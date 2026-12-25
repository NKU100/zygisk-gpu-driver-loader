/* Copyright 2022-2023 John "topjohnwu" Wu
 *
 * Permission to use, copy, modify, and/or distribute this software for any
 * purpose with or without fee is hereby granted.
 *
 * THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH
 * REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY
 * AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT,
 * INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM
 * LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR
 * OTHER TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR
 * PERFORMANCE OF THIS SOFTWARE.
 */

/*
 * Architecture note:
 *   preAppSpecialize() retains zygote privileges, including SELinux restrictions.
 *   Log lines are sent to the companion process (root) via IPC,
 *   and the companion appends them to daily files under logs/.
 *
 * Companion protocol (uint8_t opcode first):
 *   OP_READ_CONFIG (0): companion replies with uint32_t len + config bytes.
 *   OP_WRITE_LOG   (1): module sends uint32_t len + log line; companion returns nothing.
 *   OpenDriverOpcode (2): bounded driver ID and filename; companion replies with a validated file FD.
 */

#include <unistd.h>
#include <android/log.h>
#include <dirent.h>
#include <fcntl.h>
#include <string>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <mutex>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/socket.h>
#include <sys/syscall.h>

#include "zygisk.hpp"
#include "driver_loader.h"
#include "companion_fd.h"
#include "runtime_log.h"
#include "log_tag.h"

using zygisk::Api;
using zygisk::AppSpecializeArgs;
using zygisk::ServerSpecializeArgs;

// Write exactly n bytes, handling partial writes.
static ssize_t write_all(int fd, const void *buf, size_t n) {
    const char *p = static_cast<const char *>(buf);
    size_t left = n;
    while (left > 0) {
        ssize_t written = write(fd, p, left);
        if (written < 0 && errno == EINTR) continue;
        if (written <= 0) return written;
        p += written;
        left -= (size_t)written;
    }
    return (ssize_t)n;
}

static bool socket_transfer(int fd, void *buffer, size_t size, bool writing) {
    auto *p = static_cast<char *>(buffer);
    while (size) {
        ssize_t n = writing ? send(fd, p, size, MSG_NOSIGNAL) : read(fd, p, size);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        p += n;
        size -= n;
    }
    return true;
}

#if !defined(MODULE_ID) || !defined(MODULE_LOG_TAG)
#error "MODULE_ID and MODULE_LOG_TAG must be defined by the build from module.gradle.kts"
#endif
#define LOG_TAG    MODULE_LOG_TAG
#define DATA_DIR    "/data/adb/" MODULE_ID
#define CONFIG_PATH DATA_DIR "/config.json"
#define LOG_DIR     DATA_DIR "/logs"
#define LOG_LOCK_PATH DATA_DIR "/log.lock"

// IPC opcodes
static constexpr uint8_t OP_READ_CONFIG = 0;
static constexpr uint8_t OP_WRITE_LOG   = 1;

static constexpr mode_t LOG_DIR_MODE = 0700;
static constexpr mode_t LOG_FILE_MODE = 0600;
static constexpr int LOG_RETENTION_DAYS = 3;
static constexpr off_t LOG_MAX_BYTES = 10LL * 1024 * 1024;

struct LogDate {
    int year;
    int month;
    int day;
};

static bool isLeapYear(int year) {
    return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0;
}

static bool isValidDate(const LogDate &date) {
    if (date.year < 1970 || date.year > 9999 || date.month < 1 || date.month > 12) {
        return false;
    }
    static constexpr int days[] = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
    int maxDay = days[date.month - 1];
    if (date.month == 2 && isLeapYear(date.year)) maxDay = 29;
    return date.day >= 1 && date.day <= maxDay;
}

static bool dateLess(const LogDate &left, const LogDate &right) {
    if (left.year != right.year) return left.year < right.year;
    if (left.month != right.month) return left.month < right.month;
    return left.day < right.day;
}

static bool parseFixedDigits(const char *text, int count, int &value) {
    int result = 0;
    for (int i = 0; i < count; ++i) {
        char c = text[i];
        if (c < '0' || c > '9') return false;
        result = result * 10 + (c - '0');
    }
    value = result;
    return true;
}

static bool parseDatePrefix(const char *text, size_t size, LogDate &date) {
    if (size < 10 || text[4] != '-' || text[7] != '-') return false;
    LogDate parsed{};
    return parseFixedDigits(text, 4, parsed.year) &&
        parseFixedDigits(text + 5, 2, parsed.month) &&
        parseFixedDigits(text + 8, 2, parsed.day) &&
        isValidDate(parsed) &&
        (date = parsed, true);
}

static bool parseLogFileName(const char *name, LogDate &date, unsigned int &index) {
    size_t size = strlen(name);
    if (size < 14 || !parseDatePrefix(name, size, date)) return false;

    if (name[10] == '.') {
        if (strcmp(name + 11, "log") != 0) return false;
        index = 0;
        return true;
    }
    if (name[10] != '-') return false;

    unsigned int rotation = 0;
    size_t pos = 11;
    bool hasDigit = false;
    while (pos < size && name[pos] != '.') {
        char c = name[pos];
        if (c < '0' || c > '9' || rotation > 100000000U) return false;
        rotation = rotation * 10U + (unsigned int)(c - '0');
        hasDigit = true;
        ++pos;
    }
    if (!hasDigit || pos >= size || strcmp(name + pos, ".log") != 0) return false;
    index = rotation;
    return true;
}

static LogDate currentLocalDate() {
    time_t now = time(nullptr);
    struct tm local{};
    if (now == (time_t)-1 || localtime_r(&now, &local) == nullptr) {
        return LogDate{1970, 1, 1};
    }
    return LogDate{local.tm_year + 1900, local.tm_mon + 1, local.tm_mday};
}

static bool extractLogDate(const std::string &line, LogDate &date) {
    return parseDatePrefix(line.data(), line.size(), date);
}

static std::string logPathFor(const LogDate &date, unsigned int index) {
    char name[64];
    if (index == 0) {
        snprintf(name, sizeof(name), "%04d-%02d-%02d.log", date.year, date.month, date.day);
    } else {
        snprintf(name, sizeof(name), "%04d-%02d-%02d-%u.log",
            date.year, date.month, date.day, index);
    }
    return std::string(LOG_DIR) + "/" + name;
}

static bool ensureLogDirectory() {
    if (mkdir(LOG_DIR, LOG_DIR_MODE) < 0 && errno != EEXIST) return false;
    return chmod(LOG_DIR, LOG_DIR_MODE) == 0;
}

static bool lockLogWriter(int &lockFd) {
    lockFd = open(LOG_LOCK_PATH, O_RDWR | O_CREAT | O_CLOEXEC, LOG_FILE_MODE);
    if (lockFd < 0) return false;
    fchmod(lockFd, LOG_FILE_MODE);
    while (flock(lockFd, LOCK_EX) < 0) {
        if (errno == EINTR) continue;
        close(lockFd);
        lockFd = -1;
        return false;
    }
    return true;
}

static void cleanupExpiredLogs(const LogDate &today) {
    struct tm cutoffTm{};
    cutoffTm.tm_year = today.year - 1900;
    cutoffTm.tm_mon = today.month - 1;
    cutoffTm.tm_mday = today.day - (LOG_RETENTION_DAYS - 1);
    cutoffTm.tm_hour = 12;
    cutoffTm.tm_isdst = -1;
    if (mktime(&cutoffTm) == (time_t)-1) return;
    LogDate cutoff{cutoffTm.tm_year + 1900, cutoffTm.tm_mon + 1, cutoffTm.tm_mday};

    DIR *dir = opendir(LOG_DIR);
    if (!dir) return;
    while (struct dirent *entry = readdir(dir)) {
        if (entry->d_name[0] == '.') continue;
        LogDate date{};
        unsigned int index = 0;
        if (!parseLogFileName(entry->d_name, date, index)) continue;
        (void)index;
        if (!dateLess(date, cutoff)) continue;
        std::string path = std::string(LOG_DIR) + "/" + entry->d_name;
        unlink(path.c_str());
    }
    closedir(dir);
}

static unsigned int findHighestLogIndex(const LogDate &date) {
    unsigned int highest = 0;
    DIR *dir = opendir(LOG_DIR);
    if (!dir) return 0;
    while (struct dirent *entry = readdir(dir)) {
        if (entry->d_name[0] == '.') continue;
        LogDate entryDate{};
        unsigned int index = 0;
        if (!parseLogFileName(entry->d_name, entryDate, index)) continue;
        if (entryDate.year != date.year || entryDate.month != date.month ||
            entryDate.day != date.day) {
            continue;
        }
        if (index > highest) highest = index;
    }
    closedir(dir);
    return highest;
}

static int openLogFileForWrite(const LogDate &date, size_t lineSize) {
    unsigned int index = findHighestLogIndex(date);
    for (unsigned int attempts = 0; attempts < 1000000; ++attempts) {
        std::string path = logPathFor(date, index);
        struct stat st{};
        if (stat(path.c_str(), &st) == 0) {
            if (st.st_size > 0 && st.st_size >= LOG_MAX_BYTES) {
                ++index;
                continue;
            }
            if (st.st_size > 0 && st.st_size + (off_t)lineSize > LOG_MAX_BYTES) {
                ++index;
                continue;
            }
        }
        int fd = open(path.c_str(), O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, LOG_FILE_MODE);
        if (fd >= 0) fchmod(fd, LOG_FILE_MODE);
        return fd;
    }
    return -1;
}

static void companion_appendLog(const std::string &line) {
    static std::mutex logMutex;
    std::lock_guard<std::mutex> guard(logMutex);

    int lockFd = -1;
    if (!lockLogWriter(lockFd)) return;
    if (!ensureLogDirectory()) {
        close(lockFd);
        return;
    }

    LogDate today = currentLocalDate();
    static int lastCleanupDate = -1;
    int todayKey = today.year * 10000 + today.month * 100 + today.day;
    if (lastCleanupDate != todayKey) {
        cleanupExpiredLogs(today);
        lastCleanupDate = todayKey;
    }

    LogDate targetDate = today;
    extractLogDate(line, targetDate);
    int fd = openLogFileForWrite(targetDate, line.size());
    if (fd >= 0) {
        write_all(fd, line.data(), line.size());
        close(fd);
    }
    close(lockFd);
}

static void companion_handler(int sock) {
    uint8_t op = OP_READ_CONFIG;
    if (read(sock, &op, 1) != 1) return;

    if (op == OP_READ_CONFIG) {
        std::string config;
        int cfd = open(CONFIG_PATH, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
        if (cfd >= 0) {
            struct stat st{};
            if (fstat(cfd, &st) || !S_ISREG(st.st_mode) || st.st_size > gpu::MaxConfigBytes) {
                close(cfd);
                cfd = -1;
            }
        }
        if (cfd >= 0) {
            char buf[4096];
            ssize_t n;
            while ((n = read(cfd, buf, sizeof(buf))) > 0) {
                config.append(buf, n);
                if (config.size() > gpu::MaxConfigBytes) { config.clear(); break; }
            }
            if (n < 0) config.clear();
            close(cfd);
        }
        uint32_t len = (uint32_t)config.size();
        socket_transfer(sock, &len, sizeof(len), true);
        if (len > 0) socket_transfer(sock, config.data(), len, true);

    } else if (op == gpu::OpenDriverOpcode) {
        gpu::serveDriverFile(sock, op);
    } else if (op == gpu::PrepareDriverOpcode) {
        gpu::serveDriverPreparation(sock);
    } else if (op == gpu::RuntimeLogOpcode) {
        uint32_t process = 0;
        if (!socket_transfer(sock, &process, sizeof(process), false) || process == 0 || process > INT32_MAX) return;
        int channel = gpu::companion_fd::receiveFileReply(sock);
        static gpu::RuntimeLogHub hub(companion_appendLog);
        constexpr int requiredSeals = F_SEAL_SHRINK | F_SEAL_GROW | F_SEAL_SEAL;
        int seals = channel >= 0 ? fcntl(channel, F_GET_SEALS) : -1;
        bool accepted = channel >= 0 &&
            seals >= 0 && (seals & requiredSeals) == requiredSeals &&
            hub.add(channel, static_cast<pid_t>(process));
        if (channel >= 0) close(channel);
        uint8_t reply = accepted ? 1 : 0;
        socket_transfer(sock, &reply, sizeof(reply), true);
    } else if (op == OP_WRITE_LOG) {
        uint32_t len = 0;
        if (!socket_transfer(sock, &len, sizeof(len), false) || len == 0 || len > 65536) return;
        std::string line(len, '\0');
        ssize_t nread = 0;
        while (nread < (ssize_t)len) {
            ssize_t r = read(sock, &line[(size_t)nread], (size_t)(len - (uint32_t)nread));
            if (r <= 0) return;
            nread += r;
        }
        companion_appendLog(line);
    }
}

static char levelChar(int prio) {
    switch (prio) {
        case ANDROID_LOG_VERBOSE: return 'V';
        case ANDROID_LOG_DEBUG:   return 'D';
        case ANDROID_LOG_WARN:    return 'W';
        case ANDROID_LOG_ERROR:   return 'E';
        default:                  return 'I';
    }
}

/**
 * Build a dated logcat-time-format line and send it to the companion for writing.
 * Also calls __android_log_print so logcat still works normally.
 */
static gpu::RuntimeLogSender runtimeLogSender;
static std::string runtimeProcess;

static std::string logLine(int prio, const char *tag, const char *msg) {
    // Always log to logcat (works fine from app context)
    __android_log_print(prio, tag, "%s", msg);

    // Build formatted line: "YYYY-MM-DD HH:MM:SS.mmm  PID  TID  L TAG: msg\n"
    struct timespec ts{};
    clock_gettime(CLOCK_REALTIME, &ts);
    struct tm tm{};
    localtime_r(&ts.tv_sec, &tm);
    int ms = (int)(ts.tv_nsec / 1000000);

    char line[4096];
    int len = snprintf(line, sizeof(line),
        "%04d-%02d-%02d %02d:%02d:%02d.%03d %5d %5d %c %-16s: %s\n",
        tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday,
        tm.tm_hour, tm.tm_min, tm.tm_sec, ms,
        (int)getpid(), (int)gettid(),
        levelChar(prio), tag, msg);
    if (len <= 0 || len >= static_cast<int>(sizeof(line))) return {};
    return std::string(line, len);
}

static void runtimeLog(int prio, const char *message) {
    std::string identified = "process=" + runtimeProcess + " " + message;
    if (!runtimeLogSender.send(logLine(prio, gpu::LogTag, identified.c_str())))
        __android_log_print(ANDROID_LOG_WARN, gpu::LogTag, "runtime log queue unavailable or full");
}

static void remoteLog(Api *api, int prio, const char *tag, const char *msg) {
    std::string line = logLine(prio, tag, msg);
    if (line.empty()) return;

    // Send to companion (root) via IPC
    int sock = api->connectCompanion();
    if (sock < 0) return;

    uint8_t op = OP_WRITE_LOG;
    uint32_t msgLen = static_cast<uint32_t>(line.size());
    socket_transfer(sock, &op, 1, true);
    socket_transfer(sock, &msgLen, sizeof(msgLen), true);
    socket_transfer(sock, line.data(), line.size(), true);
    close(sock);
}

class MyModule : public zygisk::ModuleBase {
public:
    void onLoad(Api *api, JNIEnv *env) override {
        this->api = api;
        this->env = env;
    }

    void preAppSpecialize(AppSpecializeArgs *args) override {
        if (handled) return;
        handled = true;
        if (!args->nice_name) {
            api->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        const char *process = env->GetStringUTFChars(args->nice_name, nullptr);
        if (!process) {
            env->ExceptionClear();
            api->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        std::string processName(process);
        env->ReleaseStringUTFChars(args->nice_name, process);
        std::string dataDir;
        if (args->app_data_dir) {
            const char *data = env->GetStringUTFChars(args->app_data_dir, nullptr);
            if (data) {
                dataDir = data;
                env->ReleaseStringUTFChars(args->app_data_dir, data);
            } else {
                env->ExceptionClear();
            }
        }
        preSpecialize(processName, dataDir, args->uid, args->gid);
    }

    void postAppSpecialize(const AppSpecializeArgs *) override {
        if (prepared.result.status != gpu::DriverLoadStatus::Prepared) return;
        const auto &result = driverLoader.activate(api, prepared, env);
        std::string diagnostic = "target=" + targetPackage + " process=" + processName +
            " status=" + gpu::statusName(result.status) + " reason=" + result.reason +
            " driverPath=" + result.driverPath + " hookPath=" + result.hookPath;
        const bool installed = result.status == gpu::DriverLoadStatus::HookInstalled;
        if (!installed) {
            diagnostic += "; fallback to system driver";
        }
        runtimeLog(installed ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, diagnostic.c_str());
    }

    void preServerSpecialize(ServerSpecializeArgs *args) override {
        api->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
    }

private:
    Api *api = nullptr;
    JNIEnv *env = nullptr;
    bool handled = false;
    gpu::DriverLoader driverLoader;
    gpu::Prepared prepared{{gpu::DriverLoadStatus::NotTargeted, "not prepared", {}, {}}, {}, {}, {}};
    std::string processName;
    std::string targetPackage;

    void preSpecialize(const std::string &processName, const std::string &dataDir, uid_t uid, gid_t gid) {
        this->processName = processName;
        // Read config from companion (OP_READ_CONFIG)
        std::string configJson;
        int sock = api->connectCompanion();
        if (sock >= 0) {
            timeval timeout{2, 0};
            setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));
            setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout));
            uint8_t op = OP_READ_CONFIG;
            socket_transfer(sock, &op, 1, true);
            uint32_t len = 0;
            if (socket_transfer(sock, &len, sizeof(len), false) && len > 0 && len <= gpu::MaxConfigBytes) {
                configJson.resize(len);
                if (!socket_transfer(sock, configJson.data(), len, false)) configJson.clear();
            }
            close(sock);
        }

        const auto selection = gpu::selectDriver(configJson, processName);
        targetPackage = selection.packageName;
        prepared = driverLoader.prepare(api, selection, dataDir, uid, gid);
        const bool targeted = selection.result.status != gpu::DriverLoadStatus::NotTargeted;
        const bool hasBinding = !selection.driverId.empty();
        switch (gpu::driverLifecycleAction(targeted, hasBinding,
                                           prepared.result.status == gpu::DriverLoadStatus::Prepared)) {
        case gpu::DriverLifecycleAction::DropModuleLibrary:
            api->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            break;
        case gpu::DriverLifecycleAction::UseSystemDriver: {
            api->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            std::string diagnostic = "target=" + targetPackage + " process=" + processName +
                " status=" + gpu::statusName(prepared.result.status) + " reason=" + prepared.result.reason +
                "; fallback to system driver";
            remoteLog(api, ANDROID_LOG_WARN, gpu::LogTag, diagnostic.c_str());
            break;
        }
        case gpu::DriverLifecycleAction::KeepModuleLibrary:
            prepareRuntimeLog();
            break;
        }
    }

    void prepareRuntimeLog() {
        runtimeProcess = processName;
        gpu::setRuntimeLogSink(runtimeLog);
        int sock = api->connectCompanion();
        if (sock < 0) return;
        int channel = static_cast<int>(syscall(__NR_memfd_create, "gpu-runtime-log", 3));
        if (channel < 0 || ftruncate(channel, sizeof(gpu::RuntimeLogQueue)) != 0 ||
            !runtimeLogSender.initialize(channel) ||
            fcntl(channel, F_ADD_SEALS, F_SEAL_SHRINK | F_SEAL_GROW | F_SEAL_SEAL) != 0) {
            if (channel >= 0) close(channel);
            close(sock);
            return;
        }
        timeval timeout{2, 0};
        setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));
        setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout));
        uint8_t opcode = gpu::RuntimeLogOpcode, accepted = 0;
        uint32_t process = static_cast<uint32_t>(getpid());
        bool connected = socket_transfer(sock, &opcode, sizeof(opcode), true) &&
            socket_transfer(sock, &process, sizeof(process), true) &&
            gpu::companion_fd::sendFileReply(sock, channel) &&
            socket_transfer(sock, &accepted, sizeof(accepted), false) && accepted == 1;
        __android_log_print(ANDROID_LOG_DEBUG, gpu::LogTag,
            "runtime log queue connected=%d", connected);
        close(channel);
        close(sock);
    }
};

REGISTER_ZYGISK_MODULE(MyModule)
REGISTER_ZYGISK_COMPANION(companion_handler)

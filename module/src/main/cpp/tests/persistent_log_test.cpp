#include <cassert>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <dirent.h>
#include <fcntl.h>
#include <fstream>
#include <iterator>
#include <mutex>
#include <string>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>

#include "example_log_fixture.h"

static std::string contents(const std::string &path) {
    std::ifstream input(path);
    return {std::istreambuf_iterator<char>(input), std::istreambuf_iterator<char>()};
}

int main() {
    const std::string dataDir = DATA_DIR;
    const std::string logsDir = dataDir + "/logs";
    assert(mkdir(logsDir.c_str(), 0700) == 0 || errno == EEXIST);

    const std::string legacyPath = dataDir + "/module.log";
    {
        std::ofstream legacy(legacyPath);
        legacy << "legacy\n";
    }
    const std::string expiredPath = logsDir + "/1970-01-01.log";
    {
        std::ofstream expired(expiredPath);
        expired << "expired\n";
    }

    const std::string first =
        "2099-01-02 10:00:00.000   100   101 I GPU     : first\n";
    const std::string second =
        "2099-01-02 10:00:01.000   100   101 I GPU     : second\n";
    companion_appendLog(first);
    companion_appendLog(second);

    const std::string dailyPath = logsDir + "/2099-01-02.log";
    assert(contents(dailyPath) == first + second);
    assert(contents(legacyPath) == "legacy\n");
    assert(access(expiredPath.c_str(), F_OK) != 0);

    struct stat st{};
    assert(stat(dailyPath.c_str(), &st) == 0 && (st.st_mode & 0777) == 0600);
    assert(stat(logsDir.c_str(), &st) == 0 && (st.st_mode & 0777) == 0700);

    const std::string fullDayPath = logsDir + "/2099-01-03.log";
    int fd = open(fullDayPath.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
    assert(fd >= 0);
    assert(ftruncate(fd, LOG_MAX_BYTES) == 0);
    close(fd);

    const std::string rotated =
        "2099-01-03 10:00:00.000   100   101 I GPU     : rotated\n";
    companion_appendLog(rotated);

    const std::string rotationPath = logsDir + "/2099-01-03-1.log";
    assert(contents(rotationPath) == rotated);
    assert(stat(fullDayPath.c_str(), &st) == 0 && st.st_size == LOG_MAX_BYTES);
    return 0;
}

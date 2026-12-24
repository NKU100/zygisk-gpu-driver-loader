#pragma once

#include <cstddef>
#include <string>
#include <string_view>

namespace gpu {
inline constexpr size_t MaxDriverRequestReasonLength = 512;

inline std::string sanitizeDriverRequestReason(
    std::string_view reason, size_t maxLength = MaxDriverRequestReasonLength) {
    if (maxLength == 0) return {};
    std::string sanitized;
    sanitized.reserve(reason.size() < maxLength ? reason.size() : maxLength);
    bool pendingSpace = false;
    for (unsigned char value : reason) {
        if (sanitized.size() >= maxLength) break;
        const bool whitespace = value == ' ' || value == '\r' || value == '\n' ||
            value == '\t' || value < 0x20 || value == 0x7f;
        if (whitespace) {
            pendingSpace = !sanitized.empty();
            continue;
        }
        if (pendingSpace) {
            if (sanitized.size() + 1 >= maxLength) break;
            sanitized.push_back(' ');
            pendingSpace = false;
        }
        sanitized.push_back(static_cast<char>(value));
    }
    return sanitized;
}

inline std::string formatDriverRequestMessage(
    std::string_view prefix, const char *filename, const char *status,
    const std::string &selectedPath, std::string_view reason = {}) {
    std::string message;
    message.reserve(prefix.size() + 40 + selectedPath.size() + reason.size());
    message.append(prefix);
    message.append(" request=");
    message.append(filename ? filename : "<null>");
    message.append(" status=");
    message.append(status);
    message.append(" selectedPath=");
    message.append(selectedPath);
    const std::string sanitizedReason = sanitizeDriverRequestReason(reason);
    if (!sanitizedReason.empty()) {
        message.append(" reason=");
        message.append(sanitizedReason);
    }
    return message;
}
}

package io.github.nku100.webui.platform

/** Device local time, yyyy-MM-dd HH:mm:ss, including the offset in effect on the release date. */
internal expect fun localTimestamp(epochMillis: Long): String

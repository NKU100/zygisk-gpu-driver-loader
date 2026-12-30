package io.github.nku100.webui.platform

/** Device local time, yyyy-MM-dd HH:mm:ss, including the offset in effect on the release date. */
internal expect fun localTimestamp(epochMillis: Long): String

/** Format GitHub's calendar date without moving it across time zones. */
internal expect fun releaseDate(isoDate: String, language: String): String

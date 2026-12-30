package io.github.nku100.webui.platform

@JsFun("""millis => {
    const date = new Date(millis);
    return new Date(millis - date.getTimezoneOffset() * 60000).toISOString().slice(0,19).replace('T', ' ');
}""")
private external fun formatLocalTimestamp(millis: Double): String

internal actual fun localTimestamp(epochMillis: Long): String = formatLocalTimestamp(epochMillis.toDouble())

@JsFun("""(isoDate, language) => {
    const date = new Date(isoDate + "T00:00:00Z");
    if (!Number.isFinite(date.getTime()) || !date.toISOString().startsWith(isoDate)) return "";
    return date.toLocaleDateString(language, {dateStyle: "medium", timeZone: "UTC"});
}""")
private external fun formatReleaseDate(isoDate: String, language: String): String

internal actual fun releaseDate(isoDate: String, language: String): String = formatReleaseDate(isoDate, language)

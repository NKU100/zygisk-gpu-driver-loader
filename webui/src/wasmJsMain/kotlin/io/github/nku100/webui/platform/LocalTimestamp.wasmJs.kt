package io.github.nku100.webui.platform

@JsFun("""millis => {
    const date = new Date(millis);
    return new Date(millis - date.getTimezoneOffset() * 60000).toISOString().slice(0,19).replace('T', ' ');
}""")
private external fun formatLocalTimestamp(millis: Double): String

internal actual fun localTimestamp(epochMillis: Long): String = formatLocalTimestamp(epochMillis.toDouble())

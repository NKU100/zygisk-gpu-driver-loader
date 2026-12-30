package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.random.Random

private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

internal const val STALE_SNAPSHOT = 73

// Lock a stable sibling, never the inode replaced by mv. Every command runs in a separate shell.
internal suspend fun publishUnderLock(path: String, execute: RootCommand, body: String): Boolean {
    val result = execute(
        """
        (
          set -e
          umask 077
          {
            flock 9
            $body
          } 9>${quote("$path.lock")}
        )
        """.trimIndent(),
    )
    if (result.errno == STALE_SNAPSHOT) return false
    check(result.errno == 0) { result.stderr.ifBlank { "Configuration write failed (${result.errno})" } }
    return true
}

internal suspend fun replaceConfigFile(
    path: String,
    expected: String?,
    content: String,
    files: FileStore,
    commands: CommandRunner,
    verifyDrivers: String = "",
): Boolean {
    val prefix = "$path.tmp-${Random.nextLong().toULong().toString(16)}-${Random.nextLong().toULong().toString(16)}"
    val target = quote(path)
    val original = quote("$prefix.before")
    val pending = quote("$prefix.next")
    val cleanup = "rm -f $original $pending"
    var completed = false
    try {
        val verify = if (expected == null) {
            "[ ! -e $target ] || exit $STALE_SNAPSHOT"
        } else {
            files.write("$prefix.before", expected)
            """
            [ -e $target ] || exit $STALE_SNAPSHOT
            [ -f $target ] || exit 1
            cmp -s $original $target || { [ "$?" = 1 ] && exit $STALE_SNAPSHOT; exit 1; }
            """.trimIndent()
        }
        files.write("$prefix.next", content)
        val committed = publishUnderLock(
            path, commands::exec,
            """
            trap ${quote(cleanup)} EXIT
            [ ! -L $target ] || exit 1
            $verify
            $verifyDrivers
            chmod 600 $pending
            mv -T $pending $target
            """.trimIndent(),
        )
        completed = true
        return committed
    } finally {
        if (!completed) withContext(NonCancellable) { runCatching { commands.exec(cleanup) } }
    }
}

// Driver mutations use shell I/O. Compare the digest of the exact bytes decoded
// earlier, so the command stays short even with a large driver index or config.
internal fun requireSnapshot(path: String, original: String): String {
    val file = quote(path)
    if (original.isEmpty()) return "[ ! -s $file ] || exit $STALE_SNAPSHOT"
    val digest = Sha256.digestHex(original.encodeToByteArray())
    return """hash=$(sha256sum $file) || exit 1; [ "${'$'}{hash%% *}" = '$digest' ] || exit $STALE_SNAPSHOT"""
}

internal suspend fun stageRootText(path: String, content: String, execute: RootCommand) {
    suspend fun checked(command: String) {
        check(execute(command).errno == 0) { "Failed to stage $path" }
    }
    checked("umask 077; : > ${quote(path)}")
    val bytes = content.encodeToByteArray()
    var offset = 0
    RootFileTransfer.transfer(
        read = { buffer ->
            if (offset == bytes.size) -1 else {
                val count = minOf(buffer.size, bytes.size - offset)
                bytes.copyInto(buffer, 0, offset, offset + count)
                offset += count
                count
            }
        },
        appendBase64 = { chunk ->
            checked("printf '%s' ${quote(chunk)} | base64 -d >> ${quote(path)}")
        },
    )
}

/** Reset bindings only if the configuration used to identify them is still current. */
internal suspend fun publishReset(expected: String, config: ModuleConfig, execute: RootCommand): String {
    val path = ModuleInfo.CONFIG_PATH
    val temp = "$path.tmp-${Random.nextLong().toULong().toString(16)}-${Random.nextLong().toULong().toString(16)}"
    val content = ConfigRepository.encode(config, expected)
    try {
        stageRootText(temp, content, execute)
        val body = requireSnapshot(path, expected) + "\nmv ${quote(temp)} ${quote(path)}"
        if (!publishUnderLock(path, execute, body)) throw ConfigConflict()
        return content
    } finally {
        withContext(NonCancellable) { runCatching { execute("rm -f ${quote(temp)}") } }
    }
}

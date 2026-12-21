package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.ShellResult
import kotlinx.serialization.json.Json
import kotlin.random.Random

/**
 * Reads module configuration JSON through [files]. When [rootExecutor] is supplied,
 * writes use the same root-side atomic replacement as driver registry mutations so
 * native readers never observe a partially written config.
 */
class ConfigRepository(
    private val files: FileStore,
    private val configPath: String = ModuleInfo.CONFIG_PATH,
    private val rootExecutor: (suspend (String) -> ShellResult)? = null,
) {
    internal fun decode(content: String): ModuleConfig = decodeConfig(content)

    internal fun encode(config: ModuleConfig): String = encodeConfig(config)

    suspend fun load(): ModuleConfig {
        if (!files.exists(configPath)) return ModuleConfig()
        val content = files.read(configPath)
        return decode(content)
    }

    suspend fun save(config: ModuleConfig) {
        val executor = rootExecutor
        if (executor != null) {
            saveWith(config, executor, configPath)
            return
        }
        val content = encode(config)
        RepositoryMutationGuard.mutate {
            files.write(configPath, content)
        }
    }

    companion object {
        private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

        /** Default root configuration path used by root-side driver mutations. */
        var configPath: String = ModuleInfo.CONFIG_PATH

        internal fun decode(content: String): ModuleConfig = decodeConfig(content)

        internal fun encode(config: ModuleConfig): String = encodeConfig(config)

        internal suspend fun saveWith(config: ModuleConfig, execute: RootCommand, path: String? = null) {
            RepositoryMutationGuard.mutate {
                saveWithinMutation(config, execute, path)
            }
        }

        internal suspend fun saveWithinMutation(config: ModuleConfig, execute: RootCommand, path: String? = null) {
            val target = path ?: configPath
            val temporary = "$target.tmp-${Random.nextLong().toULong().toString(16)}-${Random.nextLong().toULong().toString(16)}"
            suspend fun checked(command: String) {
                val result = execute(command)
                if (result.errno != 0) {
                    throw IllegalStateException(
                        "Failed to save config: ${result.stderr.ifBlank { "errno=${result.errno}" }}",
                    )
                }
            }
            try {
                checked(": > ${quote(temporary)}")
                val bytes = encodeConfig(config).encodeToByteArray()
                var offset = 0
                RootFileTransfer.transfer(
                    read = { buffer ->
                        if (offset == bytes.size) {
                            -1
                        } else {
                            val count = minOf(buffer.size, bytes.size - offset)
                            bytes.copyInto(buffer, 0, offset, offset + count)
                            offset += count
                            count
                        }
                    },
                    appendBase64 = { chunk ->
                        checked("printf '%s' ${quote(chunk)} | base64 -d >> ${quote(temporary)}")
                    },
                )
                checked("mv ${quote(temporary)} ${quote(target)}")
            } finally {
                runCatching { execute("rm -f ${quote(temporary)}") }
            }
        }

        private fun decodeConfig(content: String): ModuleConfig =
            (if (content.isBlank()) {
                ModuleConfig()
            } else {
                json.decodeFromString(ModuleConfig.serializer(), content)
            }).withNormalizedTargetPackages()

        private fun encodeConfig(config: ModuleConfig): String =
            json.encodeToString(ModuleConfig.serializer(), config.withNormalizedTargetPackages())

        private fun quote(value: String): String = "'${value.replace("'", "'\\''")}'"
    }
}

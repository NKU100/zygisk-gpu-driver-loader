package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.PlatformBridge
import io.github.nku100.webui.platform.ShellResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import kotlin.coroutines.cancellation.CancellationException

@Serializable
data class DriverRecord(
    val driverId: String,
    val name: String,
    val libraryName: String,
    val abi: String,
    val importedAtEpochMillis: Long,
    val archiveSha256: String,
    val source: DriverImportSource = DriverImportSource(),
) {
    fun info() = DriverInfo(
        driverId = driverId,
        name = name,
        libraryName = libraryName,
        abi = abi,
        importedAtEpochMillis = importedAtEpochMillis,
        archiveSha256 = archiveSha256,
        source = source.sanitized(),
    )
}

enum class DriverDeleteResult { DELETED, BOUND, NOT_FOUND, INVALID_ID, IO_ERROR }

data class DriverDeleteOutcome(
    val result: DriverDeleteResult,
    val updatedConfig: ModuleConfig? = null,
    val resetPackageNames: List<String> = emptyList(),
)

internal class DriverStoreException(val code: DriverArchiveError) : Exception(code.name)
internal typealias RootCommand = suspend (String) -> ShellResult

/** Root-owned driver registry. Only completed directories referenced by index.json are visible. */
object DriverRepository {
    private val json = Json { ignoreUnknownKeys = true }
    private val root = "/data/adb/${ModuleInfo.MODULE_ID}/drivers"
    private val indexPath = "$root/index.json"
    private val idPattern = Regex("[0-9a-f]{64}:arm64-v8a:[0-9a-f]+")
    private val libraryPattern = Regex("[^/\\\\\u0000]+")
    private const val HELPER_CLASS = "io.github.nku100.gpudriver.DriverHelper"
    private const val HELPER_DEX = "driver-helper.dex"
    private const val APP_PROCESS = "/system/bin/app_process"
    private const val FILE_CHECK_BATCH_SIZE = 8

    internal suspend fun importDriverZip(
        path: String,
        fileName: String,
        onProgress: (DriverImportProgress) -> Unit,
    ): DriverImportResult = importDriverArchive(
        path = path,
        operationNonce = nonce(),
        expectedSha256 = null,
        source = DriverImportSource(DriverImportSourceKind.LOCAL_ZIP, fileName = fileName),
        onProgress = onProgress,
    )

    suspend fun downloadAndImportDriver(
        asset: DriverReleaseAsset,
        onProgress: (DriverImportProgress) -> Unit,
    ): DriverImportResult {
        if (asset.sizeBytes !in 1..DriverSources.MAX_ARCHIVE_BYTES ||
            !DriverSources.isTrustedDownloadUrl(asset.repository, asset.downloadUrl)) {
            return DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
        }
        val operationNonce = nonce()
        val downloadPath = "$root/.download-$operationNonce.zip"
        val partialPath = "$downloadPath.part"
        val pidPath = "$root/.download-$operationNonce.pid"
        val statusPath = "$root/.download-$operationNonce.status"
        val execute: RootCommand = PlatformBridge::exec
        var runnerPid = ""
        var downloadStarted = false
        var downloadFinished = false
        try {
            currentCoroutineContext().ensureActive()
            val started = withContext(NonCancellable) {
                execute(startDownloadCommand(asset, root, operationNonce, partialPath, downloadPath, pidPath, statusPath))
                    .also { downloadStarted = it.errno == 0 }
            }
            if (!downloadStarted) return DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
            runnerPid = started.stdout.trim().lineSequence().lastOrNull().orEmpty()
            if (!runnerPid.matches(Regex("[0-9]+"))) {
                return DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
            }
            repeat(600) {
                delay(500)
                val poll = execute(downloadProgressCommand(partialPath, downloadPath, statusPath))
                if (poll.errno != 0) return DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
                val fields = poll.stdout.trim().lines()
                val status = fields.getOrNull(0).orEmpty().trim()
                val bytes = fields.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
                if (bytes !in 0..asset.sizeBytes) {
                    return DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
                }
                onProgress(DriverImportProgress(DriverImportPhase.DOWNLOADING, bytes, asset.sizeBytes))
                when (status) {
                    "DONE" -> {
                        downloadFinished = true
                        currentCoroutineContext().ensureActive()
                        return importDriverArchive(
                            downloadPath,
                            operationNonce,
                            asset.sha256,
                            DriverImportSource(
                                kind = DriverImportSourceKind.ONLINE_RELEASE,
                                repository = asset.repository,
                                releaseTag = asset.releaseTag,
                            ),
                            onProgress,
                        )
                    }
                    "FAILED" -> {
                        downloadFinished = true
                        return DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
                    }
                }
            }
            return DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
        } finally {
            if (downloadStarted) withContext(NonCancellable) {
                runCatching {
                    val runner = runnerPid.ifEmpty { "0" }
                    execute(cancelDownloadCommand(partialPath, downloadPath, pidPath, statusPath, runner, !downloadFinished))
                }
            }
        }
    }

    private suspend fun importDriverArchive(
        path: String,
        operationNonce: String,
        expectedSha256: String?,
        source: DriverImportSource,
        onProgress: (DriverImportProgress) -> Unit,
    ): DriverImportResult {
        val execute: RootCommand = PlatformBridge::execDriverImport
        onProgress(DriverImportProgress(DriverImportPhase.EXTRACTING))
        return stageAndPublish(operationNonce, PlatformBridge.currentTimeMillis(), execute, source) { stageDir ->
            val downloaded = source.kind == DriverImportSourceKind.ONLINE_RELEASE
            withDriverStageIo(path, stageDir, downloaded, execute) { io ->
                DriverStager.stage(io, stageDir.substringAfterLast('/'), expectedSha256, onProgress)
            }
        }
    }

    internal suspend fun stageAndPublish(
        operationNonce: String,
        importedAtEpochMillis: Long,
        execute: RootCommand,
        source: DriverImportSource,
        stage: suspend (stageDir: String) -> DriverStagedImport,
    ): DriverImportResult {
        if (!operationNonce.matches(Regex("[0-9a-f]{1,64}"))) {
            return DriverImportResult.Rejected(DriverArchiveError.INVALID_ZIP)
        }
        val stageName = ".stage-$operationNonce"
        val stageDir = "$root/$stageName"
        var owned = false
        try {
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                checked(
                    "( umask 077; mkdir -p ${quote(root)} && test -d ${quote(root)} && " +
                        "test ! -L ${quote(root)} && mkdir ${quote(stageDir)} )",
                    execute,
                )
                owned = true
            }
            currentCoroutineContext().ensureActive()
            val staged = stage(stageDir)
            if (staged.stageName != stageName) throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
            currentCoroutineContext().ensureActive()
            // publishStaged owns the directory from here, including rollback on failure.
            owned = false
            return publishStaged(staged, importedAtEpochMillis, execute, source)
        } catch (error: DriverStoreException) {
            return DriverImportResult.Rejected(error.code)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return DriverImportResult.Rejected(DriverArchiveError.STORAGE_ERROR)
        } finally {
            if (owned) removeStage(stageDir, execute)
        }
    }

    private suspend fun removeStage(stage: String, execute: RootCommand) {
        withContext(NonCancellable) {
            runCatching { execute("rm -rf ${quote(stage)}") }
        }
    }

    internal fun startDownloadCommand(
        asset: DriverReleaseAsset,
        driversRoot: String,
        nonce: String,
        partialPath: String,
        downloadPath: String,
        pidPath: String,
        statusPath: String,
    ): String {
        val download = appProcessHelperCommand(
            "download",
            asset.downloadUrl,
            driversRoot,
            nonce,
            asset.sizeBytes.toString(),
        )
        val runnerPath = "$pidPath.runner"
        val available = listOf(partialPath, downloadPath, pidPath, runnerPath, statusPath)
            .joinToString(" && ") { "test ! -e ${quote(it)} && test ! -L ${quote(it)}" }
        return "mkdir -p ${quote(driversRoot)} && test ! -L ${quote(driversRoot)} && $available && { " +
            "(child=; trap 'child=\${child:-\$!}; [ -z \"\$child\" ] || kill -TERM \"\$child\" 2>/dev/null; exit 143' TERM INT; " +
            "$download & " +
            "child=\$!; printf '%s' \"\$child\" > ${quote(pidPath)}; wait \"\$child\"; code=\$?; " +
            "size=\$(wc -c < ${quote(downloadPath)} 2>/dev/null || echo 0); " +
            "if [ \"\$code\" -eq 0 ] && [ \"\$size\" -eq ${asset.sizeBytes} ]; then printf DONE > ${quote(statusPath)}; " +
            "else rm -f ${quote(partialPath)} ${quote(downloadPath)}; printf FAILED > ${quote(statusPath)}; fi) " +
            ">/dev/null 2>&1 </dev/null & runner=\$!; printf '%s' \"\$runner\" > ${quote(runnerPath)}; printf '%s\n' \"\$runner\"; }"
    }

    private fun downloadProgressCommand(partialPath: String, downloadPath: String, statusPath: String): String =
        "status=RUNNING; [ -f ${quote(statusPath)} ] && status=\$(cat ${quote(statusPath)}); " +
            "size=0; if [ -f ${quote(downloadPath)} ]; then size=\$(wc -c < ${quote(downloadPath)}); " +
            "elif [ -f ${quote(partialPath)} ]; then size=\$(wc -c < ${quote(partialPath)}); fi; " +
            "printf '%s\n%s\n' \"\$status\" \"\$size\""

    internal fun cancelDownloadCommand(
        partialPath: String,
        downloadPath: String,
        pidPath: String,
        statusPath: String,
        runnerPid: String,
        killProcesses: Boolean,
    ): String {
        val runnerPath = "$pidPath.runner"
        return (if (killProcesses) {
            "runner=${quote(runnerPid)}; [ -n \"\$runner\" ] && [ \"\$runner\" != 0 ] || runner=\$(cat ${quote(runnerPath)} 2>/dev/null); " +
                "case \"\$runner\" in ''|0|*[!0-9]*) ;; *) kill -TERM \"\$runner\" 2>/dev/null || true ;; esac; " +
                "child=; [ -f ${quote(pidPath)} ] && child=\$(cat ${quote(pidPath)}); " +
                "case \"\$child\" in ''|0|*[!0-9]*) ;; *) kill -TERM \"\$child\" 2>/dev/null || true ;; esac; "
        } else "") +
            "rm -f ${quote(partialPath)} ${quote(downloadPath)} ${quote(pidPath)} ${quote(runnerPath)} ${quote(statusPath)}"
    }

    internal suspend fun publishStaged(
        staged: DriverStagedImport,
        importedAtEpochMillis: Long,
        execute: RootCommand = PlatformBridge::exec,
        source: DriverImportSource = DriverImportSource(),
    ): DriverImportResult {
        if (!Regex("\\.stage-[0-9a-f]{1,64}").matches(staged.stageName)) {
            return DriverImportResult.Rejected(DriverArchiveError.INVALID_ZIP)
        }
        val stage = "$root/${staged.stageName}"
        var ownsStage = true
        try {
            val normalizedSource = source.sanitized()
            if (!Regex("[0-9a-f]{64}").matches(staged.archiveSha256)) {
                throw DriverStoreException(DriverArchiveError.INVALID_ARCHIVE_HASH)
            }
            val validation = DriverArchivePolicy.validate(staged.archiveSha256, staged.entries, staged.metaJson)
            if (validation !is DriverImportResult.Accepted) return validation
            val driver = validation.driver
            if (!idPattern.matches(driver.driverId) || driver.driverId.length > 240 ||
                !libraryPattern.matches(driver.libraryName)) {
                throw DriverStoreException(DriverArchiveError.INVALID_ENTRY_PATH)
            }
            val expectedFiles = staged.entries.filter {
                it.isRegularFile && (it.path == "meta.json" || it.path.endsWith(".so"))
            }.map { it.path }.toSet()
            if (driver.libraryName !in expectedFiles) throw DriverStoreException(DriverArchiveError.LIBRARY_NOT_FOUND)
            if (staged.fileHashes.keys != expectedFiles || staged.fileHashes.values.any {
                    !Regex("[0-9a-f]{64}").matches(it)
                }) {
                throw DriverStoreException(DriverArchiveError.INVALID_ZIP)
            }
            val final = "$root/${driver.driverId}"
            checked("test -d ${quote(stage)} && test ! -L ${quote(stage)}", execute)
            val meta = quote("$stage/meta.json")
            val stagedMeta = checked("test -f $meta && test ! -L $meta && cat $meta", execute).stdout
            if (parseMeta(stagedMeta) != staged.metaJson) {
                throw DriverStoreException(DriverArchiveError.INVALID_META_JSON_ENTRY)
            }
            verifyDriverFiles(stage, staged.fileHashes, execute, isStaged = true)
            return RepositoryMutationGuard.mutate {
                val latest = readIndex(execute)
                val existing = latest.firstOrNull { it.driverId == driver.driverId }
                if (existing != null) {
                    checked("test -d ${quote(final)} && test ! -L ${quote(final)}", execute)
                    verifyDriverFiles(final, staged.fileHashes, execute, isStaged = false)
                    val updated = if (
                        existing.source.kind == DriverImportSourceKind.UNKNOWN &&
                        normalizedSource.kind != DriverImportSourceKind.UNKNOWN
                    ) {
                        existing.copy(source = normalizedSource)
                    } else {
                        existing
                    }
                    if (updated != existing) {
                        commitIndex(
                            latest.map { record ->
                                if (record.driverId == updated.driverId) updated else record
                            },
                            execute,
                        )
                    }
                    return@mutate DriverImportResult.Accepted(updated.info())
                }
                val occupied = execute("test -e ${quote(final)} || test -L ${quote(final)}")
                if (occupied.errno == 0) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
                val record = DriverRecord(
                    driverId = driver.driverId,
                    name = driver.name,
                    libraryName = driver.libraryName,
                    abi = driver.abi,
                    importedAtEpochMillis = importedAtEpochMillis,
                    archiveSha256 = staged.archiveSha256.lowercase(),
                    source = normalizedSource,
                )
                commitIndex(latest + record, execute) {
                    val from = quote(stage)
                    val to = quote(final)
                    try {
                        checked("test ! -e $to && test ! -L $to && mv $from $to", execute)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // A lost shell reply can follow a successful rename. Never adopt an occupied path.
                        checked("test ! -e $from && test ! -L $from && test -d $to && test ! -L $to", execute)
                        verifyDriverFiles(final, staged.fileHashes, execute, isStaged = false)
                    }
                    ownsStage = false
                    final
                }
                DriverImportResult.Accepted(record.info())
            }
        } catch (error: DriverStoreException) {
            return DriverImportResult.Rejected(error.code)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return DriverImportResult.Rejected(DriverArchiveError.STORAGE_ERROR)
        } finally {
            if (ownsStage) removeStage(stage, execute)
        }
    }

    // Once a directory moves, cancellation must not interrupt the index swap or its rollback.
    private suspend fun commitIndex(
        records: List<DriverRecord>,
        execute: RootCommand,
        moveStage: suspend () -> String? = { null },
    ) {
        val prepared = prepareIndex(records, execute)
        try {
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                val moved = moveStage()
                try {
                    replaceIndex(prepared, execute)
                } catch (error: CancellationException) {
                    throw error
                } catch (failure: Exception) {
                    // Only a still-present source proves the swap didn't happen. An unreachable
                    // shell must never cause us to remove files the new index may already reference.
                    val pending = quote(prepared)
                    if (execute("test -f $pending && test ! -L $pending").errno != 0) {
                        if (readIndex(execute) == records) return@withContext
                        throw failure
                    }
                    if (moved != null) {
                        try {
                            checked("rm -rf ${quote(moved)}", execute)
                        } catch (rollbackFailure: Exception) {
                            failure.addSuppressed(rollbackFailure)
                        }
                    }
                    throw failure
                }
            }
        } finally {
            discardPreparedIndex(prepared, execute)
        }
    }

    private suspend fun discardPreparedIndex(prepared: String, execute: RootCommand) {
        withContext(NonCancellable) {
            runCatching { execute("rm -f ${quote(prepared)}") }
        }
    }

    private suspend fun verifyDriverFiles(
        directory: String,
        hashes: Map<String, String>,
        execute: RootCommand,
        isStaged: Boolean,
    ) {
        val mismatch = if (isStaged) DriverArchiveError.TRANSFER_FAILED else DriverArchiveError.STORAGE_ERROR
        // Bound both the su argument and the WebView reply. Using stdin keeps filenames out of the delimited output.
        for (batch in hashes.entries.chunked(FILE_CHECK_BATCH_SIZE)) {
            val command = batch.joinToString(" && printf '!' && ") { (name, _) ->
                val path = quote("$directory/$name")
                val check = "test -f $path && test ! -L $path && sha256sum < $path"
                if (isStaged && name.endsWith(".so")) {
                    "$check && od -An -v -t x1 -N ${DriverElfHeader.SIZE} $path"
                } else check
            }
            val results = checked(command, execute).stdout.split('!')
            if (results.size != batch.size) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
            for ((index, entry) in batch.withIndex()) {
                val output = results[index]
                if (isStaged && entry.key.endsWith(".so")) {
                    val header = parseHexBytes(output.substringAfter('\n', ""))
                    if (header.size != DriverElfHeader.SIZE || !DriverElfHeader.isArm64Library(header)) {
                        throw DriverStoreException(DriverArchiveError.UNSUPPORTED_ABI)
                    }
                }
                val hash = output.substringBefore('\n').substringBefore(' ')
                if (!hash.equals(entry.value, ignoreCase = true)) throw DriverStoreException(mismatch)
            }
        }
    }

    private fun parseHexBytes(output: String): ByteArray = try {
        output.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { token ->
            token.toInt(16).also { require(it in 0..255) }.toByte()
        }.toByteArray()
    } catch (_: Exception) {
        byteArrayOf()
    }

    // Keep exec inside a subshell so the interactive libsu shell can still emit its exit marker.
    private fun appProcessHelperCommand(vararg arguments: String): String {
        val dexPath = ModuleInfo.MODULE_PROP_PATH.substringBeforeLast('/') + "/$HELPER_DEX"
        val quotedArguments = arguments.joinToString(" ") { quote(it) }
        return "( CLASSPATH=${quote(dexPath)} exec ${quote(APP_PROCESS)} " +
            "${quote("/system/bin")} ${quote(HELPER_CLASS)} $quotedArguments )"
    }

    suspend fun listDrivers(): List<DriverInfo> = PlatformBridge.listDrivers()

    suspend fun deleteDriver(driverId: String, resetBindings: Boolean = false): DriverDeleteOutcome =
        if (resetBindings) deleteStoredAndResetBindings(driverId)
        else DriverDeleteOutcome(PlatformBridge.deleteDriver(driverId))

    internal suspend fun deleteStoredAndResetBindings(
        driverId: String,
        execute: RootCommand = PlatformBridge::exec,
    ): DriverDeleteOutcome = deleteStoredInternal(driverId, execute, resetBindings = true)

    internal fun canDelete(driverId: String, config: ModuleConfig): Boolean =
        config.packageSettings.values.none { it.driverId == driverId }

    internal fun parseMeta(raw: String): Map<String, String> = try {
        json.parseToJsonElement(raw).jsonObject.mapValues { it.value.jsonPrimitive.content }
    } catch (_: Exception) {
        throw DriverStoreException(DriverArchiveError.INVALID_META_JSON_ENTRY)
    }

    internal suspend fun readIndex(execute: RootCommand = PlatformBridge::exec): List<DriverRecord> {
        val path = quote(indexPath)
        val result = checked(
            "if [ -f $path ]; then test ! -L $path && cat $path; " +
                "else test ! -e $path && test ! -L $path && printf '[]'; fi",
            execute,
        )
        return try { json.decodeFromString(result.stdout) } catch (_: Exception) {
            throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        }
    }

    private suspend fun replaceIndex(prepared: String, execute: RootCommand) {
        // A directory appearing after readIndex must not turn the rename into a move inside it.
        checked("mv -T ${quote(prepared)} ${quote(indexPath)}", execute)
    }

    internal suspend fun listStored(execute: RootCommand = PlatformBridge::exec): List<DriverInfo> = readIndex(execute).filter { record ->
        if (!isSafeRecord(record)) return@filter false
        val dir = "$root/${record.driverId}"
        val files = "test -f ${quote("$dir/meta.json")} && test -f ${quote("$dir/${record.libraryName}")}"
        // A failed su call can have the same exit status as a missing file.
        when (checked("if $files; then printf present; else printf missing; fi", execute).stdout.trim()) {
            "present" -> true
            "missing" -> false
            else -> throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        }
    }.map { it.info() }

    internal suspend fun deleteStored(
        driverId: String,
        execute: RootCommand = PlatformBridge::exec,
    ): DriverDeleteResult = deleteStoredInternal(driverId, execute, resetBindings = false).result

    private suspend fun deleteStoredInternal(
        driverId: String,
        execute: RootCommand,
        resetBindings: Boolean,
    ): DriverDeleteOutcome {
        if (!idPattern.matches(driverId)) return DriverDeleteOutcome(DriverDeleteResult.INVALID_ID)
        return RepositoryMutationGuard.mutate {
            var updatedConfig: ModuleConfig? = null
            var resetPackageNames: List<String> = emptyList()
            try {
                val configPath = ConfigRepository.configPath
                val configResult = checked("if [ -f ${quote(configPath)} ]; then cat ${quote(configPath)}; fi", execute)
                val config = ConfigRepository.decode(configResult.stdout)
                val boundPackageNames = config.packageSettings
                    .filterValues { it.driverId == driverId }
                    .keys
                    .sorted()
                if (boundPackageNames.isNotEmpty() && !resetBindings) {
                    return@mutate DriverDeleteOutcome(DriverDeleteResult.BOUND)
                }
                val records = readIndex(execute)
                if (records.none { it.driverId == driverId }) {
                    return@mutate DriverDeleteOutcome(DriverDeleteResult.NOT_FOUND)
                }
                if (boundPackageNames.isNotEmpty()) {
                    val settings = config.packageSettings.toMutableMap()
                    for (packageName in boundPackageNames) {
                        settings.putOrRemoveDefault(packageName, settings.getValue(packageName).copy(driverId = ""))
                    }
                    val newConfig = config.copy(packageSettings = settings)
                    ConfigRepository.saveWithinMutation(newConfig, execute)
                    updatedConfig = newConfig
                    resetPackageNames = boundPackageNames
                }
                val directory = "$root/$driverId"
                val trash = "$root/.delete-${nonce()}"
                val preparedIndex = prepareIndex(records.filterNot { it.driverId == driverId }, execute)
                try {
                    checked("mv ${quote(directory)} ${quote(trash)}", execute)
                    try {
                        replaceIndex(preparedIndex, execute)
                    } catch (e: Exception) {
                        execute("mv ${quote(trash)} ${quote(directory)}")
                        throw e
                    }
                    checked("rm -rf ${quote(trash)}", execute)
                    DriverDeleteOutcome(DriverDeleteResult.DELETED, updatedConfig, resetPackageNames)
                } finally {
                    runCatching { execute("rm -f ${quote(preparedIndex)}") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                DriverDeleteOutcome(DriverDeleteResult.IO_ERROR, updatedConfig, resetPackageNames)
            }
        }
    }

    private suspend fun prepareIndex(records: List<DriverRecord>, execute: RootCommand): String {
        val temp = "$root/.index-${nonce()}"
        try {
            checked(": > ${quote(temp)}", execute)
            val bytes = json.encodeToString(records).encodeToByteArray()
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
                appendBase64 = { chunk -> checked("printf '%s' ${quote(chunk)} | base64 -d >> ${quote(temp)}", execute) },
            )
            return temp
        } catch (e: Exception) {
            discardPreparedIndex(temp, execute)
            throw e
        }
    }

    private suspend fun checked(command: String, execute: RootCommand): ShellResult {
        val result = execute(command)
        if (result.errno != 0) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        return result
    }

    private fun isSafeRecord(record: DriverRecord) =
        idPattern.matches(record.driverId) && libraryPattern.matches(record.libraryName) &&
            record.abi == DriverArchivePolicy.SUPPORTED_ABI

    private fun nonce(): String = Random.nextLong().toULong().toString(16)

    private fun quote(value: String): String = "'${value.replace("'", "'\\''")}'"
}

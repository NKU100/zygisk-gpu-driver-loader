package io.github.nku100.webui.data

import io.github.nku100.webui.ModuleInfo
import io.github.nku100.webui.platform.PlatformBridge
import io.github.nku100.webui.platform.ShellResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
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
    private const val FILE_CHECK_BATCH_SIZE = 8
    private const val LIST_BATCH_SIZE = 64
    private const val LIST_COMMAND_MAX_BYTES = 16 * 1024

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
        val key = Random.nextBytes(16).toHexString()
        return try {
            withDriverDownload(asset, key) { path ->
                currentCoroutineContext().ensureActive()
                importDriverArchive(
                    path, key, asset.sha256,
                    DriverImportSource(
                        kind = DriverImportSourceKind.ONLINE_RELEASE,
                        repository = asset.repository,
                        releaseTag = asset.releaseTag,
                    ),
                    onProgress,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            DriverImportResult.Rejected(DriverArchiveError.TRANSFER_FAILED)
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
            val record = DriverRecord(
                driverId = driver.driverId,
                name = driver.name,
                libraryName = driver.libraryName,
                abi = driver.abi,
                importedAtEpochMillis = importedAtEpochMillis,
                archiveSha256 = staged.archiveSha256,
                source = normalizedSource,
            )
            return RepositoryMutationGuard.mutate {
                // A competing import can turn an insertion into a verified duplicate.
                repeat(3) {
                    val snapshot = readSnapshot(indexPath, execute)
                    val latest = decodeIndex(snapshot)
                    val existing = latest.firstOrNull { it.driverId == driver.driverId }
                    if (existing == null) {
                        if (!commitIndex(snapshot, latest + record, execute, StageMove(stage, final))) return@repeat
                        ownsStage = false
                        return@mutate DriverImportResult.Accepted(record.info())
                    }

                    checked("test -d ${quote(final)} && test ! -L ${quote(final)}", execute)
                    verifyDriverFiles(final, staged.fileHashes, execute, isStaged = false)
                    if (existing.source.kind != DriverImportSourceKind.UNKNOWN ||
                        normalizedSource.kind == DriverImportSourceKind.UNKNOWN
                    ) {
                        return@mutate DriverImportResult.Accepted(existing.info())
                    }
                    val updated = existing.copy(source = normalizedSource)
                    val records = latest.map { if (it.driverId == updated.driverId) updated else it }
                    if (commitIndex(snapshot, records, execute)) {
                        return@mutate DriverImportResult.Accepted(updated.info())
                    }
                }
                throw ConfigConflict(contended = true)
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

    private data class StageMove(val from: String, val to: String)

    // A stale snapshot leaves the stage untouched for the next attempt.
    private suspend fun commitIndex(
        snapshot: String,
        records: List<DriverRecord>,
        execute: RootCommand,
        move: StageMove? = null,
    ): Boolean {
        val prepared = prepareIndex(records, execute)
        try {
            currentCoroutineContext().ensureActive()
            val pending = quote(prepared)
            val swap = "mv -T $pending ${quote(indexPath)}"
            val body = buildString {
                appendLine(requireIndex(snapshot))
                if (move == null) {
                    appendLine(swap)
                } else {
                    val from = quote(move.from)
                    val to = quote(move.to)
                    // Only this lock holder can undo its rename. Never delete a shared path after unlocking.
                    appendLine("test ! -e $to && test ! -L $to || exit 1")
                    appendLine("mv -T $from $to || exit 1")
                    appendLine("$swap || { test -f $pending && mv -T $to $from; exit 1; }")
                }
            }
            return withContext(NonCancellable) {
                try {
                    publishUnderLock(ModuleInfo.CONFIG_PATH, execute, body)
                } catch (error: CancellationException) {
                    throw error
                } catch (failure: Exception) {
                    // A lost shell reply can follow a successful index swap.
                    if (execute("test ! -e $pending && test ! -L $pending").errno != 0 ||
                        readIndex(execute) != records
                    ) throw failure
                    true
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

    // KernelSU joins stdout lines and drops the last line ending. The digest
    // must match the on-disk bytes, including a final LF or CRLF.
    private suspend fun readSnapshot(path: String, execute: RootCommand): String {
        val file = quote(path)
        val result = checked(
            "if [ -f $file ]; then test ! -L $file && base64 < $file; " +
                "else test ! -e $file && test ! -L $file && printf missing; fi",
            execute,
        )
        if (result.stdout == "missing") return ""
        if (path == indexPath && result.stdout.isBlank()) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        val bytes = Base64.decode(result.stdout.replace("\n", "").replace("\r", ""))
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }

    private fun requireIndex(snapshot: String): String {
        val file = quote(indexPath)
        val guard = if (snapshot.isEmpty()) "test ! -e $file || exit $STALE_SNAPSHOT"
            else requireSnapshot(indexPath, snapshot)
        return "test ! -L $file || exit 1\n$guard"
    }

    private fun decodeIndex(raw: String): List<DriverRecord> {
        if (raw.isEmpty()) return emptyList()
        return try { json.decodeFromString(raw) } catch (_: Exception) {
            throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
        }
    }

    internal suspend fun readIndex(execute: RootCommand = PlatformBridge::exec): List<DriverRecord> =
        decodeIndex(readSnapshot(indexPath, execute))

    // Build checks from validated records, then run them inside the config publication lock.
    internal suspend fun bindingGuard(driverIds: Set<String>, execute: RootCommand): String {
        if (driverIds.isEmpty()) return ""
        val snapshot = readSnapshot(indexPath, execute)
        val records = decodeIndex(snapshot).associateBy { it.driverId }
        return buildString {
            appendLine(requireIndex(snapshot))
            for (id in driverIds) {
                val record = records[id]?.takeIf { isSafeRecord(it) } ?: throw ConfigConflict()
                val dir = "$root/$id"
                appendLine("test -f ${quote("$dir/meta.json")} && test -f ${quote("$dir/${record.libraryName}")} || exit $STALE_SNAPSHOT")
            }
        }
    }

    internal suspend fun listStored(execute: RootCommand = PlatformBridge::exec): List<DriverInfo> {
        // Android's printf can be an external program. Accumulate one bit per record and emit once.
        val header = $$"""
            root=$${quote(root)}
            bits=
            check_driver() {
                if test -f "$root/$1/meta.json" && test -f "$root/$1/$2"; then
                    bits=${bits}1
                else
                    bits=${bits}0
                fi
            }
        """.trimIndent() + "\n"
        val output = "echo \"\$bits\""
        val budget = LIST_COMMAND_MAX_BYTES - (header + output).encodeToByteArray().size
        val installed = mutableListOf<DriverInfo>()
        val batch = mutableListOf<DriverRecord>()
        val checks = StringBuilder()
        var remaining = budget

        suspend fun flushBatch() {
            if (batch.isEmpty()) return
            val bits = checked("$header$checks$output", execute).stdout.removeSuffix("\n")
            // An incomplete reply must fail the refresh, never hide installed drivers.
            if (bits.length != batch.size || bits.any { it != '0' && it != '1' }) {
                throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
            }
            batch.forEachIndexed { i, record -> if (bits[i] == '1') installed += record.info() }
            batch.clear()
            checks.clear()
            remaining = budget
        }

        for (record in readIndex(execute)) {
            if (!isSafeRecord(record)) continue
            val line = "check_driver ${quote(record.driverId)} ${quote(record.libraryName)}\n"
            val bytes = line.encodeToByteArray().size
            if (bytes > budget) throw DriverStoreException(DriverArchiveError.STORAGE_ERROR)
            if (batch.size == LIST_BATCH_SIZE || bytes > remaining) flushBatch()
            batch += record
            checks.append(line)
            remaining -= bytes
        }
        flushBatch()
        return installed
    }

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
                var configText = readSnapshot(ModuleInfo.CONFIG_PATH, execute)
                val config = ConfigRepository.decode(configText)
                val boundPackageNames = config.packageSettings
                    .filterValues { it.driverId == driverId }
                    .keys
                    .sorted()
                if (boundPackageNames.isNotEmpty() && !resetBindings) {
                    return@mutate DriverDeleteOutcome(DriverDeleteResult.BOUND)
                }
                val indexText = readSnapshot(indexPath, execute)
                val records = decodeIndex(indexText)
                if (records.none { it.driverId == driverId }) {
                    return@mutate DriverDeleteOutcome(DriverDeleteResult.NOT_FOUND)
                }
                if (boundPackageNames.isNotEmpty()) {
                    val settings = config.packageSettings.toMutableMap()
                    for (packageName in boundPackageNames) {
                        settings.putOrRemoveDefault(packageName, settings.getValue(packageName).copy(driverId = ""))
                    }
                    val newConfig = config.copy(packageSettings = settings)
                    configText = publishReset(configText, newConfig, execute)
                    updatedConfig = newConfig
                    resetPackageNames = boundPackageNames
                }
                val directory = "$root/$driverId"
                val trash = "$root/.delete-${nonce()}"
                val preparedIndex = prepareIndex(records.filterNot { it.driverId == driverId }, execute)
                try {
                    val body = buildString {
                        appendLine(requireIndex(indexText))
                        appendLine(requireSnapshot(ModuleInfo.CONFIG_PATH, configText))
                        appendLine("mv ${quote(directory)} ${quote(trash)}")
                        val rollback = "mv ${quote(trash)} ${quote(directory)}"
                        appendLine("mv -T ${quote(preparedIndex)} ${quote(indexPath)} || { $rollback; exit 1; }")
                    }
                    if (!publishUnderLock(ModuleInfo.CONFIG_PATH, execute, body)) throw ConfigConflict()
                    checked("rm -rf ${quote(trash)}", execute)
                    DriverDeleteOutcome(DriverDeleteResult.DELETED, updatedConfig, resetPackageNames)
                } finally {
                    discardPreparedIndex(preparedIndex, execute)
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
            stageRootText(temp, json.encodeToString(records), execute)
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

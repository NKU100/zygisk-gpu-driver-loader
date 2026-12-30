package io.github.nku100.webui.data

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import io.github.nku100.webui.platform.PlatformBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.nio.file.Files

private val transfers = Mutex()
private const val DIRECTORY = "driver-downloads"
private val ownedKey = Regex("[0-9a-f]{32}")
private val cacheFile = Regex("""(?:[0-9a-f]{32}\.zip|\.[0-9a-f]{32}\.zip\.js)""")

internal actual suspend fun withDriverDownload(
    asset: DriverReleaseAsset,
    key: String,
    consume: suspend (String) -> DriverImportResult,
): DriverImportResult = transfers.withLock {
    require(ownedKey.matches(key))
    val app = checkNotNull(PlatformBridge.appContext)
    val manager = checkNotNull(app.getSystemService(DownloadManager::class.java))
    val external = File(checkNotNull(app.externalCacheDir), DIRECTORY)
    val internal = File(app.cacheDir, DIRECTORY)
    val source = File(external, "$key.zip")
    val snapshot = File(internal, "$key.zip")
    var owned = false
    try {
        withContext(Dispatchers.IO) {
            check(external.isDirectory || external.mkdirs())
            check(internal.isDirectory || internal.mkdirs())
            check(!source.exists() && !Files.isSymbolicLink(source.toPath()))
            check(snapshot.createNewFile())
            owned = true
            val request = DownloadManager.Request(Uri.parse(asset.downloadUrl))
                .setDestinationUri(Uri.fromFile(source))
                .setMimeType("application/zip")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN)
            currentCoroutineContext().ensureActive()
            val id = manager.enqueue(request)
            check(id >= 0)
            try {
                check(withTimeoutOrNull(300_000L) { awaitDownload(app, manager, id, asset.sizeBytes) } != null)
                ParcelFileDescriptor.AutoCloseInputStream(manager.openDownloadedFile(id)).use { input ->
                    copyDownload(input, snapshot, asset.sizeBytes)
                }
            } finally {
                // Release the external copy before extracting the private snapshot.
                try {
                    manager.remove(id)
                } catch (_: RuntimeException) {
                    // A temporarily unavailable provider is retried by startup recovery.
                }
                removeTransferCache(external, key)
            }
        }
        currentCoroutineContext().ensureActive()
        consume(snapshot.path)
    } finally {
        if (owned) withContext(NonCancellable + Dispatchers.IO) { snapshot.delete() }
    }
}

// The broadcast is only a wake-up. Query before waiting and periodically in case delivery was missed.
private suspend fun awaitDownload(app: Context, manager: DownloadManager, id: Long, expected: Long) {
    val completed = Channel<Unit>(Channel.CONFLATED)
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) == id) completed.trySend(Unit)
        }
    }
    val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
    if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
    else app.registerReceiver(receiver, filter)
    try {
        val query = DownloadManager.Query().setFilterById(id)
        while (true) {
            currentCoroutineContext().ensureActive()
            manager.query(query).use { row ->
                check(row.moveToFirst())
                val size = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                check(size <= 0 || size == expected)
                when (row.getInt(row.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                    DownloadManager.STATUS_SUCCESSFUL -> return
                    DownloadManager.STATUS_FAILED -> error("Download failed")
                }
            }
            withTimeoutOrNull(2_000L) { completed.receive() }
        }
    } finally {
        app.unregisterReceiver(receiver)
    }
}

internal suspend fun copyDownload(input: InputStream, snapshot: File, expected: Long) {
    val buffer = ByteArray(128 * 1024)
    snapshot.outputStream().use { output ->
        var remaining = expected
        while (remaining > 0) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            check(n > 0)
            output.write(buffer, 0, n)
            remaining -= n
        }
        check(input.read() == -1)
    }
}

// HyperOS may leave a hidden resume file when a download is cancelled. Android 12 can
// recreate a per-job directory after remove(), so all jobs use unique names in one cache.
internal fun removeTransferCache(directory: File, key: String) {
    require(ownedKey.matches(key))
    File(directory, "$key.zip").delete()
    File(directory, ".$key.zip.js").delete()
}

// DownloadManager can outlive this process. Skip all other jobs and all unrelated cache files.
internal actual suspend fun recoverDriverDownloads() = transfers.withLock {
    withContext(Dispatchers.IO) {
        val app = PlatformBridge.appContext ?: return@withContext
        val external = File(app.externalCacheDir ?: return@withContext, DIRECTORY)
        val internal = File(app.cacheDir, DIRECTORY)
        if (!external.isDirectory && !internal.isDirectory) return@withContext
        try {
            val manager = checkNotNull(app.getSystemService(DownloadManager::class.java))
            val abandoned = mutableListOf<Long>()
            manager.query(DownloadManager.Query()).use { row ->
                val uri = row.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
                val id = row.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                while (row.moveToNext()) {
                    val local = Uri.parse(row.getString(uri) ?: continue)
                    val key = local.lastPathSegment?.removeSuffix(".zip") ?: continue
                    if (ownedKey.matches(key) && local == Uri.fromFile(File(external, "$key.zip"))) {
                        abandoned += row.getLong(id)
                    }
                }
            }
            for (id in abandoned) manager.remove(id)
            for (dir in listOf(external, internal)) {
                dir.list()?.forEach { name ->
                    if (cacheFile.matches(name)) File(dir, name).delete()
                }
            }
        } catch (_: RuntimeException) {
            // Leave the cache intact if the provider cannot confirm which jobs are active.
            currentCoroutineContext().ensureActive()
        }
    }
}

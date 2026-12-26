package com.nuvio.app.features.player

import android.content.Context
import android.util.AtomicFile
import com.nuvio.app.Visit
import com.nuvio.app.playbackOwner
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** File access and maintenance run on a single worker, never on a player callback. */
internal object PlaybackLogs {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val io = worker.asCoroutineDispatcher()
    private val epochs = ConcurrentHashMap<String, Any>()
    private var directory: File? = null

    fun initialize(context: Context) {
        worker.execute {
            runCatching {
                val root = File(context.noBackupFilesDir, "playback-logs")
                directory = root
                root.listFiles()?.filter { it.name.endsWith(".json") }?.forEach {
                    val file = AtomicFile(it)
                    val raw = file.readFully()
                    val kept = PlaybackLogHistory.read(raw, System.currentTimeMillis())
                    if (kept.isEmpty()) file.delete()
                    else {
                        val compact = Json.encodeToString(kept).encodeToByteArray()
                        if (!raw.contentEquals(compact)) write(file, compact)
                    }
                }
            }
        }
    }

    private fun file(owner: String): AtomicFile {
        require(owner.matches(Regex("[a-f0-9]{64}")))
        return AtomicFile(File(checkNotNull(directory), "$owner.json"))
    }

    private fun read(file: AtomicFile, now: Long): List<PlaybackLog> {
        val raw = try { file.readFully() } catch (_: java.io.FileNotFoundException) { null }
        return PlaybackLogHistory.read(raw, now)
    }

    private fun write(file: AtomicFile, data: ByteArray): Boolean {
        val output = file.startWrite()
        try {
            output.write(data)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        // AtomicFile.finishWrite can log a failed rename without throwing.
        return file.readFully().contentEquals(data)
    }

    suspend fun recent(owner: String): List<PlaybackLog>? = withContext(io) {
        if (owner != playbackOwner()) emptyList()
        else runCatching { read(file(owner), System.currentTimeMillis()) }.getOrNull()
    }

    fun open(owner: String, item: Visit?, received: (() -> Long)?): PlaybackLogRecorder {
        val epoch = epochs.computeIfAbsent(owner) { Any() }
        return PlaybackLogRecorder(item, received, worker, valid = { epochs[owner] === epoch }) { record ->
            runCatching {
                if (epochs[owner] !== epoch) return@runCatching false
                val file = file(owner)
                val now = System.currentTimeMillis()
                val data = PlaybackLogHistory.updated(read(file, now), record, now) ?: return@runCatching false
                write(file, data)
            }.getOrDefault(false)
        }
    }

    // Advance the epoch before removal, including for in-flight and delayed callbacks.
    fun delete(owner: String): CompletableDeferred<Boolean> {
        val done = CompletableDeferred<Boolean>()
        epochs.remove(owner)
        worker.execute {
            done.complete(runCatching {
                val target = file(owner)
                target.delete()
                !target.baseFile.exists() && !File(target.baseFile.path + ".bak").exists()
            }.getOrDefault(false))
        }
        return done
    }

    suspend fun clearFor(owner: String): Boolean = owner == playbackOwner() && delete(owner).await()
}

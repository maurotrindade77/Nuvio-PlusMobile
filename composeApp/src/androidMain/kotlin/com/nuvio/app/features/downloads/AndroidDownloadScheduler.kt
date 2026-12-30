package com.nuvio.app.features.downloads

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.downloads.InvalidDownloadRange.Reason
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool

internal class AndroidDownloadScheduler(val context: Context) {
    init { AddonStorage.initialize(context.applicationContext) }
    val store = AndroidDownloadStore(File(context.filesDir, "download-transfers"))
    val directory = File(context.filesDir, "downloads")
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun enqueue(item: DownloadItem): AndroidDownloadTransfer {
        val previous = store.get(item.fileName)
        val transfer = store.begin(item)
        val existing = previous?.generation == transfer.generation
        if (existing && Build.VERSION.SDK_INT >= 34) return transfer
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                check(jobScheduler().schedule(buildJob(transfer)) == JobScheduler.RESULT_SUCCESS) {
                    "Android could not start the download. Open the app and try again."
                }
            } else {
                val work = OneTimeWorkRequestBuilder<DownloadsTransferWorker>()
                    .setInputData(workDataOf(FILE_NAME to item.fileName, GENERATION to transfer.generation))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                val operation = WorkManager.getInstance(context).enqueueUniqueWork(
                    workName(transfer), if (existing) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, work,
                )
                operation.result.addListener({
                    try {
                        operation.result.get()
                    } catch (error: Exception) {
                        fail(transfer, error)
                        notifyCurrent(item.fileName)
                    }
                }, ContextCompat.getMainExecutor(context))
            }
        } catch (error: Exception) {
            fail(transfer, error)
        }
        return store.get(item.fileName) ?: transfer
    }

    @RequiresApi(34)
    internal fun buildJob(transfer: AndroidDownloadTransfer): JobInfo =
        JobInfo.Builder(transfer.jobId, ComponentName(context, DownloadsTransferJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setEstimatedNetworkBytes(transfer.item.totalBytes ?: JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), 0L)
            .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setExtras(PersistableBundle().apply {
                putString(FILE_NAME, transfer.item.fileName)
                putString(GENERATION, transfer.generation)
            })
            .build()

    @RequiresApi(34)
    private fun jobScheduler(): JobScheduler =
        context.getSystemService(JobScheduler::class.java).forNamespace(JOB_NAMESPACE)

    fun restore(item: DownloadItem): DownloadItem {
        var transfer = store.get(item.fileName)?.takeIf { it.item.id == item.id }
            ?: return if (item.status == DownloadStatus.Downloading) {
                item.copy(status = DownloadStatus.Paused, stage = null, errorMessage = null)
            } else item
        if (transfer.item.status == DownloadStatus.Downloading && Build.VERSION.SDK_INT >= 34 &&
            jobScheduler().getPendingJob(transfer.jobId) == null) {
            pause(item.fileName)
            transfer = store.get(item.fileName) ?: transfer
        }
        val restored = transfer.item
        val partial = File(directory, "${item.fileName}.part")
        return if (restored.status != DownloadStatus.Completed && partial.isFile) {
            restored.copy(downloadedBytes = partial.length())
        } else restored
    }

    fun pause(fileName: String) {
        val transfer = store.get(fileName) ?: return
        if (transfer.item.status != DownloadStatus.Downloading) return
        val paused = store.update(fileName, transfer.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Paused, stage = null, errorMessage = null))
        }
        cancelScheduled(transfer)
        paused?.let { DownloadsLiveStatusPlatform.notifyTransfer(it.item) }
    }

    fun remove(fileName: String) {
        val transfer = store.get(fileName)
        store.remove(fileName)
        transfer?.let(::cancelScheduled)
        transfer?.let { DownloadsLiveStatusPlatform.removeNotification(it.item.id) }
        cleanupScope.launch {
            lock(fileName).withLock {
                if (store.get(fileName) == null) {
                    File(directory, "$fileName.part").delete()
                    File(directory, "$fileName.part.new").delete()
                    DownloadSubtitleStorage(File(directory, fileName).toURI().toString()).remove()
                }
            }
        }
    }

    private fun cancelScheduled(transfer: AndroidDownloadTransfer) {
        if (Build.VERSION.SDK_INT >= 34) jobScheduler().cancel(transfer.jobId)
        else WorkManager.getInstance(context).cancelUniqueWork(workName(transfer))
    }

    suspend fun execute(
        transfer: AndroidDownloadTransfer,
        network: Network? = null,
        onProgress: (AndroidDownloadTransfer) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        // Queue transfers across JobScheduler and WorkManager. A stalled transfer
        // never holds this slot during OS backoff, or after a pause/cancellation.
        transferSlot.withLock {
            // A network handoff can finish writing the prefix after the next callback was dispatched.
            val latest = store.get(transfer.item.fileName)
                ?.takeIf { it.generation == transfer.generation } ?: return@withLock false
            executeOne(latest, network, onProgress)
        }
    }

    private suspend fun executeOne(
        transfer: AndroidDownloadTransfer,
        network: Network?,
        onProgress: (AndroidDownloadTransfer) -> Unit,
    ): Boolean = lock(transfer.item.fileName).withLock {
        val fileName = transfer.item.fileName
        if (!isActive(transfer)) return@withLock false
        val destination = File(directory, fileName)
        // Each hop is a new call. Enforce the deadline before opening a socket, even on a retry.
        val backoff = DownloadBackoff(context)
        val base = downloadHttpClient.newBuilder().addInterceptor(backoff).build()
        val client = if (network != null) {
            base.newBuilder()
                .socketFactory(network.socketFactory)
                .apply {
                    if (!AppDns.activeCloudflare) dns { network.getAllByName(it).toList() }
                }
                .connectionPool(ConnectionPool())
                .build()
        } else base
        try {
            fun checkAccess() {
                if (!isActive(transfer)) throw DownloadRevoked()
                if (transfer.item.sourceUrl.startsWith("http://", true) && !transfer.item.allowsHttpMedia()) {
                    throw DownloadRedirectException(DownloadRedirectException.Reason.Insecure)
                }
                if (!transfer.item.allowsDownload()) throw DownloadRevoked()
            }
            checkAccess()
            currentCoroutineContext().ensureActive()
            if (!isActive(transfer)) return@withLock false
            if (transfer.waitUntilMs > System.currentTimeMillis()) {
                updateActive(transfer) { it.copy(item = it.item.copy(stage = DownloadStage.ServerWait)) }
                    ?.let(onProgress)
                return@withLock true
            }
            updateActive(transfer) { it.copy(waitUntilMs = 0L, item = it.item.copy(stage = DownloadStage.Connecting)) }
                ?.let(onProgress)
            var lastProgressAt = -1_000L
            var showingPreview = false
            fun report(bytes: Long, total: Long?, preview: Boolean) {
                val now = SystemClock.elapsedRealtime()
                if (preview != showingPreview || now - lastProgressAt >= 1_000L || bytes == total) {
                    // A replayed prefix or replacement measures network traffic, not saved bytes.
                    showingPreview = preview
                    lastProgressAt = now
                    store.progress(transfer, bytes, total, preview)?.let(onProgress)
                }
            }
            val partial = if (destination.isFile) destination else transferAndroidDownload(
                item = transfer.item,
                directory = directory,
                validator = transfer.validator,
                client = client,
                checkAccess = ::checkAccess,
                quickReconnect = transfer.retryCount == 0,
                onPreviewProgress = { bytes, total -> report(bytes, total, preview = true) },
                onReconnect = { bytes, total ->
                    updateActive(transfer) {
                        it.copy(item = it.item.copy(downloadedBytes = bytes, totalBytes = total, stage = DownloadStage.Retry))
                    }?.let(onProgress)
                },
                onHeaders = { total, validator ->
                    lastProgressAt = -1_000L
                    val saved = File(directory, "$fileName.part").length()
                    updateActive(transfer) {
                        it.copy(validator = validator, item = it.item.copy(totalBytes = total, downloadedBytes = saved))
                    }
                },
                onProgress = { bytes, total -> report(bytes, total, preview = false) },
            )
            currentCoroutineContext().ensureActive()
            checkAccess()
            if (!hasOfflineVideo(partial)) throw InvalidOfflineVideo()
            currentCoroutineContext().ensureActive()
            DownloadSubtitles.prepare(transfer.item, destination.toURI().toString()) { manifest ->
                isActive(transfer) && transfer.item.allowsDownload(manifest)
            }
            currentCoroutineContext().ensureActive()
            checkAccess()
            updateActive(transfer) { current ->
                if (partial != destination && !partial.renameTo(destination)) {
                    throw IOException("Could not finalize the downloaded file")
                }
                val bytes = destination.length()
                current.copy(validator = null, item = current.item.withoutCredentials().copy(
                    status = DownloadStatus.Completed,
                    localFileUri = destination.toURI().toString(),
                    downloadedBytes = bytes,
                    totalBytes = bytes,
                    errorMessage = null,
                ))
            }
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!isActive(transfer)) return@withLock false
            if (error is InvalidOfflineVideo && error !is InvalidDownloadRange) {
                File(directory, "$fileName.part").delete()
                if (destination.isFile) destination.delete()
            }
            // StateFlow may coalesce rapid updates. Always snapshot the actual partial on disk.
            val savedBytes = File(directory, "$fileName.part").length()
            // A locally enforced deadline sent no request. Count actual server
            // responses, including redirects that repeatedly defer the transfer.
            val localWait = error is DownloadDeferred && !error.receivedRedirect
            val retry = localWait || shouldRetryAndroidDownload(error, transfer.retryCount)
            if (retry) {
                val serverWait = error is DownloadDeferred ||
                    (error is DownloadHttpException && error.statusCode in listOf(429, 503))
                updateActive(transfer) {
                    it.copy(
                        waitUntilMs = backoff.waitUntilMs,
                        retryCount = if (localWait) it.retryCount else it.retryCount + 1,
                        item = it.item.copy(
                            downloadedBytes = savedBytes,
                            stage = if (serverWait) DownloadStage.ServerWait else DownloadStage.Retry,
                        ),
                    )
                }?.let(onProgress)
            } else fail(transfer, error)
            retry
        } finally {
            if (network != null) withContext(NonCancellable + Dispatchers.IO) { client.connectionPool.evictAll() }
        }
    }

    fun isActive(transfer: AndroidDownloadTransfer): Boolean = store.get(transfer.item.fileName)?.let {
        it.generation == transfer.generation && it.item.status == DownloadStatus.Downloading
    } == true

    fun fail(transfer: AndroidDownloadTransfer, error: Exception) {
        updateActive(transfer) {
            val needsHttp = error is DownloadRedirectException &&
                error.reason == DownloadRedirectException.Reason.Insecure
            val pending = needsHttp && PlaybackHttpPolicy.state.value.mode == PlaybackHttpMode.Ask
            it.copy(item = it.item.copy(
                status = if (pending) DownloadStatus.Paused else DownloadStatus.Failed,
                downloadedBytes = File(directory, "${it.item.fileName}.part").length(),
                stage = if (needsHttp) DownloadStage.HttpRedirect else null,
                errorMessage = if (pending) null else safeFailure(error),
            ))
        }
    }

    private fun safeFailure(error: Exception): String {
        val pt = Locale.getDefault().language == "pt"
        return when (error) {
            is InvalidDownloadRange -> when (error.reason) {
                Reason.Playlist -> if (pt) "A fonte enviou uma lista de reprodução. Escolha um arquivo de vídeo."
                    else "The source returned a playlist. Choose a video file."
                Reason.NonVideo -> if (pt) "A fonte enviou texto em vez de vídeo. Troque a fonte."
                    else "The source returned text instead of video. Try another source."
                Reason.Empty -> if (pt) "A fonte enviou uma resposta vazia. Troque a fonte."
                    else "The source returned an empty response. Try another source."
                Reason.Encoding -> if (pt) "A fonte usa uma codificação incompatível. Troque a fonte."
                    else "Unsupported response encoding. Try another source."
                Reason.Changed -> if (pt) "O arquivo mudou durante o download. Troque a fonte."
                    else "The file changed during download. Try another source."
                Reason.Range -> if (pt) "A fonte enviou um trecho inválido. Troque a fonte."
                    else "The source returned an invalid file range. Try another source."
            }
            is InvalidOfflineVideo -> if (pt) "Vídeo inválido ou incompatível" else "Invalid or unsupported video"
            is InsufficientStorage -> if (pt) "Espaço insuficiente" else "Insufficient storage"
            is DownloadRevoked -> if (pt) "Fonte desativada" else "Source disabled"
            is DownloadRedirectException -> when (error.reason) {
                DownloadRedirectException.Reason.Invalid ->
                    if (pt) "Redirecionamento inválido ou sem destino" else "Missing or invalid redirect"
                DownloadRedirectException.Reason.LoopOrLimit ->
                    if (pt) "Redirecionamentos em excesso" else "Too many redirects"
                DownloadRedirectException.Reason.Insecure ->
                    if (pt) "Redirecionamento para HTTP bloqueado" else "HTTP redirect blocked"
            }
            is DownloadDeferred -> if (pt) "Servidor adiou o download" else "Server deferred the download"
            is DownloadHttpException -> when (error.statusCode) {
                403 -> if (pt) "HTTP 403 • Acesso negado. Troque a fonte." else "HTTP 403 • Access denied. Try another source."
                406 -> if (pt) "HTTP 406 • A fonte recusou o pedido. Tente outra fonte."
                    else "HTTP 406 • Request rejected. Try another source."
                else -> "HTTP ${error.statusCode}"
            }
            // Exception details may include the host, URL or a signed query string.
            is UnknownHostException -> if (pt) "DNS • Não foi possível localizar o servidor."
                else "DNS • Could not resolve the server address."
            is SocketTimeoutException -> if (pt) "Tempo de espera do servidor esgotado."
                else "The server connection timed out."
            is ConnectException, is NoRouteToHostException ->
                if (pt) "Não foi possível conectar ao servidor." else "Could not connect to the server."
            is SSLException -> if (pt) "TLS • Falha na conexão segura." else "TLS • Secure connection failed."
            is ProtocolException -> if (pt) "Resposta interrompida ou inválida do servidor."
                else "The server response was interrupted or invalid."
            is SocketException, is EOFException -> if (pt) "Conexão interrompida durante o download."
                else "The download connection was interrupted."
            else -> if (pt) "Falha no download" else "Download failed"
        }
    }

    fun notifyCurrent(fileName: String) {
        store.get(fileName)?.let { DownloadsLiveStatusPlatform.notifyTransfer(it.item) }
    }

    private fun updateActive(
        transfer: AndroidDownloadTransfer,
        update: (AndroidDownloadTransfer) -> AndroidDownloadTransfer,
    ): AndroidDownloadTransfer? = store.update(transfer.item.fileName, transfer.generation) {
        if (it.item.status == DownloadStatus.Downloading) {
            update(it).let { changed -> changed.copy(item = changed.item.copy(updatedAtEpochMs = System.currentTimeMillis())) }
        } else it
    }

    private fun lock(fileName: String): Mutex = locks.getOrPut(fileName) { Mutex() }
    private fun workName(transfer: AndroidDownloadTransfer) = "nuvio-download-${transfer.jobId}"

    companion object {
        private val transferSlot = Mutex()
        const val FILE_NAME = "download_file_name"
        const val GENERATION = "download_generation"
        const val JOB_NAMESPACE = "nuvio-downloads"
    }
}

internal fun shouldRetryAndroidDownload(error: Exception, retries: Int): Boolean =
    retries < 4 && when (error) {
        is InvalidOfflineVideo, is InsufficientStorage, is DownloadRevoked, is DownloadRedirectException -> false
        is DownloadHttpException -> error.statusCode == 408 || error.statusCode == 429 || error.statusCode in 500..599
        is IOException -> true
        else -> false
    }

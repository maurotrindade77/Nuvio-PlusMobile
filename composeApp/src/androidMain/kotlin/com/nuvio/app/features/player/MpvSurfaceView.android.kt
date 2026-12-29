package com.nuvio.app.features.player

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import `is`.xyz.mpv.MPV
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal abstract class MpvSurfaceView(context: Context, private val vo: String) : FrameLayout(context) {
    private val mpvInstance = lazy { MPV(context) }
    val mpv by mpvInstance
    protected val mpvDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "NuvioLibmpv").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val mpvScope = CoroutineScope(SupervisorJob() + mpvDispatcher)
    // Only the callback owner may invalidate its output. Native work runs in FIFO order.
    @Volatile private var desired: Surface? = null
    private data class Output(val surface: Surface? = null, val closed: Boolean = false)
    private val ready = MutableStateFlow(Output())
    private var bound: Surface? = null
    private val createdAt = android.os.SystemClock.elapsedRealtime()
    protected fun stage(label: String) {
        if (Log.isLoggable("MpvTrial", Log.DEBUG))
            Log.i("MpvTrial", "stage=$label elapsed=" + (android.os.SystemClock.elapsedRealtime() - createdAt))
    }

    protected suspend fun withOutput(block: () -> Unit) {
        if (released.get()) return
        // Wait on the native dispatcher itself. A busy Compose frame during
        // Media3 recovery must not delay loadfile after the surface is bound.
        withContext(mpvDispatcher) {
            while (!released.get()) {
                val output = ready.first {
                    it.closed || (it.surface != null && it.surface === desired && it.surface === bound)
                }
                if (output.closed || released.get()) return@withContext
                if (output.surface === desired && output.surface === bound) {
                    block()
                    return@withContext
                }
            }
        }
    }

    protected val released = AtomicBoolean(false)
    private var destroyJob: Job? = null
    protected val surfaceAttached get() = ready.value.surface?.let { it === desired } == true
    private var activeOutput = vo

    /** Reconfigure the existing video output without closing the file or changing the saved preference. */
    protected fun tryCompatibilityOutput(): Boolean {
        if (!surfaceAttached || released.get() || activeOutput != "gpu-next") return false
        if (mpv.setPropertyString("vo", "gpu") < 0) return false
        activeOutput = "gpu"
        return true
    }

    protected abstract fun initOptions()
    protected abstract fun observeProperties()

    fun initialize(configDir: String, cacheDir: String) {
        stage("initialize")
        mpv.setConfigDir(configDir)
        mpv.setCacheDir(cacheDir)
        mpv.setOptionString("vo", vo)
        initOptions()
        mpv.setOptionString("force-window", "no")
        mpv.setOptionString("idle", "once")
        observeProperties()
        addView(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) createSurfaceView() else createTextureView())
    }

    protected fun executeMpv(block: () -> Unit) {
        if (released.get()) return
        mpvScope.launch {
            if (!released.get()) runCatching(block).onFailure(::logFailure)
        }
    }

    // A hint, never a forced display-mode change. Reapply after rotation.
    private var hintedSurface: Surface? = null
    private var hintedRate = 0f
    protected fun hintVideoRate(rate: Float) {
        if (Build.VERSION.SDK_INT < 30) return
        val surface = bound?.takeIf { it === desired && it.isValid } ?: return
        if (hintedSurface === surface && hintedRate == rate) return
        runCatching {
            surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            hintedSurface = surface
            hintedRate = rate
        }
    }

    private fun attach(surface: Surface) {
        if (released.get()) return
        desired = surface
        stage("created")
        executeMpv {
            if (surface !== desired || !surface.isValid) return@executeMpv
            if (bound != null) detachSurface()
            mpv.attachSurface(surface)
            bound = surface
            mpv.setOptionString("force-window", "yes")
            mpv.setPropertyString("vo", activeOutput)
            if (surface === desired && !released.get()) {
                ready.value = Output(surface)
                stage("bound")
            }
        }
    }

    private fun resize(surface: Surface, width: Int, height: Int) = executeMpv {
        if (surface === desired && surface === bound)
            mpv.setPropertyString("android-surface-size", "${width}x$height")
    }

    private fun detach(surface: Surface, releaseSurface: () -> Unit) {
        if (desired === surface) {
            desired = null
            ready.value = Output(closed = released.get())
            stage("lost")
        }
        val job = destroyJob ?: mpvScope.launch { if (surface === bound) detachSurface() }
        job.invokeOnCompletion { releaseSurface() }
    }

    private fun detachSurface() {
        if (bound == null) return
        hintedSurface = null
        bound = null
        ready.value = Output(closed = released.get())
        runCatching {
            try {
                mpv.setPropertyString("vo", "null")
                mpv.setPropertyString("force-window", "no")
            } finally {
                mpv.detachSurface()
            }
        }.onFailure(::logFailure)
    }

    fun releaseMpv() {
        if (!released.compareAndSet(false, true)) return
        desired = null
        ready.value = Output(closed = released.get())
        destroyJob = mpvScope.launch {
            try {
                detachSurface()
                if (mpvInstance.isInitialized()) runCatching { mpv.close() }.onFailure(::logFailure)
            } finally {
                mpvDispatcher.close()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createSurfaceView() = SurfaceView(context).apply {
        holder.addCallback(object : SurfaceHolder.Callback {
            private lateinit var layer: SurfaceControl
            private lateinit var output: Surface

            override fun surfaceCreated(holder: SurfaceHolder) {
                val frame = holder.surfaceFrame
                layer = SurfaceControl.Builder()
                    .setName("MPV video")
                    .setParent(surfaceControl)
                    .setBufferSize(frame.width(), frame.height())
                    .build()
                output = Surface(layer)
                SurfaceControl.Transaction().use {
                    it.setLayer(layer, 1).setVisibility(layer, true).apply()
                }
                attach(output)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                SurfaceControl.Transaction().use { it.setBufferSize(layer, width, height).apply() }
                resize(output, width, height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                val oldLayer = layer
                val oldOutput = output
                SurfaceControl.Transaction().use { it.reparent(oldLayer, null).apply() }
                detach(oldOutput) {
                    oldOutput.release()
                    oldLayer.release()
                }
            }
        })
    }

    private fun createTextureView() = TextureView(context).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            private lateinit var output: Surface

            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                output = Surface(texture)
                attach(output)
                resize(output, width, height)
            }

            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                resize(output, width, height)
            }

            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                val oldOutput = output
                detach(oldOutput) {
                    oldOutput.release()
                    texture.release()
                }
                return false
            }

            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
    }

    private fun logFailure(error: Throwable) {
        Log.w("MpvSurfaceView", "libmpv operation failed", error)
    }
}

package com.shamim.remotemonitor.host

import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-stream OpenGL ES (GLES 3.0 with GLES 2.0 fallback) OES fan-out pipeline for Phase 3.
 *
 * Fans out one camera SurfaceTexture to:
 *  1. HardwareVideoEncoder.inputSurface (hot-swappable via swapEncoderSurface without restarting Camera2)
 *  2. Optional local UI preview Surface (detachable for headless HostMonitorService streaming)
 *  3. Throttled GPU-downscaled ImageReader (default 480x360 @ 3-5 FPS) for SceneVisionAnalyzer
 */
class CameraEglPipeline(
    val analysisWidth: Int = 480,
    val analysisHeight: Int = 360,
    @Volatile
    private var analysisIntervalMs: Long = 250L, // 4 FPS target
    private val onAnalysisImage: (image: Image, releaseGate: () -> Unit) -> Unit,
) : SurfaceTexture.OnFrameAvailableListener {

    private val eglThread = HandlerThread("CameraEglThread", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val eglHandler = Handler(eglThread.looper)
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SceneVisionAnalysisWorker").apply { isDaemon = true }
    }

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var dummyPbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderWidth: Int = 0
    private var encoderHeight: Int = 0

    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewWidth: Int = 0
    private var previewHeight: Int = 0

    private var analysisImageReader: ImageReader? = null
    private var analysisEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var oesTextureId: Int = 0
    private var surfaceTexture: SurfaceTexture? = null
    @Volatile
    private var inputSurface: Surface? = null

    private var programId: Int = 0
    private var aPosLoc: Int = -1
    private var aTexLoc: Int = -1
    private var uMvpLoc: Int = -1
    private var uTexMatLoc: Int = -1

    private val stMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().put(QUAD_COORDS).apply { position(0) }
    private val texCoordBuffer: FloatBuffer = ByteBuffer.allocateDirect(TEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().put(TEX_COORDS).apply { position(0) }

    @Volatile private var released = false
    @Volatile private var sourceWidth = 1280
    @Volatile private var sourceHeight = 720
    @Volatile private var mirrorHorizontal = false
    @Volatile private var extraRotationDeg = 0
    @Volatile
    private var previewDrawEnabled = true
    private val encoderPacer = FramePacer()

    private val analysisBusy = AtomicBoolean(false)
    private var lastAnalysisDispatchMs = 0L

    // 5-second telemetry counters
    private var framesRendered = 0L
    private var totalRenderNs = 0L
    private var analysisEmitted = 0L
    private var analysisDropped = 0L
    private var lastTelemetryLogMs = SystemClock.elapsedRealtime()

    init {
        runSyncOnEglThread("initEgl") {
            initEglCore()
            initGlShaderAndTexture()
            initAnalysisTarget()
        }
    }

    /** Single Surface passed to CameraX Preview.SurfaceProvider, Direct Camera2, or Tier 2 LowLightBoostSession. */
    val eglInputSurface: Surface
        get() = checkNotNull(inputSurface) { "CameraEglPipeline has been released" }

    val isReleased: Boolean
        get() = released || !eglThread.isAlive

    fun setCameraBufferSize(width: Int, height: Int, mirror: Boolean = false, rotationDeg: Int = 0) {
        sourceWidth = width.coerceAtLeast(16)
        sourceHeight = height.coerceAtLeast(16)
        mirrorHorizontal = mirror
        extraRotationDeg = rotationDeg
        if (!isReleased) {
            eglHandler.post {
                if (!released) surfaceTexture?.setDefaultBufferSize(sourceWidth, sourceHeight)
            }
        }
    }

    fun setAnalysisIntervalMs(intervalMs: Long) {
        analysisIntervalMs = intervalMs.coerceIn(100L, 10_000L)
    }

    /**
     * Hot-swaps the MediaCodec encoder input Surface (e.g., on resolution or HEVC/AVC switch)
     * without closing or recreating CameraCaptureSession.
     */
    fun swapEncoderSurface(surface: Surface?, width: Int, height: Int) {
        if (isReleased) return
        try {
            runSyncOnEglThread("swapEncoderSurface") {
                if (released) return@runSyncOnEglThread
                destroyWindowSurface(encoderEglSurface)
                encoderEglSurface = EGL14.EGL_NO_SURFACE
                encoderWidth = 0
                encoderHeight = 0
                if ((surface != null) && surface.isValid) {
                    encoderEglSurface = createWindowSurface(surface)
                    encoderWidth = width
                    encoderHeight = height
                }
                makeCurrent(dummyPbufferSurface)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "swapEncoderSurface aborted (EGL thread shutting down): ${e.message}")
        }
    }

    /** Attaches or detaches an optional UI preview Surface; pass null for headless foreground service. */
    fun setPreviewSurface(surface: Surface?, width: Int = 0, height: Int = 0) {
        if (isReleased) return
        try {
            runSyncOnEglThread("setPreviewSurface") {
                if (released) return@runSyncOnEglThread
                destroyWindowSurface(previewEglSurface)
                previewEglSurface = EGL14.EGL_NO_SURFACE
                previewWidth = 0
                previewHeight = 0
                if ((surface != null) && surface.isValid) {
                    previewEglSurface = createWindowSurface(surface)
                    previewWidth = width
                    previewHeight = height
                }
                makeCurrent(dummyPbufferSurface)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "setPreviewSurface aborted (EGL thread shutting down): ${e.message}")
        }
    }

    /** Caps the FPS drawn to the encoder surface (>= 30 means uncapped). Safe from any thread. */
    fun setEncoderTargetFps(fps: Int) {
        encoderPacer.setTargetFps(fps)
    }

    /** Enables/disables GPU draws to the UI preview surface (thermal shedding). Safe from any thread. */
    fun setPreviewDrawEnabled(enabled: Boolean) {
        previewDrawEnabled = enabled
    }

    override fun onFrameAvailable(st: SurfaceTexture) {
        if (released) return
        val renderStartNs = System.nanoTime()

        try {
            makeCurrent(dummyPbufferSurface)
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            val presentationTimeNs = normalizeTimestampNs(st.timestamp)

            // 1. Hardware Video Encoder target (paced to the thermal/adaptive FPS cap)
            if ((encoderEglSurface != EGL14.EGL_NO_SURFACE) && (encoderWidth > 0) && (encoderHeight > 0) &&
                encoderPacer.shouldEmit(presentationTimeNs)
            ) {
                runCatching {
                    drawToSurface(encoderEglSurface, encoderWidth, encoderHeight, presentationTimeNs)
                }.onFailure { e ->
                    Log.w(TAG, "Encoder EGL draw failed (detaching encoder surface): ${e.message}")
                    destroyWindowSurface(encoderEglSurface)
                    encoderEglSurface = EGL14.EGL_NO_SURFACE
                }
            }

            // 2. Optional UI Preview target (skipped in headless service or under thermal shedding)
            if (previewDrawEnabled && previewEglSurface != EGL14.EGL_NO_SURFACE && previewWidth > 0 && previewHeight > 0) {
                runCatching {
                    drawToSurface(previewEglSurface, previewWidth, previewHeight, presentationTimeNs = null)
                }.onFailure { e ->
                    Log.w(TAG, "Preview EGL draw failed (detaching preview surface): ${e.message}")
                    destroyWindowSurface(previewEglSurface)
                    previewEglSurface = EGL14.EGL_NO_SURFACE
                }
            }

            // 3. Throttled GPU-downscaled SceneVisionAnalyzer target (never blocks encoder)
            val nowMs = SystemClock.elapsedRealtime()
            if (analysisEglSurface != EGL14.EGL_NO_SURFACE && (nowMs - lastAnalysisDispatchMs) >= analysisIntervalMs) {
                if (analysisBusy.compareAndSet(false, true)) {
                    lastAnalysisDispatchMs = nowMs
                    runCatching {
                        drawToSurface(analysisEglSurface, analysisWidth, analysisHeight, presentationTimeNs = null)
                        analysisEmitted++
                    }.onFailure { e ->
                        analysisBusy.set(false)
                        Log.w(TAG, "Analysis EGL draw failed: ${e.message}")
                    }
                } else {
                    analysisDropped++
                }
            }

            makeCurrent(dummyPbufferSurface)

            framesRendered++
            totalRenderNs += (System.nanoTime() - renderStartNs)
            maybeLogTelemetry(nowMs)
        } catch (t: Throwable) {
            Log.w(TAG, "onFrameAvailable error: ${t.message}")
        }
    }

    fun release() {
        if (released) return
        released = true
        runSyncOnEglThread("release") {
            surfaceTexture?.setOnFrameAvailableListener(null)
            destroyWindowSurface(encoderEglSurface).also { encoderEglSurface = EGL14.EGL_NO_SURFACE }
            destroyWindowSurface(previewEglSurface).also { previewEglSurface = EGL14.EGL_NO_SURFACE }
            destroyWindowSurface(analysisEglSurface).also { analysisEglSurface = EGL14.EGL_NO_SURFACE }

            runCatching { analysisImageReader?.close() }
            analysisImageReader = null

            runCatching { inputSurface?.release() }
            inputSurface = null
            runCatching { surfaceTexture?.release() }
            surfaceTexture = null

            if (oesTextureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
                oesTextureId = 0
            }
            if (programId != 0) {
                GLES20.glDeleteProgram(programId)
                programId = 0
            }

            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                destroyWindowSurface(dummyPbufferSurface).also { dummyPbufferSurface = EGL14.EGL_NO_SURFACE }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                EGL14.eglReleaseThread()
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
        }
        analysisExecutor.shutdownNow()
        eglThread.quitSafely()
    }

    private fun initEglCore() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }

        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

        // Try GLES 3.0 first, fall back cleanly to GLES 2.0
        var config = chooseRecordableConfig(tryGles3 = true)
        var ctx = if (config != null) createContext(config, glesVersion = 3) else EGL14.EGL_NO_CONTEXT
        if (ctx == EGL14.EGL_NO_CONTEXT) {
            config = checkNotNull(chooseRecordableConfig(tryGles3 = false)) { "No recordable EGLConfig found" }
            ctx = createContext(config, glesVersion = 2)
            check(ctx != EGL14.EGL_NO_CONTEXT) { "Failed to create GLES 2.0 EGLContext" }
            Log.i(TAG, "Initialized EGL with GLES 2.0 fallback")
        } else {
            Log.i(TAG, "Initialized EGL with GLES 3.0")
        }

        eglConfig = config
        eglContext = ctx

        val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        dummyPbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, config, pbufferAttribs, 0)
        check(dummyPbufferSurface != EGL14.EGL_NO_SURFACE) { "Failed to create dummy PBuffer surface" }
        makeCurrent(dummyPbufferSurface)
    }

    private fun chooseRecordableConfig(tryGles3: Boolean): EGLConfig? {
        val renderableBit = if (tryGles3) EGLExt.EGL_OPENGL_ES3_BIT_KHR else EGL14.EGL_OPENGL_ES2_BIT
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, renderableBit,
            EGL_RECORDABLE_ANDROID, 1, // Required for MediaCodec ANativeWindow compatibility
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val ok = EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numConfigs, 0)
        return if (ok && numConfigs[0] > 0) configs[0] else null
    }

    private fun createContext(config: EGLConfig, glesVersion: Int): EGLContext {
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, glesVersion, EGL14.EGL_NONE)
        return EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
    }

    private fun initGlShaderAndTexture() {
        programId = buildProgram()
        aPosLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uMvpLoc = GLES20.glGetUniformLocation(programId, "uMvpMatrix")
        uTexMatLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        oesTextureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        surfaceTexture = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(sourceWidth, sourceHeight)
            setOnFrameAvailableListener(this@CameraEglPipeline, eglHandler)
        }
        inputSurface = Surface(surfaceTexture)
    }

    private fun initAnalysisTarget() {
        val reader = ImageReader.newInstance(analysisWidth, analysisHeight, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener(
            { r ->
                val img = r.acquireLatestImage()
                if (img == null) {
                    analysisBusy.set(false)
                    return@setOnImageAvailableListener
                }
                try {
                    analysisExecutor.execute {
                        val closed = AtomicBoolean(false)
                        val releaseGate = {
                            if (closed.compareAndSet(false, true)) {
                                runCatching { img.close() }
                                analysisBusy.set(false)
                            }
                        }
                        try {
                            onAnalysisImage(img, releaseGate)
                        } catch (t: Throwable) {
                            Log.w(TAG, "SceneVisionAnalyzer callback error: ${t.message}")
                            releaseGate()
                        }
                    }
                } catch (_: Throwable) {
                    runCatching { img.close() }
                    analysisBusy.set(false)
                }
            },
            eglHandler,
        )

        analysisImageReader = reader
        analysisEglSurface = createWindowSurface(reader.surface)
    }

    private fun drawToSurface(target: EGLSurface, targetW: Int, targetH: Int, presentationTimeNs: Long?) {
        makeCurrent(target)
        GLES20.glViewport(0, 0, targetW, targetH)
        computeMvpMatrix(targetW, targetH)

        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)

        GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(uTexMatLoc, 1, false, stMatrix, 0)

        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aTexLoc)
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aTexLoc)

        presentationTimeNs?.let {
            EGLExt.eglPresentationTimeANDROID(eglDisplay, target, it)
        }
        EGL14.eglSwapBuffers(eglDisplay, target)
    }

    private fun computeMvpMatrix(targetW: Int, targetH: Int) {
        Matrix.setIdentityM(mvpMatrix, 0)
        val rotated = (extraRotationDeg % 180) != 0
        val srcW = if (rotated) sourceHeight.toFloat() else sourceWidth.toFloat()
        val srcH = if (rotated) sourceWidth.toFloat() else sourceHeight.toFloat()
        val srcAspect = if (srcH > 0f) srcW / srcH else 1f
        val dstAspect = if (targetH > 0) targetW.toFloat() / targetH.toFloat() else 1f

        // Center-crop scaling to eliminate stretching across aspect ratios and black-bar distortion
        val scaleX = if (srcAspect > dstAspect) srcAspect / dstAspect else 1f
        val scaleY = if (srcAspect < dstAspect) dstAspect / srcAspect else 1f
        val flipX = if (mirrorHorizontal) -1f else 1f

        Matrix.scaleM(mvpMatrix, 0, scaleX * flipX, scaleY, 1f)
        if (extraRotationDeg != 0) {
            // Android SENSOR_ORIENTATION is clockwise; OpenGL NDC (+Y up) rotates CCW for positive angles.
            Matrix.rotateM(mvpMatrix, 0, -extraRotationDeg.toFloat(), 0f, 0f, 1f)
        }
    }

    private fun normalizeTimestampNs(cameraTsNs: Long): Long {
        return if (cameraTsNs > 0L) cameraTsNs else System.nanoTime()
    }

    private fun createWindowSurface(surface: Surface): EGLSurface {
        val attribs = intArrayOf(EGL14.EGL_NONE)
        val eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attribs, 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}" }
        return eglSurface
    }

    private fun destroyWindowSurface(surface: EGLSurface) {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && surface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, surface)
        }
    }

    private fun makeCurrent(surface: EGLSurface) {
        if (!EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)) {
            Log.e(TAG, "eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
        }
    }

    private fun maybeLogTelemetry(nowMs: Long) {
        val elapsedMs = nowMs - lastTelemetryLogMs
        if (elapsedMs >= 5_000L && framesRendered > 0L) {
            val fps = framesRendered * 1000.0 / elapsedMs
            val avgMs = (totalRenderNs / framesRendered) / 1_000_000.0
            Log.d(
                TAG,
                "EGL telemetry: fps=${"%.1f".format(fps)} avgRenderMs=${"%.2f".format(avgMs)} " +
                    "mlEmit=$analysisEmitted mlDrop=$analysisDropped " +
                        "preview=${previewEglSurface != EGL14.EGL_NO_SURFACE && previewDrawEnabled} encFpsCap=${encoderPacer.targetFpsLabel()}",
            )
            framesRendered = 0L
            totalRenderNs = 0L
            analysisEmitted = 0L
            analysisDropped = 0L
            lastTelemetryLogMs = nowMs
        }
    }

    private fun runSyncOnEglThread(label: String, block: () -> Unit) {
        if (Thread.currentThread() == eglThread) {
            block()
            return
        }
        if (!eglThread.isAlive || eglThread.looper == null) {
            if (label == "release") return
            throw IllegalStateException("CameraEglPipeline thread is not running for EGL op: $label")
        }
        val latch = CountDownLatch(1)
        var failure: Throwable? = null
        val posted = eglHandler.post {
            try {
                block()
            } catch (t: Throwable) {
                failure = t
            } finally {
                latch.countDown()
            }
        }
        if (!posted) {
            if (label == "release") return
            throw IllegalStateException("CameraEglPipeline handler rejected EGL op: $label")
        }
        check(latch.await(3, TimeUnit.SECONDS)) { "Timed out waiting for EGL op: $label" }
        failure?.let { throw it }
    }

    private fun buildProgram(): Int {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_OES)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vShader)
        GLES20.glAttachShader(prog, fShader)
        GLES20.glLinkProgram(prog)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)
        check(status[0] == GLES20.GL_TRUE) { "Program link failed: ${GLES20.glGetProgramInfoLog(prog)}" }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] == GLES20.GL_TRUE) { "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}" }
        return shader
    }

    companion object {
        private const val TAG = "CameraEglPipeline"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private val QUAD_COORDS = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f,
        )
        private val TEX_COORDS = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f,
        )

        private const val VERTEX_SHADER = """
            uniform mat4 uMvpMatrix;
            uniform mat4 uTexMatrix;
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMvpMatrix * aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """

        private const val FRAGMENT_SHADER_OES = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """
    }
}

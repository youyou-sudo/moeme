package dev.moemo.overlay

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Arrays
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * High-speed frame extractor from a local MP4 video with GifNom-compatible frame planning:
 * - Duration-based frame count (`ceil(durationCs * fps / 100)`)
 * - Cumulative pixel budget scaling (`min(1, edge / max(w, h), sqrt(budget / (w * h * frames)))`)
 * - Exact centisecond frame delays (`(round((i+1)*len/n) - round(i*len/n)) * 10`, min 20ms)
 * - Primary path: single-pass streaming hardware [MediaExtractor] + [MediaCodec] + offscreen
 *   [EGL14] Pbuffer + [SurfaceTexture] (`GL_TEXTURE_EXTERNAL_OES`) with 4-tap bilinear area
 *   anti-aliasing when downscaling (decodes each GOP once in `O(N)` instead of `O(N^2)` seeks).
 * - Fallback path: parallel [MediaMetadataRetriever] workers if hardware codec/EGL is unavailable.
 */
object VideoFrameExtractor {
    private data class VideoProbe(
        val durationMs: Long,
        val rawW: Int,
        val rawH: Int,
        val sourceFps: Double,
    )

    private data class ExtractionPlan(
        val durationMs: Long,
        val durationCs: Long,
        val effectiveFps: Double,
        val desiredCount: Int,
        val dstW: Int,
        val dstH: Int,
        val scale: Double,
        val targetTimesUs: LongArray,
        val frameDelaysMs: IntArray,
    )

    private data class WorkerChunkResult(
        val fileName: String,
        val delays: List<Int>,
        val error: Throwable? = null,
    )

    @JvmStatic
    fun extractFrames(
        videoPath: String,
        outDir: String,
        maxSide: Int,
        maxFrames: Int,
        targetFps: Int,
    ): String {
        val dir = File(outDir)
        dir.mkdirs()

        val probe = probeVideoMetadata(videoPath)
        val plan = buildExtractionPlan(probe, maxSide, maxFrames, targetFps)

        val hwJson = runCatching {
            extractViaMediaCodecGl(videoPath, dir, plan)
        }.getOrNull()
        if (hwJson != null) {
            return hwJson
        }

        dir.listFiles()?.forEach { runCatching { it.delete() } }
        return extractFramesRetrieverFallback(videoPath, dir, plan)
    }

    /**
     * Exposes the legacy [MediaMetadataRetriever] path for deterministic A/B benchmarking
     * and pixel-accuracy verification on real Android devices.
     */
    @JvmStatic
    fun extractFramesLegacyRetriever(
        videoPath: String,
        outDir: String,
        maxSide: Int,
        maxFrames: Int,
        targetFps: Int,
    ): String {
        val dir = File(outDir)
        dir.mkdirs()
        val probe = probeVideoMetadata(videoPath)
        val plan = buildExtractionPlan(probe, maxSide, maxFrames, targetFps)
        return extractFramesRetrieverFallback(videoPath, dir, plan)
    }

    private fun probeVideoMetadata(videoPath: String): VideoProbe {
        var durationMs = 2000L
        var rawW = 480
        var rawH = 480
        var sourceFps = 24.0

        val probe = MediaMetadataRetriever()
        try {
            probe.setDataSource(videoPath)
            durationMs = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(100L)
                ?: 2000L
            val metaW = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?.coerceAtLeast(1)
                ?: 480
            val metaH = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?.coerceAtLeast(1)
                ?: 480
            val rotation = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()
                ?: 0
            if (rotation == 90 || rotation == 270) {
                rawW = metaH
                rawH = metaW
            } else {
                rawW = metaW
                rawH = metaH
            }
            sourceFps = detectSourceFps(probe, durationMs)
        } finally {
            runCatching { probe.release() }
        }
        return VideoProbe(durationMs, rawW, rawH, sourceFps)
    }

    private fun buildExtractionPlan(
        probe: VideoProbe,
        maxSide: Int,
        maxFrames: Int,
        targetFps: Int,
    ): ExtractionPlan {
        val durationMs = probe.durationMs
        val rawW = probe.rawW
        val rawH = probe.rawH
        val durationCs = max(2L, (durationMs / 10.0).roundToLong())
        val isMaxPreset = targetFps <= 0
        val effectiveFps: Double = if (isMaxPreset) {
            probe.sourceFps.coerceIn(1.0, 50.0)
        } else {
            targetFps.toDouble().coerceIn(4.0, 50.0)
        }

        val edge: Double = when {
            isMaxPreset -> if (maxSide > 0) maxSide.toDouble() else Double.POSITIVE_INFINITY
            targetFps <= 7 -> if (durationCs > 600L) 180.0 else 240.0
            targetFps <= 10 -> if (durationCs > 600L) 240.0 else 320.0
            targetFps <= 15 -> 640.0
            else -> maxSide.coerceIn(120, 1280).toDouble()
        }
        val pixelBudget: Double = when {
            isMaxPreset -> 148_000_000.0
            targetFps <= 7 -> 12_000_000.0
            targetFps <= 10 -> 35_000_000.0
            targetFps <= 15 -> 38_000_000.0
            else -> 38_000_000.0
        }

        val clampedMaxFrames = maxFrames.coerceIn(2, 600)
        val minFrames = if (durationCs >= 4L) 2 else 1
        val desiredCount = ceil(durationCs.toDouble() * effectiveFps / 100.0)
            .toInt()
            .coerceIn(minFrames, clampedMaxFrames)

        val maxDim = max(rawW, rawH).toDouble()
        val edgeScale = if (edge.isInfinite()) 1.0 else (edge / maxDim)
        val totalRawPixels = rawW.toDouble() * rawH.toDouble() * desiredCount.toDouble()
        val budgetScale = if (totalRawPixels > 0.0) sqrt(pixelBudget / totalRawPixels) else 1.0
        val scale = min(1.0, min(edgeScale, budgetScale))
        val dstW = max(2, (rawW * scale).roundToInt())
        val dstH = max(2, (rawH * scale).roundToInt())

        val targetTimesUs = LongArray(desiredCount)
        val frameDelaysMs = IntArray(desiredCount)
        val maxTimeMs = max(0L, durationMs - 10L)
        for (i in 0 until desiredCount) {
            val tickStart = ((i.toDouble() * durationCs.toDouble()) / desiredCount.toDouble()).roundToLong()
            val tickEnd = (((i + 1).toDouble() * durationCs.toDouble()) / desiredCount.toDouble()).roundToLong()
            frameDelaysMs[i] = max(20L, (tickEnd - tickStart) * 10L).toInt()
            targetTimesUs[i] = ((i.toDouble() * durationMs.toDouble()) / desiredCount.toDouble())
                .roundToLong()
                .coerceAtMost(maxTimeMs) * 1000L
        }

        return ExtractionPlan(
            durationMs = durationMs,
            durationCs = durationCs,
            effectiveFps = effectiveFps,
            desiredCount = desiredCount,
            dstW = dstW,
            dstH = dstH,
            scale = scale,
            targetTimesUs = targetTimesUs,
            frameDelaysMs = frameDelaysMs,
        )
    }

    /**
     * Single-pass streaming hardware decode via [MediaExtractor] + [MediaCodec] + [EGL14] Pbuffer.
     * Pre-scans sample PTS values in <1ms to map every target tick to its exact closest presentation
     * timestamp (`OPTION_CLOSEST`), skips non-selected decoded frames with `render = false`,
     * and reads GPU-scaled RGBA8888 pixels sequentially into `chunk_0.rgba`.
     */
    private fun extractViaMediaCodecGl(
        videoPath: String,
        dir: File,
        plan: ExtractionPlan,
    ): String? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var glSurface: OffscreenOesRenderer? = null
        val outFile = File(dir, "chunk_0.rgba")

        try {
            extractor.setDataSource(videoPath)
            var videoTrack = -1
            var trackFormat: MediaFormat? = null
            var mime = ""
            for (t in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(t)
                val m = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/")) {
                    videoTrack = t
                    trackFormat = fmt
                    mime = m
                    break
                }
            }
            if (videoTrack < 0 || trackFormat == null) return null
            extractor.selectTrack(videoTrack)

            // Fast (<1ms) container sample table walk to collect exact presentation timestamps.
            var ptsBuf = LongArray(256)
            var ptsLen = 0
            while (true) {
                val st = extractor.sampleTime
                if (st < 0L) break
                if (ptsLen == ptsBuf.size) {
                    ptsBuf = ptsBuf.copyOf(ptsBuf.size * 2)
                }
                ptsBuf[ptsLen++] = st
                if (!extractor.advance()) break
            }
            if (ptsLen <= 0) return null

            val ptsSorted = ptsBuf.copyOf(ptsLen)
            Arrays.sort(ptsSorted)

            // Map each desired output frame to the exact closest video frame PTS (`OPTION_CLOSEST`).
            val desiredCount = plan.desiredCount
            val chosenPtsUs = LongArray(desiredCount)
            for (i in 0 until desiredCount) {
                val targetUs = plan.targetTimesUs[i]
                val pos = Arrays.binarySearch(ptsSorted, targetUs)
                chosenPtsUs[i] = if (pos >= 0) {
                    ptsSorted[pos]
                } else {
                    val ins = -pos - 1
                    when {
                        ins <= 0 -> ptsSorted[0]
                        ins >= ptsLen -> ptsSorted[ptsLen - 1]
                        else -> {
                            val before = ptsSorted[ins - 1]
                            val after = ptsSorted[ins]
                            if (abs(targetUs - before) <= abs(after - targetUs)) before else after
                        }
                    }
                }
            }

            extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val dstW = plan.dstW
            val dstH = plan.dstH
            val renderer = OffscreenOesRenderer(
                width = dstW,
                height = dstH,
                antiAliasSubpixel = plan.scale < 0.85,
            )
            glSurface = renderer

            // Hint operating rate / priority for maximum offline decode throughput.
            runCatching {
                trackFormat.setInteger(MediaFormat.KEY_PRIORITY, 0)
                trackFormat.setFloat(MediaFormat.KEY_OPERATING_RATE, 480f)
            }

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(trackFormat, renderer.surface, null, 0)
            decoder.start()

            val frameByteCount = dstW * dstH * 4
            val directBuf = ByteBuffer.allocateDirect(frameByteCount).order(ByteOrder.nativeOrder())
            val pixelBytes = ByteArray(frameByteCount)
            val writtenDelays = ArrayList<Int>(desiredCount)

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var nextTargetIdx = 0
            var hasLastFrame = false
            val maxNeededPtsUs = chosenPtsUs[desiredCount - 1]

            BufferedOutputStream(FileOutputStream(outFile), 524_288).use { bos ->
                while (!outputDone && nextTargetIdx < desiredCount) {
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(2_500L)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)
                            if (inBuf == null) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    decoder.queueInputBuffer(
                                        inIdx,
                                        0,
                                        0,
                                        0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    inputDone = true
                                } else {
                                    val sampleTimeUs = extractor.sampleTime
                                    val sampleFlags = extractor.sampleFlags
                                    decoder.queueInputBuffer(inIdx, 0, sampleSize, sampleTimeUs, sampleFlags)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = decoder.dequeueOutputBuffer(info, 5_000L)
                    when {
                        outIdx >= 0 -> {
                            val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            val hasImage = info.size > 0 || (!isEos && info.presentationTimeUs >= 0L)
                            val outPts = info.presentationTimeUs
                            val neededPts = chosenPtsUs[nextTargetIdx]

                            if (hasImage && outPts >= neededPts - 500L) {
                                renderer.prepareForNextFrame()
                                decoder.releaseOutputBuffer(outIdx, true)
                                if (!renderer.awaitAndDrawToBuffer(directBuf)) {
                                    throw IllegalStateException("OES frame timeout at pts=$outPts")
                                }
                                directBuf.position(0)
                                directBuf.get(pixelBytes)
                                hasLastFrame = true

                                while (nextTargetIdx < desiredCount && chosenPtsUs[nextTargetIdx] <= outPts + 500L) {
                                    bos.write(pixelBytes)
                                    writtenDelays.add(plan.frameDelaysMs[nextTargetIdx])
                                    nextTargetIdx++
                                }
                            } else {
                                // Skip unneeded intermediate frame without rendering to SurfaceTexture!
                                decoder.releaseOutputBuffer(outIdx, false)
                            }

                            if (isEos || outPts > maxNeededPtsUs + 100_000L) {
                                outputDone = true
                            }
                        }
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (inputDone) {
                                // Wait slightly longer when draining final B-frames after input EOS.
                                val drainIdx = decoder.dequeueOutputBuffer(info, 25_000L)
                                if (drainIdx >= 0) {
                                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                                    val outPts = info.presentationTimeUs
                                    val neededPts = chosenPtsUs[nextTargetIdx]
                                    if (info.size > 0 && outPts >= neededPts - 500L) {
                                        renderer.prepareForNextFrame()
                                        decoder.releaseOutputBuffer(drainIdx, true)
                                        if (!renderer.awaitAndDrawToBuffer(directBuf)) {
                                            throw IllegalStateException("OES drain timeout at pts=$outPts")
                                        }
                                        directBuf.position(0)
                                        directBuf.get(pixelBytes)
                                        hasLastFrame = true
                                        while (nextTargetIdx < desiredCount && chosenPtsUs[nextTargetIdx] <= outPts + 500L) {
                                            bos.write(pixelBytes)
                                            writtenDelays.add(plan.frameDelaysMs[nextTargetIdx])
                                            nextTargetIdx++
                                        }
                                    } else {
                                        decoder.releaseOutputBuffer(drainIdx, false)
                                    }
                                    if (isEos) outputDone = true
                                }
                            }
                        }
                    }
                }

                // Pad any trailing duplicate ticks at stream end using the final decoded frame.
                if (hasLastFrame && nextTargetIdx < desiredCount) {
                    while (nextTargetIdx < desiredCount) {
                        bos.write(pixelBytes)
                        writtenDelays.add(plan.frameDelaysMs[nextTargetIdx])
                        nextTargetIdx++
                    }
                }
            }

            if (writtenDelays.isEmpty()) {
                runCatching { outFile.delete() }
                return null
            }

            val delaysJson = JSONArray()
            var totalDelayMs = 0L
            for (d in writtenDelays) {
                delaysJson.put(d)
                totalDelayMs += d
            }
            val avgDelayMs = max(20, (totalDelayMs / writtenDelays.size).toInt())
            val chunksJson = JSONArray().put("chunk_0.rgba")

            return JSONObject()
                .put("format", "rgba")
                .put("rgbaChunks", chunksJson)
                .put("count", writtenDelays.size)
                .put("frameDelayMs", avgDelayMs)
                .put("delaysMs", delaysJson)
                .put("width", dstW)
                .put("height", dstH)
                .put("sourceFps", plan.effectiveFps)
                .toString()
        } catch (_: Throwable) {
            runCatching { outFile.delete() }
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { glSurface?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Offscreen EGL 1.4 Pbuffer + OpenGL ES 2.0 renderer converting `GL_TEXTURE_EXTERNAL_OES`
     * frames from [MediaCodec] directly into top-down `RGBA_8888` bytes at `(width, height)`.
     */
    private class OffscreenOesRenderer(
        private val width: Int,
        private val height: Int,
        private val antiAliasSubpixel: Boolean,
    ) : SurfaceTexture.OnFrameAvailableListener {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        private val cbThread = HandlerThread("moemo-oes-cb").apply { start() }
        private val cbHandler = Handler(cbThread.looper)

        private var oesTexId = 0
        private var program = 0
        private var aPositionLoc = 0
        private var aTexCoordLoc = 0
        private var uSTMatrixLoc = 0
        private var uSubOffsetLoc = 0

        private val stMatrix = FloatArray(16)
        private val quadBuffer: FloatBuffer
        private val frameLock = ReentrantLock()
        private val frameCond = frameLock.newCondition()
        private var frameAvailable = false

        val surfaceTexture: SurfaceTexture
        val surface: Surface

        init {
            // Interleaved (x_ndc, y_ndc, u, v).
            // Because glReadPixels reads from bottom-left (y_ndc = -1) to top-left (y_ndc = +1),
            // binding v = 1 at y_ndc = -1 and v = 0 at y_ndc = +1 produces top-down RGBA rows
            // matching Bitmap.copyPixelsToBuffer with zero CPU row-flipping.
            val quadCoords = floatArrayOf(
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f,
            )
            quadBuffer = ByteBuffer.allocateDirect(quadCoords.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(quadCoords)
                    position(0)
                }

            initEgl()
            initGl()

            surfaceTexture = SurfaceTexture(oesTexId)
            surfaceTexture.setOnFrameAvailableListener(this, cbHandler)
            surface = Surface(surfaceTexture)
        }

        private fun initEgl() {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay === EGL14.EGL_NO_DISPLAY) {
                throw IllegalStateException("eglGetDisplay failed")
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                throw IllegalStateException("eglInitialize failed")
            }
            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0 ||
                configs[0] == null
            ) {
                throw IllegalStateException("eglChooseConfig failed")
            }
            val ctxAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE,
            )
            eglContext = EGL14.eglCreateContext(
                eglDisplay,
                configs[0],
                EGL14.EGL_NO_CONTEXT,
                ctxAttribs,
                0,
            )
            if (eglContext === EGL14.EGL_NO_CONTEXT) {
                throw IllegalStateException("eglCreateContext failed")
            }
            val pbufferAttribs = intArrayOf(
                EGL14.EGL_WIDTH, width,
                EGL14.EGL_HEIGHT, height,
                EGL14.EGL_NONE,
            )
            eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, configs[0], pbufferAttribs, 0)
            if (eglSurface === EGL14.EGL_NO_SURFACE) {
                throw IllegalStateException("eglCreatePbufferSurface failed")
            }
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                throw IllegalStateException("eglMakeCurrent failed")
            }
        }

        private fun initGl() {
            val vertexShaderSrc = """
                uniform mat4 uSTMatrix;
                uniform vec2 uSubOffset;
                attribute vec4 aPosition;
                attribute vec2 aTexCoord;
                varying vec2 vUv0;
                varying vec2 vUv1;
                varying vec2 vUv2;
                varying vec2 vUv3;
                void main() {
                    gl_Position = aPosition;
                    vUv0 = (uSTMatrix * vec4(aTexCoord + vec2(-uSubOffset.x, -uSubOffset.y), 0.0, 1.0)).xy;
                    vUv1 = (uSTMatrix * vec4(aTexCoord + vec2( uSubOffset.x, -uSubOffset.y), 0.0, 1.0)).xy;
                    vUv2 = (uSTMatrix * vec4(aTexCoord + vec2(-uSubOffset.x,  uSubOffset.y), 0.0, 1.0)).xy;
                    vUv3 = (uSTMatrix * vec4(aTexCoord + vec2( uSubOffset.x,  uSubOffset.y), 0.0, 1.0)).xy;
                }
            """.trimIndent()

            val fragmentShaderSrc = if (antiAliasSubpixel) {
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vUv0;
                varying vec2 vUv1;
                varying vec2 vUv2;
                varying vec2 vUv3;
                uniform samplerExternalOES sTexture;
                void main() {
                    vec4 c = texture2D(sTexture, vUv0)
                           + texture2D(sTexture, vUv1)
                           + texture2D(sTexture, vUv2)
                           + texture2D(sTexture, vUv3);
                    gl_FragColor = vec4((c * 0.25).rgb, 1.0);
                }
                """.trimIndent()
            } else {
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vUv0;
                uniform samplerExternalOES sTexture;
                void main() {
                    gl_FragColor = vec4(texture2D(sTexture, vUv0).rgb, 1.0);
                }
                """.trimIndent()
            }

            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexShaderSrc)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentShaderSrc)
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
            if (linkStatus[0] != GLES20.GL_TRUE) {
                val log = GLES20.glGetProgramInfoLog(program)
                GLES20.glDeleteProgram(program)
                throw IllegalStateException("glLinkProgram failed: $log")
            }

            aPositionLoc = GLES20.glGetAttribLocation(program, "aPosition")
            aTexCoordLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
            uSTMatrixLoc = GLES20.glGetUniformLocation(program, "uSTMatrix")
            uSubOffsetLoc = GLES20.glGetUniformLocation(program, "uSubOffset")

            val texIds = IntArray(1)
            GLES20.glGenTextures(1, texIds, 0)
            oesTexId = texIds[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR,
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR,
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE,
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE,
            )

            GLES20.glViewport(0, 0, width, height)
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1)
            GLES20.glUseProgram(program)

            val subX = if (antiAliasSubpixel) 0.25f / width.toFloat() else 0f
            val subY = if (antiAliasSubpixel) 0.25f / height.toFloat() else 0f
            GLES20.glUniform2f(uSubOffsetLoc, subX, subY)

            quadBuffer.position(0)
            GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
            GLES20.glEnableVertexAttribArray(aPositionLoc)

            quadBuffer.position(2)
            GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
            GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val compiled = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] == 0) {
                val info = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("glCompileShader failed: $info")
            }
            return shader
        }

        fun prepareForNextFrame() {
            frameLock.lock()
            try {
                frameAvailable = false
            } finally {
                frameLock.unlock()
            }
        }

        override fun onFrameAvailable(st: SurfaceTexture?) {
            frameLock.lock()
            try {
                frameAvailable = true
                frameCond.signalAll()
            } finally {
                frameLock.unlock()
            }
        }

        fun awaitAndDrawToBuffer(dstBuf: ByteBuffer): Boolean {
            frameLock.lock()
            try {
                var remNs = 1_500_000_000L
                while (!frameAvailable) {
                    if (remNs <= 0L) return false
                    remNs = frameCond.awaitNanos(remNs)
                }
                frameAvailable = false
            } finally {
                frameLock.unlock()
            }

            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(stMatrix)

            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glUniformMatrix4fv(uSTMatrixLoc, 1, false, stMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            dstBuf.position(0)
            GLES20.glReadPixels(
                0,
                0,
                width,
                height,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                dstBuf,
            )
            return true
        }

        fun release() {
            runCatching { surface.release() }
            runCatching { surfaceTexture.release() }
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                runCatching {
                    EGL14.eglMakeCurrent(
                        eglDisplay,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT,
                    )
                }
                if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
                if (oesTexId != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0) }
                if (eglSurface !== EGL14.EGL_NO_SURFACE) {
                    runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                }
                if (eglContext !== EGL14.EGL_NO_CONTEXT) {
                    runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                }
                runCatching { EGL14.eglTerminate(eglDisplay) }
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
            runCatching { cbThread.quitSafely() }
        }
    }

    private fun extractFramesRetrieverFallback(
        videoPath: String,
        dir: File,
        plan: ExtractionPlan,
    ): String {
        val desiredCount = plan.desiredCount
        val durationMs = plan.durationMs
        val durationCs = plan.durationCs
        val dstW = plan.dstW
        val dstH = plan.dstH

        val workerCount = when {
            desiredCount >= 16 -> 4
            desiredCount >= 8 -> 2
            else -> 1
        }

        var results = runExtractionWorkers(
            videoPath = videoPath,
            dir = dir,
            desiredCount = desiredCount,
            durationMs = durationMs,
            durationCs = durationCs,
            dstW = dstW,
            dstH = dstH,
            workerCount = workerCount,
        )

        if (workerCount > 1 && results.any { it.error != null }) {
            dir.listFiles()?.forEach { runCatching { it.delete() } }
            results = runExtractionWorkers(
                videoPath = videoPath,
                dir = dir,
                desiredCount = desiredCount,
                durationMs = durationMs,
                durationCs = durationCs,
                dstW = dstW,
                dstH = dstH,
                workerCount = 1,
            )
        }

        val delaysMs = JSONArray()
        val rgbaChunks = JSONArray()
        var written = 0
        var totalDelayMs = 0L

        for (r in results) {
            if (r.delays.isNotEmpty()) {
                rgbaChunks.put(r.fileName)
                for (d in r.delays) {
                    delaysMs.put(d)
                    totalDelayMs += d
                    written += 1
                }
            }
        }

        val avgDelayMs = if (written > 0) max(20, (totalDelayMs / written).toInt()) else 100

        return JSONObject()
            .put("format", "rgba")
            .put("rgbaChunks", rgbaChunks)
            .put("count", written)
            .put("frameDelayMs", avgDelayMs)
            .put("delaysMs", delaysMs)
            .put("width", dstW)
            .put("height", dstH)
            .put("sourceFps", plan.effectiveFps)
            .toString()
    }

    private fun runExtractionWorkers(
        videoPath: String,
        dir: File,
        desiredCount: Int,
        durationMs: Long,
        durationCs: Long,
        dstW: Int,
        dstH: Int,
        workerCount: Int,
    ): List<WorkerChunkResult> {
        val results = arrayOfNulls<WorkerChunkResult>(workerCount)
        val chunkSize = (desiredCount + workerCount - 1) / workerCount

        if (workerCount == 1) {
            results[0] = extractChunkRange(
                videoPath = videoPath,
                dir = dir,
                chunkIdx = 0,
                startIdx = 0,
                endIdx = desiredCount,
                desiredCount = desiredCount,
                durationMs = durationMs,
                durationCs = durationCs,
                dstW = dstW,
                dstH = dstH,
            )
            return listOf(results[0]!!)
        }

        val threads = ArrayList<Thread>(workerCount)
        for (w in 0 until workerCount) {
            val startIdx = w * chunkSize
            val endIdx = min(desiredCount, startIdx + chunkSize)
            if (startIdx >= endIdx) {
                results[w] = WorkerChunkResult("chunk_$w.rgba", emptyList())
                continue
            }
            val t = Thread({
                results[w] = extractChunkRange(
                    videoPath = videoPath,
                    dir = dir,
                    chunkIdx = w,
                    startIdx = startIdx,
                    endIdx = endIdx,
                    desiredCount = desiredCount,
                    durationMs = durationMs,
                    durationCs = durationCs,
                    dstW = dstW,
                    dstH = dstH,
                )
            }, "moemo-frame-$w")
            t.start()
            threads.add(t)
        }
        for (t in threads) {
            runCatching { t.join() }
        }
        return results.map { it ?: WorkerChunkResult("", emptyList()) }
    }

    private fun extractChunkRange(
        videoPath: String,
        dir: File,
        chunkIdx: Int,
        startIdx: Int,
        endIdx: Int,
        desiredCount: Int,
        durationMs: Long,
        durationCs: Long,
        dstW: Int,
        dstH: Int,
    ): WorkerChunkResult {
        val fileName = "chunk_$chunkIdx.rgba"
        val outFile = File(dir, fileName)
        val delays = ArrayList<Int>(endIdx - startIdx)
        val frameByteCount = dstW * dstH * 4
        val pixelBytes = ByteArray(frameByteCount)
        val pixelBuf = ByteBuffer.wrap(pixelBytes)
        val retriever = MediaMetadataRetriever()

        return try {
            retriever.setDataSource(videoPath)
            val bitmapParams = if (Build.VERSION.SDK_INT >= 28) {
                MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
            } else {
                null
            }

            BufferedOutputStream(FileOutputStream(outFile), 262_144).use { bos ->
                for (i in startIdx until endIdx) {
                    val tickStart = ((i.toDouble() * durationCs.toDouble()) / desiredCount.toDouble()).roundToLong()
                    val tickEnd = (((i + 1).toDouble() * durationCs.toDouble()) / desiredCount.toDouble()).roundToLong()
                    val frameDelayMs = max(20L, (tickEnd - tickStart) * 10L)

                    val timeUs = ((i.toDouble() * durationMs.toDouble()) / desiredCount.toDouble())
                        .roundToLong()
                        .coerceAtMost(max(0L, durationMs - 10L)) * 1000L

                    val rawBmp: Bitmap? = if (Build.VERSION.SDK_INT >= 28 && bitmapParams != null) {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST,
                            dstW,
                            dstH,
                            bitmapParams,
                        )
                    } else if (Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST,
                            dstW,
                            dstH,
                        )
                    } else {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    }
                    if (rawBmp == null) continue

                    var cur: Bitmap = rawBmp
                    try {
                        if (cur.width != dstW || cur.height != dstH) {
                            val scaled = Bitmap.createScaledBitmap(cur, dstW, dstH, true)
                            if (scaled !== cur) {
                                cur.recycle()
                                cur = scaled
                            }
                        }
                        if (cur.config != Bitmap.Config.ARGB_8888) {
                            val argb = cur.copy(Bitmap.Config.ARGB_8888, false)
                            if (argb != null && argb !== cur) {
                                cur.recycle()
                                cur = argb
                            }
                        }
                        if (cur.config == Bitmap.Config.ARGB_8888 && cur.byteCount == frameByteCount) {
                            pixelBuf.clear()
                            cur.copyPixelsToBuffer(pixelBuf)
                            bos.write(pixelBytes)
                            delays.add(frameDelayMs.toInt())
                        }
                    } finally {
                        cur.recycle()
                    }
                }
            }
            WorkerChunkResult(fileName, delays, null)
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            WorkerChunkResult(fileName, emptyList(), t)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun detectSourceFps(retriever: MediaMetadataRetriever, durationMs: Long): Double {
        val captureFps = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
            ?.toDoubleOrNull()
        if (captureFps != null && captureFps > 0.5 && captureFps <= 120.0) {
            return captureFps
        }
        if (Build.VERSION.SDK_INT >= 28 && durationMs > 0L) {
            val frameCount = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toLongOrNull()
            if (frameCount != null && frameCount >= 2L) {
                val computed = (frameCount.toDouble() * 1000.0) / durationMs.toDouble()
                if (computed > 0.5 && computed <= 120.0) {
                    return computed
                }
            }
        }
        return 24.0
    }
}

package com.jackassistant.app.wakeword

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.min

/**
 * Minimal ONNX-based openWakeWord inference pipeline.
 *
 * Pipeline (per openWakeWord docs):
 * 16kHz PCM16 audio (80ms / 1280 samples) -> melspectrogram.onnx -> embedding_model.onnx -> wake word model -> probability.
 *
 * Notes:
 * - openWakeWord's reference implementation maintains internal streaming buffers. This engine mirrors the important parts:
 *   it accumulates recent raw PCM, maintains a rolling mel-spectrogram frame buffer, and generates one embedding per 80ms chunk.
 * - If model assets are missing, this engine disables itself (no crashes).
 */
class OnnxWakeWordEngine private constructor(
    private val env: OrtEnvironment?,
    private val melSession: OrtSession?,
    private val embeddingSession: OrtSession?,
    private val wakeWordSession: OrtSession?,
    private val tag: String = "OnnxWakeWordEngine",
) : Closeable {

    companion object {
        private const val SAMPLE_RATE_HZ = 16_000
        private const val CHUNK_SAMPLES = 1_280 // 80ms @ 16k
        private const val MEL_CONTEXT_PAD_SAMPLES = 160 * 3 // matches openWakeWord streaming implementation
        private const val MEL_BINS = 32
        private const val MEL_CONTEXT_FRAMES = 76

        private const val RAW_BUFFER_SECONDS = 10
        private const val MEL_MAX_FRAMES = 10 * 97 // openWakeWord uses 97 frames/sec
        private const val FEATURE_MAX_FRAMES = 120
        private const val DEFAULT_WAKEWORD_FEATURE_FRAMES = 16

        fun create(context: Context): OnnxWakeWordEngine {
            val models = listOf(
                "models/melspectrogram.onnx",
                "models/embedding_model.onnx",
                "models/hey_jack.onnx",
            )

            val missing = models.filterNot { assetExists(context, it) }
            if (missing.isNotEmpty()) {
                Log.w(
                    "OnnxWakeWordEngine",
                    "Wake word models missing from assets; wake word disabled. Missing: ${missing.joinToString()}",
                )
                return OnnxWakeWordEngine(env = null, melSession = null, embeddingSession = null, wakeWordSession = null)
            }

            return try {
                val env = OrtEnvironment.getEnvironment()
                val melBytes = context.assets.open("models/melspectrogram.onnx").use { it.readBytes() }
                val embedBytes = context.assets.open("models/embedding_model.onnx").use { it.readBytes() }
                val wakeBytes = context.assets.open("models/hey_jack.onnx").use { it.readBytes() }

                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(1)
                    setInterOpNumThreads(1)
                }

                val melSession = env.createSession(melBytes, opts)
                val embeddingSession = env.createSession(embedBytes, opts)
                val wakeSession = env.createSession(wakeBytes, opts)

                OnnxWakeWordEngine(
                    env = env,
                    melSession = melSession,
                    embeddingSession = embeddingSession,
                    wakeWordSession = wakeSession,
                )
            } catch (t: Throwable) {
                Log.w("OnnxWakeWordEngine", "Failed to initialize ONNX wake word engine; wake word disabled", t)
                OnnxWakeWordEngine(env = null, melSession = null, embeddingSession = null, wakeWordSession = null)
            }
        }

        private fun assetExists(context: Context, path: String): Boolean {
            return try {
                context.assets.open(path).close()
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    val isEnabled: Boolean
        get() = env != null && melSession != null && embeddingSession != null && wakeWordSession != null

    private val mutex = Mutex()

    // Streaming state
    private val rawRing = ShortRingBuffer(capacity = SAMPLE_RATE_HZ * RAW_BUFFER_SECONDS)
    private val melFrameBuffer = ArrayDeque<FloatArray>()
    private val featureBuffer = ArrayDeque<FloatArray>()

    private val wakeWordFeatureFramesRequired: Int by lazy {
        val session = wakeWordSession ?: return@lazy DEFAULT_WAKEWORD_FEATURE_FRAMES
        try {
            val nodeInfo = session.inputInfo.values.firstOrNull()
            val tensorInfo = nodeInfo?.info as? ai.onnxruntime.TensorInfo
            val shape = tensorInfo?.shape
            val frames = shape?.getOrNull(1)?.toInt() ?: DEFAULT_WAKEWORD_FEATURE_FRAMES
            if (frames <= 0) DEFAULT_WAKEWORD_FEATURE_FRAMES else frames
        } catch (_: Throwable) {
            DEFAULT_WAKEWORD_FEATURE_FRAMES
        }
    }

    /**
     * Returns wake word probability for this audio chunk. If the engine is disabled, always returns 0.
     */
    suspend fun predict(pcm16: ShortArray, samplesRead: Int = pcm16.size): Float = withContext(Dispatchers.Default) {
        if (!isEnabled) return@withContext 0f

        // openWakeWord expects 16k mono PCM16. For best efficiency, frames should be multiples of 80ms.
        if (samplesRead <= 0) return@withContext 0f

        mutex.withLock {
            try {
                val n = min(samplesRead, pcm16.size)
                rawRing.push(pcm16, n)

                // Match openWakeWord: compute melspectrogram using the last (chunk + 30ms) samples.
                val neededSamples = CHUNK_SAMPLES + MEL_CONTEXT_PAD_SAMPLES
                if (rawRing.size < neededSamples) return@withLock 0f

                val melInput = rawRing.readLastAsFloat(neededSamples)

                val melFrames = runMelSpectrogram(melInput)
                for (frame in melFrames) {
                    melFrameBuffer.addLast(frame)
                    while (melFrameBuffer.size > MEL_MAX_FRAMES) melFrameBuffer.removeFirst()
                }

                if (melFrameBuffer.size < MEL_CONTEXT_FRAMES) return@withLock 0f

                val embedding = runEmbedding(lastMelWindow())
                featureBuffer.addLast(embedding)
                while (featureBuffer.size > FEATURE_MAX_FRAMES) featureBuffer.removeFirst()

                if (featureBuffer.size < wakeWordFeatureFramesRequired) return@withLock 0f

                val features = lastFeatureWindow(wakeWordFeatureFramesRequired)
                return@withLock runWakeWordModel(features)
            } catch (t: Throwable) {
                Log.w(tag, "Wake word inference failed (frame dropped)", t)
                return@withLock 0f
            }
        }
    }

    private fun runMelSpectrogram(audio: FloatArray): List<FloatArray> {
        val env = checkNotNull(env)
        val session = checkNotNull(melSession)

        val inputName = session.inputNames.first()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(audio), longArrayOf(1, audio.size.toLong())).use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val out = result[0] as OnnxTensor
                val outShape = out.info.shape
                val fb = out.floatBuffer

                val flat = FloatArray(fb.remaining())
                fb.get(flat)

                // openWakeWord: spec = spec/10 + 2
                for (i in flat.indices) {
                    flat[i] = flat[i] / 10f + 2f
                }

                // Expected shape: [1, frames, 32]
                val frames: Int
                val bins: Int
                when (outShape.size) {
                    3 -> {
                        frames = outShape[1].toInt()
                        bins = outShape[2].toInt()
                    }
                    2 -> {
                        frames = outShape[0].toInt()
                        bins = outShape[1].toInt()
                    }
                    else -> {
                        // Fallback: infer bins from constant if possible
                        bins = MEL_BINS
                        frames = flat.size / bins
                    }
                }

                val melBins = if (bins > 0) bins else MEL_BINS
                val melFrames = frames.coerceAtLeast(0)
                val outFrames = ArrayList<FloatArray>(melFrames)
                for (f in 0 until melFrames) {
                    val frame = FloatArray(melBins)
                    val base = f * melBins
                    if (base + melBins <= flat.size) {
                        java.lang.System.arraycopy(flat, base, frame, 0, melBins)
                    }
                    outFrames.add(frame)
                }
                return outFrames
            }
        }
    }

    private fun lastMelWindow(): FloatArray {
        // Flatten last 76 frames into [1, 76, 32, 1]
        val out = FloatArray(MEL_CONTEXT_FRAMES * MEL_BINS)
        val startIndex = melFrameBuffer.size - MEL_CONTEXT_FRAMES
        var k = 0
        var idx = 0
        for (frame in melFrameBuffer) {
            if (idx >= startIndex) {
                java.lang.System.arraycopy(frame, 0, out, k, MEL_BINS)
                k += MEL_BINS
            }
            idx++
        }
        return out
    }

    private fun runEmbedding(melWindowFlat: FloatArray): FloatArray {
        val env = checkNotNull(env)
        val session = checkNotNull(embeddingSession)

        val inputName = session.inputNames.first()
        val shape = longArrayOf(1, MEL_CONTEXT_FRAMES.toLong(), MEL_BINS.toLong(), 1)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(melWindowFlat), shape).use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val out = result[0] as OnnxTensor
                val fb = out.floatBuffer
                val flat = FloatArray(fb.remaining())
                fb.get(flat)

                // Expect embedding dim 96.
                val embeddingDim = min(96, flat.size)
                return flat.copyOfRange(0, embeddingDim)
            }
        }
    }

    private fun lastFeatureWindow(nFrames: Int): FloatArray {
        // Flatten last nFrames embeddings into [1, nFrames, 96]
        val embeddingDim = 96
        val out = FloatArray(nFrames * embeddingDim)

        val startIndex = featureBuffer.size - nFrames
        var write = 0
        var idx = 0
        for (emb in featureBuffer) {
            if (idx >= startIndex) {
                val copyLen = min(embeddingDim, emb.size)
                java.lang.System.arraycopy(emb, 0, out, write, copyLen)
                // pad remaining with zeros if needed
                write += embeddingDim
            }
            idx++
        }
        return out
    }

    private fun runWakeWordModel(featuresFlat: FloatArray): Float {
        val env = checkNotNull(env)
        val session = checkNotNull(wakeWordSession)

        val inputName = session.inputNames.first()
        val shape = longArrayOf(1, wakeWordFeatureFramesRequired.toLong(), 96)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(featuresFlat), shape).use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val out = result[0] as OnnxTensor
                val fb = out.floatBuffer
                return if (fb.remaining() > 0) fb.get(0) else 0f
            }
        }
    }

    override fun close() {
        try {
            wakeWordSession?.close()
        } catch (_: Throwable) {
        }
        try {
            embeddingSession?.close()
        } catch (_: Throwable) {
        }
        try {
            melSession?.close()
        } catch (_: Throwable) {
        }
        try {
            env?.close()
        } catch (_: Throwable) {
        }
    }

    private class ShortRingBuffer(private val capacity: Int) {
        private val data = ShortArray(capacity)
        private var writeIdx = 0
        var size: Int = 0
            private set

        fun push(src: ShortArray, n: Int) {
            val count = min(n, src.size)
            for (i in 0 until count) {
                data[writeIdx] = src[i]
                writeIdx++
                if (writeIdx >= capacity) writeIdx = 0
            }
            size = min(capacity, size + count)
        }

        fun readLastAsFloat(count: Int): FloatArray {
            val n = min(count, size)
            val out = FloatArray(n)
            val start = (writeIdx - n + capacity) % capacity
            for (i in 0 until n) {
                out[i] = data[(start + i) % capacity].toFloat()
            }
            return out
        }
    }
}

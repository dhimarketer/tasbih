package expo.modules.tasbihdetector.audio

import android.content.res.AssetManager
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Silero VAD v5 streaming engine (16 kHz, 512-sample / 32 ms chunks).
 *
 * Contract (verified against the bundled model metadata):
 *  - input: [1, 576] float32 = 64 context samples + current 512 samples in [-1, 1]
 *  - state: [2, 1, 128] float32, updated from output stateN each step
 *  - sr: scalar int64 (auto-inspected; float fallback supported)
 */
class SileroVadEngine(
  assetManager: AssetManager,
  private val sampleRate: Int = 16_000,
) : AutoCloseable {
  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val session: OrtSession
  private val srIsInt64: Boolean

  private val context = FloatArray(64)
  private val state = FloatArray(2 * 1 * 128)
  private val input576 = FloatArray(576)
  private val probHistory = ArrayDeque<Float>(16)
  private var silentChunks = 0

  private val stateShape = longArrayOf(2, 1, 128)
  private val inputShape = longArrayOf(1, 576)

  private val srIntTensor: OnnxTensor?
  private val srFloatTensor: OnnxTensor?

  init {
    val modelBytes = assetManager.open("silero_vad.onnx").use { it.readBytes() }
    val options = OrtSession.SessionOptions()
    session = env.createSession(modelBytes, options)

    val srType = runCatching {
      val nodeInfo = session.inputInfo["sr"]?.info
      (nodeInfo as? TensorInfo)?.type
    }.getOrNull()

    srIsInt64 = srType != OnnxJavaType.FLOAT
    srIntTensor = if (srIsInt64) {
      OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(sampleRate.toLong())), longArrayOf())
    } else {
      null
    }
    srFloatTensor = if (!srIsInt64) {
      OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(sampleRate.toFloat())), longArrayOf())
    } else {
      null
    }
  }

  /** Reset context window, RNN state, and VAD probability history. */
  fun reset() {
    context.fill(0f)
    state.fill(0f)
    probHistory.clear()
    silentChunks = 0
  }

  /**
   * Run one 512-sample chunk. Input MUST be normalized to [-1, 1]
   * (short / 32768f). Returns speech probability in [0, 1].
   */
  fun processChunk(normalized512: FloatArray): Float {
    require(normalized512.size == 512) { "Silero VAD expects 512 samples, got ${normalized512.size}" }

    context.copyInto(input576, 0, 0, 64)
    normalized512.copyInto(input576, 64, 0, 512)

    OnnxTensor.createTensor(env, FloatBuffer.wrap(input576), inputShape).use { inputTensor ->
      OnnxTensor.createTensor(env, FloatBuffer.wrap(state), stateShape).use { stateTensor ->
        val srTensor = srIntTensor ?: srFloatTensor!!
        val inputs = mapOf(
          "input" to inputTensor,
          "state" to stateTensor,
          "sr" to srTensor,
        )
        session.run(inputs).use { result ->
          val outputTensor = result.get(0) as OnnxTensor
          val outBuffer = outputTensor.floatBuffer
          val prob = outBuffer.get(0).coerceIn(0f, 1f)

          val stateOutTensor = result.get(1) as OnnxTensor
          val stateBuffer = stateOutTensor.floatBuffer
          stateBuffer.rewind()
          stateBuffer.get(state, 0, state.size)

          // Preserve the last 64 samples of this chunk as next context.
          normalized512.copyInto(context, 0, 512 - 64, 512)

          probHistory.addLast(prob)
          while (probHistory.size > 13) probHistory.removeFirst() // ~400 ms

          // Reset RNN state after >10 s continuous silence to prevent long-drive drift.
          if (prob < 0.15f) {
            silentChunks++
            if (silentChunks >= 313) { // ~10.0 s at 32 ms/chunk
              state.fill(0f)
              silentChunks = 0
            }
          } else {
            silentChunks = 0
          }
          return prob
        }
      }
    }
  }

  /**
   * Rolling ~400 ms audio quality Q_a in [0, 1] combining max/mean speech
   * probability and penalizing clipped microphones (>5% saturated samples).
   */
  fun audioQuality(clippedFraction: Float = 0f): Float {
    if (probHistory.isEmpty()) return 0f
    var maxP = 0f
    var sum = 0f
    for (p in probHistory) {
      if (p > maxP) maxP = p
      sum += p
    }
    val meanP = sum / probHistory.size
    val combined = (0.5f * maxP + 0.5f * meanP).coerceIn(0f, 1f)
    val clipPenalty = if (clippedFraction > 0.05f) {
      1f - 0.25f * ((clippedFraction - 0.05f) / 0.20f).coerceIn(0f, 1f)
    } else 1f
    return (combined * clipPenalty).coerceIn(0f, 1f)
  }

  fun lastProb(): Float = probHistory.lastOrNull() ?: 0f

  override fun close() {
    runCatching { srIntTensor?.close() }
    runCatching { srFloatTensor?.close() }
    runCatching { session.close() }
  }
}

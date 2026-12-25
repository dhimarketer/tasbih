package expo.modules.tasbihdetector.audio

import android.content.res.AssetManager
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.sqrt

/**
 * openWakeWord shared-backbone speech embedder:
 *   melspectrogram.onnx (input 480 overlap + 1280 new = 1760 raw-int16-scale Float32 -> 8 mel frames)
 *   -> (mel / 10) + 2 -> 76 x 32 mel window (stride 8) -> embedding_model.onnx -> 96-dim L2-normalized vector
 *
 * CRITICAL SCALING INVARIANT: melspectrogram.onnx expects Float32 samples in
 * [-32768, 32767] (short.toFloat()), NOT normalized [-1, 1]. Silero VAD does the
 * opposite. Also, the (mel / 10) + 2 normalization and 480-sample STFT overlap
 * must always be applied so every 1280-sample (80 ms) step yields 8 continuous
 * mel frames (exact 12.5 Hz embedding cadence).
 */
class OpenWakeWordEmbeddingExtractor(
  assetManager: AssetManager,
) : AudioFeatureExtractor, AutoCloseable {
  override val extractorId: String = "oww_v1"
  override val dimension: Int = 96
  override val frameMs: Int = 80

  private companion object {
    const val MEL_OVERLAP_SAMPLES = 480 // 30 ms STFT overlap (3 hops of 160)
    const val MEL_STEP_SAMPLES = 1280 // 80 ms new audio at 16 kHz -> 8 mel frames
    const val MEL_INPUT_SAMPLES = MEL_OVERLAP_SAMPLES + MEL_STEP_SAMPLES // 1760
    const val MEL_BINS = 32
    const val EMBEDDING_WINDOW = 76
    const val EMBEDDING_STRIDE_FRAMES = 8
    const val MEL_BUFFER_CAPACITY = 200
  }

  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val melSession: OrtSession
  private val embedSession: OrtSession
  private val melInputName: String
  private val embedInputName: String

  private val melInput = FloatArray(MEL_INPUT_SAMPLES)
  private var pendingCount = 0

  private val melBuffer = ArrayDeque<FloatArray>(MEL_BUFFER_CAPACITY)
  private var newMelFrames = 0

  init {
    val melBytes = assetManager.open("melspectrogram.onnx").use { it.readBytes() }
    val embedBytes = assetManager.open("embedding_model.onnx").use { it.readBytes() }
    melSession = env.createSession(melBytes, OrtSession.SessionOptions())
    embedSession = env.createSession(embedBytes, OrtSession.SessionOptions())
    melInputName = melSession.inputNames.firstOrNull() ?: "input"
    embedInputName = embedSession.inputNames.firstOrNull() ?: "input_1"
  }

  override fun reset() {
    melInput.fill(0f)
    pendingCount = 0
    melBuffer.clear()
    newMelFrames = 0
  }

  override fun processChunk(pcm: ShortArray, timestampNs: Long): List<AudioFeatureFrame> {
    val out = ArrayList<AudioFeatureFrame>(2)
    for (sample in pcm) {
      melInput[MEL_OVERLAP_SAMPLES + pendingCount] = sample.toFloat() // raw int16 scale!
      pendingCount++
      if (pendingCount == MEL_STEP_SAMPLES) {
        processMelWindow(timestampNs, out)
        // Shift last 480 samples into overlap prefix for bit-exact continuity.
        System.arraycopy(melInput, MEL_STEP_SAMPLES, melInput, 0, MEL_OVERLAP_SAMPLES)
        pendingCount = 0
      }
    }
    return out
  }

  private fun processMelWindow(timestampNs: Long, out: MutableList<AudioFeatureFrame>) {
    val inputBuffer = FloatBuffer.wrap(melInput.copyOf(MEL_INPUT_SAMPLES))
    OnnxTensor.createTensor(env, inputBuffer, longArrayOf(1, MEL_INPUT_SAMPLES.toLong())).use { input ->
      melSession.run(mapOf(melInputName to input)).use { result ->
        val outputTensor = result.get(0) as OnnxTensor
        val flat = outputTensor.floatBuffer
        val total = flat.remaining()
        val frameCount = total / MEL_BINS
        if (frameCount <= 0) return

        // Apply required post-transform to every mel bin and split into frames.
        val raw = FloatArray(total)
        flat.rewind()
        flat.get(raw)
        for (i in raw.indices) {
          raw[i] = raw[i] / 10.0f + 2.0f
        }
        for (f in 0 until frameCount) {
          val frame = FloatArray(MEL_BINS)
          System.arraycopy(raw, f * MEL_BINS, frame, 0, MEL_BINS)
          melBuffer.addLast(frame)
          while (melBuffer.size > MEL_BUFFER_CAPACITY) melBuffer.removeFirst()
        }
        newMelFrames += frameCount
      }
    }

    while (newMelFrames >= EMBEDDING_STRIDE_FRAMES && melBuffer.size >= EMBEDDING_WINDOW) {
      newMelFrames -= EMBEDDING_STRIDE_FRAMES
      val vector = runEmbedding()
      out.add(AudioFeatureFrame(timestampNs = timestampNs, vector = vector, vadProb = 0f))
    }
  }

  private fun runEmbedding(): FloatArray {
    val windowFloats = FloatArray(EMBEDDING_WINDOW * MEL_BINS)
    val startFrame = melBuffer.size - EMBEDDING_WINDOW
    var k = 0
    for (i in 0 until EMBEDDING_WINDOW) {
      val frame = melBuffer[startFrame + i]
      for (b in 0 until MEL_BINS) windowFloats[k++] = frame[b]
    }
    // Shape [1, 76, 32, 1]
    OnnxTensor.createTensor(
      env,
      FloatBuffer.wrap(windowFloats),
      longArrayOf(1, EMBEDDING_WINDOW.toLong(), MEL_BINS.toLong(), 1),
    ).use { input ->
      embedSession.run(mapOf(embedInputName to input)).use { result ->
        val outTensor = result.get(0) as OnnxTensor
        val buffer = outTensor.floatBuffer
        val vec = FloatArray(dimension)
        buffer.rewind()
        buffer.get(vec, 0, dimension)

        // L2-normalize.
        var sum = 0.0
        for (v in vec) sum += v.toDouble() * v.toDouble()
        val norm = sqrt(sum).toFloat().coerceAtLeast(1e-6f)
        for (i in vec.indices) vec[i] /= norm
        return vec
      }
    }
  }

  override fun close() {
    runCatching { melSession.close() }
    runCatching { embedSession.close() }
  }
}

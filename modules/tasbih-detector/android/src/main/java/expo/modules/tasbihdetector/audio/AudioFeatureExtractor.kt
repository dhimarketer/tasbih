package expo.modules.tasbihdetector.audio

/**
 * One 12.5 Hz (or extractor-specific cadence) audio embedding frame.
 */
data class AudioFeatureFrame(
  val timestampNs: Long,
  val vector: FloatArray,
  val vadProb: Float = 0f,
)

/**
 * Swappable audio embedding backend. Implementations receive the filtered
 * 16 kHz mono PCM shorts (post 180 Hz high-pass) and are responsible for their
 * own input scaling (see the scaling guardrails in PLAN.md §11):
 *  - OpenWakeWord melspectrogram expects raw int16-scale float samples.
 *  - Silero VAD expects normalized [-1, 1] floats.
 */
interface AudioFeatureExtractor {
  val extractorId: String
  val dimension: Int
  val frameMs: Int

  fun reset()

  /**
   * Feed a chunk of filtered 16 kHz PCM samples (512 samples = 32 ms).
   * Returns zero or more embedding frames ready at this point.
   */
  fun processChunk(pcm: ShortArray, timestampNs: Long): List<AudioFeatureFrame>
}

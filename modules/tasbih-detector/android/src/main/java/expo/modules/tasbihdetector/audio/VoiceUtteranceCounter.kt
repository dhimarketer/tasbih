package expo.modules.tasbihdetector.audio

import kotlin.math.max

/**
 * Uncalibrated voice-only tasbih repetition counter driven by Silero VAD v5
 * speech probability and high-pass-filtered PCM RMS energy (32 ms chunks).
 *
 * Allows hands-free voice counting out-of-the-box without calibration or camera
 * access. Uses hysteresis onset/offset thresholds so short clicks/coughs and
 * intra-word stop consonants do not false-trigger, and aborts continuous
 * long monologues (>maxDurationMs) so radio/conversations are not sliced into
 * counts.
 */
class VoiceUtteranceCounter(
  sensitivity: String = "balanced",
) {
  data class UtteranceMatch(
    val startNs: Long,
    val endNs: Long,
    val durationMs: Float,
    val confidence: Float,
    val peakRms: Float = 0f,
  )

  private data class Params(
    val onsetVad: Float,
    val offsetVad: Float,
    val onsetChunks: Int,
    val offsetChunks: Int,
    val minDurationMs: Float,
    val maxDurationMs: Float,
    val minPeakRms: Float,
  )

  private var params: Params = paramsFor(sensitivity)

  private var inUtterance = false
  private var abortedLongSpeech = false
  private var voiceRun = 0
  private var voiceRunStartNs = 0L
  private var utteranceStartNs = 0L
  private var lastSpeechNs = 0L
  private var silenceRun = 0
  private var peakRms = 0f
  private var vadSum = 0f
  private var vadCount = 0

  fun setSensitivity(sensitivity: String) {
    params = paramsFor(sensitivity)
  }

  fun reset() {
    inUtterance = false
    abortedLongSpeech = false
    voiceRun = 0
    voiceRunStartNs = 0L
    utteranceStartNs = 0L
    lastSpeechNs = 0L
    silenceRun = 0
    peakRms = 0f
    vadSum = 0f
    vadCount = 0
  }

  /**
   * Process one 512-sample (32 ms) chunk.
   * @param timestampNs monotonic end-of-read timestamp in nanoseconds
   * @param vadProb Silero VAD v5 speech probability in [0, 1]
   * @param rms normalized RMS amplitude in [0, 1] of the filtered PCM chunk
   */
  fun onChunk(timestampNs: Long, vadProb: Float, rms: Float): UtteranceMatch? {
    val p = params

    // Wait for silence after an aborted long monologue before arming again.
    if (abortedLongSpeech) {
      if (vadProb < p.offsetVad) {
        silenceRun++
        if (silenceRun >= p.offsetChunks) {
          abortedLongSpeech = false
          silenceRun = 0
          voiceRun = 0
        }
      } else {
        silenceRun = 0
      }
      return null
    }

    if (!inUtterance) {
      if (vadProb >= p.onsetVad && rms >= p.minPeakRms * 0.5f) {
        if (voiceRun == 0) {
          voiceRunStartNs = timestampNs
          peakRms = rms
          vadSum = vadProb
          vadCount = 1
        } else {
          peakRms = max(peakRms, rms)
          vadSum += vadProb
          vadCount++
        }
        voiceRun++
        if (voiceRun >= p.onsetChunks) {
          inUtterance = true
          utteranceStartNs = voiceRunStartNs
          lastSpeechNs = timestampNs
          silenceRun = 0
          voiceRun = 0
        }
      } else {
        voiceRun = 0
        peakRms = 0f
        vadSum = 0f
        vadCount = 0
      }
      return null
    }

    // Currently inside an utterance.
    if (vadProb >= p.offsetVad) {
      silenceRun = 0
      lastSpeechNs = timestampNs
      peakRms = max(peakRms, rms)
      vadSum += vadProb
      vadCount++
      val elapsedMs = (timestampNs - utteranceStartNs) / 1_000_000f
      if (elapsedMs > p.maxDurationMs) {
        inUtterance = false
        abortedLongSpeech = true
        silenceRun = 0
        voiceRun = 0
        peakRms = 0f
        vadSum = 0f
        vadCount = 0
      }
      return null
    }

    silenceRun++
    if (silenceRun < p.offsetChunks) return null

    // Utterance ended.
    val startNs = utteranceStartNs
    val endNs = max(startNs, lastSpeechNs)
    val durationMs = (endNs - startNs) / 1_000_000f + 32f
    val meanVad = if (vadCount > 0) vadSum / vadCount else 0f
    val peak = peakRms

    inUtterance = false
    silenceRun = 0
    voiceRun = 0
    peakRms = 0f
    vadSum = 0f
    vadCount = 0

    if (durationMs < p.minDurationMs || durationMs > p.maxDurationMs) return null
    if (peak < p.minPeakRms) return null

    return UtteranceMatch(
      startNs = startNs,
      endNs = endNs,
      durationMs = durationMs,
      confidence = meanVad.coerceIn(0.4f, 1.0f),
      peakRms = peak,
    )
  }

  private fun paramsFor(sensitivity: String): Params = when (sensitivity) {
    "strict" -> Params(
      onsetVad = 0.65f,
      offsetVad = 0.30f,
      onsetChunks = 3, // 96 ms
      offsetChunks = 8, // 256 ms
      minDurationMs = 340f,
      maxDurationMs = 4500f,
      minPeakRms = 0.015f,
    )
    "relaxed" -> Params(
      onsetVad = 0.38f,
      offsetVad = 0.25f,
      onsetChunks = 2, // 64 ms
      offsetChunks = 5, // 160 ms
      minDurationMs = 180f,
      maxDurationMs = 5000f,
      minPeakRms = 0.004f,
    )
    else -> Params(
      onsetVad = 0.50f,
      offsetVad = 0.30f,
      onsetChunks = 3, // 96 ms
      offsetChunks = 6, // 192 ms
      minDurationMs = 240f,
      maxDurationMs = 4500f,
      minPeakRms = 0.008f,
    )
  }
}

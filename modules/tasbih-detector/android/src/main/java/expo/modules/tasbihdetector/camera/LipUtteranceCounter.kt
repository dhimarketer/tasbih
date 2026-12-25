package expo.modules.tasbihdetector.camera

import kotlin.math.max

/**
 * Zero-calibration, FPS-independent silent lip-sync repetition counter.
 *
 * Detects spoken or silently mouthed tasbih repetitions directly from
 * MediaPipe FaceLandmarker lip articulation activity (instantaneous velocity
 * plus baseline-centered articulator displacement) without needing any prior
 * calibration session. Uses time-based hysteresis windows so it works reliably
 * across 8–30 FPS Android front cameras, and runs [LipArtifactFilter] on every
 * completed segment to reject yawns, smiles, flat-lines, and low-quality frames.
 */
class LipUtteranceCounter(
  sensitivity: String = "balanced",
) {
  data class LipUtteranceMatch(
    val startNs: Long,
    val endNs: Long,
    val durationMs: Float,
    val confidence: Float,
  )

  private data class Params(
    val onsetActivity: Float,
    val offsetActivity: Float,
    val onsetHoldMs: Float,
    val offsetHoldMs: Float,
    val minDurationMs: Float,
    val maxDurationMs: Float,
    val minPeakMotion: Float,
    val minVisualQuality: Float,
  )

  private var params: Params = paramsFor(sensitivity)

  private var inUtterance = false
  private var abortedLongSpeech = false
  private var activeSinceNs = 0L
  private var restSinceNs = 0L
  private var utteranceStartNs = 0L
  private var lastActiveNs = 0L
  private var peakMotion = 0f
  private var peakActivity = 0f

  private val frames = ArrayList<LipLandmarkExtractor.LipFeatureFrame>(64)
  private val qualities = ArrayList<Float>(64)

  // Rolling ~2.5 s window of raw articulationActivity used to estimate the
  // device's resting noise floor (20th percentile). This makes onset/offset
  // thresholds adapt to camera/MediaPipe jitter so a noisy resting signal can
  // never keep the counter stuck in an endless "long speech" abort.
  private val activityWindow = FloatArray(64)
  private var activityIndex = 0
  private var activityCount = 0

  var lastVetoReason: String? = null
    private set

  fun setSensitivity(sensitivity: String) {
    params = paramsFor(sensitivity)
  }

  fun reset() {
    inUtterance = false
    abortedLongSpeech = false
    activeSinceNs = 0L
    restSinceNs = 0L
    utteranceStartNs = 0L
    lastActiveNs = 0L
    peakMotion = 0f
    peakActivity = 0f
    frames.clear()
    qualities.clear()
    activityIndex = 0
    activityCount = 0
    lastVetoReason = null
  }

  private fun pushActivity(activity: Float) {
    activityWindow[activityIndex] = activity
    activityIndex = (activityIndex + 1) % activityWindow.size
    if (activityCount < activityWindow.size) activityCount++
  }

  private fun noiseFloor(): Float {
    if (activityCount < 8) return 0f
    val sorted = FloatArray(activityCount) { activityWindow[it] }
    sorted.sort()
    // 10th percentile = quiet resting activity, robust to movement spikes.
    val idx = ((activityCount - 1) * 0.10f).toInt().coerceIn(0, activityCount - 1)
    return sorted[idx]
  }

  /**
   * Feed one extracted lip frame and its visual quality Q_v.
   * Returns a [LipUtteranceMatch] when a valid lip-articulated repetition ends
   * and passes yawn/smile/quality artifact checks.
   */
  fun onFrame(
    frame: LipLandmarkExtractor.LipFeatureFrame,
    quality: Float,
    artifactFilter: LipArtifactFilter,
  ): LipUtteranceMatch? {
    val p = params
    val ts = frame.timestampNs
    val activity = frame.articulationActivity
    val motion = max(frame.instantMotionRms, frame.lipMotionRms)
    // Feed the noise-floor window only with quiet/idle samples. Active speech
    // peaks must never raise the floor (otherwise continuous talking would
    // break abort logic or suppress the very phrase that is being learned).
    if (!abortedLongSpeech && activity < p.onsetActivity * 1.8f) {
      pushActivity(activity)
    }
    val floor = noiseFloor()
    val effOnset = max(p.onsetActivity, floor * 2.2f)
    val effOffset = max(p.offsetActivity, floor * 1.6f)
    val effMinPeak = max(p.minPeakMotion, floor * 2.2f)

    if (abortedLongSpeech) {
      if (activity < effOffset) {
        if (restSinceNs == 0L) restSinceNs = ts
        if ((ts - restSinceNs) / 1_000_000f >= p.offsetHoldMs) {
          abortedLongSpeech = false
          restSinceNs = 0L
          activeSinceNs = 0L
        }
      } else {
        restSinceNs = 0L
      }
      return null
    }

    if (!inUtterance) {
      if (activity >= effOnset && quality >= p.minVisualQuality * 0.7f) {
        if (activeSinceNs == 0L) {
          activeSinceNs = ts
          frames.clear()
          qualities.clear()
          peakMotion = motion
          peakActivity = activity
        } else {
          peakMotion = max(peakMotion, motion)
          peakActivity = max(peakActivity, activity)
        }
        frames.add(frame)
        qualities.add(quality)
        val heldMs = (ts - activeSinceNs) / 1_000_000f
        if (heldMs >= p.onsetHoldMs || frames.size >= 2) {
          inUtterance = true
          utteranceStartNs = activeSinceNs
          lastActiveNs = ts
          restSinceNs = 0L
        }
      } else {
        activeSinceNs = 0L
        frames.clear()
        qualities.clear()
        peakMotion = 0f
        peakActivity = 0f
      }
      return null
    }

    // Inside an active lip articulation segment.
    if (activity >= effOffset) {
      restSinceNs = 0L
      lastActiveNs = ts
      peakMotion = max(peakMotion, motion)
      peakActivity = max(peakActivity, activity)
      if (frames.size < 240) {
        frames.add(frame)
        qualities.add(quality)
      }
      val elapsedMs = (ts - utteranceStartNs) / 1_000_000f
      if (elapsedMs > p.maxDurationMs) {
        inUtterance = false
        abortedLongSpeech = true
        restSinceNs = 0L
        activeSinceNs = 0L
        frames.clear()
        qualities.clear()
        lastVetoReason = "long_speech"
      }
      return null
    }

    // Lips returned near rest; wait for offsetHoldMs before finalizing.
    if (restSinceNs == 0L) restSinceNs = ts
    val restMs = (ts - restSinceNs) / 1_000_000f
    if (restMs < p.offsetHoldMs) return null

    // Finalize candidate lip repetition.
    val startNs = utteranceStartNs
    val endNs = max(startNs, lastActiveNs)
    val durationMs = (endNs - startNs) / 1_000_000f + 40f
    val segFrames = ArrayList(frames)
    val segQualities = FloatArray(qualities.size) { qualities[it] }
    // Peak energy must include articulationActivity (displacement from rest):
    // slow silent mouthing can have a high displacement activity even when
    // per-frame velocity (peakMotion) is modest.
    val peak = max(peakMotion, peakActivity)
    val peakAct = peakActivity

    inUtterance = false
    activeSinceNs = 0L
    restSinceNs = 0L
    frames.clear()
    qualities.clear()
    peakMotion = 0f
    peakActivity = 0f

    if (durationMs < p.minDurationMs || durationMs > p.maxDurationMs) {
      lastVetoReason = "duration"
      return null
    }
    if (peak < effMinPeak || segFrames.size < 2) {
      lastVetoReason = "low_motion"
      return null
    }

    // Run yawn, smile, and visual quality vetoes (skip strict flat_line floor in
    // relaxed mode since peakMotion already verified real articulation above).
    val veto = artifactFilter.evaluateWithQuality(segFrames, segQualities, templateMeanMotion = 0f)
    if (!veto.passed) {
      val relaxedFlatOk = veto.reason == "flat_line" && peak >= effMinPeak && veto.meanQuality >= p.minVisualQuality
      val relaxedQualityOk = veto.reason == "low_visual_quality" && veto.meanQuality >= p.minVisualQuality
      if (!relaxedFlatOk && !relaxedQualityOk) {
        lastVetoReason = veto.reason
        return null
      }
    }

    lastVetoReason = null
    val conf = (0.55f + (peakAct - p.onsetActivity) * 4.0f).coerceIn(0.55f, 0.98f)
    return LipUtteranceMatch(
      startNs = startNs,
      endNs = endNs,
      durationMs = durationMs,
      confidence = conf,
    )
  }

  private fun paramsFor(sensitivity: String): Params = when (sensitivity) {
    "strict" -> Params(
      onsetActivity = 0.016f,
      offsetActivity = 0.008f,
      onsetHoldMs = 90f,
      offsetHoldMs = 230f,
      minDurationMs = 220f,
      maxDurationMs = 4500f,
      minPeakMotion = 0.013f,
      minVisualQuality = 0.25f,
    )
    "relaxed" -> Params(
      onsetActivity = 0.006f,
      offsetActivity = 0.003f,
      onsetHoldMs = 40f,
      offsetHoldMs = 160f,
      minDurationMs = 110f,
      maxDurationMs = 5000f,
      minPeakMotion = 0.0045f,
      minVisualQuality = 0.08f,
    )
    else -> Params(
      onsetActivity = 0.009f,
      offsetActivity = 0.0045f,
      onsetHoldMs = 50f,
      offsetHoldMs = 200f,
      minDurationMs = 140f,
      maxDurationMs = 4500f,
      minPeakMotion = 0.007f,
      minVisualQuality = 0.12f,
    )
  }
}

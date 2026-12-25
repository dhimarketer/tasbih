package expo.modules.tasbihdetector.camera

import kotlin.math.abs
import kotlin.math.max

/**
 * Zero-calibration, FPS-independent silent lip-sync repetition counter.
 *
 * Detects spoken or silently mouthed tasbih repetitions directly from
 * lip-only articulation activity (top-3 mean of focused lip/speech channels,
 * time-normalized velocity + baseline displacement) without needing any prior
 * calibration session. Time-based hysteresis windows, an additive resting
 * noise floor, and a lip-closure valley splitter handle back-to-back short
 * phrases across 8–30 FPS Android front cameras. Completed segments pass
 * [LipArtifactFilter] yawn/smile/quality vetoes.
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
    val onsetMargin: Float,
    val offsetActivity: Float,
    val offsetMargin: Float,
    val peakMargin: Float,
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

  private val frames = ArrayList<LipLandmarkExtractor.LipFeatureFrame>(240)
  private val qualities = ArrayList<Float>(240)

  // Rolling ~2.5 s window of strictly idle resting samples used for an
  // additive noise floor (25th percentile).
  private val idleWindow = FloatArray(64)
  private var idleIndex = 0
  private var idleCount = 0

  var isActive: Boolean = false
    private set
  var lastVetoReason: String? = null
    private set
  var lastActivity: Float = 0f
    private set
  var lastEffectiveOnset: Float = 0f
    private set
  var lastEffectiveOffset: Float = 0f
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
    idleIndex = 0
    idleCount = 0
    isActive = false
    lastActivity = 0f
    lastEffectiveOnset = 0f
    lastEffectiveOffset = 0f
    lastVetoReason = null
  }

  private fun pushIdle(activity: Float) {
    idleWindow[idleIndex] = activity
    idleIndex = (idleIndex + 1) % idleWindow.size
    if (idleCount < idleWindow.size) idleCount++
  }

  private fun idleFloor(): Float {
    if (idleCount < 8) return 0f
    val sorted = FloatArray(idleCount) { idleWindow[it] }
    sorted.sort()
    // 25th percentile = typical resting noise level, robust to spikes.
    val idx = ((idleCount - 1) * 0.25f).toInt().coerceIn(0, idleCount - 1)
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
    lastActivity = activity

    var floor = idleFloor()
    var effOnset = max(p.onsetActivity, floor + p.onsetMargin)
    var effOffset = max(p.offsetActivity, floor + p.offsetMargin)
    var effMinPeak = max(p.minPeakMotion, floor + p.peakMargin)

    // Only feed strictly idle samples into the noise floor; movement and
    // active utterance frames must never raise it.
    if (!inUtterance && !abortedLongSpeech && activity < effOnset) {
      pushIdle(activity)
      floor = idleFloor()
      effOnset = max(p.onsetActivity, floor + p.onsetMargin)
      effOffset = max(p.offsetActivity, floor + p.offsetMargin)
      effMinPeak = max(p.minPeakMotion, floor + p.peakMargin)
    }
    lastEffectiveOnset = effOnset
    lastEffectiveOffset = effOffset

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
        if (frames.size < 240) {
          frames.add(frame)
          qualities.add(quality)
        }
        val heldMs = (ts - activeSinceNs) / 1_000_000f
        if (heldMs >= p.onsetHoldMs || frames.size >= 2) {
          inUtterance = true
          isActive = true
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
    val elapsedMs = (ts - utteranceStartNs) / 1_000_000f
    val marCentered = if (frame.features.isNotEmpty()) abs(frame.features[0]) else 1f
    // Closed lips alone are part of normal articulation (/m/, /b/, /f/); only
    // treat a sustained bilabial closure as a pause after a real activity dip
    // and after at least one complete phrase.
    val closureDip = activity <= effOffset * 1.25f
    val bilabialPause = elapsedMs >= 420f && activity < effOnset * 0.75f && marCentered <= 0.015f
    val inValley = closureDip || bilabialPause

    if (!inValley || activity >= effOnset) {
      val restSince = restSinceNs
      if (restSince != 0L && activity >= effOnset) {
        val restMs = (ts - restSince) / 1_000_000f
        val completedMs = (lastActiveNs - utteranceStartNs) / 1_000_000f + 40f
        // Lip-closure valley splitter: a clear 80 ms+ closure after at least
        // one complete phrase (>=420 ms) separates back-to-back recitations
        // even when the pause is shorter than offsetHoldMs.
        if (restMs >= 80f && completedMs >= 420f) {
          val finished = finalizeUtterance(p, artifactFilter, effMinPeak)
          startNewUtterance(ts, frame, quality, motion, activity)
          return finished
        }
      }
      restSinceNs = 0L
      lastActiveNs = ts
      peakMotion = max(peakMotion, motion)
      peakActivity = max(peakActivity, activity)
      if (frames.size < 240) {
        frames.add(frame)
        qualities.add(quality)
      }
      if (elapsedMs > p.maxDurationMs) {
        inUtterance = false
        isActive = false
        abortedLongSpeech = true
        restSinceNs = 0L
        activeSinceNs = 0L
        frames.clear()
        qualities.clear()
        peakMotion = 0f
        peakActivity = 0f
        lastVetoReason = "long_speech"
      }
      return null
    }

    // Lips in closure valley / near rest; wait for offsetHoldMs before
    // finalizing unless the activity rises again (handled above).
    if (restSinceNs == 0L) restSinceNs = ts
    val restMs = (ts - restSinceNs) / 1_000_000f
    if (restMs >= p.offsetHoldMs) {
      val finished = finalizeUtterance(p, artifactFilter, effMinPeak)
      inUtterance = false
      isActive = false
      activeSinceNs = 0L
      restSinceNs = 0L
      return finished
    }
    return null
  }

  private fun startNewUtterance(
    ts: Long,
    frame: LipLandmarkExtractor.LipFeatureFrame,
    quality: Float,
    motion: Float,
    activity: Float,
  ) {
    inUtterance = true
    isActive = true
    activeSinceNs = ts
    utteranceStartNs = ts
    lastActiveNs = ts
    restSinceNs = 0L
    peakMotion = motion
    peakActivity = activity
    frames.clear()
    qualities.clear()
    if (frames.size < 240) {
      frames.add(frame)
      qualities.add(quality)
    }
  }

  private fun finalizeUtterance(
    p: Params,
    artifactFilter: LipArtifactFilter,
    effMinPeak: Float,
  ): LipUtteranceMatch? {
    val startNs = utteranceStartNs
    val endNs = max(startNs, lastActiveNs)
    val durationMs = (endNs - startNs) / 1_000_000f + 40f
    val segFrames = ArrayList(frames)
    val segQualities = FloatArray(qualities.size) { qualities[it] }
    val peak = max(peakMotion, peakActivity)
    val peakAct = peakActivity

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

    val veto = artifactFilter.evaluateWithQuality(segFrames, segQualities, templateMeanMotion = 0f)
    if (!veto.passed) {
      val flatOk = veto.reason == "flat_line" && peak >= effMinPeak && veto.meanQuality >= p.minVisualQuality
      val qualityOk = veto.reason == "low_visual_quality" && veto.meanQuality >= p.minVisualQuality
      if (!flatOk && !qualityOk) {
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
      onsetActivity = 0.028f,
      onsetMargin = 0.012f,
      offsetActivity = 0.014f,
      offsetMargin = 0.006f,
      peakMargin = 0.016f,
      onsetHoldMs = 90f,
      offsetHoldMs = 190f,
      minDurationMs = 300f,
      maxDurationMs = 3000f,
      minPeakMotion = 0.020f,
      minVisualQuality = 0.30f,
    )
    "relaxed" -> Params(
      onsetActivity = 0.012f,
      onsetMargin = 0.0055f,
      offsetActivity = 0.007f,
      offsetMargin = 0.0035f,
      peakMargin = 0.008f,
      onsetHoldMs = 40f,
      offsetHoldMs = 120f,
      minDurationMs = 160f,
      maxDurationMs = 4000f,
      minPeakMotion = 0.008f,
      minVisualQuality = 0.12f,
    )
    else -> Params(
      // Cold-start burst detector (used only until 3 consistent reps lock the
      // streaming DTW lip pattern).
      onsetActivity = 0.018f,
      onsetMargin = 0.008f,
      offsetActivity = 0.010f,
      offsetMargin = 0.005f,
      peakMargin = 0.012f,
      onsetHoldMs = 60f,
      offsetHoldMs = 150f,
      minDurationMs = 220f,
      maxDurationMs = 3000f,
      minPeakMotion = 0.012f,
      minVisualQuality = 0.20f,
    )
  }
}

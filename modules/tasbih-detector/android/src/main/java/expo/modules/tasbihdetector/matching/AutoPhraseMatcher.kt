package expo.modules.tasbihdetector.matching

import expo.modules.tasbihdetector.audio.AudioFeatureFrame

/**
 * Zero-calibration automatic phrase-pattern verifier for the uncalibrated
 * voice counter (legacy facade over [AdaptivePatternLearner]).
 *
 * The first consistent cluster of [referenceReps] utterances builds a DBA
 * audio template; later utterances must match its duration ratio and DTW
 * distance, with trusted matches refining the template over time.
 */
class AutoPhraseMatcher(
  private val frameMs: Float = 80f,
  referenceReps: Int = 3,
) {
  private val learner = AdaptivePatternLearner(
    audioFrameMs = frameMs,
    referenceReps = referenceReps,
  )

  val isLearned: Boolean get() = learner.audioReady
  val threshold: Float get() = learner.audioThreshold
  var lastDistance: Float = Float.NaN
    private set
  var lastReason: String? = null
    private set
  var templateFrames: Int = 0
    private set

  fun reset() {
    learner.reset()
    lastDistance = Float.NaN
    lastReason = null
    templateFrames = 0
  }

  /**
   * Evaluate one detected voice utterance (its embedding frames inside the
   * utterance span). Returns true when the utterance should be counted.
   */
  fun evaluate(frames: List<AudioFeatureFrame>): Boolean {
    val valid = frames.filter { it.vector.isNotEmpty() }
    lastReason = null
    if (valid.size < 2) {
      // Embeddings not warmed up yet (e.g. very first phrase right after
      // Start): never block the voice counter, and don't poison the template.
      lastDistance = Float.NaN
      return true
    }
    val vectors = valid.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.vector.copyOf())
    }
    val durationMs = if (vectors.size > 1 && vectors.last().timestampNs > vectors.first().timestampNs) {
      (vectors.last().timestampNs - vectors.first().timestampNs) / 1_000_000f + frameMs
    } else {
      vectors.size * frameMs
    }
    val decision = learner.observeAudioCandidate(vectors, durationMs)
    lastDistance = if (decision.distance.isFinite()) decision.distance else Float.NaN
    lastReason = decision.reason
    templateFrames = learner.audioTemplate.size
    return decision.accepted
  }
}

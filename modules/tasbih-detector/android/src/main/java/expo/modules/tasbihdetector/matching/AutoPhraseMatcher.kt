package expo.modules.tasbihdetector.matching

import expo.modules.tasbihdetector.audio.AudioFeatureFrame

/**
 * Zero-calibration automatic phrase-pattern verifier for the uncalibrated
 * voice counter.
 *
 * The first [referenceReps] utterances are accepted and used to build a
 * lightweight openWakeWord audio embedding template (DBA-averaged) plus an
 * automatic distance threshold. Every later utterance must match that phrase
 * pattern within the calibrated threshold and duration ratio; a different
 * phrase (e.g. Astaghfirullah while the learned phrase is SubhanAllah) is
 * rejected as `phrase_mismatch` instead of being counted.
 *
 * State is per-session; Pause/Start re-learns the phrase.
 */
class AutoPhraseMatcher(
  private val frameMs: Float = 80f,
  private val referenceReps: Int = 3,
) {
  var isLearned: Boolean = false
    private set
  var threshold: Float = 0.30f
    private set
  var lastDistance: Float = Float.NaN
    private set
  var lastReason: String? = null
    private set
  var templateFrames: Int = 0
    private set

  private val refs = ArrayList<List<TemplateBuilder.TimedVector>>()
  private var template: Array<FloatArray>? = null

  fun reset() {
    refs.clear()
    template = null
    isLearned = false
    threshold = 0.30f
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

    val tpl = template
    if (tpl == null) {
      refs.add(
        valid.map {
          TemplateBuilder.TimedVector(
            timestampNs = it.timestampNs,
            vector = it.vector.copyOf(),
          )
        }
      )
      if (refs.size >= referenceReps) buildTemplate()
      lastDistance = 0f
      return true
    }

    val ratio = valid.size.toFloat() / templateFrames.coerceAtLeast(1)
    if (ratio < 0.65f || ratio > 1.55f) {
      lastDistance = Float.NaN
      lastReason = "phrase_duration"
      return false
    }

    val distance = TemplateBuilder.normalizedDtwDistance(
      tpl.toList(),
      valid.map { it.vector },
    )
    lastDistance = distance
    if (distance <= threshold) return true
    lastReason = "phrase_mismatch"
    return false
  }

  private fun buildTemplate() {
    val built = TemplateBuilder.buildAudioReference(refs.toList(), frameMs) ?: return
    template = built.template
    templateFrames = built.template.size
    threshold = built.thresholdBal
    isLearned = true
  }
}

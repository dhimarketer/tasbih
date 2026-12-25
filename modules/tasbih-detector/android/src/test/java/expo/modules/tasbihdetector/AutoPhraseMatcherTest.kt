package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.audio.AudioFeatureFrame
import expo.modules.tasbihdetector.matching.AutoPhraseMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class AutoPhraseMatcherTest {
  private val frameMs = 80L
  private val nMs = 1_000_000L

  private fun normalize(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x.toDouble() * x.toDouble()
    val norm = sqrt(sum).toFloat().coerceAtLeast(1e-6f)
    return FloatArray(v.size) { v[it] / norm }
  }

  private fun phraseFrames(
    phraseSeed: Double,
    length: Int,
    startMs: Long,
    jitter: Double = 0.01,
  ): List<AudioFeatureFrame> = (0 until length).map { k ->
    val t = k.toDouble() / (length - 1).coerceAtLeast(1)
    val v = FloatArray(96) { d ->
      (sin(5.0 * t + 0.3 * d + phraseSeed) +
        0.5 * cos(9.0 * t + 0.17 * d + phraseSeed * 1.7) +
        jitter * sin(d * 0.5 + k)).toFloat()
    }
    AudioFeatureFrame(
      timestampNs = (startMs + k * frameMs) * nMs,
      vector = normalize(v),
      vadProb = 0.8f,
    )
  }

  @Test
  fun learnsFromFirstThreeRepsThenAcceptsSamePhrase() {
    val matcher = AutoPhraseMatcher()
    assertTrue(matcher.evaluate(phraseFrames(0.0, 10, 0)))
    assertFalse(matcher.isLearned)
    assertTrue(matcher.evaluate(phraseFrames(0.0, 11, 2000, jitter = 0.02)))
    assertFalse(matcher.isLearned)
    assertTrue(matcher.evaluate(phraseFrames(0.0, 10, 4000, jitter = 0.015)))
    assertTrue(matcher.isLearned)

    // Slightly time-warped same phrase should still pass.
    assertTrue(matcher.evaluate(phraseFrames(0.0, 9, 6000, jitter = 0.015)))
    assertEquals(null, matcher.lastReason)
  }

  @Test
  fun rejectsDifferentPhraseAfterLearning() {
    val matcher = AutoPhraseMatcher()
    assertTrue(matcher.evaluate(phraseFrames(0.0, 10, 0)))
    assertTrue(matcher.evaluate(phraseFrames(0.0, 10, 2000)))
    assertTrue(matcher.evaluate(phraseFrames(0.0, 10, 4000)))
    assertTrue(matcher.isLearned)

    // Different spectral patterns (e.g. Astaghfirullah vs SubhanAllah).
    assertFalse(matcher.evaluate(phraseFrames(6.0, 10, 6000)))
    assertEquals("phrase_mismatch", matcher.lastReason)
    assertFalse(matcher.evaluate(phraseFrames(2.5, 10, 8000)))
    assertEquals("phrase_mismatch", matcher.lastReason)
  }

  @Test
  fun rejectsVeryDifferentDuration() {
    val matcher = AutoPhraseMatcher()
    assertTrue(matcher.evaluate(phraseFrames(0.0, 12, 0)))
    assertTrue(matcher.evaluate(phraseFrames(0.0, 12, 2000)))
    assertTrue(matcher.evaluate(phraseFrames(0.0, 12, 4000)))
    assertTrue(matcher.isLearned)

    assertFalse(matcher.evaluate(phraseFrames(0.0, 4, 6000)))
    assertEquals("phrase_duration", matcher.lastReason)
  }

  @Test
  fun doesNotBlockWhenEmbeddingsTooFew() {
    val matcher = AutoPhraseMatcher()
    // Too few frames (e.g. phrase started immediately after Start before mel
    // window warmed up) must pass and must not poison the reference template.
    assertTrue(matcher.evaluate(phraseFrames(0.0, 1, 0)))
    assertFalse(matcher.isLearned)
    assertTrue(matcher.evaluate(phraseFrames(0.0, 1, 2000)))
    assertFalse(matcher.isLearned)
  }
}

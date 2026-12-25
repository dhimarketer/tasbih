package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.matching.SubsequenceDtwMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class SubsequenceDtwMatcherTest {
  private val dim = 96
  private val templateFrames = 20
  private val framePeriodMs = 80f
  private val baseDurationMs = templateFrames * framePeriodMs // 1600 ms

  private fun normalize(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x.toDouble() * x.toDouble()
    val norm = sqrt(sum).toFloat().coerceAtLeast(1e-6f)
    return FloatArray(v.size) { v[it] / norm }
  }

  private fun templateVector(i: Int): FloatArray {
    val v = FloatArray(dim) { d ->
      val t = i.toDouble() / templateFrames
      (sin(6.0 * t + 0.35 * d) + 0.6 * cos(11.0 * t * (1 + d % 5) / 5.0 + 0.2 * d)).toFloat()
    }
    return normalize(v)
  }

  private fun template(): Array<FloatArray> = Array(templateFrames) { templateVector(it) }

  private fun resample(tpl: Array<FloatArray>, targetLen: Int): List<FloatArray> {
    return (0 until targetLen).map { k ->
      val srcPos = k.toDouble() * (tpl.size - 1) / (targetLen - 1).coerceAtLeast(1)
      val i0 = kotlin.math.floor(srcPos).toInt().coerceIn(0, tpl.size - 1)
      val i1 = (i0 + 1).coerceAtMost(tpl.size - 1)
      val frac = (srcPos - i0).toFloat()
      val v = FloatArray(dim) { d -> tpl[i0][d] * (1f - frac) + tpl[i1][d] * frac }
      normalize(v)
    }
  }

  private fun randomVector(rng: Random): FloatArray {
    val v = FloatArray(dim) { rng.nextFloat() * 2f - 1f }
    return normalize(v)
  }

  private fun runSpeedTest(speed: Double) {
    val tpl = template()
    val matcher = SubsequenceDtwMatcher(
      template = tpl,
      weights = FloatArray(templateFrames) { 1f },
      framePeriodMs = framePeriodMs,
      baseDurationMs = baseDurationMs,
      distanceFn = { a, b -> SubsequenceDtwMatcher.cosineDistance(a, b) },
    )
    matcher.setThreshold(0.22f)

    val repLen = kotlin.math.round(templateFrames / speed).toInt()
    val rep = resample(tpl, repLen)

    val rng = Random(42)
    val frames = ArrayList<FloatArray>()
    repeat(5) {
      frames.addAll(rep)
    }
    // Flush the lookahead pending valley (2 frames at 80 ms = 160 ms).
    frames.add(randomVector(rng))
    frames.add(randomVector(rng))

    var count = 0
    val durations = ArrayList<Float>()
    for ((i, vec) in frames.withIndex()) {
      val ts = i * 80_000_000L
      val candidate = matcher.onFrame(ts, vec)
      if (candidate != null) {
        count++
        durations.add(candidate.durationMs)
        assertTrue(
          "Duration ${candidate.durationMs} outside bound at speed $speed",
          candidate.durationMs >= 0.60f * baseDurationMs && candidate.durationMs <= 1.60f * baseDurationMs,
        )
        assertTrue(candidate.confidence in 0f..1f)
      }
    }
    assertEquals("Expected 5 detections at speed $speed", 5, count)
  }

  @Test
  fun detectsFiveBackToBackRepsAt08xSpeed() = runSpeedTest(0.8)

  @Test
  fun detectsFiveBackToBackRepsAt10xSpeed() = runSpeedTest(1.0)

  @Test
  fun detectsFiveBackToBackRepsAt13xSpeed() = runSpeedTest(1.3)

  @Test
  fun randomNoiseProducesNoFalsePositives() {
    val tpl = template()
    val matcher = SubsequenceDtwMatcher(
      template = tpl,
      weights = FloatArray(templateFrames) { 1f },
      framePeriodMs = framePeriodMs,
      baseDurationMs = baseDurationMs,
      distanceFn = { a, b -> SubsequenceDtwMatcher.cosineDistance(a, b) },
    )
    matcher.setThreshold(0.22f)
    val rng = Random(7)
    var detections = 0
    for (i in 0 until 400) {
      val ts = i * 80_000_000L
      if (matcher.onFrame(ts, randomVector(rng)) != null) detections++
    }
    assertEquals(0, detections)
  }
}

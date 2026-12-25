package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.matching.TemplateBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class TemplateBuilderTest {
  private fun normalize(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x.toDouble() * x.toDouble()
    val norm = sqrt(sum).toFloat().coerceAtLeast(1e-6f)
    return FloatArray(v.size) { v[it] / norm }
  }

  private fun audioVector(t: Double, repIndex: Int): FloatArray {
    val v = FloatArray(96) { d ->
      val jitter = if (repIndex == 0) 0.0 else 0.01 * sin(d * 0.7 + repIndex)
      (sin(5.0 * t + 0.3 * d) + 0.5 * cos(9.0 * t + 0.17 * d) + jitter).toFloat()
    }
    return normalize(v)
  }

  private fun lipVector(t: Double, repIndex: Int): FloatArray {
    val v = FloatArray(24) { d ->
      val jitter = if (repIndex == 0) 0.0 else 0.01 * cos(d * 0.9 + repIndex)
      (0.4 * sin(7.0 * t + 0.4 * d) + 0.2 * cos(3.0 * t + d) + jitter).toFloat()
    }
    return v
  }

  @Test
  fun buildsTemplateFromTimeWarpedReps() {
    val audioLengths = listOf(19, 20, 21, 20)
    val lipLengths = listOf(38, 40, 42, 40)

    val audioReps = audioLengths.mapIndexed { repIdx, len ->
      (0 until len).map { k ->
        val t = k.toDouble() / (len - 1)
        TemplateBuilder.TimedVector(
          timestampNs = k * 80_000_000L,
          vector = audioVector(t, repIdx),
        )
      }
    }
    val lipReps = lipLengths.mapIndexed { repIdx, len ->
      (0 until len).map { k ->
        val t = k.toDouble() / (len - 1)
        TemplateBuilder.TimedVector(
          timestampNs = k * 40_000_000L,
          vector = lipVector(t, repIdx),
          motionRms = 0.05f + 0.01f * repIdx,
        )
      }
    }

    val built = TemplateBuilder.build(audioReps, lipReps)

    assertTrue(built.audioTemplate.isNotEmpty())
    assertTrue(built.lipTemplate.isNotEmpty())
    assertEquals(96, built.audioTemplate[0].size)
    assertEquals(24, built.lipTemplate[0].size)
    assertEquals(built.audioTemplate.size, built.audioWeights.size)
    assertEquals(built.lipTemplate.size, built.lipWeights.size)

    // Weights normalized to mean 1.0.
    val meanW = built.audioWeights.sum() / built.audioWeights.size
    assertEquals(1.0f, meanW, 1e-3f)

    // Thresholds must be auto-calibrated within documented ranges.
    assertTrue(built.audioThresholdBal in 0.18f..0.52f)
    assertTrue(built.lipThresholdBal in 0.14f..0.45f)
    assertTrue(built.selfDistanceAudio >= 0f)
    assertTrue(built.selfDistanceLip >= 0f)
    assertTrue(built.lipMeanMotion > 0f)

    // L0 median duration ~ 40 frames * 40 ms = 1600 ms.
    assertEquals(1600f, built.durationMs, 80f)

    // Audio template vectors remain L2-normalized after DBA.
    var normSum = 0.0
    for (v in built.audioTemplate[0]) normSum += v.toDouble() * v.toDouble()
    assertEquals(1.0, sqrt(normSum), 0.01)
  }
}

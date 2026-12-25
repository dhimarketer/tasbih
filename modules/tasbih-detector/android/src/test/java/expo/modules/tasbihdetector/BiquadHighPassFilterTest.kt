package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.audio.BiquadHighPassFilter
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class BiquadHighPassFilterTest {
  private fun rmsAfterFilter(freqHz: Double, amplitude: Double = 0.5): Double {
    val fs = 16_000.0
    val filter = BiquadHighPassFilter(sampleRateHz = fs, cutoffHz = 180.0)
    val total = 16_000
    val skip = 8_000
    var sumSq = 0.0
    var count = 0
    for (i in 0 until total) {
      val x = (amplitude * sin(2.0 * PI * freqHz * i / fs)).toFloat()
      val y = filter.process(x)
      if (i >= skip) {
        sumSq += y.toDouble() * y.toDouble()
        count++
      }
    }
    return sqrt(sumSq / count)
  }

  @Test
  fun attenuates80HzByMoreThan12dB() {
    val inRms = 0.5 / sqrt(2.0)
    val outRms = rmsAfterFilter(80.0)
    val attenuationDb = 20.0 * log10(outRms / inRms)
    assertTrue(
      "Expected >12 dB attenuation at 80 Hz, got $attenuationDb dB",
      attenuationDb < -12.0,
    )
  }

  @Test
  fun preserves1000HzWithin1dB() {
    val inRms = 0.5 / sqrt(2.0)
    val outRms = rmsAfterFilter(1000.0)
    val gainDb = 20.0 * log10(outRms / inRms)
    assertTrue(
      "Expected 1000 Hz gain within 1 dB of 0 dB, got $gainDb dB",
      kotlin.math.abs(gainDb) <= 1.0,
    )
  }
}

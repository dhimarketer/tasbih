package expo.modules.tasbihdetector.audio

import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 2nd-order Butterworth high-pass biquad (Direct Form II transposed).
 *
 * Defaults to 180 Hz at 16 kHz: strips engine rumble and road thumps while
 * preserving speech formants. Coefficients are precomputed once using the
 * standard bilinear transform:
 *   K = tan(pi * fc / fs), Q = 1 / sqrt(2)
 *   norm = 1 / (1 + K/Q + K^2)
 *   b0 = 1/norm, b1 = -2/norm, b2 = 1/norm
 *   a1 = 2 * (K^2 - 1) / norm, a2 = (1 - K/Q + K^2) / norm
 */
class BiquadHighPassFilter(
  private val sampleRateHz: Double = 16_000.0,
  cutoffHz: Double = 180.0,
) {
  private val b0: Double
  private val b1: Double
  private val b2: Double
  private val a1: Double
  private val a2: Double

  private var z1: Double = 0.0
  private var z2: Double = 0.0

  init {
    val k = tan(PI * cutoffHz / sampleRateHz)
    val q = 1.0 / sqrt(2.0)
    val norm = 1.0 / (1.0 + k / q + k * k)
    b0 = 1.0 * norm
    b1 = -2.0 * norm
    b2 = 1.0 * norm
    a1 = 2.0 * (k * k - 1.0) * norm
    a2 = (1.0 - k / q + k * k) * norm
  }

  fun reset() {
    z1 = 0.0
    z2 = 0.0
  }

  /** Filter one normalized sample in [-1, 1]. */
  fun process(x: Float): Float {
    val input = x.toDouble()
    val y = b0 * input + z1
    z1 = b1 * input - a1 * y + z2
    z2 = b2 * input - a2 * y
    return y.toFloat()
  }

  /**
   * Filter a ShortArray chunk in place, preserving short-scale amplitude.
   * Output is rounded/clamped back to Short range.
   */
  fun process(samples: ShortArray): ShortArray {
    val out = ShortArray(samples.size)
    for (i in samples.indices) {
      val y = process(samples[i] / 32768.0f)
      val scaled = (y * 32768.0f).toInt().coerceIn(-32768, 32767)
      out[i] = scaled.toShort()
    }
    return out
  }
}

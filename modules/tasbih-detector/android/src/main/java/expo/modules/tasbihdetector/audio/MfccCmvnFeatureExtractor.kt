package expo.modules.tasbihdetector.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 100% Apache/MIT pure-Kotlin fallback embedder (no external weights):
 * 25 ms Hann window / 20 ms hop -> 512-pt radix-2 FFT -> adaptive
 * minimum-statistics spectral subtraction -> 26-band Mel (200–7000 Hz) ->
 * DCT -> 13 MFCC + 13 delta -> 3 s sliding CMVN -> L2-normalized 26-dim
 * vector. Emits every 40 ms (25 Hz).
 */
class MfccCmvnFeatureExtractor(
  private val sampleRate: Int = 16_000,
) : AudioFeatureExtractor {
  override val extractorId: String = "mfcc_cmvn_v1"
  override val dimension: Int = 26
  override val frameMs: Int = 40

  private companion object {
    const val WINDOW_SIZE = 400 // 25 ms
    const val HOP_SIZE = 320 // 20 ms
    const val FFT_SIZE = 512
    const val MEL_BANDS = 26
    const val MFCC_COUNT = 13
    const val CMVN_WINDOW_FRAMES = 75 // 3 s at 40 ms cadence
    const val EMIT_EVERY_N_HOPS = 2
  }

  private val window = DoubleArray(WINDOW_SIZE) { i ->
    0.5 - 0.5 * cos(2.0 * PI * i / (WINDOW_SIZE - 1))
  }
  private val melFilters: Array<DoubleArray>
  private val noiseFloor = DoubleArray(MEL_BANDS) { Double.NaN }

  private val sampleRing = FloatArray(8192)
  private var ringWrite = 0
  private var ringCount = 0
  private var samplesSinceHop = 0
  private var hopsSinceEmit = 0

  private val cmvnWindow = ArrayDeque<FloatArray>(CMVN_WINDOW_FRAMES)
  private var prevMfcc: FloatArray? = null

  private val real = DoubleArray(FFT_SIZE)
  private val imag = DoubleArray(FFT_SIZE)
  private val power = DoubleArray(FFT_SIZE / 2 + 1)

  init {
    melFilters = Array(MEL_BANDS) { DoubleArray(FFT_SIZE / 2 + 1) }
    val lowMel = hzToMel(200.0)
    val highMel = hzToMel(7000.0)
    val melPoints = DoubleArray(MEL_BANDS + 2) { i ->
      lowMel + (highMel - lowMel) * i / (MEL_BANDS + 1)
    }
    val hzPoints = DoubleArray(MEL_BANDS + 2) { melToHz(melPoints[it]) }
    val binHz = sampleRate.toDouble() / FFT_SIZE
    for (b in 0 until MEL_BANDS) {
      val left = hzPoints[b]
      val center = hzPoints[b + 1]
      val right = hzPoints[b + 2]
      for (k in 0 until FFT_SIZE / 2 + 1) {
        val hz = k * binHz
        val w = when {
          hz <= left || hz >= right -> 0.0
          hz <= center -> (hz - left) / maxOf(center - left, 1e-9)
          else -> (right - hz) / maxOf(right - center, 1e-9)
        }
        melFilters[b][k] = w
      }
    }
  }

  override fun reset() {
    ringWrite = 0
    ringCount = 0
    samplesSinceHop = 0
    hopsSinceEmit = 0
    cmvnWindow.clear()
    prevMfcc = null
    for (i in noiseFloor.indices) noiseFloor[i] = Double.NaN
  }

  override fun processChunk(pcm: ShortArray, timestampNs: Long): List<AudioFeatureFrame> {
    val frames = ArrayList<AudioFeatureFrame>(2)
    for (sample in pcm) {
      sampleRing[ringWrite] = sample / 32768.0f
      ringWrite = (ringWrite + 1) % sampleRing.size
      if (ringCount < sampleRing.size) ringCount++
      samplesSinceHop++
      if (samplesSinceHop >= HOP_SIZE && ringCount >= WINDOW_SIZE) {
        samplesSinceHop = 0
        hopsSinceEmit++
        if (hopsSinceEmit >= EMIT_EVERY_N_HOPS) {
          hopsSinceEmit = 0
          frames.add(AudioFeatureFrame(timestampNs, computeFrame(), 0f))
        }
      }
    }
    return frames
  }

  private fun computeFrame(): FloatArray {
    // Copy newest WINDOW_SIZE samples in chronological order.
    val start = (ringWrite - WINDOW_SIZE + sampleRing.size) % sampleRing.size
    for (i in 0 until FFT_SIZE) {
      if (i < WINDOW_SIZE) {
        val s = sampleRing[(start + i) % sampleRing.size].toDouble()
        real[i] = s * window[i]
      } else {
        real[i] = 0.0
      }
      imag[i] = 0.0
    }
    fft(real, imag)
    for (k in power.indices) {
      power[k] = real[k] * real[k] + imag[k] * imag[k]
    }

    val melEnergy = DoubleArray(MEL_BANDS)
    for (b in 0 until MEL_BANDS) {
      var sum = 0.0
      val filt = melFilters[b]
      for (k in power.indices) sum += power[k] * filt[k]
      melEnergy[b] = sum
    }

    // Adaptive minimum-statistics spectral subtraction per mel band.
    val logMel = DoubleArray(MEL_BANDS)
    for (b in 0 until MEL_BANDS) {
      val e = melEnergy[b]
      if (noiseFloor[b].isNaN()) {
        noiseFloor[b] = e
      } else {
        noiseFloor[b] = minOf(e, noiseFloor[b] * 1.002 + 1e-12)
      }
      val cleaned = maxOf(e - 1.5 * noiseFloor[b], 0.05 * e + 1e-10)
      logMel[b] = ln(cleaned + 1e-10)
    }

    // DCT-II -> 13 MFCCs.
    val mfcc = FloatArray(MFCC_COUNT)
    for (c in 0 until MFCC_COUNT) {
      var sum = 0.0
      for (b in 0 until MEL_BANDS) {
        sum += logMel[b] * cos(PI * c * (b + 0.5) / MEL_BANDS)
      }
      val scale = if (c == 0) sqrt(1.0 / MEL_BANDS) else sqrt(2.0 / MEL_BANDS)
      mfcc[c] = (sum * scale).toFloat()
    }

    val delta = FloatArray(MFCC_COUNT)
    val prev = prevMfcc
    if (prev != null) {
      for (i in 0 until MFCC_COUNT) delta[i] = mfcc[i] - prev[i]
    }
    prevMfcc = mfcc.copyOf()

    val raw = FloatArray(dimension)
    mfcc.copyInto(raw, 0)
    delta.copyInto(raw, MFCC_COUNT)

    cmvnWindow.addLast(raw)
    while (cmvnWindow.size > CMVN_WINDOW_FRAMES) cmvnWindow.removeFirst()

    val n = cmvnWindow.size
    val mean = FloatArray(dimension)
    for (v in cmvnWindow) for (d in 0 until dimension) mean[d] += v[d]
    for (d in 0 until dimension) mean[d] /= n
    val variance = FloatArray(dimension)
    for (v in cmvnWindow) {
      for (d in 0 until dimension) {
        val diff = v[d] - mean[d]
        variance[d] += diff * diff
      }
    }
    for (d in 0 until dimension) variance[d] /= n

    val normalized = FloatArray(dimension)
    var normSq = 0.0
    for (d in 0 until dimension) {
      val z = ((raw[d] - mean[d]) / sqrt(variance[d] + 1e-6f)).toDouble()
      normalized[d] = z.toFloat()
      normSq += z * z
    }
    val norm = sqrt(normSq).toFloat().coerceAtLeast(1e-6f)
    for (d in 0 until dimension) normalized[d] /= norm
    return normalized
  }

  private fun fft(re: DoubleArray, im: DoubleArray) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
      var bit = n shr 1
      while (j and bit != 0) {
        j = j xor bit
        bit = bit shr 1
      }
      j = j xor bit
      if (i < j) {
        val tr = re[i]; re[i] = re[j]; re[j] = tr
        val ti = im[i]; im[i] = im[j]; im[j] = ti
      }
    }
    var len = 2
    while (len <= n) {
      val angle = -2.0 * PI / len
      val wRe = cos(angle)
      val wIm = sin(angle)
      var i = 0
      while (i < n) {
        var curRe = 1.0
        var curIm = 0.0
        for (k in 0 until len / 2) {
          val uRe = re[i + k]
          val uIm = im[i + k]
          val vRe = re[i + k + len / 2] * curRe - im[i + k + len / 2] * curIm
          val vIm = re[i + k + len / 2] * curIm + im[i + k + len / 2] * curRe
          re[i + k] = uRe + vRe
          im[i + k] = uIm + vIm
          re[i + k + len / 2] = uRe - vRe
          im[i + k + len / 2] = uIm - vIm
          val nextRe = curRe * wRe - curIm * wIm
          curIm = curRe * wIm + curIm * wRe
          curRe = nextRe
        }
        i += len
      }
      len = len shl 1
    }
  }

  private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
  private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)
}

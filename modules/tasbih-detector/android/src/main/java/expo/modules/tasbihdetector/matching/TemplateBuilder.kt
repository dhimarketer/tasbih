package expo.modules.tasbihdetector.matching

import kotlin.math.sqrt

/**
 * Guided enrollment template builder: DTW Barycenter Averaging (DBA) over 4
 * repetitions, consistency weights, and auto-calibrated balanced thresholds.
 */
object TemplateBuilder {
  data class TimedVector(
    val timestampNs: Long,
    val vector: FloatArray,
    val motionRms: Float = 0f,
  )

  data class AudioReference(
    val template: Array<FloatArray>,
    val thresholdBal: Float,
    val selfDistance: Float,
  )

  data class AdaptiveReference(
    val template: Array<FloatArray>,
    val weights: FloatArray,
    val thresholdBal: Float,
    val meanDistance: Float,
    val stdDistance: Float,
    val selfDistance: Float,
  )

  data class BuiltTemplate(
    val durationMs: Float,
    val audioFrameMs: Float,
    val lipFrameMs: Float,
    val audioDim: Int,
    val lipDim: Int,
    val audioTemplate: Array<FloatArray>,
    val audioWeights: FloatArray,
    val audioThresholdBal: Float,
    val lipTemplate: Array<FloatArray>,
    val lipWeights: FloatArray,
    val lipThresholdBal: Float,
    val lipMeanMotion: Float,
    val selfDistanceAudio: Float,
    val selfDistanceLip: Float,
  )

  fun build(
    audioReps: List<List<TimedVector>>,
    lipReps: List<List<TimedVector>>,
    audioFrameMs: Float = 80f,
    lipFrameMs: Float = 40f,
  ): BuiltTemplate {
    require(audioReps.isNotEmpty()) { "Need at least one audio rep" }
    require(lipReps.isNotEmpty()) { "Need at least one lip rep" }
    require(audioReps.size == lipReps.size) { "Audio and lip rep counts must match" }

    val audioVectors = audioReps.map { rep -> rep.map { it.vector } }
    val lipVectors = lipReps.map { rep -> rep.map { it.vector } }

    val audioT = dba(audioVectors, normalizeL2 = true, iterations = 3)
    val lipT = dba(lipVectors, normalizeL2 = false, iterations = 3)

    val audioWeights = consistencyWeights(audioVectors, audioT, normalizeL2 = true)
    val lipWeights = consistencyWeights(lipVectors, lipT, normalizeL2 = false)

    val selfAudio = meanSelfDistance(audioVectors, audioT, normalizeL2 = true)
    val selfLip = meanSelfDistance(lipVectors, lipT, normalizeL2 = false)

    val audioThreshold = (selfAudio * 1.65f).coerceIn(0.18f, 0.52f)
    val lipThreshold = (selfLip * 1.65f).coerceIn(0.14f, 0.45f)

    val measuredLipPeriods = lipReps.mapNotNull { rep ->
      if (rep.size > 1) {
        val dt = ((rep.last().timestampNs - rep.first().timestampNs) / 1_000_000.0).toFloat()
        if (dt > 0f) (dt / (rep.size - 1)).coerceIn(25f, 160f) else null
      } else null
    }
    val effectiveLipFrameMs = if (measuredLipPeriods.isNotEmpty()) median(measuredLipPeriods) else lipFrameMs

    val lipDurations = lipReps.map { rep ->
      if (rep.size > 1) {
        ((rep.last().timestampNs - rep.first().timestampNs) / 1_000_000.0).toFloat() + effectiveLipFrameMs
      } else {
        effectiveLipFrameMs
      }
    }
    val audioDurations = audioReps.map { rep ->
      if (rep.size > 1) {
        ((rep.last().timestampNs - rep.first().timestampNs) / 1_000_000.0).toFloat() + audioFrameMs
      } else {
        audioFrameMs
      }
    }
    val durationMs = median(lipDurations.ifEmpty { audioDurations })

    var motionSum = 0f
    var motionCount = 0
    for (rep in lipReps) {
      for (v in rep) {
        motionSum += v.motionRms
        motionCount++
      }
    }
    val lipMeanMotion = if (motionCount > 0) motionSum / motionCount else 0f

    return BuiltTemplate(
      durationMs = durationMs,
      audioFrameMs = audioFrameMs,
      lipFrameMs = effectiveLipFrameMs,
      audioDim = audioT.firstOrNull()?.size ?: 0,
      lipDim = lipT.firstOrNull()?.size ?: 0,
      audioTemplate = audioT,
      audioWeights = audioWeights,
      audioThresholdBal = audioThreshold,
      lipTemplate = lipT,
      lipWeights = lipWeights,
      lipThresholdBal = lipThreshold,
      lipMeanMotion = lipMeanMotion,
      selfDistanceAudio = selfAudio,
      selfDistanceLip = selfLip,
    )
  }

  /**
   * Build a lightweight audio-only phrase reference for zero-calibration
   * automatic pattern learning (no lip template required).
   */
  fun buildAudioReference(
    reps: List<List<TimedVector>>,
    frameMs: Float = 80f,
  ): AudioReference? {
    val valid = reps.filter { it.isNotEmpty() }
    if (valid.isEmpty()) return null
    val vectors = valid.map { rep -> rep.map { it.vector } }
    val template = dba(vectors, normalizeL2 = true, iterations = if (vectors.size > 1) 2 else 1)
    if (template.isEmpty()) return null
    var sum = 0f
    for (rep in vectors) sum += normalizedDtwDistance(template.toList(), rep)
    val self = sum / vectors.size
    // Tight phrase-identity threshold: same phrase with natural variation
    // passes, but different tasbihs / unrelated words (even similar rhythm)
    // are rejected.
    val threshold = (0.10f + self * 1.0f).coerceIn(0.16f, 0.32f)
    return AudioReference(template, threshold, self)
  }

  /**
   * Build a DBA-averaged template from a consistent seed cluster for online
   * auto-learning. Audio embeddings use cosine distance; lip features use the
   * focused visual distance. The threshold starts at clamp(mu + 2.2 sigma).
   */
  fun buildAdaptiveReference(
    reps: List<List<TimedVector>>,
    normalizeL2: Boolean,
    thresholdMin: Float,
    thresholdMax: Float,
  ): AdaptiveReference? {
    val valid = reps.filter { it.isNotEmpty() }
    if (valid.isEmpty()) return null
    val vectors = valid.map { rep -> rep.map { it.vector } }
    val template = dba(vectors, normalizeL2, iterations = if (vectors.size > 1) 2 else 1)
    if (template.isEmpty()) return null
    val weights = consistencyWeights(vectors, template, normalizeL2)
    val distances = vectors.map { normalizedDtwDistance(template.toList(), it, normalizeL2) }
    val mean = distances.sum() / distances.size
    var variance = 0f
    for (d in distances) {
      val diff = d - mean
      variance += diff * diff
    }
    val std = sqrt(variance / distances.size)
    val threshold = (mean + 2.2f * std).coerceIn(thresholdMin, thresholdMax)
    return AdaptiveReference(
      template = template,
      weights = weights,
      thresholdBal = threshold,
      meanDistance = mean,
      stdDistance = std,
      selfDistance = mean,
    )
  }

  /**
   * Full-sequence DTW average distance normalized by alignment length (so
   * comparing a phrase against a slightly faster/slower rendition is fair).
   * For audio [normalizeL2] = true uses cosine distance; for lip features
   * false uses the focused visual distance.
   */
  fun normalizedDtwDistance(
    template: List<FloatArray>,
    rep: List<FloatArray>,
    normalizeL2: Boolean = true,
  ): Float {
    val m = template.size
    val k = rep.size
    if (m == 0 || k == 0) return 1f
    val dp = Array(m + 1) { DoubleArray(k + 1) { Double.POSITIVE_INFINITY } }
    dp[0][0] = 0.0
    for (i in 1..m) {
      for (j in 1..k) {
        val d = localDist(template[i - 1], rep[j - 1], normalizeL2).toDouble()
        dp[i][j] = d + minOf(dp[i - 1][j - 1], dp[i - 1][j], dp[i][j - 1])
      }
    }
    return (dp[m][k] / ((m + k) * 0.5)).toFloat()
  }

  /**
   * Online EMA-DBA refinement: DTW-align [rep] to [template] and blend each
   * template frame toward the mean of aligned exemplar frames. Template length
   * stays fixed so streaming matchers can hot-update their rows in place.
   */
  fun blendTemplate(
    template: Array<FloatArray>,
    rep: List<FloatArray>,
    beta: Float,
    normalizeL2: Boolean,
  ): Array<FloatArray> {
    if (template.isEmpty() || rep.isEmpty()) {
      return Array(template.size) { template[it].copyOf() }
    }
    val b = beta.coerceIn(0f, 1f)
    val mapping = dtwAlign(template.toList(), rep, normalizeL2)
    val dim = template[0].size
    val sums = Array(template.size) { FloatArray(dim) }
    val counts = IntArray(template.size)
    for (j in rep.indices) {
      val i = mapping[j].coerceIn(0, template.size - 1)
      val v = rep[j]
      val limit = minOf(dim, v.size)
      for (d in 0 until limit) sums[i][d] += v[d]
      counts[i]++
    }
    return Array(template.size) { i ->
      val old = template[i]
      if (counts[i] == 0) {
        old.copyOf()
      } else {
        val mean = FloatArray(dim)
        for (d in 0 until dim) mean[d] = sums[i][d] / counts[i]
        val blended = FloatArray(dim) { d -> (1f - b) * old[d] + b * mean[d] }
        if (normalizeL2) normalizeL2(blended) else blended
      }
    }
  }

  private fun median(values: List<Float>): Float {
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else 0.5f * (sorted[mid - 1] + sorted[mid])
  }

  private fun normalizeL2(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x.toDouble() * x.toDouble()
    val norm = sqrt(sum).toFloat().coerceAtLeast(1e-6f)
    return FloatArray(v.size) { v[it] / norm }
  }

  private fun cosDist(a: FloatArray, b: FloatArray): Float {
    var dot = 0.0
    var na = 0.0
    var nb = 0.0
    for (i in 0 until minOf(a.size, b.size)) {
      dot += a[i].toDouble() * b[i].toDouble()
      na += a[i].toDouble() * a[i].toDouble()
      nb += b[i].toDouble() * b[i].toDouble()
    }
    val denom = sqrt(na * nb)
    if (denom < 1e-9) return 1f
    return (1.0 - (dot / denom).coerceIn(-1.0, 1.0)).toFloat()
  }

  private fun localDist(a: FloatArray, b: FloatArray, normalizeL2: Boolean): Float {
    if (normalizeL2) return cosDist(a, b)
    return SubsequenceDtwMatcher.visualDistance(a, b)
  }

  /** Standard full DTW alignment; returns path pairs (templateIdx -> repIdx). */
  private fun dtwAlign(
    template: List<FloatArray>,
    rep: List<FloatArray>,
    normalizeL2: Boolean,
  ): IntArray {
    // returns for each rep index j the aligned template index i
    val m = template.size
    val k = rep.size
    val dp = Array(m + 1) { DoubleArray(k + 1) { Double.POSITIVE_INFINITY } }
    val back = Array(m + 1) { ByteArray(k + 1) } // 0 diag, 1 up (i-1), 2 left (j-1)
    dp[0][0] = 0.0
    for (i in 1..m) dp[i][0] = Double.POSITIVE_INFINITY
    for (j in 1..k) dp[0][j] = Double.POSITIVE_INFINITY
    for (i in 1..m) {
      for (j in 1..k) {
        val d = localDist(template[i - 1], rep[j - 1], normalizeL2).toDouble()
        val diag = dp[i - 1][j - 1]
        val up = dp[i - 1][j]
        val left = dp[i][j - 1]
        var best = diag
        var dir = 0.toByte()
        if (up < best) {
          best = up
          dir = 1
        }
        if (left < best) {
          best = left
          dir = 2
        }
        dp[i][j] = d + best
        back[i][j] = dir
      }
    }
    val mapping = IntArray(k) { m - 1 }
    var i = m
    var j = k
    while (i > 0 && j > 0) {
      mapping[j - 1] = (i - 1).coerceIn(0, m - 1)
      when (back[i][j].toInt()) {
        0 -> { i--; j-- }
        1 -> { i-- }
        else -> { j-- }
      }
    }
    return mapping
  }

  private fun dtwDistance(
    template: List<FloatArray>,
    rep: List<FloatArray>,
    normalizeL2: Boolean,
  ): Float {
    val m = template.size
    val k = rep.size
    if (m == 0 || k == 0) return 1f
    val dp = Array(m + 1) { DoubleArray(k + 1) { Double.POSITIVE_INFINITY } }
    dp[0][0] = 0.0
    for (i in 1..m) {
      for (j in 1..k) {
        val d = localDist(template[i - 1], rep[j - 1], normalizeL2).toDouble()
        dp[i][j] = d + minOf(dp[i - 1][j - 1], dp[i - 1][j], dp[i][j - 1])
      }
    }
    return (dp[m][k] / m).toFloat()
  }

  private fun dba(
    reps: List<List<FloatArray>>,
    normalizeL2: Boolean,
    iterations: Int,
  ): Array<FloatArray> {
    val lengths = reps.map { it.size }
    val sortedLengths = lengths.sorted()
    val medianLength = sortedLengths[sortedLengths.size / 2]
    var templateIndex = lengths.indices.minByOrNull { kotlin.math.abs(lengths[it] - medianLength) } ?: 0
    var template: List<FloatArray> = reps[templateIndex].map { it.copyOf() }
    if (template.isEmpty()) return emptyArray()
    val dim = template[0].size

    repeat(iterations) {
      val accum = Array(template.size) { FloatArray(dim) }
      val counts = IntArray(template.size)
      for (rep in reps) {
        val mapping = dtwAlign(template, rep, normalizeL2)
        for (j in rep.indices) {
          val i = mapping[j]
          val v = rep[j]
          for (d in 0 until dim) accum[i][d] += v[d]
          counts[i]++
        }
      }
      val newTemplate = ArrayList<FloatArray>(template.size)
      for (i in template.indices) {
        val vec = if (counts[i] > 0) {
          val mean = FloatArray(dim)
          for (d in 0 until dim) mean[d] = accum[i][d] / counts[i]
          if (normalizeL2) normalizeL2(mean) else mean
        } else {
          template[i].copyOf()
        }
        newTemplate.add(vec)
      }
      // Keep template length fixed at initial barycenter length.
      template = newTemplate
    }
    return template.toTypedArray()
  }

  private fun consistencyWeights(
    reps: List<List<FloatArray>>,
    template: Array<FloatArray>,
    normalizeL2: Boolean,
  ): FloatArray {
    val m = template.size
    val values = Array(m) { ArrayList<FloatArray>() }
    for (rep in reps) {
      val mapping = dtwAlign(template.toList(), rep, normalizeL2)
      for (j in rep.indices) {
        values[mapping[j]].add(rep[j])
      }
    }
    val weights = FloatArray(m)
    for (i in 0 until m) {
      val list = values[i]
      var std: Float
      if (list.size <= 1) {
        std = 0.25f
      } else {
        var sumSq = 0f
        for (v in list) {
          val d = localDist(v, template[i], normalizeL2)
          sumSq += d * d
        }
        std = sqrt(sumSq / list.size)
      }
      weights[i] = (1f / (0.15f + std)).coerceIn(0.5f, 2.0f)
    }
    var mean = 0f
    for (w in weights) mean += w
    mean = if (m > 0) mean / m else 1f
    if (mean > 1e-6f) {
      for (i in 0 until m) weights[i] = weights[i] / mean
    }
    return weights
  }

  private fun meanSelfDistance(
    reps: List<List<FloatArray>>,
    template: Array<FloatArray>,
    normalizeL2: Boolean,
  ): Float {
    if (reps.isEmpty() || template.isEmpty()) return 0f
    var sum = 0f
    for (rep in reps) sum += dtwDistance(template.toList(), rep, normalizeL2)
    return sum / reps.size
  }
}

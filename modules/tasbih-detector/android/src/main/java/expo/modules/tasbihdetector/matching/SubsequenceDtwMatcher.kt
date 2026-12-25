package expo.modules.tasbihdetector.matching

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Streaming subsequence DTW matcher shared by audio (12.5 Hz, L2-normalized
 * embeddings) and visual (25 Hz, 24-dim lip features) pipelines.
 *
 * Free subsequence starts allow zero-pause back-to-back recitations. Slope is
 * limited to at most 2 consecutive horizontal or vertical steps. Only O(M)
 * state is kept, and pending valleys are held for [lookaheadMs] before a
 * candidate is emitted.
 */
class SubsequenceDtwMatcher(
  template: Array<FloatArray>,
  weights: FloatArray,
  private val framePeriodMs: Float,
  private var baseDurationMs: Float,
  private val lookaheadMs: Float = 160f,
  private val distanceFn: (FloatArray, FloatArray) -> Float,
  private val gate: ((startNs: Long, endNs: Long) -> GateResult)? = null,
) {
  private var template: Array<FloatArray> = template
  private var weights: FloatArray = weights.copyOf()
  data class GateResult(val passed: Boolean, val reason: String? = null)

  data class MatchCandidate(
    val startNs: Long,
    val endNs: Long,
    val distance: Float,
    val confidence: Float,
    val durationMs: Float,
    val spanFrames: Int,
    val startFrameIndex: Int,
    val endFrameIndex: Int,
  )

  private data class Pending(
    val bestD: Float,
    val bestTimeNs: Long,
    val startNs: Long,
    val endNs: Long,
    val distance: Float,
    val spanFrames: Int,
    val startFrameIndex: Int,
    val endFrameIndex: Int,
  )

  private val m = template.size
  private val lookaheadNs = (lookaheadMs * 1_000_000.0).toLong()

  var threshold: Float = 0.5f
    private set

  var lastDistance: Float = Float.NaN
    private set
  var lastReason: String? = null
    private set

  private var cost = DoubleArray(m)
  private var len = IntArray(m)
  private var startFrame = IntArray(m)
  private var vRun = IntArray(m)
  private var hRun = IntArray(m)

  private var prevCost = DoubleArray(m)
  private var prevLen = IntArray(m)
  private var prevStart = IntArray(m)
  private var prevVRun = IntArray(m)
  private var prevHRun = IntArray(m)

  private var frameCount = 0
  private val timestampRing = LongArray(RING_SIZE)
  private var ringBaseFrame = 0

  private var pending: Pending? = null
  private var lastEmittedEndNs: Long = Long.MIN_VALUE
  private val refractoryMarginNs = (150.0 * 1_000_000.0).toLong()

  init {
    require(m > 0) { "Template must not be empty" }
    require(weights.size == m) { "Weights size must match template frames" }
    resetState()
  }

  fun setThreshold(value: Float) {
    threshold = value
  }

  fun setBaseDurationMs(value: Float) {
    if (value > 0f) baseDurationMs = value
  }

  /**
   * Hot-update template rows/weights after an online DBA refinement. Template
   * length and vector dimension must stay unchanged (true for EMA-DBA).
   */
  fun updateTemplate(newTemplate: Array<FloatArray>, newWeights: FloatArray): Boolean {
    if (newTemplate.size != m || newWeights.size != m) return false
    if (m == 0 || newTemplate[0].size != template[0].size) return false
    for (i in 0 until m) {
      newTemplate[i].copyInto(template[i])
      weights[i] = newWeights[i]
    }
    // Keep the in-flight DP state so an ongoing phrase is not interrupted; the
    // next frame's local costs use the refined template immediately.
    return true
  }

  fun refreshDistanceForDiagnostics(vector: FloatArray): Float {
    if (m == 0) return 0f
    // Best current template-frame distance is a cheap proxy for diagnostics.
    var best = Float.MAX_VALUE
    for (i in 0 until m) {
      val d = distanceFn(template[i], vector)
      if (d < best) best = d
    }
    return best
  }

  fun resetState() {
    for (i in 0 until m) {
      prevCost[i] = Double.POSITIVE_INFINITY
      prevLen[i] = 0
      prevStart[i] = -1
      prevVRun[i] = 0
      prevHRun[i] = 0
      cost[i] = Double.POSITIVE_INFINITY
      len[i] = 0
      startFrame[i] = -1
      vRun[i] = 0
      hRun[i] = 0
    }
    frameCount = 0
    ringBaseFrame = 0
    pending = null
    lastEmittedEndNs = Long.MIN_VALUE
    lastDistance = Float.NaN
    lastReason = null
  }

  fun reset() = resetState()

  private fun rememberTimestamp(frame: Int, timestampNs: Long) {
    if (frame - ringBaseFrame >= RING_SIZE) {
      ringBaseFrame = frame - RING_SIZE + 1
    }
    timestampRing[(frame % RING_SIZE + RING_SIZE) % RING_SIZE] = timestampNs
  }

  private fun timestampAt(frame: Int): Long {
    val clamped = max(frame, ringBaseFrame)
    return timestampRing[(clamped % RING_SIZE + RING_SIZE) % RING_SIZE]
  }

  /**
   * Feed one frame. Returns a confirmed MatchCandidate when a local-minimum
   * valley has been held for the lookahead window and passes all guards.
   */
  fun onFrame(timestampNs: Long, vector: FloatArray): MatchCandidate? {
    val t = frameCount
    rememberTimestamp(t, timestampNs)

    // Local distances c(i, t) for each template frame.
    val localCost = DoubleArray(m)
    for (i in 0 until m) {
      val c = distanceFn(template[i], vector).toDouble()
      localCost[i] = weights[i] * c
    }

    // i = 0: free subsequence start at this frame.
    cost[0] = localCost[0]
    len[0] = 1
    startFrame[0] = t
    vRun[0] = 0
    hRun[0] = 0

    for (i in 1 until m) {
      var bestScore = Double.POSITIVE_INFINITY
      var bestCost = Double.POSITIVE_INFINITY
      var bestLen = 0
      var bestStart = -1
      var bestVRun = 0
      var bestHRun = 0

      fun consider(
        predCost: Double,
        predLen: Int,
        predStart: Int,
        newVRun: Int,
        newHRun: Int,
        stepWeight: Double,
      ) {
        if (predLen <= 0 || predStart < 0 || predCost.isInfinite()) return
        val newLen = predLen + 1
        val newCost = predCost + localCost[i] * stepWeight
        val score = newCost / newLen
        if (score < bestScore) {
          bestScore = score
          bestCost = newCost
          bestLen = newLen
          bestStart = predStart
          bestVRun = newVRun
          bestHRun = newHRun
        }
      }

      // Diagonal (preferred, weight 1.0)
      consider(prevCost[i - 1], prevLen[i - 1], prevStart[i - 1], 0, 0, 1.0)

      // Horizontal: stay on template index i, advance input time (weight 1.05)
      if (prevLen[i] > 0 && prevHRun[i] < 2) {
        consider(prevCost[i], prevLen[i], prevStart[i], 0, prevHRun[i] + 1, 1.05)
      }

      // Vertical: advance template index, same input frame (weight 1.05)
      if (len[i - 1] > 0 && vRun[i - 1] < 2) {
        consider(cost[i - 1], len[i - 1], startFrame[i - 1], vRun[i - 1] + 1, 0, 1.05)
      }

      cost[i] = bestCost
      len[i] = bestLen
      startFrame[i] = bestStart
      vRun[i] = bestVRun
      hRun[i] = bestHRun
    }

    val endIdx = m - 1
    val d = if (len[endIdx] > 0) (cost[endIdx] / len[endIdx]).toFloat() else Float.NaN
    lastDistance = d

    val startIdx = if (startFrame[endIdx] >= 0) startFrame[endIdx] else t
    val spanFrames = t - startIdx + 1
    val startNs = timestampAt(startIdx)
    val elapsedMs = ((timestampNs - startNs) / 1_000_000.0).toFloat()
    val spanMs = if (elapsedMs > 0f) elapsedMs + framePeriodMs else spanFrames * framePeriodMs
    val durationInBounds = spanMs >= 0.50f * baseDurationMs && spanMs <= 1.75f * baseDurationMs

    var emitted: MatchCandidate? = null

    // Step 1: if a pending valley is older than lookahead and not improved on
    // this frame, confirm it.
    val p = pending
    if (p != null && timestampNs - p.bestTimeNs >= lookaheadNs && !(d <= p.bestD && d <= threshold && durationInBounds)) {
      pending = null
      emitted = tryConfirm(p, timestampNs)
    }

    // Step 2: update pending valley with this frame if it qualifies.
    if (d.isFinite() && d <= threshold && durationInBounds) {
      val currentPending = pending
      if (currentPending == null || d <= currentPending.bestD) {
        pending = Pending(
          bestD = d,
          bestTimeNs = timestampNs,
          startNs = startNs,
          endNs = timestampNs,
          distance = d,
          spanFrames = spanFrames,
          startFrameIndex = startIdx,
          endFrameIndex = t,
        )
      }
    }

    // Swap DP buffers.
    val tc = prevCost; prevCost = cost; cost = tc
    val tl = prevLen; prevLen = len; len = tl
    val ts = prevStart; prevStart = startFrame; startFrame = ts
    val tv = prevVRun; prevVRun = vRun; vRun = tv
    val th = prevHRun; prevHRun = hRun; hRun = th

    frameCount++

    return emitted
  }

  private fun tryConfirm(p: Pending, nowNs: Long): MatchCandidate? {
    // Refractory guard (step 4 of spec). First candidate always passes.
    if (lastEmittedEndNs != Long.MIN_VALUE) {
      val startOk = p.startNs >= lastEmittedEndNs - refractoryMarginNs
      val endDeltaMs = (p.endNs - lastEmittedEndNs) / 1_000_000.0
      val endOk = endDeltaMs >= 0.55 * baseDurationMs
      if (!startOk || !endOk) {
        lastReason = "refractory"
        return null
      }
    }

    // Modality activity gate.
    val g = gate?.invoke(p.startNs, p.endNs)
    if (g != null && !g.passed) {
      lastReason = g.reason ?: "gate_rejected"
      return null
    }

    lastEmittedEndNs = p.endNs
    lastReason = null
    val conf = (1.0f - (p.bestD / (threshold * 1.25f))).coerceIn(0f, 1f)
    val actualDurMs = ((p.endNs - p.startNs) / 1_000_000.0).toFloat()
    val durationMs = if (actualDurMs > 0f) actualDurMs + framePeriodMs else p.spanFrames * framePeriodMs
    return MatchCandidate(
      startNs = p.startNs,
      endNs = p.endNs,
      distance = p.bestD,
      confidence = conf,
      durationMs = durationMs,
      spanFrames = p.spanFrames,
      startFrameIndex = p.startFrameIndex,
      endFrameIndex = p.endFrameIndex,
    )
  }

  companion object {
    private const val RING_SIZE = 1024

    fun cosineDistance(a: FloatArray, b: FloatArray): Float {
      val n = min(a.size, b.size)
      var dot = 0.0
      var na = 0.0
      var nb = 0.0
      for (i in 0 until n) {
        val av = a[i].toDouble()
        val bv = b[i].toDouble()
        dot += av * bv
        na += av * av
        nb += bv * bv
      }
      val denom = sqrt(na * nb)
      if (denom < 1e-9) return 1.0f
      val cos = (dot / denom).coerceIn(-1.0, 1.0)
      return (1.0 - cos).toFloat()
    }

    fun l2DistanceNormalized(a: FloatArray, b: FloatArray): Float {
      val n = min(a.size, b.size)
      var sum = 0.0
      for (i in 0 until n) {
        val d = a[i].toDouble() - b[i].toDouble()
        sum += d * d
      }
      if (n == 0) return 0f
      return sqrt(sum / n).toFloat()
    }

    // Focused 15-dim lip distance: 9 centered lip/speech channels + the 6
    // delta channels, ignoring noisy mouth-width/jaw-drop/roll/stretch dims.
    private val FOCUSED_LIP_DIMS = intArrayOf(
      0, 1, 4, 8, 10, 11, 12, 16, 17,
      18, 19, 20, 21, 22, 23,
    )

    fun visualDistance(a: FloatArray, b: FloatArray): Float {
      if (a.size >= 24 && b.size >= 24) {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        var sq = 0.0
        for (idx in FOCUSED_LIP_DIMS) {
          val av = a[idx].toDouble()
          val bv = b[idx].toDouble()
          dot += av * bv
          na += av * av
          nb += bv * bv
          sq += (av - bv) * (av - bv)
        }
        val denom = sqrt(na * nb)
        val cosDist = if (denom < 1e-9) 1f else (1.0 - (dot / denom).coerceIn(-1.0, 1.0)).toFloat()
        val ampDist = sqrt(sq / FOCUSED_LIP_DIMS.size).toFloat()
        return 0.6f * cosDist + 0.4f * ampDist
      }
      val cosDist = cosineDistance(a, b)
      val ampDist = l2DistanceNormalized(a, b)
      return 0.6f * cosDist + 0.4f * ampDist
    }
  }
}

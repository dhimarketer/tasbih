package expo.modules.tasbihdetector.camera

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin feature extractor producing the pose- & distance-invariant
 * 24-dim lip feature vector described in PLAN.md §4.1C.
 *
 * Input landmarks are expected as 478 entries of [x, y, z] normalized image
 * coordinates (MediaPipe FaceLandmarker order). Blendshapes are keyed by their
 * ARKit category names (e.g. "jawOpen").
 *
 * Lip-reading activity uses a high-SNR top-3 mean over a focused set of
 * lip/speech articulator channels (not whole-face RMS), time-normalized frame
 * deltas, and a time-normalized resting baseline that freezes during speech.
 */
class LipLandmarkExtractor {
  data class LipFeatureFrame(
    val timestampNs: Long,
    val features: FloatArray, // 24
    val marInner: Float,
    val jawOpen: Float,
    val smile: Float,
    val lipMotionRms: Float,
    val blendshapes: Map<String, Float>,
    val instantMotionRms: Float = lipMotionRms,
    val articulationActivity: Float = lipMotionRms,
  )

  private data class TimedVelocity(val timestampNs: Long, val velocity: Float)

  private val rawHistory = ArrayDeque<FloatArray>(2)
  private val restingMean = FloatArray(18)
  private var hasRestingMean = false
  private var prevCentered = FloatArray(18)
  private var hasPrevCentered = false
  private var prevLipCentered = FloatArray(18)
  private var hasPrevLipCentered = false
  private var prevTimestampNs = 0L
  private var lowVelocityAccumNs = 0L
  private var speechActive = false
  private val velocityHistory = ArrayDeque<TimedVelocity>(8)

  fun reset() {
    rawHistory.clear()
    restingMean.fill(0f)
    hasRestingMean = false
    prevCentered = FloatArray(18)
    hasPrevCentered = false
    prevLipCentered = FloatArray(18)
    hasPrevLipCentered = false
    prevTimestampNs = 0L
    lowVelocityAccumNs = 0L
    speechActive = false
    velocityHistory.clear()
  }

  /** Freeze resting-baseline adaptation while an utterance is active. */
  fun setSpeechActive(active: Boolean) {
    speechActive = active
  }

  /** Current slow exponential resting baseline for dims 0..17 (mainly for diagnostics/tests). */
  fun restingBaseline(): FloatArray = restingMean.copyOf()

  fun extract(
    landmarks: List<FloatArray>,
    blendshapes: Map<String, Float>,
    timestampNs: Long,
  ): LipFeatureFrame {
    require(landmarks.size > MAX_INDEX) {
      "Need at least ${MAX_INDEX + 1} face landmarks, got ${landmarks.size}"
    }

    fun p(i: Int): FloatArray = landmarks[i]

    val lEye = p(33)
    val rEye = p(263)
    val iod = hypot((rEye[0] - lEye[0]).toDouble(), (rEye[1] - lEye[1]).toDouble())
      .toFloat()
      .coerceAtLeast(1e-4f)

    val theta = atan2((rEye[1] - lEye[1]).toDouble(), (rEye[0] - lEye[0]).toDouble())

    // Mouth centroid = midpoint(78, 308); rotation is around this centroid.
    val cx = (p(78)[0] + p(308)[0]) * 0.5f
    val cy = (p(78)[1] + p(308)[1]) * 0.5f
    val cosT = cos(-theta).toFloat()
    val sinT = sin(-theta).toFloat()

    // Returns rotation-normalized, IOD-normalized coordinates.
    fun norm(i: Int): FloatArray {
      val x = (p(i)[0] - cx) / iod
      val y = (p(i)[1] - cy) / iod
      return floatArrayOf(x * cosT - y * sinT, x * sinT + y * cosT)
    }

    fun distNormalized(a: FloatArray, b: FloatArray): Float =
      hypot((a[0] - b[0]).toDouble(), (a[1] - b[1]).toDouble()).toFloat()

    val n13 = norm(13)
    val n14 = norm(14)
    val n0 = norm(0)
    val n17 = norm(17)
    val n78 = norm(78)
    val n308 = norm(308)
    val n61 = norm(61)
    val n291 = norm(291)
    val n82 = norm(82)
    val n87 = norm(87)
    val n312 = norm(312)
    val n317 = norm(317)
    val n1 = norm(1)
    val n152 = norm(152)

    val marInner = distNormalized(n13, n14)
    val marOuter = distNormalized(n0, n17)
    val mwrInner = max(distNormalized(n78, n308), 1e-4f)
    val mwrOuter = max(distNormalized(n61, n291), 1e-4f)
    val lar = marInner / max(mwrInner, 0.05f)
    val marLeft = distNormalized(n82, n87)
    val marRight = distNormalized(n312, n317)
    val jawDrop = distNormalized(n1, n152)

    val bs = { name: String -> blendshapes[name] ?: 0f }
    val jawOpen = bs("jawOpen")
    val mouthClose = bs("mouthClose")
    val mouthFunnel = bs("mouthFunnel")
    val mouthPucker = bs("mouthPucker")
    val mouthPress = 0.5f * (bs("mouthPressLeft") + bs("mouthPressRight"))
    val mouthStretch = 0.5f * (bs("mouthStretchLeft") + bs("mouthStretchRight"))
    val mouthRollUpper = bs("mouthRollUpper")
    val mouthRollLower = bs("mouthRollLower")
    val mouthLowerDown = 0.5f * (bs("mouthLowerDownLeft") + bs("mouthLowerDownRight"))
    val mouthUpperUp = 0.5f * (bs("mouthUpperUpLeft") + bs("mouthUpperUpRight"))
    val smile = 0.5f * (bs("mouthSmileLeft") + bs("mouthSmileRight"))

    val raw18 = floatArrayOf(
      marInner,
      marOuter,
      mwrInner,
      mwrOuter,
      lar,
      marLeft,
      marRight,
      jawDrop,
      jawOpen,
      mouthClose,
      mouthFunnel,
      mouthPucker,
      mouthPress,
      mouthStretch,
      mouthRollUpper,
      mouthRollLower,
      mouthLowerDown,
      mouthUpperUp,
    )

    // Single light low-lag 2-frame smoothing on dims 0..17 (no second EMA).
    rawHistory.addLast(raw18.copyOf())
    while (rawHistory.size > 2) rawHistory.removeFirst()
    val smoothed = FloatArray(18)
    if (rawHistory.size == 1) {
      rawHistory[0].copyInto(smoothed)
    } else {
      val a = rawHistory[0]
      val b = rawHistory[1]
      for (j in 0 until 18) smoothed[j] = 0.30f * a[j] + 0.70f * b[j]
    }

    if (!hasRestingMean) {
      smoothed.copyInto(restingMean)
      hasRestingMean = true
    }

    val centered = FloatArray(18)
    for (j in 0 until 18) centered[j] = smoothed[j] - restingMean[j]

    // Legacy 6-delta tail kept in the 24-dim feature vector for template
    // compatibility; lip activity below uses the focused articulator set.
    val deltaIndices = intArrayOf(0, 2, 8, 10, 11, 12)
    val featureDeltas = FloatArray(6)
    if (hasPrevCentered) {
      for (k in deltaIndices.indices) {
        featureDeltas[k] = centered[deltaIndices[k]] - prevCentered[deltaIndices[k]]
      }
    }
    prevCentered = centered.copyOf()
    hasPrevCentered = true

    val dtMs = if (prevTimestampNs > 0L && timestampNs > prevTimestampNs) {
      (timestampNs - prevTimestampNs) / 1_000_000f
    } else {
      40f
    }
    val timeScale = (40f / dtMs.coerceIn(20f, 160f)).coerceIn(0.4f, 2.0f)

    // Signed weighted lip velocity per focused channel (time-normalized).
    val weightedVelocity = FloatArray(LIP_ACTIVITY_DIMS.size)
    val absVelocity = FloatArray(LIP_ACTIVITY_DIMS.size)
    if (hasPrevLipCentered) {
      for (k in LIP_ACTIVITY_DIMS.indices) {
        val idx = LIP_ACTIVITY_DIMS[k]
        val v = (centered[idx] - prevLipCentered[idx]) * timeScale * LIP_ACTIVITY_WEIGHTS[k]
        weightedVelocity[k] = v
        absVelocity[k] = abs(v)
      }
    }
    prevLipCentered = centered.copyOf()
    hasPrevLipCentered = true
    prevTimestampNs = timestampNs

    val lipVelocity = topKMean(absVelocity, TOP_K)

    // Top-3 mean of lip-only displacement from resting mouth shape (un-diluted).
    val absDisplacement = FloatArray(LIP_ACTIVITY_DIMS.size)
    for (k in LIP_ACTIVITY_DIMS.indices) {
      val idx = LIP_ACTIVITY_DIMS[k]
      absDisplacement[k] = abs(centered[idx]) * LIP_ACTIVITY_WEIGHTS[k]
    }
    val lipDisplacement = topKMean(absDisplacement, TOP_K)
    val articulationActivity = max(lipVelocity, 0.70f * lipDisplacement)

    // Time-bounded (~300 ms) sliding window of per-frame lip velocity so
    // lipMotionRms behaves consistently across 10–30 FPS devices.
    velocityHistory.addLast(TimedVelocity(timestampNs, lipVelocity))
    while (velocityHistory.size > 8) velocityHistory.removeFirst()
    while (velocityHistory.size > 2 &&
      timestampNs - velocityHistory.first().timestampNs > 300_000_000L
    ) {
      velocityHistory.removeFirst()
    }
    var velSqSum = 0f
    for (v in velocityHistory) velSqSum += v.velocity * v.velocity
    val lipMotionRms = if (velocityHistory.isNotEmpty()) {
      sqrt(velSqSum / velocityHistory.size)
    } else 0f

    // Time-normalized resting baseline: fast 400 ms warmup during the first
    // 1.5 s of low-velocity idle frames, then slow 3 s drift while idle.
    // Never adapt while an utterance is active (slow silent mouthing must not
    // pull the baseline toward the open mouth).
    if (!speechActive && lipVelocity < IDLE_VELOCITY_THRESH) {
      lowVelocityAccumNs += (dtMs * 1_000_000f).toLong().coerceAtLeast(0L)
      val tauMs = if (lowVelocityAccumNs < WARMUP_MS * 1_000_000L) WARMUP_TAU_MS else DRIFT_TAU_MS
      val alpha = (1f - exp((-dtMs / tauMs).toDouble()).toFloat()).coerceIn(0f, 0.35f)
      for (j in 0 until 18) {
        restingMean[j] += alpha * (smoothed[j] - restingMean[j])
      }
    }

    val features = FloatArray(24)
    for (j in 0 until 18) features[j] = centered[j]
    for (k in 0 until 6) features[18 + k] = featureDeltas[k]

    return LipFeatureFrame(
      timestampNs = timestampNs,
      features = features,
      marInner = marInner,
      jawOpen = jawOpen,
      smile = smile,
      lipMotionRms = lipMotionRms,
      blendshapes = blendshapes,
      instantMotionRms = lipVelocity,
      articulationActivity = articulationActivity,
    )
  }

  /** Mean of the k largest values (returns 0 for empty input). */
  private fun topKMean(values: FloatArray, k: Int): Float {
    if (values.isEmpty()) return 0f
    val kk = k.coerceIn(1, values.size)
    var sum = 0f
    var count = 0
    // Values are small (<= 9 channels); a simple selection of top-k is fastest.
    val used = BooleanArray(values.size)
    repeat(kk) {
      var bestIdx = -1
      var bestVal = -1f
      for (i in values.indices) {
        if (!used[i] && values[i] > bestVal) {
          bestVal = values[i]
          bestIdx = i
        }
      }
      if (bestIdx >= 0) {
        sum += bestVal
        used[bestIdx] = true
        count++
      }
    }
    return if (count > 0) sum / count else 0f
  }

  companion object {
    const val MAX_INDEX = 477
    const val FEATURE_DIM = 24
    // Focused lip/speech articulators in the 18-dim centered feature space:
    // 0 marInner, 1 marOuter, 4 LAR, 8 jawOpen, 10 mouthFunnel,
    // 11 mouthPucker, 12 mouthPress, 16 mouthLowerDown, 17 mouthUpperUp.
    val LIP_ACTIVITY_DIMS = intArrayOf(0, 1, 4, 8, 10, 11, 12, 16, 17)
    val LIP_ACTIVITY_WEIGHTS = floatArrayOf(1f, 1f, 1f, 0.75f, 1f, 1f, 1f, 1f, 1f)
    const val TOP_K = 3
    const val IDLE_VELOCITY_THRESH = 0.020f
    const val WARMUP_MS = 1_500L
    const val WARMUP_TAU_MS = 400f
    const val DRIFT_TAU_MS = 3_000f
  }
}

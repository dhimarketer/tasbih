package expo.modules.tasbihdetector.camera

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/** Head pose in degrees extracted from MediaPipe's 4x4 facial transformation matrix. */
data class HeadPose(val yawDeg: Float, val pitchDeg: Float)

object PoseEstimator {
  /**
   * MediaPipe's facialTransformationMatrix is a 4x4 OpenGL-style column-major
   * matrix: flat[col * 4 + row].
   *   r00=m[0], r10=m[1], r20=m[2], r21=m[6], r22=m[10]
   *   yaw   = atan2(-r20, sqrt(r00² + r10²))
   *   pitch = atan2(r21, r22)
   * This avoids the asin() distortion that made natural dashboard angles look
   * "Turned" whenever yaw and pitch combined.
   * Verified by LipLandmarkExtractorTest with synthetic rotation matrices.
   */
  fun fromColumnMajorMatrix(m: FloatArray?): HeadPose {
    if (m == null || m.size < 16) return HeadPose(0f, 0f)
    val r00 = m[0]
    val r10 = m[1]
    val r20 = m[2]
    val r21 = m[6]
    val r22 = m[10]
    val sy = sqrt(r00 * r00 + r10 * r10)
    val yaw = Math.toDegrees(atan2(-r20.toDouble(), sy.toDouble())).toFloat()
    val pitch = Math.toDegrees(atan2(r21.toDouble(), r22.toDouble())).toFloat()
    return HeadPose(yaw, pitch)
  }

  fun fromRowMajorMatrix(m: FloatArray?): HeadPose {
    if (m == null || m.size < 16) return HeadPose(0f, 0f)
    // Row-major flat[row * 4 + col] → same rotation entries as above.
    val r00 = m[0]
    val r10 = m[4]
    val r20 = m[8]
    val r21 = m[9]
    val r22 = m[10]
    val sy = sqrt(r00 * r00 + r10 * r10)
    val yaw = Math.toDegrees(atan2(-r20.toDouble(), sy.toDouble())).toFloat()
    val pitch = Math.toDegrees(atan2(r21.toDouble(), r22.toDouble())).toFloat()
    return HeadPose(yaw, pitch)
  }
}

data class VisualQuality(
  val quality: Float,
  val poseOk: Boolean,
  val yawDeg: Float,
  val pitchDeg: Float,
  val lumaScore: Float,
)

data class ArtifactVetoResult(
  val passed: Boolean,
  val reason: String?,
  val meanQuality: Float,
  val meanMotion: Float,
  val maxMotion: Float,
  val meanSmile: Float,
)

/**
 * Visual quality scoring and non-speech artifact rejection (yawn, smile/laugh,
 * flat-line). Operates on LipLandmarkExtractor.LipFeatureFrame sequences.
 */
class LipArtifactFilter(
  // Lip geometry is eye-line/roll normalized, so moderate dashboard/head
  // angles are still readable; don't reject natural car-mount poses as
  // "Turned". Only clearly away-from-camera poses should pause lip reading.
  private val maxYawDeg: Float = 48f,
  private val maxPitchDeg: Float = 42f,
) {
  companion object {
    const val FLAT_MOTION_FLOOR = 0.012f
    const val FLAT_MOTION_TEMPLATE_RATIO = 0.22f
    const val YAWN_JAW_THRESHOLD = 0.55f
    const val YAWN_MIN_DURATION_MS = 650L
    const val SMILE_THRESHOLD = 0.55f
    const val SMILE_MAX_MAR_VARIANCE = 0.0009f
    const val MIN_MEAN_VISUAL_QUALITY = 0.45f
  }

  fun computeVisualQuality(
    facePresent: Boolean,
    yawDeg: Float,
    pitchDeg: Float,
    luma: Float,
  ): VisualQuality {
    if (!facePresent) {
      return VisualQuality(0f, false, yawDeg, pitchDeg, 0f)
    }
    val poseOk = abs(yawDeg) <= maxYawDeg && abs(pitchDeg) <= maxPitchDeg
    if (!poseOk) {
      return VisualQuality(0f, false, yawDeg, pitchDeg, lumaScore(luma))
    }
    val poseScore = (1f - 0.35f * max(abs(yawDeg) / maxYawDeg, abs(pitchDeg) / maxPitchDeg))
      .coerceIn(0f, 1f)
    val lumaScore = lumaScore(luma)
    val q = poseScore * lumaScore
    return VisualQuality(q, true, yawDeg, pitchDeg, lumaScore)
  }

  fun lumaScore(luma: Float): Float = ((luma - 0.08f) / 0.14f).coerceIn(0f, 1f)

  fun lowLight(luma: Float): Boolean = luma < 28f / 255f

  /**
   * Evaluate a candidate lip match segment.
   * @param frames frames within the candidate span (chronologically ordered)
   * @param templateMeanMotion baseline lip motion RMS from the enrolled template
   */
  fun evaluate(
    frames: List<LipLandmarkExtractor.LipFeatureFrame>,
    templateMeanMotion: Float,
  ): ArtifactVetoResult {
    if (frames.isEmpty()) {
      return ArtifactVetoResult(false, "no_frames", 0f, 0f, 0f, 0f)
    }
    // Quality isn't stored on the frame, so callers without per-frame Q_v use
    // a neutral 1.0 (evaluateWithQuality is the full path used by sessions).
    return evaluateWithQuality(frames, FloatArray(frames.size) { 1f }, templateMeanMotion)
  }

  fun evaluateWithQuality(
    frames: List<LipLandmarkExtractor.LipFeatureFrame>,
    frameQualities: FloatArray,
    templateMeanMotion: Float,
  ): ArtifactVetoResult {
    if (frames.isEmpty()) {
      return ArtifactVetoResult(false, "no_frames", 0f, 0f, 0f, 0f)
    }
    val n = frames.size
    val meanQ = if (frameQualities.isNotEmpty()) {
      var s = 0f
      for (q in frameQualities) s += q
      s / frameQualities.size
    } else 1f
    var motionSum = 0f
    var maxMotion = 0f
    var smileSum = 0f
    for (f in frames) {
      motionSum += f.lipMotionRms
      if (f.lipMotionRms > maxMotion) maxMotion = f.lipMotionRms
      smileSum += f.smile
    }
    val meanMotion = motionSum / n
    val meanSmile = smileSum / n

    // Estimate frame period from timestamps (fallback 40ms).
    val framePeriodMs = if (n > 1 && frames.last().timestampNs > frames.first().timestampNs) {
      ((frames.last().timestampNs - frames.first().timestampNs) / 1_000_000.0) / (n - 1)
    } else {
      40.0
    }

    // 1. Yawn veto: jawOpen > 0.55 continuously >= 650 ms with <2 MAR sign changes.
    var yawnRunStart = -1
    for (i in frames.indices) {
      if (frames[i].jawOpen > YAWN_JAW_THRESHOLD) {
        if (yawnRunStart < 0) yawnRunStart = i
        val durMs = (frames[i].timestampNs - frames[yawnRunStart].timestampNs) / 1_000_000.0
        val effective = if (durMs < 1.0 && framePeriodMs > 0) {
          (i - yawnRunStart + 1) * framePeriodMs
        } else durMs + framePeriodMs
        if (effective >= YAWN_MIN_DURATION_MS) {
          val signChanges = countMarSignChanges(frames, yawnRunStart, i)
          if (signChanges < 2) {
            return ArtifactVetoResult(false, "yawn", meanQ, meanMotion, maxMotion, meanSmile)
          }
        }
      } else {
        yawnRunStart = -1
      }
    }

    // 2. Smile/laugh veto: mean smile > 0.55 while MAR variance is very low.
    val marVariance = marVariance(frames)
    if (meanSmile > SMILE_THRESHOLD && marVariance < SMILE_MAX_MAR_VARIANCE) {
      return ArtifactVetoResult(false, "smile", meanQ, meanMotion, maxMotion, meanSmile)
    }

    // 3. Flat-line veto.
    val motionFloor = max(FLAT_MOTION_FLOOR, FLAT_MOTION_TEMPLATE_RATIO * templateMeanMotion)
    if (meanMotion < motionFloor) {
      return ArtifactVetoResult(false, "flat_line", meanQ, meanMotion, maxMotion, meanSmile)
    }

    // 4. Mean visual quality gate.
    if (meanQ < MIN_MEAN_VISUAL_QUALITY) {
      return ArtifactVetoResult(false, "low_visual_quality", meanQ, meanMotion, maxMotion, meanSmile)
    }

    return ArtifactVetoResult(true, null, meanQ, meanMotion, maxMotion, meanSmile)
  }

  private fun countMarSignChanges(
    frames: List<LipLandmarkExtractor.LipFeatureFrame>,
    from: Int,
    to: Int,
  ): Int {
    var changes = 0
    var lastSign = 0
    for (i in (from + 1)..to) {
      val d = frames[i].marInner - frames[i - 1].marInner
      val sign = if (d > 1e-4f) 1 else if (d < -1e-4f) -1 else 0
      if (sign != 0) {
        if (lastSign != 0 && sign != lastSign) changes++
        lastSign = sign
      }
    }
    return changes
  }

  private fun marVariance(frames: List<LipLandmarkExtractor.LipFeatureFrame>): Float {
    val n = frames.size
    if (n == 0) return 0f
    var mean = 0f
    for (f in frames) mean += f.marInner
    mean /= n
    var v = 0f
    for (f in frames) {
      val d = f.marInner - mean
      v += d * d
    }
    return v / n
  }
}

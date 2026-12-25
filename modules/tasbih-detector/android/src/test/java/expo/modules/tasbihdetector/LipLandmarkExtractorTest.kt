package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.camera.LipLandmarkExtractor
import expo.modules.tasbihdetector.camera.PoseEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class LipLandmarkExtractorTest {
  private fun baseLandmarks(): Array<FloatArray> {
    val landmarks = Array(478) { floatArrayOf(0f, 0f, 0f) }
    fun set(idx: Int, x: Float, y: Float) {
      landmarks[idx] = floatArrayOf(x, y, 0f)
    }
    // Eyes (IOD = 0.3)
    set(33, 0.35f, 0.40f)
    set(263, 0.65f, 0.40f)
    // Mouth corners / centroid around (0.5, 0.6)
    set(78, 0.42f, 0.60f)
    set(308, 0.58f, 0.60f)
    set(13, 0.48f, 0.575f)
    set(14, 0.48f, 0.605f)
    set(0, 0.48f, 0.57f)
    set(17, 0.48f, 0.61f)
    set(61, 0.41f, 0.60f)
    set(291, 0.59f, 0.60f)
    set(82, 0.45f, 0.575f)
    set(87, 0.45f, 0.595f)
    set(312, 0.51f, 0.575f)
    set(317, 0.51f, 0.595f)
    set(1, 0.50f, 0.45f)
    set(152, 0.50f, 0.75f)
    return landmarks
  }

  private fun transform(
    landmarks: Array<FloatArray>,
    rotationDeg: Double,
    scale: Double,
  ): List<FloatArray> {
    val cx = 0.5
    val cy = 0.5
    val rad = rotationDeg * PI / 180.0
    val c = cos(rad)
    val s = sin(rad)
    return landmarks.map { p ->
      val x = (p[0] - cx).toDouble()
      val y = (p[1] - cy).toDouble()
      val rx = (x * c - y * s) * scale + cx
      val ry = (x * s + y * c) * scale + cy
      floatArrayOf(rx.toFloat(), ry.toFloat(), 0f)
    }
  }

  @Test
  fun geometricRatiosAreInvariantToRotationAndScale() {
    val base = baseLandmarks()
    val extractor = LipLandmarkExtractor()
    val reference = extractor.extract(base.toList(), emptyMap(), 0L)
    // Verify the ratios are sane/non-zero before invariance checks.
    assertTrue(reference.features[0] > 0.01f)
    assertTrue(reference.features[2] > 0.01f)
    assertTrue(reference.features[7] > 0.01f)

    val cases = listOf(
      Pair(20.0, 0.5),
      Pair(-20.0, 2.0),
      Pair(20.0, 1.5),
      Pair(-20.0, 0.75),
    )
    for ((rotation, scale) in cases) {
      extractor.reset()
      val transformed = transform(base, rotation, scale)
      val frame = extractor.extract(transformed, emptyMap(), 0L)
      for (d in 0..7) {
        assertEquals(
          "dim $d mismatch for rotation=$rotation scale=$scale",
          reference.features[d],
          frame.features[d],
          1e-3f,
        )
      }
    }
  }

  @Test
  fun poseYawAndPitchFromColumnMajorMatrix() {
    val yawDeg = 20.0
    val yawRad = Math.toRadians(yawDeg)
    val cy = cos(yawRad).toFloat()
    val sy = sin(yawRad).toFloat()
    // OpenGL column-major rotation about Y:
    // [cy,0,-sy,0, 0,1,0,0, sy,0,cy,0, 0,0,0,1]
    val yawMatrix = floatArrayOf(
      cy, 0f, -sy, 0f,
      0f, 1f, 0f, 0f,
      sy, 0f, cy, 0f,
      0f, 0f, 0f, 1f,
    )
    val poseYaw = PoseEstimator.fromColumnMajorMatrix(yawMatrix)
    assertEquals(yawDeg, poseYaw.yawDeg.toDouble(), 0.01)

    val pitchDeg = 15.0
    val pitchRad = Math.toRadians(pitchDeg)
    val cp = cos(pitchRad).toFloat()
    val sp = sin(pitchRad).toFloat()
    // Rotation about X column-major:
    // [1,0,0,0, 0,cp,sp,0, 0,-sp,cp,0, 0,0,0,1]
    val pitchMatrix = floatArrayOf(
      1f, 0f, 0f, 0f,
      0f, cp, sp, 0f,
      0f, -sp, cp, 0f,
      0f, 0f, 0f, 1f,
    )
    val posePitch = PoseEstimator.fromColumnMajorMatrix(pitchMatrix)
    assertEquals(pitchDeg, posePitch.pitchDeg.toDouble(), 0.01)
  }

  @Test
  fun rotationPreservesDistancesUsedByRatios() {
    val base = baseLandmarks()
    val scaled = transform(base, 17.0, 2.0)
    val d13 = hypot((scaled[13][0] - scaled[14][0]).toDouble(), (scaled[13][1] - scaled[14][1]).toDouble())
    val iod = hypot((scaled[263][0] - scaled[33][0]).toDouble(), (scaled[263][1] - scaled[33][1]).toDouble())
    val ratio = (d13 / iod).toFloat()
    val extractor = LipLandmarkExtractor()
    val frame = extractor.extract(scaled, emptyMap(), 0L)
    // First frame centered by (1 - alpha) = 0.98 baseline update.
    assertTrue(kotlin.math.abs(frame.features[0] - ratio) < 0.05f)
  }
}

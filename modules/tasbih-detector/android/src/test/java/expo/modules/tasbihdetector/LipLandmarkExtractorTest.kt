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

  private fun openMouthLandmarks(): Array<FloatArray> {
    val landmarks = baseLandmarks()
    // Open mouth vertically while keeping eye anchors fixed.
    landmarks[13] = floatArrayOf(0.48f, 0.56f, 0f)
    landmarks[14] = floatArrayOf(0.48f, 0.64f, 0f)
    landmarks[0] = floatArrayOf(0.48f, 0.55f, 0f)
    landmarks[17] = floatArrayOf(0.48f, 0.65f, 0f)
    landmarks[152] = floatArrayOf(0.50f, 0.78f, 0f)
    return landmarks
  }

  @Test
  fun geometricRatiosAreInvariantToRotationAndScale() {
    val rest = baseLandmarks()
    val open = openMouthLandmarks()
    val extractor = LipLandmarkExtractor()
    // Frame 0 initializes the resting baseline; frame 1 measures articulated delta from rest.
    extractor.extract(rest.toList(), emptyMap(), 0L)
    val reference = extractor.extract(open.toList(), emptyMap(), 40_000_000L)
    assertTrue(reference.features[0] > 0.05f)
    assertTrue(reference.features[1] > 0.05f)
    assertTrue(reference.features[7] > 0.02f)

    val cases = listOf(
      Pair(20.0, 0.5),
      Pair(-20.0, 2.0),
      Pair(20.0, 1.5),
      Pair(-20.0, 0.75),
    )
    for ((rotation, scale) in cases) {
      extractor.reset()
      extractor.extract(transform(rest, rotation, scale), emptyMap(), 0L)
      val frame = extractor.extract(transform(open, rotation, scale), emptyMap(), 40_000_000L)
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
  fun openMouthFrameZeroBaselineConvergesAtRestWithin15s() {
    val extractor = LipLandmarkExtractor()
    val open = openMouthLandmarks().toList()
    val rest = baseLandmarks().toList()
    // Frame 0 captures the mouth already open (e.g. user starts mid-recitation).
    val first = extractor.extract(open, mapOf("jawOpen" to 0.6f), 0L)
    val openBaseline = extractor.restingBaseline()[0]
    assertTrue(openBaseline > 0.2f)
    assertTrue(first.articulationActivity >= 0f)

    // Then lips rest for 1.5 s at 25 FPS.
    var last = first
    for (i in 1..38) {
      last = extractor.extract(rest, mapOf("jawOpen" to 0.05f), i * 40_000_000L)
    }
    val restMarInner = last.marInner
    val baselineAfter = extractor.restingBaseline()[0]
    assertEquals(
      "resting baseline should converge to closed-mouth resting value",
      restMarInner,
      baselineAfter,
      0.02f,
    )
    assertTrue(
      "articulation activity should settle near rest after convergence",
      last.articulationActivity < 0.04f,
    )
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
    assertEquals(ratio, frame.marInner, 1e-3f)
    // First frame initializes resting baseline so centered features start at 0.
    assertEquals(0f, frame.features[0], 1e-4f)
    assertEquals(ratio, extractor.restingBaseline()[0], 1e-3f)
  }
}

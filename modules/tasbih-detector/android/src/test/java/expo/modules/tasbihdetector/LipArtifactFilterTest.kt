package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.camera.LipArtifactFilter
import expo.modules.tasbihdetector.camera.LipLandmarkExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class LipArtifactFilterTest {
  private fun frame(
    index: Int,
    marInner: Float,
    jawOpen: Float,
    smile: Float,
    motionRms: Float,
  ): LipLandmarkExtractor.LipFeatureFrame {
    return LipLandmarkExtractor.LipFeatureFrame(
      timestampNs = index * 40_000_000L,
      features = FloatArray(24),
      marInner = marInner,
      jawOpen = jawOpen,
      smile = smile,
      lipMotionRms = motionRms,
      blendshapes = emptyMap(),
    )
  }

  @Test
  fun sustainedYawnIsRejected() {
    val filter = LipArtifactFilter()
    val frames = (0 until 25).map { i ->
      frame(i, marInner = 0.25f, jawOpen = 0.8f, smile = 0.05f, motionRms = 0.030f)
    }
    val result = filter.evaluate(frames, templateMeanMotion = 0.05f)
    assertFalse(result.passed)
    assertEquals("yawn", result.reason)
  }

  @Test
  fun wideStaticSmileIsRejected() {
    val filter = LipArtifactFilter()
    val frames = (0 until 25).map { i ->
      frame(i, marInner = 0.20f, jawOpen = 0.04f, smile = 0.72f, motionRms = 0.030f)
    }
    val result = filter.evaluate(frames, templateMeanMotion = 0.05f)
    assertFalse(result.passed)
    assertEquals("smile", result.reason)
  }

  @Test
  fun oscillatingSpeechPasses() {
    val filter = LipArtifactFilter()
    val frames = (0 until 25).map { i ->
      val phase = i * 0.8
      val mar = 0.20f + 0.08f * sin(phase).toFloat()
      val jaw = 0.15f + 0.12f * abs(sin(phase * 1.3)).toFloat()
      frame(i, marInner = mar, jawOpen = jaw, smile = 0.1f, motionRms = 0.05f)
    }
    val result = filter.evaluate(frames, templateMeanMotion = 0.05f)
    assertTrue("Expected speech to pass, got veto ${result.reason}", result.passed)
  }

  @Test
  fun flatLineIsRejected() {
    val filter = LipArtifactFilter()
    val frames = (0 until 25).map { i ->
      val mar = 0.20f + 0.02f * sin(i * 0.9).toFloat()
      frame(i, marInner = mar, jawOpen = 0.1f, smile = 0.1f, motionRms = 0.003f)
    }
    val result = filter.evaluate(frames, templateMeanMotion = 0.05f)
    assertFalse(result.passed)
    assertEquals("flat_line", result.reason)
  }

  @Test
  fun visualQualityRespectsHeadPoseAndLuma() {
    val filter = LipArtifactFilter()
    val good = filter.computeVisualQuality(true, 5f, 5f, 0.5f)
    assertTrue(good.quality > 0.9f)
    val moderate = filter.computeVisualQuality(true, 40f, 20f, 0.5f)
    assertTrue(moderate.poseOk)
    assertTrue(moderate.quality > 0.5f)
    val angled = filter.computeVisualQuality(true, 55f, 0f, 0.5f)
    assertEquals(0f, angled.quality, 1e-6f)
    assertFalse(angled.poseOk)
    val dark = filter.computeVisualQuality(true, 0f, 0f, 0.02f)
    assertEquals(0f, dark.quality, 1e-6f)
    val shadedCabin = filter.computeVisualQuality(true, 5f, 5f, 0.10f)
    assertTrue(shadedCabin.quality > 0.3f)
  }
}

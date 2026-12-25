package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.camera.LipArtifactFilter
import expo.modules.tasbihdetector.camera.LipLandmarkExtractor
import expo.modules.tasbihdetector.camera.LipUtteranceCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LipUtteranceCounterTest {
  private val frameNs = 40_000_000L // 40 ms at 25 FPS
  private val filter = LipArtifactFilter()

  private fun frame(
    tsNs: Long,
    motion: Float,
    jawOpen: Float = 0.1f,
    smile: Float = 0.05f,
  ): LipLandmarkExtractor.LipFeatureFrame = LipLandmarkExtractor.LipFeatureFrame(
    timestampNs = tsNs,
    features = FloatArray(24),
    marInner = 0.25f,
    jawOpen = jawOpen,
    smile = smile,
    lipMotionRms = motion,
    blendshapes = emptyMap(),
    instantMotionRms = motion,
    articulationActivity = motion,
  )

  private fun feed(
    counter: LipUtteranceCounter,
    startFrame: Int,
    count: Int,
    motion: Float,
    jawOpen: Float = 0.1f,
    smile: Float = 0.05f,
    quality: Float = 1f,
  ): List<LipUtteranceCounter.LipUtteranceMatch> {
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    for (i in 0 until count) {
      val ts = (startFrame + i) * frameNs
      counter.onFrame(frame(ts, motion, jawOpen, smile), quality, filter)?.let { matches.add(it) }
    }
    return matches
  }

  @Test
  fun countsDistinctShortLipBurstsOneForOne() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    var total = 0
    repeat(3) {
      // ~600 ms phrase (15 frames) + 320 ms pause (8 frames)
      total += feed(counter, t, 15, motion = 0.05f).size
      t += 15
      total += feed(counter, t, 8, motion = 0.001f).size
      t += 8
    }
    assertEquals(3, total)
  }

  @Test
  fun ignoresBriefIntraWordGap() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    matches += feed(counter, t, 8, motion = 0.05f); t += 8
    matches += feed(counter, t, 3, motion = 0.001f); t += 3 // 120 ms closure
    matches += feed(counter, t, 10, motion = 0.05f); t += 10
    matches += feed(counter, t, 8, motion = 0.001f)
    assertEquals(1, matches.size)
    assertTrue(matches[0].durationMs > 500f)
  }

  @Test
  fun rejectsShortClick() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    matches += feed(counter, t, 2, motion = 0.08f); t += 2
    matches += feed(counter, t, 12, motion = 0.001f)
    assertEquals(0, matches.size)
  }

  @Test
  fun rejectsYawnButAcceptsSpeechLikeMouthMovement() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    // Yawn: sustained wide-open jaw for 800 ms.
    matches += feed(counter, t, 20, motion = 0.04f, jawOpen = 0.8f); t += 20
    matches += feed(counter, t, 10, motion = 0.001f, jawOpen = 0.1f); t += 10
    assertEquals(0, matches.size)

    // Normal speech-like articulation (jaw moving, not sustained wide open).
    matches += feed(counter, t, 12, motion = 0.05f, jawOpen = 0.25f); t += 12
    matches += feed(counter, t, 10, motion = 0.001f, jawOpen = 0.1f)
    assertEquals(1, matches.size)
  }

  @Test
  fun abortsLongContinuousMovementAndResumesAfterSilence() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    // 5 seconds of continuous talking/chewing (125 frames) -> must abort.
    matches += feed(counter, t, 125, motion = 0.05f); t += 125
    matches += feed(counter, t, 10, motion = 0.001f); t += 10
    assertEquals(0, matches.size)

    // Subsequent normal phrase (~600 ms) counts cleanly.
    matches += feed(counter, t, 15, motion = 0.05f); t += 15
    matches += feed(counter, t, 8, motion = 0.001f)
    assertEquals(1, matches.size)
  }

  @Test
  fun lowQualityFramesDoNotTriggerCounts() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    matches += feed(counter, t, 15, motion = 0.05f, quality = 0f); t += 15
    matches += feed(counter, t, 8, motion = 0.001f, quality = 0f)
    assertEquals(0, matches.size)
  }

  @Test
  fun adaptsToNoisyRestingSignalAndStillCountsMovement() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    // Resting camera/landmark jitter above the static onset threshold: must not
    // get stuck in an endless long-speech abort.
    matches += feed(counter, t, 12, motion = 0.012f); t += 12
    matches += feed(counter, t, 15, motion = 0.06f); t += 15
    matches += feed(counter, t, 12, motion = 0.012f)
    assertEquals(1, matches.size)
  }

  @Test
  fun countsFiveBackToBackSilentRepsWithShortClosures() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    repeat(5) {
      // ~600 ms phrase (15 frames) + 120 ms lip closure (3 frames)
      matches += feed(counter, t, 15, motion = 0.05f); t += 15
      matches += feed(counter, t, 3, motion = 0.001f); t += 3
    }
    // Final offset hold to finalize the 5th repetition.
    matches += feed(counter, t, 4, motion = 0.001f)
    assertEquals("Expected 5 back-to-back counts", 5, matches.size)
  }

  @Test
  fun countsSubtleMovementAboveRestingJitterFloor() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    // Resting jitter floor ~0.010, subtle mouth articulation peak 0.030.
    matches += feed(counter, t, 12, motion = 0.010f); t += 12
    matches += feed(counter, t, 15, motion = 0.030f); t += 15
    matches += feed(counter, t, 10, motion = 0.010f)
    assertEquals(1, matches.size)
  }

  @Test
  fun ignoresWeakFlatNoiseWithoutRealArticulation() {
    val counter = LipUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    matches += feed(counter, t, 40, motion = 0.008f); t += 40
    matches += feed(counter, t, 10, motion = 0.001f)
    assertEquals(0, matches.size)
  }

  @Test
  fun relaxedCountsSubtleWhisperMovementThatStrictRejects() {
    val strict = LipUtteranceCounter("strict")
    val relaxed = LipUtteranceCounter("relaxed")
    val strictMatches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()
    val relaxedMatches = ArrayList<LipUtteranceCounter.LipUtteranceMatch>()

    strictMatches += feed(strict, 0, 12, motion = 0.013f)
    strictMatches += feed(strict, 12, 8, motion = 0.001f)
    relaxedMatches += feed(relaxed, 0, 12, motion = 0.013f)
    relaxedMatches += feed(relaxed, 12, 8, motion = 0.001f)

    assertEquals(0, strictMatches.size)
    assertEquals(1, relaxedMatches.size)
  }

  @Test
  fun worksAtLowerRealWorldCameraFps10Fps() {
    val counter = LipUtteranceCounter("balanced")
    val slowFrameNs = 100_000_000L // 10 FPS
    var ts = 0L
    var total = 0
    repeat(3) {
      // ~500 ms short SubhanAllah (5 frames at 10 FPS) + 300 ms pause (3 frames)
      for (i in 0 until 5) {
        counter.onFrame(frame(ts, motion = 0.045f), 1f, filter)?.let { total++ }
        ts += slowFrameNs
      }
      for (i in 0 until 4) {
        counter.onFrame(frame(ts, motion = 0.001f), 1f, filter)?.let { total++ }
        ts += slowFrameNs
      }
    }
    assertEquals(3, total)
  }
}

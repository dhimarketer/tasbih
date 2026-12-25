package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.matching.CountSource
import expo.modules.tasbihdetector.matching.FusionEngine
import expo.modules.tasbihdetector.matching.FusionMatch
import expo.modules.tasbihdetector.matching.FusionMode
import expo.modules.tasbihdetector.matching.FusionResult
import expo.modules.tasbihdetector.matching.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionEngineTest {
  private val ms = 1_000_000L

  private fun audioMatch(
    startMs: Long,
    endMs: Long,
    conf: Float = 0.85f,
    qv: Float = 0f,
    motion: Float = 1f,
  ) = FusionMatch(
    modality = Modality.AUDIO,
    startNs = startMs * ms,
    endNs = endMs * ms,
    confidence = conf,
    durationMs = 1000f,
    meanVisualQuality = qv,
    maxLipMotionRms = motion,
  )

  private fun lipMatch(startMs: Long, endMs: Long, conf: Float = 0.85f) = FusionMatch(
    modality = Modality.LIP,
    startNs = startMs * ms,
    endNs = endMs * ms,
    confidence = conf,
    durationMs = 1000f,
  )

  @Test
  fun simultaneousAudioAndLipEmitExactlyOneCountUpgraded() {
    var now = 0L
    val engine = FusionEngine(
      mode = FusionMode.AUTO,
      durationMs = 1000f,
      templateMeanMotion = 0.05f,
      clockNs = { now },
    )

    val resultsA = engine.onMatch(audioMatch(startMs = 1000, endMs = 2000))
    assertEquals(1, resultsA.size)
    val counted = resultsA[0] as FusionResult.Counted
    assertEquals(CountSource.AUDIO, counted.source)
    assertEquals(1, engine.count)

    now = 2000 * ms
    val resultsL = engine.onMatch(lipMatch(startMs = 1100, endMs = 2100))
    assertEquals(1, resultsL.size)
    val confirmed = resultsL[0] as FusionResult.Confirmed
    assertEquals("audio+lip", confirmed.source)
    assertEquals(counted.eventId, confirmed.eventId)
    assertEquals(1, engine.count)
    assertEquals(CountSource.AUDIO_PLUS_LIP, engine.events().first().source)
  }

  @Test
  fun stillLipsVetoInAutoButAcceptedInMicOnly() {
    var now = 0L
    val engine = FusionEngine(
      mode = FusionMode.AUTO,
      durationMs = 1000f,
      templateMeanMotion = 0.05f,
      clockNs = { now },
    )
    val vetoResults = engine.onMatch(
      audioMatch(startMs = 1000, endMs = 2000, qv = 0.9f, motion = 0.002f)
    )
    assertEquals(1, vetoResults.size)
    assertTrue(vetoResults[0] is FusionResult.Vetoed)
    assertEquals("veto_still_lips", (vetoResults[0] as FusionResult.Vetoed).reason)
    assertEquals("veto_still_lips", engine.lastVetoReason)
    assertEquals(0, engine.count)

    engine.setMode(FusionMode.MIC_ONLY)
    val micResults = engine.onMatch(
      audioMatch(startMs = 3000, endMs = 4000, qv = 0.9f, motion = 0.002f)
    )
    assertEquals(1, micResults.size)
    assertTrue(micResults[0] is FusionResult.Counted)
    assertEquals(1, engine.count)
  }

  @Test
  fun audioDroppedDuringMuteWhileLipStillCounts() {
    var now = 0L
    val engine = FusionEngine(
      mode = FusionMode.AUTO,
      durationMs = 1000f,
      templateMeanMotion = 0.0f,
      clockNs = { now },
    )
    engine.muteAudioFor(1500)
    now = 500 * ms
    val audioResults = engine.onMatch(audioMatch(startMs = 500, endMs = 1000))
    assertEquals(0, engine.count)
    assertTrue(audioResults.isEmpty())

    val lipResults = engine.onMatch(lipMatch(startMs = 600, endMs = 1100))
    assertEquals(1, lipResults.size)
    assertTrue(lipResults[0] is FusionResult.Counted)
    assertEquals(1, engine.count)
    assertEquals(CountSource.LIP, (lipResults[0] as FusionResult.Counted).source)
  }

  @Test
  fun triggersCloserThan055L0AreDeduplicated() {
    var now = 0L
    val engine = FusionEngine(
      mode = FusionMode.AUTO,
      durationMs = 1000f,
      templateMeanMotion = 0.0f,
      clockNs = { now },
    )
    val first = engine.onMatch(audioMatch(startMs = 1000, endMs = 2000))
    assertTrue(first[0] is FusionResult.Counted)
    assertEquals(1, engine.count)

    // 400 ms later: closer than 0.55 * L0 (550 ms) -> deduplicated.
    val dup = engine.onMatch(audioMatch(startMs = 2200, endMs = 2400))
    assertTrue(dup.isEmpty())
    assertEquals(1, engine.count)

    // 600 ms after last counted end: accepted.
    val next = engine.onMatch(audioMatch(startMs = 2500, endMs = 2600))
    assertEquals(1, next.size)
    assertTrue(next[0] is FusionResult.Counted)
    assertEquals(2, engine.count)
  }
}

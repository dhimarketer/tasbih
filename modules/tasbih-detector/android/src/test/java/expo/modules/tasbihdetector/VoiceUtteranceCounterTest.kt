package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.audio.VoiceUtteranceCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceUtteranceCounterTest {
  private val chunkNs = 32_000_000L // 32 ms per 512-sample chunk

  private fun feed(
    counter: VoiceUtteranceCounter,
    startChunk: Int,
    count: Int,
    vad: Float,
    rms: Float,
  ): List<VoiceUtteranceCounter.UtteranceMatch> {
    val matches = ArrayList<VoiceUtteranceCounter.UtteranceMatch>()
    for (i in 0 until count) {
      val ts = (startChunk + i) * chunkNs
      counter.onChunk(ts, vad, rms)?.let { matches.add(it) }
    }
    return matches
  }

  @Test
  fun countsDistinctSpokenRepetitionsOneForOne() {
    val counter = VoiceUtteranceCounter("balanced")
    var t = 0
    var total = 0

    // 3 repetitions of ~800 ms (25 chunks) separated by ~320 ms (10 chunks) silence
    repeat(3) {
      total += feed(counter, t, 25, vad = 0.85f, rms = 0.06f).size
      t += 25
      total += feed(counter, t, 10, vad = 0.05f, rms = 0.001f).size
      t += 10
    }
    assertEquals(3, total)
  }

  @Test
  fun ignoresBriefIntraWordStopConsonantGap() {
    val counter = VoiceUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<VoiceUtteranceCounter.UtteranceMatch>()

    // "Sub" (10 chunks = 320 ms) + 64 ms /b/ closure (2 chunks) + "hanAllah" (15 chunks) + 320 ms pause
    matches += feed(counter, t, 10, vad = 0.80f, rms = 0.05f); t += 10
    matches += feed(counter, t, 2, vad = 0.10f, rms = 0.002f); t += 2
    matches += feed(counter, t, 15, vad = 0.85f, rms = 0.06f); t += 15
    matches += feed(counter, t, 10, vad = 0.05f, rms = 0.001f)

    assertEquals(1, matches.size)
    assertTrue(matches[0].durationMs > 800f)
  }

  @Test
  fun rejectsShortCoughOrClick() {
    val counter = VoiceUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<VoiceUtteranceCounter.UtteranceMatch>()

    // 4 chunks = 128 ms click/cough followed by silence
    matches += feed(counter, t, 4, vad = 0.90f, rms = 0.08f); t += 4
    matches += feed(counter, t, 10, vad = 0.05f, rms = 0.001f)

    assertEquals(0, matches.size)
  }

  @Test
  fun abortsLongContinuousMonologueAndResumesAfterSilence() {
    val counter = VoiceUtteranceCounter("balanced")
    var t = 0
    val matches = ArrayList<VoiceUtteranceCounter.UtteranceMatch>()

    // 6 seconds of continuous talking (~188 chunks) -> must NOT count
    matches += feed(counter, t, 190, vad = 0.85f, rms = 0.05f); t += 190
    matches += feed(counter, t, 12, vad = 0.05f, rms = 0.001f); t += 12
    assertEquals(0, matches.size)

    // Subsequent normal tasbih (~700 ms) should count cleanly
    matches += feed(counter, t, 22, vad = 0.85f, rms = 0.05f); t += 22
    matches += feed(counter, t, 10, vad = 0.05f, rms = 0.001f)
    assertEquals(1, matches.size)
    assertNotNull(matches.firstOrNull())
  }

  @Test
  fun relaxedCountsQuietWhisperThatStrictRejects() {
    val strict = VoiceUtteranceCounter("strict")
    val relaxed = VoiceUtteranceCounter("relaxed")

    val strictMatches = ArrayList<VoiceUtteranceCounter.UtteranceMatch>()
    val relaxedMatches = ArrayList<VoiceUtteranceCounter.UtteranceMatch>()

    strictMatches += feed(strict, 0, 12, vad = 0.45f, rms = 0.006f)
    strictMatches += feed(strict, 12, 10, vad = 0.05f, rms = 0.001f)

    relaxedMatches += feed(relaxed, 0, 12, vad = 0.45f, rms = 0.006f)
    relaxedMatches += feed(relaxed, 12, 10, vad = 0.05f, rms = 0.001f)

    assertEquals(0, strictMatches.size)
    assertEquals(1, relaxedMatches.size)
    assertNull(strict.onChunk(30 * chunkNs, 0.05f, 0.001f))
  }
}

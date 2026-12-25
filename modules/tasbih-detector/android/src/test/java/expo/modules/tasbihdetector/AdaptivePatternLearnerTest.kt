package expo.modules.tasbihdetector

import expo.modules.tasbihdetector.matching.AdaptivePatternLearner
import expo.modules.tasbihdetector.matching.Modality
import expo.modules.tasbihdetector.matching.SubsequenceDtwMatcher
import expo.modules.tasbihdetector.matching.TemplateBuilder
import expo.modules.tasbihdetector.matching.TemplateSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class AdaptivePatternLearnerTest {
  private val audioFrameMs = 80L
  private val lipFrameMs = 40L
  private val nMs = 1_000_000L
  private val secNs = 1_000_000_000L

  private fun normalize(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x.toDouble() * x.toDouble()
    val norm = sqrt(sum).toFloat().coerceAtLeast(1e-6f)
    return FloatArray(v.size) { v[it] / norm }
  }

  private fun audioPhrase(
    phraseSeed: Double,
    length: Int,
    startMs: Long,
    jitter: Double = 0.01,
  ): List<TemplateBuilder.TimedVector> = (0 until length).map { k ->
    val t = k.toDouble() / (length - 1).coerceAtLeast(1)
    val v = FloatArray(96) { d ->
      (sin(5.0 * t + 0.3 * d + phraseSeed) +
        0.5 * cos(9.0 * t + 0.17 * d + phraseSeed * 1.7) +
        jitter * sin(d * 0.5 + k)).toFloat()
    }
    TemplateBuilder.TimedVector(
      timestampNs = (startMs + k * audioFrameMs) * nMs,
      vector = normalize(v),
    )
  }

  private fun lipPhrase(
    phraseSeed: Double,
    length: Int,
    startMs: Long,
    jitter: Double = 0.01,
    bias: Float = 0f,
  ): List<TemplateBuilder.TimedVector> = (0 until length).map { k ->
    val t = k.toDouble() / (length - 1).coerceAtLeast(1)
    val v = FloatArray(24)
    // Focused 15-dim lip space: centered dims 0,1,4,8,10,11,12,16,17 and
    // delta tail 18..23.
    val focused = intArrayOf(0, 1, 4, 8, 10, 11, 12, 16, 17)
    for ((n, d) in focused.withIndex()) {
      v[d] = (0.35 * sin(6.0 * t + 0.45 * d + phraseSeed) +
        0.20 * cos(3.0 * t + 0.31 * d * (1 + n % 3) + phraseSeed * 1.3) +
        (if (n == 0) bias else bias * 0.5f) +
        jitter * sin(d * 0.9 + k)).toFloat()
    }
    for (d in 18 until 24) {
      val base = d - 18
      v[d] = (0.15 * sin(8.0 * t + 0.5 * base + phraseSeed) +
        0.08 * cos(4.0 * t + 0.2 * d) +
        jitter * cos(d * 0.4 + k)).toFloat()
    }
    // Noisy non-focused dims should be ignored by focused visualDistance.
    v[2] = (0.2 * jitter * sin(k * 1.7 + phraseSeed)).toFloat()
    v[3] = (0.3 * jitter * cos(k * 1.1 + phraseSeed)).toFloat()
    TemplateBuilder.TimedVector(
      timestampNs = (startMs + k * lipFrameMs) * nMs,
      vector = v,
      motionRms = 0.04f,
    )
  }

  private fun randomAudio(length: Int, seed: Int, startMs: Long): List<TemplateBuilder.TimedVector> {
    val rng = Random(seed)
    return (0 until length).map { k ->
      TemplateBuilder.TimedVector(
        timestampNs = (startMs + k * audioFrameMs) * nMs,
        vector = normalize(FloatArray(96) { rng.nextFloat() * 2f - 1f }),
      )
    }
  }

  private fun randomLip(length: Int, seed: Int, startMs: Long): List<TemplateBuilder.TimedVector> {
    val rng = Random(seed)
    return (0 until length).map { k ->
      val v = FloatArray(24) { rng.nextFloat() * 0.8f - 0.4f }
      TemplateBuilder.TimedVector(
        timestampNs = (startMs + k * lipFrameMs) * nMs,
        vector = v,
        motionRms = 0.03f,
      )
    }
  }

  @Test
  fun outlierRejectionOnColdStart() {
    val learner = AdaptivePatternLearner()
    // One random/cough rep must not poison the cluster.
    learner.observeAudioCandidate(randomAudio(8, seed = 3, startMs = 0), durationMs = 640f)
    assertFalse(learner.audioReady)

    assertTrue(learner.observeAudioCandidate(audioPhrase(0.0, 20, 2000), 1600f).accepted)
    assertFalse(learner.audioReady)
    assertTrue(learner.observeAudioCandidate(audioPhrase(0.0, 21, 4000, jitter = 0.02), 1680f).accepted)
    assertFalse(learner.audioReady)
    val lock = learner.observeAudioCandidate(audioPhrase(0.0, 20, 6000, jitter = 0.015), 1600f)
    assertTrue(lock.lockedNow)
    assertTrue(learner.audioReady)
    // Outlier length (8 frames) did not become the template length.
    assertTrue(abs(learner.audioTemplate.size - 20) <= 1)

    // 4th SubhanAllah matches; a different phrase is rejected.
    assertTrue(learner.observeAudioCandidate(audioPhrase(0.0, 19, 8000, jitter = 0.015), 1520f).accepted)
    val wrong = learner.observeAudioCandidate(audioPhrase(6.0, 20, 10000), 1600f)
    assertFalse(wrong.accepted)
    assertEquals("phrase_mismatch", wrong.reason)
  }

  @Test
  fun crossModalAudioTeachesLipAndStreamingDtwCountsZeroPauseReps() {
    val learner = AdaptivePatternLearner()
    val audio = audioPhrase(0.0, 20, 0, jitter = 0.012)
    for (rep in 0 until 3) {
      val start = rep * 2000L
      val a = audioPhrase(0.0, 20, start, jitter = 0.012)
      val l = lipPhrase(0.0, 30, start, jitter = 0.012)
      assertTrue(learner.observeAudioCandidate(a, 1600f).accepted)
      learner.observeLipTeacher(l, 1200f, meanMotion = 0.04f)
    }
    assertTrue(learner.audioReady)
    assertTrue("audio counts should teach the lip pattern", learner.lipReady)

    val matcher = SubsequenceDtwMatcher(
      template = learner.lipTemplate,
      weights = learner.lipWeights,
      framePeriodMs = learner.lipFrameMs,
      baseDurationMs = learner.lipDurationMs,
      distanceFn = { a, b -> SubsequenceDtwMatcher.visualDistance(a, b) },
    )
    matcher.setThreshold(learner.lipThreshold)

    val frames = ArrayList<Pair<Long, FloatArray>>()
    val periodNs = 40 * nMs
    var t = 0L
    repeat(5) { rep ->
      lipPhrase(0.0, 30, 0, jitter = 0.012 + 0.002 * rep).forEach { tv ->
        frames.add(Pair(t, tv.vector))
        t += periodNs
      }
    }
    // Flush lookahead (160 ms = 4 frames at 40 ms) with rest frames.
    val rng = Random(9)
    repeat(6) {
      frames.add(Pair(t, FloatArray(24) { rng.nextFloat() * 0.01f }))
      t += periodNs
    }
    var count = 0
    for ((ts, vec) in frames) {
      if (matcher.onFrame(ts, vec) != null) count++
    }
    assertEquals("Expected 5 zero-pause lip counts", 5, count)
    // Ensure unused audio variable does not confuse: touch it.
    assertTrue(audio.isNotEmpty())
  }

  @Test
  fun unsupervisedSilentLipLearningRejectsTwitchAndWrongPhrase() {
    val learner = AdaptivePatternLearner()
    // Random twitch first must not lock.
    learner.observeLipCandidate(randomLip(10, seed = 21, startMs = 0), 400f, 0.03f)
    assertFalse(learner.lipReady)

    assertTrue(learner.observeLipCandidate(lipPhrase(0.0, 30, 1000), 1200f, 0.04f).accepted)
    assertTrue(learner.observeLipCandidate(lipPhrase(0.0, 31, 3000, jitter = 0.015), 1240f, 0.04f).accepted)
    assertFalse(learner.lipReady)
    val lock = learner.observeLipCandidate(lipPhrase(0.0, 30, 5000, jitter = 0.02), 1200f, 0.04f)
    assertTrue(lock.lockedNow)
    assertTrue(learner.lipReady)

    assertTrue(learner.observeLipCandidate(lipPhrase(0.0, 30, 7000, jitter = 0.015), 1200f, 0.04f).accepted)
    val twitch = learner.observeLipCandidate(randomLip(10, seed = 22, startMs = 9000), 400f, 0.03f)
    assertFalse(twitch.accepted)
    val wrong = learner.observeLipCandidate(lipPhrase(3.0, 30, 11000), 1200f, 0.04f)
    assertFalse(wrong.accepted)
    assertEquals("phrase_mismatch", wrong.reason)
  }

  @Test
  fun onlineRefinementImprovesPatternOverUse() {
    val learner = AdaptivePatternLearner()
    learner.observeAudioCandidate(audioPhrase(0.0, 20, 0, jitter = 0.09), 1600f)
    learner.observeAudioCandidate(audioPhrase(0.0, 20, 2000, jitter = 0.09), 1600f)
    learner.observeAudioCandidate(audioPhrase(0.0, 20, 4000, jitter = 0.09), 1600f)
    assertTrue(learner.audioReady)

    val cleanTarget = audioPhrase(0.0, 20, 6000, jitter = 0.005)
    val nonTarget = audioPhrase(4.0, 20, 8000, jitter = 0.005)
    val beforeTarget = TemplateBuilder.normalizedDtwDistance(
      learner.audioTemplate.toList(),
      cleanTarget.map { it.vector },
      true,
    )
    val beforeWrong = TemplateBuilder.normalizedDtwDistance(
      learner.audioTemplate.toList(),
      nonTarget.map { it.vector },
      true,
    )
    val beforeSamples = learner.audioSamples

    for (rep in 0 until 10) {
      val start = 10_000L + rep * 2000L
      val decision = learner.observeAudioCandidate(
        audioPhrase(0.0, 20, start, jitter = 0.006),
        1600f,
        nowNs = 0L,
      )
      assertTrue(decision.accepted)
    }
    assertEquals(beforeSamples + 10, learner.audioSamples)

    val afterTarget = TemplateBuilder.normalizedDtwDistance(
      learner.audioTemplate.toList(),
      cleanTarget.map { it.vector },
      true,
    )
    val afterWrong = TemplateBuilder.normalizedDtwDistance(
      learner.audioTemplate.toList(),
      nonTarget.map { it.vector },
      true,
    )
    assertTrue(
      "self distance should narrow: before=$beforeTarget after=$afterTarget",
      afterTarget <= beforeTarget,
    )
    assertTrue(
      "wrong-phrase distance should not shrink closer than target: wrong=$afterWrong target=$afterTarget",
      afterWrong > afterTarget,
    )
    assertTrue(
      "separation should not degrade: before=${beforeWrong - beforeTarget} after=${afterWrong - afterTarget}",
      (afterWrong - afterTarget) >= (beforeWrong - beforeTarget) - 0.01f,
    )
  }

  @Test
  fun nearMissCrossModalAdaptationUpdatesLipPatternAndThreshold() {
    val learner = AdaptivePatternLearner()
    // Seed and lock the lip pattern from 3 spoken reps (audio -> lip teacher).
    for (rep in 0 until 3) {
      val start = rep * 2000L
      learner.observeAudioCandidate(audioPhrase(0.0, 20, start), 1600f)
      learner.observeLipTeacher(lipPhrase(0.0, 30, start), 1200f, 0.04f)
    }
    assertTrue(learner.lipReady)
    val thresholdBefore = learner.lipThreshold
    val templateBefore = learner.lipTemplate

    // Find a slightly shifted example whose distance is in the near-miss band.
    var nearMiss: List<TemplateBuilder.TimedVector>? = null
    for (step in 1..40) {
      val bias = step * 0.01f
      val candidate = lipPhrase(0.0, 30, 9000, jitter = 0.02, bias = bias)
      val d = TemplateBuilder.normalizedDtwDistance(
        templateBefore.toList(),
        candidate.map { it.vector },
        false,
      )
      if (d > learner.lipThreshold && d <= learner.lipThreshold * 1.40f) {
        nearMiss = candidate
        break
      }
    }
    assertTrue("test setup should find a near-miss lip trajectory", nearMiss != null)
    val decision = learner.observeLipTeacher(
      nearMiss!!,
      durationMs = 1200f,
      meanMotion = 0.04f,
      nowNs = 1 * secNs,
    )
    assertTrue(decision.accepted)
    // Still pending within the 5 s undo window; flush after it.
    assertEquals(0, learner.flushPending(3 * secNs))
    assertTrue(learner.flushPending(7 * secNs) >= 1)
    val thresholdAfter = learner.lipThreshold
    assertTrue(
      "lip threshold should adapt toward near miss: before=$thresholdBefore after=$thresholdAfter",
      thresholdAfter >= thresholdBefore - 1e-4f,
    )
    // The same near-miss trajectory should now be accepted as a silent lip rep.
    val next = learner.observeLipCandidate(nearMiss, 1200f, 0.04f, nowNs = 0L)
    assertTrue("next near-miss rep should match adapted lip pattern", next.accepted)
  }

  @Test
  fun manualUndoDiscardsBufferedExemplarAndTightensThreshold() {
    val learner = AdaptivePatternLearner()
    learner.observeAudioCandidate(audioPhrase(0.0, 20, 0), 1600f)
    learner.observeAudioCandidate(audioPhrase(0.0, 20, 2000), 1600f)
    learner.observeAudioCandidate(audioPhrase(0.0, 20, 4000), 1600f)
    assertTrue(learner.audioReady)
    val thresholdBefore = learner.audioThreshold
    val samplesBefore = learner.audioSamples

    // Clean match queues a pending trusted refinement at t=1 s.
    val decision = learner.observeAudioCandidate(
      audioPhrase(0.0, 20, 6000),
      1600f,
      nowNs = 1 * secNs,
    )
    assertTrue(decision.accepted)
    learner.noteAutoCount(setOf(Modality.AUDIO), 1 * secNs)

    // Manual -1 at t=2 s cancels the buffered exemplar and tightens audio.
    val changed = learner.notifyFalsePositive(2 * secNs, modalities = setOf(Modality.AUDIO))
    assertTrue(changed)
    assertTrue(
      "threshold should tighten 6%: before=$thresholdBefore after=${learner.audioThreshold}",
      learner.audioThreshold <= thresholdBefore * 0.941f,
    )
    // Flushing after the window must not apply the cancelled exemplar.
    assertEquals(0, learner.flushPending(10 * secNs, force = true))
    assertEquals(samplesBefore, learner.audioSamples)
  }

  @Test
  fun partialTemplateSerializationRoundTrip() {
    // Audio-only pattern.
    val audioLearner = AdaptivePatternLearner()
    audioLearner.observeAudioCandidate(audioPhrase(0.0, 20, 0), 1600f)
    audioLearner.observeAudioCandidate(audioPhrase(0.0, 20, 2000), 1600f)
    audioLearner.observeAudioCandidate(audioPhrase(0.0, 20, 4000), 1600f)
    assertTrue(audioLearner.audioReady)
    assertFalse(audioLearner.lipReady)
    val audioTpl = audioLearner.toTemplateV1("oww_v1")
    assertTrue(audioTpl != null)
    assertTrue(audioTpl!!.hasAudio)
    assertFalse(audioTpl.hasLip)
    assertTrue(audioTpl.autoLearned)
    assertEquals(3, audioTpl.sampleCountAudio)

    val json = TemplateSerializer.toJson(audioTpl)
    val parsed = TemplateSerializer.fromJson(json)
    assertTrue(parsed.hasAudio)
    assertFalse(parsed.hasLip)
    assertTrue(parsed.autoLearned)
    assertEquals(audioTpl.sampleCountAudio, parsed.sampleCountAudio)
    assertEquals(audioTpl.audioThresholdBal, parsed.audioThresholdBal, 1e-4f)
    val reloadedAudio = AdaptivePatternLearner()
    reloadedAudio.loadFromTemplate(parsed)
    assertTrue(reloadedAudio.audioReady)
    assertFalse(reloadedAudio.lipReady)
    assertTrue(
      reloadedAudio.observeAudioCandidate(audioPhrase(0.0, 20, 6000), 1600f).accepted,
    )

    // Lip-only pattern.
    val lipLearner = AdaptivePatternLearner()
    lipLearner.observeLipCandidate(lipPhrase(0.0, 30, 0), 1200f, 0.04f)
    lipLearner.observeLipCandidate(lipPhrase(0.0, 30, 2000), 1200f, 0.04f)
    lipLearner.observeLipCandidate(lipPhrase(0.0, 30, 4000), 1200f, 0.04f)
    assertTrue(lipLearner.lipReady)
    assertFalse(lipLearner.audioReady)
    val lipTpl = lipLearner.toTemplateV1("oww_v1")
    assertTrue(lipTpl != null)
    assertTrue(lipTpl!!.hasLip)
    assertFalse(lipTpl.hasAudio)
    val lipParsed = TemplateSerializer.fromJson(TemplateSerializer.toJson(lipTpl))
    assertTrue(lipParsed.hasLip)
    assertFalse(lipParsed.hasAudio)
    assertEquals(lipTpl.sampleCountLip, lipParsed.sampleCountLip)
    val reloadedLip = AdaptivePatternLearner()
    reloadedLip.loadFromTemplate(lipParsed)
    assertTrue(reloadedLip.lipReady)
    assertFalse(reloadedLip.audioReady)
    assertTrue(
      reloadedLip.observeLipCandidate(lipPhrase(0.0, 30, 6000), 1200f, 0.04f).accepted,
    )
  }
}

package expo.modules.tasbihdetector.matching

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Online self-learning audio + lip pattern engine (PLAN.md §12.4).
 *
 * Zero-calibration lifecycle per modality:
 *  - Cold start: collect candidate repetitions (up to [maxCandidates]) and
 *    lock a DBA template only when a mutually consistent cluster of
 *    [referenceReps] candidates exists (duration ratio 0.65–1.55 and DTW
 *    distance <= seed max). A single cough / twitch never poisons the template.
 *  - Locked: evaluate new repetitions against the template and queue trusted
 *    refinements (decaying EMA-DBA + Welford distance statistics) so patterns
 *    adapt to the user's real voice / lighting / mount over use.
 *  - Cross-modal teacher: a spoken count can label synchronized lip frames and
 *    vice versa; near-misses gently adapt the other modality instead of
 *    discarding the sample.
 *  - Negative feedback: [notifyFalsePositive] discards the buffered exemplar
 *    and tightens the triggering modality threshold.
 */
class AdaptivePatternLearner(
  audioFrameMs: Float = 80f,
  lipFrameMs: Float = 40f,
  private val referenceReps: Int = 3,
  private val maxCandidates: Int = 6,
  private val seedMaxDistAudio: Float = 0.36f,
  private val seedMaxDistLip: Float = 0.34f,
  private val undoWindowNs: Long = 5_000_000_000L,
) {
  data class Decision(
    val accepted: Boolean,
    val lockedNow: Boolean = false,
    val reason: String? = null,
    val distance: Float = Float.NaN,
    val refined: Boolean = false,
  )

  private data class Candidate(
    val vectors: List<TemplateBuilder.TimedVector>,
    val durationMs: Float,
    val meanMotion: Float = 0f,
  )

  private data class PendingRefinement(
    val modality: Modality,
    val vectors: List<FloatArray>,
    val durationMs: Float,
    val observedDistance: Float,
    val meanMotion: Float,
    val queuedAtNs: Long,
    val rescue: Boolean,
  )

  private data class CheckResult(
    val ok: Boolean,
    val reason: String?,
    val distance: Float,
  )

  var audioFrameMs: Float = audioFrameMs
    private set
  var lipFrameMs: Float = lipFrameMs
    private set

  private var _audioTemplate: Array<FloatArray>? = null
  private var _audioWeights: FloatArray = FloatArray(0)
  private var _lipTemplate: Array<FloatArray>? = null
  private var _lipWeights: FloatArray = FloatArray(0)

  val audioReady: Boolean get() = _audioTemplate != null
  val lipReady: Boolean get() = _lipTemplate != null

  var audioThreshold: Float = 0.30f
    private set
  var lipThreshold: Float = 0.30f
    private set

  var audioSamples: Int = 0
    private set
  var lipSamples: Int = 0
    private set

  var audioDistMean: Float = 0f
    private set
  var audioDistStd: Float = 0f
    private set
  var lipDistMean: Float = 0f
    private set
  var lipDistStd: Float = 0f
    private set

  var audioDurationMs: Float = 0f
    private set
  var lipDurationMs: Float = 0f
    private set
  var lipMeanMotion: Float = 0f
    private set

  val audioTemplate: Array<FloatArray>
    get() = _audioTemplate?.map { it.copyOf() }?.toTypedArray() ?: emptyArray()
  val lipTemplate: Array<FloatArray>
    get() = _lipTemplate?.map { it.copyOf() }?.toTypedArray() ?: emptyArray()
  val audioWeights: FloatArray
    get() = _audioWeights.copyOf()
  val lipWeights: FloatArray
    get() = _lipWeights.copyOf()

  val primaryDurationMs: Float
    get() = when {
      _audioTemplate != null && _lipTemplate != null && audioDurationMs > 0f && lipDurationMs > 0f ->
        (audioDurationMs + lipDurationMs) * 0.5f
      _audioTemplate != null && audioDurationMs > 0f -> audioDurationMs
      _lipTemplate != null && lipDurationMs > 0f -> lipDurationMs
      else -> 0f
    }

  private val audioCandidates = ArrayList<Candidate>()
  private val lipCandidates = ArrayList<Candidate>()
  private val pending = ArrayDeque<PendingRefinement>()

  private var audioM2 = 0f
  private var lipM2 = 0f
  private var lastAutoCountNs: Long = 0L
  private var lastAutoCountModalities: Set<Modality> = emptySet()
  private var lastQueuedModality: Modality? = null

  fun reset() {
    _audioTemplate = null
    _audioWeights = FloatArray(0)
    _lipTemplate = null
    _lipWeights = FloatArray(0)
    audioThreshold = 0.30f
    lipThreshold = 0.30f
    audioFrameMs = 80f
    lipFrameMs = 40f
    audioSamples = 0
    lipSamples = 0
    audioDistMean = 0f
    audioDistStd = 0f
    lipDistMean = 0f
    lipDistStd = 0f
    audioDurationMs = 0f
    lipDurationMs = 0f
    lipMeanMotion = 0f
    audioM2 = 0f
    lipM2 = 0f
    audioCandidates.clear()
    lipCandidates.clear()
    pending.clear()
    lastAutoCountNs = 0L
    lastAutoCountModalities = emptySet()
    lastQueuedModality = null
  }

  /** Load a full or partial (audio-only / lip-only) template from SQLite. */
  fun loadFromTemplate(tpl: TemplateSerializer.TemplateV1) {
    if (tpl.audioFrameMs > 0f) audioFrameMs = tpl.audioFrameMs
    if (tpl.lipFrameMs > 0f) lipFrameMs = tpl.lipFrameMs
    if (tpl.hasAudio) {
      val t = tpl.audioTemplate.map { it.copyOf() }.toTypedArray()
      _audioTemplate = t
      _audioWeights = normalizeWeights(tpl.audioWeights, t.size)
      audioDurationMs = if (tpl.audioDurationMs > 0f) tpl.audioDurationMs else tpl.durationMs
      if (audioDurationMs <= 0f) audioDurationMs = t.size * audioFrameMs
      audioThreshold = (if (tpl.audioThresholdBal > 0f) tpl.audioThresholdBal else 0.30f)
        .coerceIn(0.10f, 0.52f)
      audioSamples = if (tpl.sampleCountAudio > 0) tpl.sampleCountAudio else 4
      audioDistMean = if (tpl.audioDistMean > 0f) {
        tpl.audioDistMean
      } else if (tpl.selfDistanceAudio > 0f) {
        tpl.selfDistanceAudio
      } else {
        audioThreshold / 1.65f
      }
      audioDistStd = if (tpl.audioDistStd > 0f) {
        tpl.audioDistStd
      } else {
        max((audioThreshold - audioDistMean) / 2.2f, 0.02f)
      }
      audioM2 = audioDistStd * audioDistStd * audioSamples
    }
    if (tpl.hasLip) {
      val t = tpl.lipTemplate.map { it.copyOf() }.toTypedArray()
      _lipTemplate = t
      _lipWeights = normalizeWeights(tpl.lipWeights, t.size)
      lipDurationMs = if (tpl.lipDurationMs > 0f) tpl.lipDurationMs else tpl.durationMs
      if (lipDurationMs <= 0f) lipDurationMs = t.size * lipFrameMs
      lipThreshold = (if (tpl.lipThresholdBal > 0f) tpl.lipThresholdBal else 0.30f)
        .coerceIn(0.10f, 0.52f)
      lipSamples = if (tpl.sampleCountLip > 0) tpl.sampleCountLip else 4
      lipDistMean = if (tpl.lipDistMean > 0f) {
        tpl.lipDistMean
      } else if (tpl.selfDistanceLip > 0f) {
        tpl.selfDistanceLip
      } else {
        lipThreshold / 1.65f
      }
      lipDistStd = if (tpl.lipDistStd > 0f) {
        tpl.lipDistStd
      } else {
        max((lipThreshold - lipDistMean) / 2.2f, 0.02f)
      }
      lipM2 = lipDistStd * lipDistStd * lipSamples
      lipMeanMotion = tpl.lipMeanMotion.coerceAtLeast(0f)
    }
    audioCandidates.clear()
    lipCandidates.clear()
  }

  /**
   * Observe one voice utterance. Before lock, seeds the outlier-resistant
   * cluster; after lock, verifies duration + DTW and queues a trusted
   * refinement when the match is high-confidence.
   */
  fun observeAudioCandidate(
    frames: List<TemplateBuilder.TimedVector>,
    durationMs: Float,
    nowNs: Long = 0L,
  ): Decision {
    val valid = frames.filter { it.vector.isNotEmpty() }
    if (valid.size < 2) return Decision(accepted = true, distance = Float.NaN)
    val vectors = valid.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.vector.copyOf(), it.motionRms)
    }
    val effectiveDur = effectiveDuration(vectors, durationMs, audioFrameMs)
    val tpl = _audioTemplate
    if (tpl == null) {
      audioCandidates.add(Candidate(vectors, effectiveDur))
      while (audioCandidates.size > maxCandidates) audioCandidates.removeAt(0)
      val locked = tryLockAudio()
      return Decision(accepted = true, lockedNow = locked, distance = 0f)
    }
    val check = checkDurationAndDistance(
      tpl,
      vectors.map { it.vector },
      effectiveDur,
      audioDurationMs,
      audioFrameMs,
      normalizeL2 = true,
    )
    if (!check.ok) return Decision(accepted = false, reason = check.reason, distance = check.distance)
    if (check.distance > audioThreshold) {
      return Decision(accepted = false, reason = "phrase_mismatch", distance = check.distance)
    }
    val refined = maybeRefineOnMatch(
      Modality.AUDIO,
      vectors.map { it.vector },
      effectiveDur,
      check.distance,
      0f,
      nowNs,
    )
    return Decision(accepted = true, distance = check.distance, refined = refined)
  }

  /** Observe one silent lip burst candidate. */
  fun observeLipCandidate(
    frames: List<TemplateBuilder.TimedVector>,
    durationMs: Float,
    meanMotion: Float = 0f,
    nowNs: Long = 0L,
  ): Decision {
    val valid = frames.filter { it.vector.isNotEmpty() }
    if (valid.size < 2) return Decision(accepted = true, distance = Float.NaN)
    val vectors = valid.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.vector.copyOf(), it.motionRms)
    }
    val effectiveDur = effectiveDuration(vectors, durationMs, lipFrameMs)
    val tpl = _lipTemplate
    if (tpl == null) {
      lipCandidates.add(Candidate(vectors, effectiveDur, meanMotion))
      while (lipCandidates.size > maxCandidates) lipCandidates.removeAt(0)
      val locked = tryLockLip()
      return Decision(accepted = true, lockedNow = locked, distance = 0f)
    }
    val check = checkDurationAndDistance(
      tpl,
      vectors.map { it.vector },
      effectiveDur,
      lipDurationMs,
      lipFrameMs,
      normalizeL2 = false,
    )
    if (!check.ok) return Decision(accepted = false, reason = check.reason, distance = check.distance)
    if (check.distance > lipThreshold) {
      return Decision(accepted = false, reason = "phrase_mismatch", distance = check.distance)
    }
    val refined = maybeRefineOnMatch(
      Modality.LIP,
      vectors.map { it.vector },
      effectiveDur,
      check.distance,
      meanMotion,
      nowNs,
    )
    return Decision(accepted = true, distance = check.distance, refined = refined)
  }

  /**
   * Cross-modal teacher: a trusted spoken count labels synchronized lip frames.
   * Seeds the lip cluster before lock; afterwards refines on a good match and
   * gently rescues a narrow miss (up to 1.4× lip threshold).
   */
  fun observeLipTeacher(
    frames: List<TemplateBuilder.TimedVector>,
    durationMs: Float,
    meanMotion: Float = 0f,
    nowNs: Long = 0L,
  ): Decision {
    val valid = frames.filter { it.vector.isNotEmpty() }
    if (valid.size < 2) return Decision(accepted = false, reason = "too_few_frames")
    val vectors = valid.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.vector.copyOf(), it.motionRms)
    }
    val effectiveDur = effectiveDuration(vectors, durationMs, lipFrameMs)
    val tpl = _lipTemplate
    if (tpl == null) {
      lipCandidates.add(Candidate(vectors, effectiveDur, meanMotion))
      while (lipCandidates.size > maxCandidates) lipCandidates.removeAt(0)
      val locked = tryLockLip()
      return Decision(accepted = true, lockedNow = locked, distance = 0f)
    }
    val check = checkDurationAndDistance(
      tpl,
      vectors.map { it.vector },
      effectiveDur,
      lipDurationMs,
      lipFrameMs,
      normalizeL2 = false,
    )
    if (!check.ok) return Decision(accepted = false, reason = check.reason, distance = check.distance)
    if (check.distance <= lipThreshold) {
      val refined = maybeRefineOnMatch(
        Modality.LIP,
        vectors.map { it.vector },
        effectiveDur,
        check.distance,
        meanMotion,
        nowNs,
      )
      return Decision(accepted = true, distance = check.distance, refined = refined)
    }
    if (check.distance <= lipThreshold * 1.40f) {
      val refined = queueRefinement(
        Modality.LIP,
        vectors.map { it.vector },
        effectiveDur,
        check.distance,
        meanMotion,
        nowNs,
        rescue = true,
      )
      return Decision(accepted = true, distance = check.distance, refined = refined)
    }
    return Decision(accepted = false, reason = "phrase_mismatch", distance = check.distance)
  }

  /**
   * Symmetric near-miss rescue: a high-confidence lip count whose VAD speech
   * narrowly missed the audio threshold gently adapts the audio pattern.
   */
  fun rescueAudio(
    frames: List<TemplateBuilder.TimedVector>,
    durationMs: Float,
    observedDistance: Float,
    nowNs: Long = 0L,
  ): Boolean {
    val tpl = _audioTemplate ?: return false
    val valid = frames.filter { it.vector.isNotEmpty() }
    if (valid.size < 2) return false
    if (!observedDistance.isFinite() || observedDistance <= 0f) return false
    if (observedDistance > audioThreshold * 1.35f) return false
    val vectors = valid.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.vector.copyOf(), it.motionRms)
    }
    val effectiveDur = effectiveDuration(vectors, durationMs, audioFrameMs)
    return queueRefinement(
      Modality.AUDIO,
      vectors.map { it.vector },
      effectiveDur,
      observedDistance,
      0f,
      nowNs,
      rescue = true,
    )
  }

  /** Queue (or immediately apply when [nowNs] is 0) a trusted refinement. */
  fun queueRefinement(
    modality: Modality,
    vectors: List<FloatArray>,
    durationMs: Float,
    observedDistance: Float,
    meanMotion: Float = 0f,
    nowNs: Long = 0L,
    rescue: Boolean = false,
  ): Boolean {
    val ready = if (modality == Modality.AUDIO) _audioTemplate != null else _lipTemplate != null
    if (!ready || vectors.isEmpty()) return false
    val item = PendingRefinement(
      modality = modality,
      vectors = vectors.map { it.copyOf() },
      durationMs = durationMs,
      observedDistance = observedDistance,
      meanMotion = meanMotion,
      queuedAtNs = nowNs,
      rescue = rescue,
    )
    lastQueuedModality = modality
    if (nowNs == 0L) return applyRefinement(item)
    pending.addLast(item)
    return true
  }

  /** Apply pending refinements older than the 5 s undo window. */
  fun flushPending(nowNs: Long, force: Boolean = false): Int {
    if (pending.isEmpty()) return 0
    var applied = 0
    val iterator = pending.iterator()
    while (iterator.hasNext()) {
      val item = iterator.next()
      if (force || nowNs - item.queuedAtNs >= undoWindowNs) {
        iterator.remove()
        if (applyRefinement(item)) applied++
      }
    }
    return applied
  }

  /** Record the modality(ies) of the most recent automatic count. */
  fun noteAutoCount(modalities: Set<Modality>, nowNs: Long) {
    lastAutoCountNs = nowNs
    lastAutoCountModalities = modalities
  }

  /**
   * Manual -1 undo feedback: if within the 5 s window, discard the newest
   * buffered exemplar and tighten the triggering modality threshold.
   */
  fun notifyFalsePositive(
    nowNs: Long,
    modalities: Set<Modality>? = null,
    windowNs: Long = undoWindowNs,
  ): Boolean {
    val recentPendingIdx = pending.indexOfLast { nowNs - it.queuedAtNs in 0..windowNs }
    val recentCount = lastAutoCountNs != 0L && nowNs - lastAutoCountNs in 0..windowNs
    if (recentPendingIdx < 0 && !recentCount) return false
    var removedModality: Modality? = null
    if (recentPendingIdx >= 0) {
      removedModality = pending.removeAt(recentPendingIdx).modality
    }
    val targets = when {
      modalities != null && modalities.isNotEmpty() -> modalities
      lastAutoCountModalities.isNotEmpty() -> lastAutoCountModalities
      removedModality != null -> setOf(removedModality)
      lastQueuedModality != null -> setOf(lastQueuedModality!!)
      else -> emptySet()
    }
    var changed = false
    for (m in targets) {
      if (m == Modality.AUDIO && _audioTemplate != null) {
        audioThreshold = (audioThreshold * 0.94f).coerceAtLeast(AUDIO_FLOOR)
        changed = true
      } else if (m == Modality.LIP && _lipTemplate != null) {
        lipThreshold = (lipThreshold * 0.94f).coerceAtLeast(LIP_FLOOR)
        changed = true
      }
    }
    return changed
  }

  /** Serialize current learned state (full or partial) for SQLite. */
  fun toTemplateV1(extractorId: String): TemplateSerializer.TemplateV1? {
    if (!audioReady && !lipReady) return null
    val aT = audioTemplate
    val lT = lipTemplate
    val duration = primaryDurationMs.takeIf { it > 0f } ?: 650f
    return TemplateSerializer.TemplateV1(
      version = 1,
      extractorId = extractorId,
      durationMs = duration,
      audioFrameMs = audioFrameMs,
      lipFrameMs = lipFrameMs,
      audioDim = aT.firstOrNull()?.size ?: 0,
      lipDim = lT.firstOrNull()?.size ?: 0,
      audioTemplate = aT,
      audioWeights = if (audioReady) audioWeights else FloatArray(0),
      audioThresholdBal = if (audioReady) audioThreshold else 0f,
      lipTemplate = lT,
      lipWeights = if (lipReady) lipWeights else FloatArray(0),
      lipThresholdBal = if (lipReady) lipThreshold else 0f,
      lipMeanMotion = lipMeanMotion,
      selfDistanceAudio = if (audioReady) audioDistMean else 0f,
      selfDistanceLip = if (lipReady) lipDistMean else 0f,
      sampleCountAudio = if (audioReady) audioSamples else 0,
      sampleCountLip = if (lipReady) lipSamples else 0,
      audioDistMean = if (audioReady) audioDistMean else 0f,
      audioDistStd = if (audioReady) audioDistStd else 0f,
      lipDistMean = if (lipReady) lipDistMean else 0f,
      lipDistStd = if (lipReady) lipDistStd else 0f,
      autoLearned = true,
      audioDurationMs = if (audioReady) audioDurationMs else 0f,
      lipDurationMs = if (lipReady) lipDurationMs else 0f,
    )
  }

  // ------------------------------------------------------------ internals

  private fun maybeRefineOnMatch(
    modality: Modality,
    vectors: List<FloatArray>,
    durationMs: Float,
    distance: Float,
    meanMotion: Float,
    nowNs: Long,
  ): Boolean {
    val threshold = if (modality == Modality.AUDIO) audioThreshold else lipThreshold
    if (!distance.isFinite() || distance > threshold * 0.80f) return false
    return queueRefinement(modality, vectors, durationMs, distance, meanMotion, nowNs, rescue = false)
  }

  private fun applyRefinement(item: PendingRefinement): Boolean =
    if (item.modality == Modality.AUDIO) refineAudio(item) else refineLip(item)

  private fun refineAudio(item: PendingRefinement): Boolean {
    val old = _audioTemplate ?: return false
    if (item.vectors.isEmpty()) return false
    val n = audioSamples.coerceAtLeast(0)
    val baseBeta = max(0.05f, 1f / (n + 2))
    val beta = if (item.rescue) baseBeta * 0.5f else baseBeta
    val updated = TemplateBuilder.blendTemplate(old, item.vectors, beta, normalizeL2 = true)
    _audioTemplate = updated
    val observed = if (item.observedDistance.isFinite()) {
      item.observedDistance
    } else {
      TemplateBuilder.normalizedDtwDistance(old.toList(), item.vectors, true)
    }
    audioSamples = n + 1
    val delta = observed - audioDistMean
    audioDistMean += delta / audioSamples
    val delta2 = observed - audioDistMean
    audioM2 += delta * delta2
    audioDistStd = sqrt(audioM2 / audioSamples)
    var next = (audioDistMean + 2.2f * audioDistStd).coerceIn(AUDIO_MIN, AUDIO_MAX)
    if (item.rescue) {
      next = max(next, (observed * 1.08f).coerceIn(AUDIO_MIN, AUDIO_MAX))
    }
    audioThreshold = next
    if (item.durationMs > 0f) {
      audioDurationMs = if (audioDurationMs > 0f) {
        0.85f * audioDurationMs + 0.15f * item.durationMs
      } else {
        item.durationMs
      }
    }
    return true
  }

  private fun refineLip(item: PendingRefinement): Boolean {
    val old = _lipTemplate ?: return false
    if (item.vectors.isEmpty()) return false
    val n = lipSamples.coerceAtLeast(0)
    val baseBeta = max(0.05f, 1f / (n + 2))
    val beta = if (item.rescue) baseBeta * 0.6f else baseBeta
    val updated = TemplateBuilder.blendTemplate(old, item.vectors, beta, normalizeL2 = false)
    _lipTemplate = updated
    val observed = if (item.observedDistance.isFinite()) {
      item.observedDistance
    } else {
      TemplateBuilder.normalizedDtwDistance(old.toList(), item.vectors, false)
    }
    lipSamples = n + 1
    val delta = observed - lipDistMean
    lipDistMean += delta / lipSamples
    val delta2 = observed - lipDistMean
    lipM2 += delta * delta2
    lipDistStd = sqrt(lipM2 / lipSamples)
    var next = (lipDistMean + 2.2f * lipDistStd).coerceIn(LIP_MIN, LIP_MAX)
    if (item.rescue) {
      next = max(next, (observed * 1.08f).coerceIn(LIP_MIN, LIP_MAX))
    }
    lipThreshold = next
    if (item.durationMs > 0f) {
      lipDurationMs = if (lipDurationMs > 0f) {
        0.85f * lipDurationMs + 0.15f * item.durationMs
      } else {
        item.durationMs
      }
    }
    if (item.meanMotion > 0f && item.meanMotion.isFinite()) {
      lipMeanMotion = if (lipMeanMotion > 0f) {
        0.85f * lipMeanMotion + 0.15f * item.meanMotion
      } else {
        item.meanMotion
      }
    }
    return true
  }

  private fun tryLockAudio(): Boolean {
    val cluster = findBestCluster(audioCandidates, normalizeL2 = true, maxSeed = seedMaxDistAudio)
      ?: return false
    val ref = TemplateBuilder.buildAdaptiveReference(
      cluster.map { it.vectors },
      normalizeL2 = true,
      thresholdMin = AUDIO_MIN,
      thresholdMax = AUDIO_MAX,
    ) ?: return false
    _audioTemplate = ref.template
    _audioWeights = ref.weights
    val durations = cluster.map { it.durationMs }.filter { it > 0f }
    audioDurationMs = median(durations.ifEmpty { listOf(ref.template.size * audioFrameMs) })
    audioSamples = cluster.size
    val distances = cluster.map {
      TemplateBuilder.normalizedDtwDistance(ref.template.toList(), it.vectors.map { v -> v.vector }, true)
    }
    val mean = distances.sum() / distances.size
    var sumSq = 0f
    for (d in distances) {
      val diff = d - mean
      sumSq += diff * diff
    }
    audioDistMean = mean
    audioM2 = sumSq
    audioDistStd = sqrt(sumSq / distances.size)
    audioThreshold = (mean + 2.2f * audioDistStd).coerceIn(AUDIO_MIN, AUDIO_MAX)
    audioCandidates.clear()
    return true
  }

  private fun tryLockLip(): Boolean {
    val cluster = findBestCluster(lipCandidates, normalizeL2 = false, maxSeed = seedMaxDistLip)
      ?: return false
    val ref = TemplateBuilder.buildAdaptiveReference(
      cluster.map { it.vectors },
      normalizeL2 = false,
      thresholdMin = LIP_MIN,
      thresholdMax = LIP_MAX,
    ) ?: return false
    _lipTemplate = ref.template
    _lipWeights = ref.weights
    val durations = cluster.map { it.durationMs }.filter { it > 0f }
    lipDurationMs = median(durations.ifEmpty { listOf(ref.template.size * lipFrameMs) })
    lipSamples = cluster.size
    val distances = cluster.map {
      TemplateBuilder.normalizedDtwDistance(ref.template.toList(), it.vectors.map { v -> v.vector }, false)
    }
    val mean = distances.sum() / distances.size
    var sumSq = 0f
    for (d in distances) {
      val diff = d - mean
      sumSq += diff * diff
    }
    lipDistMean = mean
    lipM2 = sumSq
    lipDistStd = sqrt(sumSq / distances.size)
    lipThreshold = (mean + 2.2f * lipDistStd).coerceIn(LIP_MIN, LIP_MAX)
    val motions = cluster.map { it.meanMotion }.filter { it > 0f && it.isFinite() }
    if (motions.isNotEmpty()) lipMeanMotion = motions.average().toFloat()
    lipCandidates.clear()
    return true
  }

  private fun findBestCluster(
    candidates: List<Candidate>,
    normalizeL2: Boolean,
    maxSeed: Float,
  ): List<Candidate>? {
    if (candidates.size < referenceReps) return null
    var best: List<Candidate>? = null
    var bestMean = Float.MAX_VALUE
    for (i in candidates.indices) {
      val cluster = ArrayList<Candidate>()
      cluster.add(candidates[i])
      for (j in candidates.indices) {
        if (j == i) continue
        val cand = candidates[j]
        if (cluster.all { consistent(it, cand, normalizeL2, maxSeed) }) {
          cluster.add(cand)
        }
      }
      if (cluster.size < referenceReps) continue
      var sum = 0f
      var count = 0
      for (a in cluster.indices) {
        for (b in a + 1 until cluster.size) {
          sum += TemplateBuilder.normalizedDtwDistance(
            cluster[a].vectors.map { it.vector },
            cluster[b].vectors.map { it.vector },
            normalizeL2,
          )
          count++
        }
      }
      val mean = if (count > 0) sum / count else 0f
      if (best == null ||
        cluster.size > best.size ||
        (cluster.size == best.size && mean < bestMean)
      ) {
        best = cluster
        bestMean = mean
      }
    }
    return best
  }

  private fun consistent(
    a: Candidate,
    b: Candidate,
    normalizeL2: Boolean,
    maxSeed: Float,
  ): Boolean {
    val durA = a.durationMs.coerceAtLeast(1f)
    val durB = b.durationMs.coerceAtLeast(1f)
    val ratio = durA / durB
    if (ratio < 0.65f || ratio > 1.55f) return false
    val dist = TemplateBuilder.normalizedDtwDistance(
      a.vectors.map { it.vector },
      b.vectors.map { it.vector },
      normalizeL2,
    )
    return dist <= maxSeed
  }

  private fun checkDurationAndDistance(
    template: Array<FloatArray>,
    rep: List<FloatArray>,
    durationMs: Float,
    templateDurationMs: Float,
    frameMs: Float,
    normalizeL2: Boolean,
  ): CheckResult {
    val baseDur = if (templateDurationMs > 0f) templateDurationMs else template.size * frameMs
    val ratio = durationMs / baseDur.coerceAtLeast(1f)
    if (ratio < 0.65f || ratio > 1.55f) {
      return CheckResult(false, "phrase_duration", Float.NaN)
    }
    val dist = TemplateBuilder.normalizedDtwDistance(template.toList(), rep, normalizeL2)
    return CheckResult(true, null, dist)
  }

  private fun effectiveDuration(
    vectors: List<TemplateBuilder.TimedVector>,
    providedMs: Float,
    frameMs: Float,
  ): Float {
    if (vectors.size > 1) {
      val first = vectors.first().timestampNs
      val last = vectors.last().timestampNs
      if (last > first) {
        val span = (last - first) / 1_000_000.0f + frameMs
        if (span > 0f) return span
      }
    }
    return if (providedMs > 0f) providedMs else vectors.size * frameMs
  }

  private fun normalizeWeights(weights: FloatArray, frames: Int): FloatArray {
    if (weights.size == frames && frames > 0) return weights.copyOf()
    return FloatArray(frames) { 1f }
  }

  private fun median(values: List<Float>): Float {
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else 0.5f * (sorted[mid - 1] + sorted[mid])
  }

  companion object {
    const val AUDIO_MIN = 0.18f
    const val AUDIO_MAX = 0.46f
    const val LIP_MIN = 0.16f
    const val LIP_MAX = 0.46f
    // Negative feedback (manual -1) may tighten below the seed floor, but not
    // into pure-noise territory.
    const val AUDIO_FLOOR = 0.12f
    const val LIP_FLOOR = 0.10f
  }
}

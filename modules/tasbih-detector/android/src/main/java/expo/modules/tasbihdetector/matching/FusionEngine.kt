package expo.modules.tasbihdetector.matching

import java.util.UUID
import kotlin.math.max

enum class FusionMode { AUTO, MIC_ONLY, LIP_ONLY }
enum class Modality { AUDIO, LIP }
enum class CountSource(val wire: String) {
  AUDIO("audio"),
  LIP("lip"),
  AUDIO_PLUS_LIP("audio+lip");
}

data class FusionMatch(
  val modality: Modality,
  val startNs: Long,
  val endNs: Long,
  val confidence: Float,
  val durationMs: Float,
  /** Mean visual quality Q_v across the match span (audio matches). */
  val meanVisualQuality: Float = 0f,
  /** Peak lipMotionRms across the match span (audio matches). */
  val maxLipMotionRms: Float = Float.MAX_VALUE,
)

sealed class FusionResult {
  data class Counted(
    val eventId: String,
    val source: CountSource,
    val confidence: Float,
    val timestampMs: Long,
    val durationMs: Float,
  ) : FusionResult()

  data class Confirmed(
    val eventId: String,
    val source: String = "audio+lip",
    val confidence: Float,
  ) : FusionResult()

  data class Vetoed(val reason: String) : FusionResult()
}

/**
 * Audio-visual fusion state machine (PLAN.md §4.5). All timestamps are on the
 * shared monotonic clock in nanoseconds.
 */
class FusionEngine(
  mode: FusionMode = FusionMode.AUTO,
  durationMs: Float = 1000f,
  templateMeanMotion: Float = 0f,
  private val clockNs: () -> Long = { System.nanoTime() },
) {
  data class CountedEvent(
    var eventId: String,
    var source: CountSource,
    val startNs: Long,
    val endNs: Long,
    var confidence: Float,
    val timestampMs: Long,
    val durationMs: Float,
  )

  data class StoredMatch(
    val eventId: String,
    var source: CountSource,
    val startNs: Long,
    val endNs: Long,
    var confidence: Float,
    val timestampMs: Long,
    val durationMs: Float,
  )

  var mode: FusionMode = mode
    private set
  var durationMs: Float = durationMs
    private set
  var templateMeanMotion: Float = templateMeanMotion
    private set

  var count: Int = 0
    private set
  var lastVetoReason: String? = null
    private set
  var lastCountEndNs: Long = Long.MIN_VALUE
    private set

  @Volatile
  private var audioMutedUntilNs: Long = Long.MIN_VALUE
  private val recentEvents = ArrayList<StoredMatch>()
  private val confirmedEvents = ArrayList<StoredMatch>()
  private var latestMatchEndNs: Long = 0L

  fun setMode(newMode: FusionMode) {
    mode = newMode
  }

  fun setTemplate(l0Ms: Float, meanMotion: Float) {
    durationMs = l0Ms
    templateMeanMotion = meanMotion
  }

  fun reset() {
    count = 0
    lastVetoReason = null
    lastCountEndNs = Long.MIN_VALUE
    audioMutedUntilNs = Long.MIN_VALUE
    recentEvents.clear()
    confirmedEvents.clear()
    latestMatchEndNs = 0L
  }

  /** Mute audio matches for [durationMs] from the current clock. */
  fun muteAudioFor(durationMs: Long) {
    muteAudioFor(durationMs, clockNs())
  }

  fun muteAudioFor(durationMs: Long, nowNs: Long) {
    audioMutedUntilNs = nowNs + durationMs * 1_000_000L
  }

  fun isAudioMuted(nowNs: Long = clockNs()): Boolean = nowNs <= audioMutedUntilNs

  fun onMatch(match: FusionMatch): List<FusionResult> {
    latestMatchEndNs = max(latestMatchEndNs, match.endNs)
    pruneOldEvents(match.endNs)

    // Mode gating: ignore modality that is disabled.
    if (match.modality == Modality.AUDIO && mode == FusionMode.LIP_ONLY) return emptyList()
    if (match.modality == Modality.LIP && mode == FusionMode.MIC_ONLY) return emptyList()

    // 1. Self-chime / self-TTS mute window (lip matcher stays active).
    if (match.modality == Modality.AUDIO && match.endNs <= audioMutedUntilNs) {
      lastVetoReason = "self_mute"
      return emptyList()
    }

    // 2. Cross-modal merge (deduplication) with an overlapping counted event.
    val mergeTailNs = (max(350f, 0.45f * durationMs) * 1_000_000.0).toLong()
    val mergeHeadNs = (150.0 * 1_000_000.0).toLong()

    val otherSource = when (match.modality) {
      Modality.AUDIO -> CountSource.LIP
      Modality.LIP -> CountSource.AUDIO
    }
    val alreadyFusedSource = CountSource.AUDIO_PLUS_LIP

    val otherEvent = recentEvents.firstOrNull { ev ->
      ev.source == otherSource &&
        match.startNs <= ev.endNs + mergeTailNs &&
        match.endNs >= ev.startNs - mergeHeadNs
    }
    if (otherEvent != null) {
      otherEvent.source = alreadyFusedSource
      otherEvent.confidence = max(otherEvent.confidence, match.confidence)
      return listOf(FusionResult.Confirmed(otherEvent.eventId, "audio+lip", otherEvent.confidence))
    }

    // Already-fused event: absorb silently without re-emitting or double counting.
    val fusedEvent = recentEvents.firstOrNull { ev ->
      ev.source == alreadyFusedSource &&
        match.startNs <= ev.endNs + mergeTailNs &&
        match.endNs >= ev.startNs - mergeHeadNs
    }
    if (fusedEvent != null) {
      return emptyList()
    }

    // 3. Still-lips anti-radio veto (AUTO audio only).
    if (match.modality == Modality.AUDIO && mode == FusionMode.AUTO) {
      val qOk = match.meanVisualQuality >= 0.70f
      val motionFloor = max(0.010f, 0.18f * templateMeanMotion)
      val stillLips = match.maxLipMotionRms < motionFloor
      if (qOk && stillLips) {
        lastVetoReason = "veto_still_lips"
        return listOf(FusionResult.Vetoed("veto_still_lips"))
      }
    }

    // 4. Refractory guard.
    if (lastCountEndNs != Long.MIN_VALUE) {
      val deltaMs = (match.endNs - lastCountEndNs) / 1_000_000.0
      if (deltaMs < 0.55 * durationMs) {
        lastVetoReason = "refractory"
        return emptyList()
      }
    }

    // 5 / 6. Valid audible or silent lip count.
    val source = when (match.modality) {
      Modality.AUDIO -> CountSource.AUDIO
      Modality.LIP -> CountSource.LIP
    }
    val id = UUID.randomUUID().toString()
    val event = StoredMatch(
      eventId = id,
      source = source,
      startNs = match.startNs,
      endNs = match.endNs,
      confidence = match.confidence,
      timestampMs = match.endNs / 1_000_000L,
      durationMs = match.durationMs,
    )
    recentEvents.add(event)
    confirmedEvents.add(event)
    count++
    lastCountEndNs = match.endNs
    lastVetoReason = null
    return listOf(
      FusionResult.Counted(
        eventId = id,
        source = source,
        confidence = match.confidence,
        timestampMs = event.timestampMs,
        durationMs = match.durationMs,
      )
    )
  }

  /** Snapshot of counted/fused events (newest last). */
  fun events(): List<StoredMatch> = confirmedEvents.map { it.copy() }

  private fun StoredMatch.copy() = StoredMatch(
    eventId, source, startNs, endNs, confidence, timestampMs, durationMs
  )

  private fun pruneOldEvents(nowNs: Long) {
    val cutoff = nowNs - 15_000L * 1_000_000L
    recentEvents.removeAll { it.endNs < cutoff }
  }

}

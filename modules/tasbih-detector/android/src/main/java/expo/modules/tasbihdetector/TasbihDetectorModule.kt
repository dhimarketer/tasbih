package expo.modules.tasbihdetector

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.tasbihdetector.audio.AudioCaptureController
import expo.modules.tasbihdetector.audio.AudioFeatureExtractor
import expo.modules.tasbihdetector.audio.AudioFeatureFrame
import expo.modules.tasbihdetector.audio.BiquadHighPassFilter
import expo.modules.tasbihdetector.audio.MfccCmvnFeatureExtractor
import expo.modules.tasbihdetector.audio.OpenWakeWordEmbeddingExtractor
import expo.modules.tasbihdetector.audio.SileroVadEngine
import expo.modules.tasbihdetector.audio.VoiceUtteranceCounter
import expo.modules.tasbihdetector.camera.HeadlessCameraController
import expo.modules.tasbihdetector.camera.LipArtifactFilter
import expo.modules.tasbihdetector.camera.LipLandmarkExtractor
import expo.modules.tasbihdetector.camera.LipUtteranceCounter
import expo.modules.tasbihdetector.feedback.MilestoneAnnouncer
import expo.modules.tasbihdetector.matching.AdaptivePatternLearner
import expo.modules.tasbihdetector.matching.CountSource
import expo.modules.tasbihdetector.matching.FusionEngine
import expo.modules.tasbihdetector.matching.FusionMatch
import expo.modules.tasbihdetector.matching.FusionMode
import expo.modules.tasbihdetector.matching.FusionResult
import expo.modules.tasbihdetector.matching.Modality
import expo.modules.tasbihdetector.matching.SubsequenceDtwMatcher
import expo.modules.tasbihdetector.matching.TemplateBuilder
import expo.modules.tasbihdetector.matching.TemplateSerializer
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import kotlin.math.max
import kotlin.math.sqrt

class TasbihDetectorModule : Module() {
  private val context: Context
    get() = appContext.reactContext ?: error("React context is unavailable")

  private val audioDspExecutor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "tasbih-audio-dsp")
  }
  private val fusionExecutor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "tasbih-fusion")
  }

  private var announcer: MilestoneAnnouncer? = null

  // ---- Session state (owned by fusionExecutor) ----
  private var running = false
  private var tasbihId = ""
  private var modeStr = "auto"
  private var sensitivityStr = "balanced"
  private var diagnosticsEnabled = false
  private var useNoiseSuppressor = false
  private var template: TemplateSerializer.TemplateV1? = null
  private var fusionEngine: FusionEngine? = null
  private var lipExtractor: LipLandmarkExtractor? = null
  private var artifactFilter: LipArtifactFilter? = null
  private var audioMatcher: SubsequenceDtwMatcher? = null
  private var lipMatcher: SubsequenceDtwMatcher? = null
  private var voiceCounter: VoiceUtteranceCounter? = null
  private var lipCounter: LipUtteranceCounter? = null
  private var learner: AdaptivePatternLearner? = null
  private var templateExtractorId: String = "oww_v1"
  private var templateDirty = false
  private var refinementsSinceEmit = 0
  private var lastTemplateEmitNs = 0L
  private var lastAutoCountNs = 0L
  private var lastAutoCountModalities: Set<Modality> = emptySet()
  private var lastAudioDistNs = 0L
  private var lastLipDistNs = 0L

  // Audio DSP state (owned by audioDspExecutor)
  @Volatile
  private var vadEngine: SileroVadEngine? = null
  @Volatile
  private var featureExtractor: AudioFeatureExtractor? = null
  @Volatile
  private var highPassFilter: BiquadHighPassFilter? = null

  private var audioCapture: AudioCaptureController? = null
  private var cameraController: HeadlessCameraController? = null

  // Shared histories / diagnostics (owned by fusionExecutor)
  private val audioFrameHistory = ArrayDeque<AudioFeatureFrame>()
  private val vadHistory = ArrayDeque<VadSample>()
  private val lipHistory = ArrayDeque<LipSample>()

  private data class VadSample(val timestampNs: Long, val prob: Float)
  private data class LipSample(
    val timestampNs: Long,
    val frame: LipLandmarkExtractor.LipFeatureFrame,
    val quality: Float,
  )

  private var currentAudioThreshold = 0.3f
  private var currentLipThreshold = 0.3f

  private var lastVisualQuality = 0f
  private var lastAudioQuality = 0f
  private var lastLipMotion = 0f
  private var lastYaw = 0f
  private var lastPitch = 0f
  private var lastLuma = 0f
  private var lastLowLight = false
  private var lastPoseOk = false
  private var lastFaceSeenNs = 0L
  private var awayStartNs = 0L
  private var lastAudioDist = 0f
  private var lastLipDist = 0f
  private var lastStatusEmitMs = 0L
  private var lastStatusKey = ""
  private var lastDiagEmitMs = 0L
  private var lastVetoReason: String? = null
  private var lastCameraError: String? = null
  // Span of the most recent spoken utterance rejected by the auto phrase-pattern
  // matcher, used to suppress a simultaneous lip count in uncalibrated AUTO.
  private var lastPhraseMismatchStartNs = 0L
  private var lastPhraseMismatchEndNs = 0L

  // ---- Enrollment state (owned by fusionExecutor) ----
  private var alignmentActive = false
  private var enrollmentActive = false
  private var enrollmentRecording = false
  private var enrollmentTargetReps = 4
  private var enrollmentRepsAudio = ArrayList<List<TemplateBuilder.TimedVector>>()
  private var enrollmentRepsLip = ArrayList<List<TemplateBuilder.TimedVector>>()
  private val enrollBufferedAudio = ArrayDeque<TemplateBuilder.TimedVector>()
  private val enrollBufferedLip = ArrayDeque<EnrollLipSample>()
  private data class EnrollLipSample(
    val timestampNs: Long,
    val features: FloatArray,
    val motionRms: Float,
  )
  private var enrollAlignReadySinceNs = 0L
  private var enrollLipsReady = false
  private var enrollVoiceRunStartNs = 0L
  private var enrollVoiceRunCount = 0
  private var enrollActiveRep = false
  private var enrollRepStartNs = 0L
  private var enrollLastSpeechNs = 0L
  private var enrollSilenceRunCount = 0
  private var lastEnrollProgressEmitMs = 0L
  private var lastVadProbNow = 0f
  private var lastEnrollErrorMessage: String? = null
  private var lastEnrollErrorUntilMs = 0L

  private val cameraListener = object : HeadlessCameraController.Listener {
    override fun onFaceFrame(
      timestampNs: Long,
      landmarks: List<FloatArray>,
      blendshapes: Map<String, Float>,
      luma: Float,
      yawDeg: Float,
      pitchDeg: Float,
    ) {
      fusionExecutor.execute {
        handleFaceFrame(timestampNs, landmarks, blendshapes, luma, yawDeg, pitchDeg)
      }
    }

    override fun onNoFace(timestampNs: Long, luma: Float) {
      fusionExecutor.execute {
        lastVisualQuality = 0f
        lastPoseOk = false
        lastLuma = luma
        lastLowLight = artifactFilter?.lowLight(luma) ?: false
        if (lastFaceSeenNs > 0L && timestampNs - lastFaceSeenNs > 500_000_000L) {
          lipCounter?.reset()
          lipMatcher?.resetState()
        }
        if (enrollmentActive) {
          enrollLipsReady = false
          enrollAlignReadySinceNs = 0L
        }
        maybeEmitStatus()
        maybeEmitDiagnostic()
      }
    }

    override fun onCameraError(message: String) {
      fusionExecutor.execute {
        lastCameraError = message
        if (enrollmentActive) {
          emitEnrollmentProgress("error", errorMessage = message)
        }
        emitStatusNow()
      }
    }
  }

  // ---------------------------------------------------------------- lifecycle

  override fun definition() = ModuleDefinition {
    Name("TasbihDetector")

    Events(
      "onCount",
      "onCountConfirmed",
      "onStatus",
      "onEnrollmentProgress",
      "onDiagnostic",
      "onHardwareAdjust",
      "onTemplateUpdated",
    )

    OnCreate {
      announcer = MilestoneAnnouncer(context)
      VolumeKeyDispatcher.onAdjust = { delta ->
        if (running) {
          sendEvent("onHardwareAdjust", mapOf("delta" to delta))
        }
      }
    }

    OnDestroy {
      onFusionSync { stopInternal(emitStatus = false) }
      cameraController?.release()
      cameraController = null
      announcer?.release()
      announcer = null
      VolumeKeyDispatcher.onAdjust = null
      VolumeKeyDispatcher.enabled = false
      VolumeKeyDispatcher.activeSession = false
      audioDspExecutor.shutdown()
      fusionExecutor.shutdown()
    }

    AsyncFunction("startSession") { options: Map<String, Any?> ->
      onFusionSync {
        startSessionInternal(options)
      }
    }

    AsyncFunction("stopSession") {
      onFusionSync {
        stopInternal(emitStatus = true)
      }
    }

    AsyncFunction("setMode") { mode: String ->
      onFusionSync {
        val newMode = normalizeMode(mode)
        if (newMode != modeStr) {
          voiceCounter?.reset()
          lipCounter?.reset()
          audioMatcher?.resetState()
          lipMatcher?.resetState()
        }
        modeStr = newMode
        fusionEngine?.setMode(fusionModeFrom(modeStr))
        if (running) {
          syncPipelinesForMode()
        }
        emitStatusNow()
      }
    }

    AsyncFunction("setSensitivity") { sensitivity: String ->
      onFusionSync {
        sensitivityStr = when (sensitivity) {
          "strict", "relaxed" -> sensitivity
          else -> "balanced"
        }
        applyThresholds()
      }
    }

    AsyncFunction("setDiagnosticsEnabled") { enabled: Boolean ->
      onFusionSync {
        diagnosticsEnabled = enabled
        lastDiagEmitMs = 0L
      }
    }

    AsyncFunction("notifyManualAdjust") { delta: Int ->
      onFusionSync {
        if (delta < 0 && running) {
          val nowNs = SystemClock.elapsedRealtimeNanos()
          val l = learner ?: return@onFusionSync
          if (nowNs - lastAutoCountNs <= 5_000_000_000L) {
            val targetModalities = lastAutoCountModalities
            val changed = l.notifyFalsePositive(
              nowNs = nowNs,
              modalities = targetModalities.takeIf { it.isNotEmpty() },
            )
            if (changed) {
              applyThresholds()
              templateDirty = true
              emitTemplateUpdateIfDue(force = false, nowNs = nowNs)
            }
          }
        }
      }
    }

    AsyncFunction("startEnrollment") { targetReps: Int ->
      onFusionSync {
        startEnrollmentInternal(targetReps)
      }
    }

    AsyncFunction("redoLastRep") {
      onFusionSync {
        if (enrollmentActive && enrollmentRepsAudio.isNotEmpty()) {
          enrollmentRepsAudio.removeAt(enrollmentRepsAudio.size - 1)
          enrollmentRepsLip.removeAt(enrollmentRepsLip.size - 1)
          enrollActiveRep = false
          enrollVoiceRunCount = 0
          enrollSilenceRunCount = 0
          emitEnrollmentProgress("recording")
        }
      }
    }

    AsyncFunction("cancelEnrollment") {
      onFusionSync {
        cancelEnrollmentInternal()
      }
    }

    AsyncFunction("announceMilestone") { type: String, text: String? ->
      val engine = fusionEngine
      announcer?.announce(type, text) { muteMs ->
        engine?.muteAudioFor(muteMs)
      }
    }

    AsyncFunction("setVolumeButtonIntercept") { enabled: Boolean ->
      VolumeKeyDispatcher.enabled = enabled
    }

    AsyncFunction("startAlignmentPreview") {
      onFusionSync {
        if (!running && !enrollmentActive) {
          if (lipExtractor == null) lipExtractor = LipLandmarkExtractor()
          if (artifactFilter == null) artifactFilter = LipArtifactFilter()
          alignmentActive = true
          startCameraPipeline()
          emitStatusNow()
        }
      }
    }

    AsyncFunction("stopAlignmentPreview") {
      onFusionSync {
        alignmentActive = false
        if (!running && !enrollmentActive) {
          stopCameraPipeline()
          lipExtractor = null
          artifactFilter = null
        }
        emitStatusNow()
      }
    }

    View(FramingPreviewView::class) {
      Name("TasbihFramingPreviewView")
      Prop("active") { view: FramingPreviewView, active: Boolean ->
        view.visibility = if (active) android.view.View.VISIBLE else android.view.View.INVISIBLE
      }
      Prop("oval") { view: FramingPreviewView, oval: Boolean ->
        view.setOvalClip(oval)
      }
    }
  }

  // ------------------------------------------------------------- threading

  private fun <T> onFusionSync(block: () -> T): T {
    if (Thread.currentThread().name == "tasbih-fusion") return block()
    val task = FutureTask(block)
    fusionExecutor.execute(task)
    return task.get()
  }

  private fun onAudioDspSync(block: () -> Unit) {
    if (Thread.currentThread().name == "tasbih-audio-dsp") {
      block()
      return
    }
    val task = FutureTask(block, Unit)
    audioDspExecutor.execute(task)
    task.get()
  }

  // ------------------------------------------------------------ start/stop

  private fun startSessionInternal(options: Map<String, Any?>) {
    stopInternal(emitStatus = false)
    if (enrollmentActive) cancelEnrollmentInternal()

    tasbihId = options["tasbihId"] as? String ?: ""
    val parsedTemplate = parseTemplate(options["template"])
    template = parsedTemplate
    templateExtractorId = parsedTemplate?.extractorId ?: "oww_v1"
    // Both calibrated and uncalibrated sessions support auto / mic / lip modes.
    modeStr = normalizeMode(options["mode"] as? String ?: "auto")
    sensitivityStr = (options["sensitivity"] as? String ?: "balanced").let {
      if (it == "strict" || it == "relaxed") it else "balanced"
    }
    useNoiseSuppressor = options["useHardwareNoiseSuppressor"] as? Boolean ?: false
    diagnosticsEnabled = options["diagnosticsEnabled"] as? Boolean ?: false

    resetSessionState()
    running = true
    VolumeKeyDispatcher.activeSession = true

    val l = AdaptivePatternLearner()
    learner = l
    if (parsedTemplate != null) l.loadFromTemplate(parsedTemplate)

    val meanMotion = l.lipMeanMotion
    val durationMs = l.primaryDurationMs.takeIf { it > 0f } ?: parsedTemplate?.durationMs ?: 650f
    val engine = FusionEngine(
      mode = fusionModeFrom(modeStr),
      durationMs = durationMs,
      templateMeanMotion = meanMotion,
      clockNs = { SystemClock.elapsedRealtimeNanos() },
    )
    fusionEngine = engine
    voiceCounter = VoiceUtteranceCounter(sensitivityStr)
    lipCounter = LipUtteranceCounter(sensitivityStr)
    lipExtractor = LipLandmarkExtractor()
    artifactFilter = LipArtifactFilter()
    audioMatcher = null
    lipMatcher = null
    rebuildMatchersFromLearner()
    applyThresholds()

    syncPipelinesForMode()
    emitStatusNow()
  }

  private fun stopInternal(emitStatus: Boolean) {
    if (running && learner != null) {
      val nowNs = SystemClock.elapsedRealtimeNanos()
      learner?.flushPending(nowNs, force = true)
      if (templateDirty) emitTemplateUpdate()
    }
    running = false
    alignmentActive = false
    VolumeKeyDispatcher.activeSession = false
    stopAudioPipeline()
    stopCameraPipeline()
    audioMatcher = null
    lipMatcher = null
    voiceCounter = null
    lipCounter = null
    learner = null
    fusionEngine = null
    lipExtractor = null
    artifactFilter = null
    template = null
    templateDirty = false
    refinementsSinceEmit = 0
    lastAutoCountNs = 0L
    lastAutoCountModalities = emptySet()
    audioFrameHistory.clear()
    vadHistory.clear()
    lipHistory.clear()
    lastStatusKey = ""
    lastCameraError = null
    if (emitStatus) {
      lastStatusEmitMs = 0L
      sendStatusEvent()
    }
  }

  private fun resetSessionState() {
    audioFrameHistory.clear()
    vadHistory.clear()
    lipHistory.clear()
    lastVisualQuality = 0f
    lastAudioQuality = 0f
    lastLipMotion = 0f
    lastYaw = 0f
    lastPitch = 0f
    lastLuma = 0f
    lastLowLight = false
    lastPoseOk = false
    lastFaceSeenNs = 0L
    awayStartNs = 0L
    lastAudioDist = 0f
    lastLipDist = 0f
    lastStatusEmitMs = 0L
    lastDiagEmitMs = 0L
    lastStatusKey = ""
    lastVetoReason = null
    lastCameraError = null
    lastPhraseMismatchStartNs = 0L
    lastPhraseMismatchEndNs = 0L
    lastVadProbNow = 0f
    templateDirty = false
    refinementsSinceEmit = 0
    lastTemplateEmitNs = 0L
    lastAutoCountNs = 0L
    lastAutoCountModalities = emptySet()
    lastAudioDistNs = 0L
    lastLipDistNs = 0L
  }

  private fun normalizeMode(mode: String): String = when (mode) {
    "mic", "lip" -> mode
    else -> "auto"
  }

  private fun fusionModeFrom(mode: String): FusionMode = when (mode) {
    "mic" -> FusionMode.MIC_ONLY
    "lip" -> FusionMode.LIP_ONLY
    else -> FusionMode.AUTO
  }

  private fun makeAudioGate(): (Long, Long) -> SubsequenceDtwMatcher.GateResult = { startNs, endNs ->
    val meanVad = meanVad(startNs, endNs)
    if (meanVad >= 0.25f) {
      SubsequenceDtwMatcher.GateResult(true)
    } else {
      SubsequenceDtwMatcher.GateResult(false, "low_vad")
    }
  }

  private fun makeLipGate(): (Long, Long) -> SubsequenceDtwMatcher.GateResult = { startNs, endNs ->
    val filter = artifactFilter
    if (filter == null) {
      SubsequenceDtwMatcher.GateResult(false, "no_filter")
    } else {
      val samples = lipHistory.filter { it.timestampNs in startNs..endNs }
      if (samples.isEmpty()) {
        SubsequenceDtwMatcher.GateResult(false, "no_lip_frames")
      } else {
        val q = FloatArray(samples.size) { samples[it].quality }
        val veto = filter.evaluateWithQuality(
          samples.map { it.frame },
          q,
          learner?.lipMeanMotion ?: 0f,
        )
        if (veto.passed) {
          SubsequenceDtwMatcher.GateResult(true)
        } else {
          SubsequenceDtwMatcher.GateResult(false, veto.reason)
        }
      }
    }
  }

  private fun rebuildMatchersFromLearner() {
    val l = learner ?: return
    audioMatcher = if (l.audioReady) {
      SubsequenceDtwMatcher(
        template = l.audioTemplate,
        weights = l.audioWeights,
        framePeriodMs = l.audioFrameMs,
        baseDurationMs = l.audioDurationMs.takeIf { it > 0f } ?: 650f,
        distanceFn = { a, b -> SubsequenceDtwMatcher.cosineDistance(a, b) },
        gate = makeAudioGate(),
      )
    } else {
      null
    }
    lipMatcher = if (l.lipReady) {
      SubsequenceDtwMatcher(
        template = l.lipTemplate,
        weights = l.lipWeights,
        framePeriodMs = l.lipFrameMs,
        baseDurationMs = l.lipDurationMs.takeIf { it > 0f } ?: 650f,
        distanceFn = { a, b -> SubsequenceDtwMatcher.visualDistance(a, b) },
        gate = makeLipGate(),
      )
    } else {
      null
    }
  }

  private fun updateMatchersFromLearner() {
    val l = learner ?: return
    if (l.audioReady) {
      val am = audioMatcher
      if (am == null || !am.updateTemplate(l.audioTemplate, l.audioWeights)) {
        rebuildMatchersFromLearner()
      }
    }
    if (l.lipReady) {
      val lm = lipMatcher
      if (lm == null || !lm.updateTemplate(l.lipTemplate, l.lipWeights)) {
        rebuildMatchersFromLearner()
      }
    }
    if (l.audioReady) audioMatcher?.setBaseDurationMs(l.audioDurationMs)
    if (l.lipReady) lipMatcher?.setBaseDurationMs(l.lipDurationMs)
    applyThresholds()
  }

  private fun applyThresholds() {
    voiceCounter?.setSensitivity(sensitivityStr)
    lipCounter?.setSensitivity(sensitivityStr)
    val mult = when (sensitivityStr) {
      "strict" -> 0.82f
      "relaxed" -> 1.18f
      else -> 1.0f
    }
    val l = learner
    currentAudioThreshold = ((l?.audioThreshold ?: 0.30f) * mult).coerceIn(0.08f, 0.70f)
    currentLipThreshold = ((l?.lipThreshold ?: 0.30f) * mult).coerceIn(0.08f, 0.70f)
    audioMatcher?.setThreshold(currentAudioThreshold)
    lipMatcher?.setThreshold(currentLipThreshold)
    if (l != null) {
      val dur = l.primaryDurationMs.takeIf { it > 0f } ?: template?.durationMs ?: 650f
      fusionEngine?.setTemplate(dur, l.lipMeanMotion)
    }
  }

  private fun markTemplateDirty(emitNow: Boolean = false) {
    templateDirty = true
    if (emitNow) {
      emitTemplateUpdate()
      lastTemplateEmitNs = SystemClock.elapsedRealtimeNanos()
    }
  }

  private fun emitTemplateUpdateIfDue(
    force: Boolean = false,
    nowNs: Long = SystemClock.elapsedRealtimeNanos(),
  ) {
    if (!templateDirty) return
    if (!force) {
      if (refinementsSinceEmit < 5) return
      if (nowNs - lastTemplateEmitNs < 3_000_000_000L) return
    }
    emitTemplateUpdate()
    lastTemplateEmitNs = nowNs
  }

  private fun emitTemplateUpdate() {
    if (!running) return
    if (tasbihId.isEmpty() || tasbihId == "verification") return
    val l = learner ?: return
    if (!l.audioReady && !l.lipReady) return
    val tpl = l.toTemplateV1(templateExtractorId) ?: return
    template = tpl
    val templateMap = templateToMap(tpl)
    runCatching {
      sendEvent(
        "onTemplateUpdated",
        mapOf("tasbihId" to tasbihId, "template" to templateMap),
      )
    }
    templateDirty = false
    refinementsSinceEmit = 0
  }

  private fun flushPendingLearner(nowNs: Long, force: Boolean = false) {
    val l = learner ?: return
    val applied = l.flushPending(nowNs, force)
    if (applied <= 0) return
    updateMatchersFromLearner()
    applyThresholds()
    refinementsSinceEmit += applied
    templateDirty = true
    emitTemplateUpdateIfDue(force = false, nowNs = nowNs)
  }

  // ----------------------------------------------------------- pipelines

  private fun syncPipelinesForMode() {
    if (!running) return
    val wantAudio = modeStr != "lip" || enrollmentActive
    val wantCamera = modeStr != "mic"

    if (wantAudio) {
      if (audioCapture?.isRunning != true) startAudioPipeline()
    } else {
      stopAudioPipeline()
    }

    if (wantCamera) {
      if (cameraController?.isRunning != true) startCameraPipeline()
    } else {
      stopCameraPipeline()
    }
  }

  private fun startAudioPipeline() {
    if (audioCapture?.isRunning == true) return

    val hasMicPermission = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasMicPermission) return

    // Embeddings are now used both for calibrated templates and for automatic
    // phrase-pattern learning in uncalibrated voice sessions.
    val needEmbeddings = true
    val extractorId = if (enrollmentActive) "oww_v1" else template?.extractorId ?: "oww_v1"
    if (vadEngine == null || (needEmbeddings && featureExtractor == null) || highPassFilter == null) {
      onAudioDspSync {
        if (vadEngine == null) {
          vadEngine = SileroVadEngine(context.assets)
        }
        if (needEmbeddings && featureExtractor == null) {
          featureExtractor = if (extractorId == "mfcc_cmvn_v1") {
            MfccCmvnFeatureExtractor()
          } else {
            OpenWakeWordEmbeddingExtractor(context.assets)
          }
        } else if (!needEmbeddings && featureExtractor != null) {
          runCatching { (featureExtractor as? AutoCloseable)?.close() }
          featureExtractor = null
        }
        if (highPassFilter == null) {
          highPassFilter = BiquadHighPassFilter()
        } else {
          highPassFilter?.reset()
        }
        vadEngine?.reset()
        featureExtractor?.reset()
      }
    }

    val capture = AudioCaptureController(useNoiseSuppressor) { raw, timestampNs ->
      audioDspExecutor.execute {
        handleRawAudioChunk(raw, timestampNs)
      }
    }
    audioCapture = capture
    runCatching { capture.start() }.onFailure { e ->
      fusionExecutor.execute {
        if (enrollmentActive) emitEnrollmentProgress("error", errorMessage = "Audio start failed: ${e.message}")
      }
    }
  }

  private fun stopAudioPipeline() {
    val capture = audioCapture
    audioCapture = null
    runCatching { capture?.stop() }
    onAudioDspSync {
      runCatching { vadEngine?.close() }
      vadEngine = null
      runCatching { (featureExtractor as? AutoCloseable)?.close() }
      featureExtractor = null
      highPassFilter = null
    }
  }

  private fun startCameraPipeline() {
    if (cameraController?.isRunning == true) return
    if (!running && !enrollmentActive && !alignmentActive) return

    val hasCameraPermission = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.CAMERA,
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasCameraPermission) {
      lastCameraError = "Camera permission not granted"
      emitStatusNow()
      return
    }

    val owner = appContext.currentActivity as? LifecycleOwner
    if (owner == null) {
      lastCameraError = "Activity unavailable for camera"
      if (enrollmentActive) emitEnrollmentProgress("error", errorMessage = lastCameraError)
      emitStatusNow()
      return
    }
    lastCameraError = null
    val controller = cameraController ?: HeadlessCameraController(context, cameraListener).also {
      cameraController = it
    }
    controller.start(owner)
  }

  private fun stopCameraPipeline() {
    val controller = cameraController
    controller?.stop()
    // Keep controller instance alive for reuse; cameraExecutor is released in OnDestroy.
  }

  // ---------------------------------------------------------- audio path

  private fun handleRawAudioChunk(raw: ShortArray, timestampNs: Long) {
    val vad = vadEngine ?: return
    val hpf = highPassFilter ?: return
    val filtered = hpf.process(raw)
    val normalized = FloatArray(filtered.size) { filtered[it] / 32768.0f }

    val prob = runCatching { vad.processChunk(normalized) }.getOrDefault(0f)
    val extractor = featureExtractor
    val frames = if (extractor != null) {
      runCatching { extractor.processChunk(filtered, timestampNs) }.getOrDefault(emptyList())
    } else emptyList()

    var clipped = 0
    var sumSq = 0.0
    for (i in raw.indices) {
      val s = raw[i]
      if (s == Short.MAX_VALUE || s == Short.MIN_VALUE) clipped++
      val nf = normalized[i].toDouble()
      sumSq += nf * nf
    }
    val rms = if (normalized.isNotEmpty()) sqrt(sumSq / normalized.size).toFloat() else 0f
    val clippedFraction = clipped.toFloat() / max(raw.size, 1)
    val audioQuality = vad.audioQuality(clippedFraction)

    fusionExecutor.execute {
      lastAudioQuality = audioQuality
      lastVadProbNow = prob
      vadHistory.addLast(VadSample(timestampNs, prob))
      while (vadHistory.size > 350) vadHistory.removeFirst() // ~11 s

      if (enrollmentActive) {
        for (f in frames) {
          if (f.vector.isNotEmpty()) {
            enrollBufferedAudio.addLast(
              TemplateBuilder.TimedVector(f.timestampNs, f.vector)
            )
          }
        }
        while (enrollBufferedAudio.size > 180) enrollBufferedAudio.removeFirst() // ~14 s
        updateEnrollmentWithVad(timestampNs, prob)
        maybeEmitEnrollmentLive()
      } else if (running) {
        for (f in frames) {
          audioFrameHistory.addLast(f)
          while (audioFrameHistory.size > 300) audioFrameHistory.removeFirst()
          if (audioMatcher != null) processSessionAudioFrame(f)
        }
        // Cold start (no audio pattern yet): VAD-segmented utterances seed the
        // outlier-resistant learner. Once locked, the streaming DTW matcher
        // above handles both paused and zero-pause continuous recitation.
        if (audioMatcher == null) {
          val counter = voiceCounter
          val engine = fusionEngine
          if (counter != null && engine != null) {
            val match = counter.onChunk(timestampNs, prob, rms)
            if (match != null) handleVoiceUtterance(match)
          }
        }
        flushPendingLearner(SystemClock.elapsedRealtimeNanos())
      }
      maybeEmitStatus()
      maybeEmitDiagnostic()
    }
  }

  private fun handleVoiceUtterance(match: VoiceUtteranceCounter.UtteranceMatch) {
    val engine = fusionEngine ?: return
    val l = learner ?: return
    val nowNs = SystemClock.elapsedRealtimeNanos()
    val spanFrames = audioFrameHistory.filter {
      it.timestampNs in match.startNs..match.endNs && it.vector.isNotEmpty()
    }
    val vectors = spanFrames.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.vector.copyOf())
    }
    val decision = l.observeAudioCandidate(vectors, match.durationMs, nowNs)
    lastAudioDist = if (decision.distance.isFinite()) decision.distance else 0f
    if (decision.distance.isFinite()) lastAudioDistNs = nowNs
    if (!decision.accepted) {
      lastVetoReason = decision.reason ?: "phrase_mismatch"
      // Only clearly loud spoken wrong phrases suppress overlapping lip counts;
      // soft whispers/noise must not veto real silent lip recitation.
      val loudRejectedSpeech = match.confidence >= 0.72f &&
        match.peakRms >= 0.035f &&
        match.durationMs >= 300f
      if (loudRejectedSpeech) {
        lastPhraseMismatchStartNs = match.startNs
        lastPhraseMismatchEndNs = match.endNs
      }
      return
    }
    lastVetoReason = null
    val (meanQv, maxMotion) = lipStatsForSpan(match.startNs, match.endNs)
    val results = engine.onMatch(
      FusionMatch(
        modality = Modality.AUDIO,
        startNs = match.startNs,
        endNs = match.endNs,
        confidence = match.confidence,
        durationMs = match.durationMs,
        meanVisualQuality = meanQv,
        maxLipMotionRms = maxMotion,
      )
    )
    val countedAudio = results.any { it is FusionResult.Counted && it.source == CountSource.AUDIO }
    if (countedAudio) teachLipFromAudio(match.startNs, match.endNs, match.durationMs)
    if (decision.lockedNow && l.audioReady) {
      rebuildMatchersFromLearner()
      applyThresholds()
      markTemplateDirty(emitNow = true)
    }
    handleFusionResults(results)
  }

  private fun processSessionAudioFrame(frame: AudioFeatureFrame) {
    if (!running) return
    val matcher = audioMatcher ?: return
    val candidate = matcher.onFrame(frame.timestampNs, frame.vector)
    val nowNs = SystemClock.elapsedRealtimeNanos()
    lastAudioDist = if (matcher.lastDistance.isFinite()) matcher.lastDistance else 0f
    lastAudioDistNs = nowNs
    if (candidate == null) return
    val engine = fusionEngine ?: return
    val l = learner ?: return

    val (meanQv, maxMotion) = lipStatsForSpan(candidate.startNs, candidate.endNs)
    val results = engine.onMatch(
      FusionMatch(
        modality = Modality.AUDIO,
        startNs = candidate.startNs,
        endNs = candidate.endNs,
        confidence = candidate.confidence,
        durationMs = candidate.durationMs,
        meanVisualQuality = meanQv,
        maxLipMotionRms = maxMotion,
      )
    )
    val accepted = results.any { it is FusionResult.Counted || it is FusionResult.Confirmed }
    if (accepted && candidate.distance <= currentAudioThreshold * 0.80f) {
      val exemplar = audioFrameHistory.filter {
        it.timestampNs in candidate.startNs..candidate.endNs && it.vector.isNotEmpty()
      }
      if (exemplar.size >= 2) {
        l.queueRefinement(
          modality = Modality.AUDIO,
          vectors = exemplar.map { it.vector.copyOf() },
          durationMs = candidate.durationMs,
          observedDistance = candidate.distance,
          meanMotion = 0f,
          nowNs = nowNs,
        )
        templateDirty = true
      }
    }
    val countedAudio = results.any { it is FusionResult.Counted && it.source == CountSource.AUDIO }
    if (countedAudio) teachLipFromAudio(candidate.startNs, candidate.endNs, candidate.durationMs)
    handleFusionResults(results)
  }

  /** Cross-modal teacher: label synchronized lip frames from an accepted voice count. */
  private fun teachLipFromAudio(startNs: Long, endNs: Long, durationMs: Float) {
    val l = learner ?: return
    val from = startNs - 120_000_000L
    val to = endNs + 120_000_000L
    val samples = lipHistory.filter { it.timestampNs in from..to }
    if (samples.size < 4) return
    var qSum = 0f
    var motionSum = 0f
    var maxMotion = 0f
    for (s in samples) {
      qSum += s.quality
      val m = max(s.frame.lipMotionRms, s.frame.instantMotionRms)
      motionSum += m
      if (m > maxMotion) maxMotion = m
    }
    val meanQ = qSum / samples.size
    if (meanQ < 0.35f || maxMotion < 0.012f) return
    val vectors = samples.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.frame.features.copyOf(), it.frame.lipMotionRms)
    }
    val beforeReady = l.lipReady
    val decision = l.observeLipTeacher(
      frames = vectors,
      durationMs = durationMs,
      meanMotion = motionSum / samples.size,
      nowNs = SystemClock.elapsedRealtimeNanos(),
    )
    if (decision.distance.isFinite()) {
      lastLipDist = decision.distance
      lastLipDistNs = SystemClock.elapsedRealtimeNanos()
    }
    if (!beforeReady && l.lipReady) {
      rebuildMatchersFromLearner()
      applyThresholds()
      markTemplateDirty(emitNow = true)
    } else if (decision.refined) {
      templateDirty = true
    }
  }

  private fun lipStatsForSpan(startNs: Long, endNs: Long): Pair<Float, Float> {
    val lipSamples = lipHistory.filter { it.timestampNs in startNs..endNs }
    val meanQv = if (lipSamples.isNotEmpty()) {
      var sum = 0f
      for (s in lipSamples) sum += s.quality
      sum / lipSamples.size
    } else 0f
    val maxMotion = lipSamples.maxOfOrNull { max(it.frame.lipMotionRms, it.frame.instantMotionRms) } ?: 0f
    return meanQv to maxMotion
  }

  // --------------------------------------------------------- camera path

  private fun handleFaceFrame(
    timestampNs: Long,
    landmarks: List<FloatArray>,
    blendshapes: Map<String, Float>,
    luma: Float,
    yawDeg: Float,
    pitchDeg: Float,
  ) {
    val extractor = lipExtractor ?: return
    val filter = artifactFilter ?: return
    extractor.setSpeechActive(lipCounter?.isActive == true)
    val frame = runCatching { extractor.extract(landmarks, blendshapes, timestampNs) }.getOrNull() ?: return
    val q = filter.computeVisualQuality(true, yawDeg, pitchDeg, luma)

    lastYaw = yawDeg
    lastPitch = pitchDeg
    lastLuma = luma
    lastVisualQuality = q.quality
    lastPoseOk = q.poseOk
    lastLipMotion = maxOf(frame.lipMotionRms, frame.articulationActivity)
    lastLowLight = filter.lowLight(luma)
    lastFaceSeenNs = SystemClock.elapsedRealtimeNanos()
    lastCameraError = null

    if (enrollmentActive) {
      handleEnrollmentLipFrameInternal(timestampNs, frame, q.quality, q.poseOk, q.lumaScore)
      maybeEmitStatus()
      return
    }

    if (alignmentActive && !running) {
      maybeEmitStatus()
      return
    }
    if (!running) return
    lipHistory.addLast(LipSample(timestampNs, frame, q.quality))
    while (lipHistory.size > 500) lipHistory.removeFirst()

    if (!q.poseOk) {
      if (awayStartNs == 0L) awayStartNs = timestampNs
      if (timestampNs - awayStartNs > 500_000_000L) {
        lipCounter?.reset()
        lipMatcher?.resetState()
      }
    } else {
      awayStartNs = 0L
      if (modeStr != "mic") {
        val counter = lipCounter
        val engine = fusionEngine
        val l = learner
        if (counter != null && engine != null && l != null) {
          // LipUtteranceCounter always runs for speech-active/resting-baseline
          // hints and cold-start seeds; it only emits counts until the lip
          // pattern locks, after which streaming DTW is authoritative.
          val counterMatch = counter.onFrame(frame, q.quality, filter)
          val matcher = lipMatcher
          if (matcher != null) {
            val candidate = matcher.onFrame(timestampNs, frame.features)
            lastLipDist = if (matcher.lastDistance.isFinite()) matcher.lastDistance else 0f
            lastLipDistNs = SystemClock.elapsedRealtimeNanos()
            if (candidate != null) handleLipMatchCandidate(candidate, l, engine)
          } else {
            if (counter.lastVetoReason != null) {
              lastVetoReason = counter.lastVetoReason
            }
            if (counterMatch != null) handleColdLipMatch(counterMatch, l, engine)
          }
        }
      }
    }
    flushPendingLearner(SystemClock.elapsedRealtimeNanos())
    maybeEmitStatus()
    maybeEmitDiagnostic()
  }

  private fun overlapsRejectedAudio(startNs: Long, endNs: Long): Boolean =
    lastPhraseMismatchEndNs > 0L &&
      startNs <= lastPhraseMismatchEndNs + 250_000_000L &&
      endNs >= lastPhraseMismatchStartNs - 250_000_000L

  private fun handleColdLipMatch(
    match: LipUtteranceCounter.LipUtteranceMatch,
    l: AdaptivePatternLearner,
    engine: FusionEngine,
  ) {
    if (overlapsRejectedAudio(match.startNs, match.endNs)) {
      lastVetoReason = "phrase_mismatch"
      return
    }
    val samples = lipHistory.filter { it.timestampNs in match.startNs..match.endNs }
    val vectors = samples.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.frame.features.copyOf(), it.frame.lipMotionRms)
    }
    val meanMotion = if (samples.isNotEmpty()) {
      samples.map { it.frame.lipMotionRms }.average().toFloat()
    } else {
      0f
    }
    val nowNs = SystemClock.elapsedRealtimeNanos()
    val decision = l.observeLipCandidate(vectors, match.durationMs, meanMotion, nowNs)
    lastLipDist = if (decision.distance.isFinite()) decision.distance else 0f
    if (decision.distance.isFinite()) lastLipDistNs = nowNs
    if (!decision.accepted) {
      lastVetoReason = decision.reason ?: "phrase_mismatch"
      return
    }
    lastVetoReason = null
    val results = engine.onMatch(
      FusionMatch(
        modality = Modality.LIP,
        startNs = match.startNs,
        endNs = match.endNs,
        confidence = match.confidence,
        durationMs = match.durationMs,
      )
    )
    if (decision.lockedNow && l.lipReady) {
      rebuildMatchersFromLearner()
      applyThresholds()
      markTemplateDirty(emitNow = true)
    }
    handleFusionResults(results)
  }

  private fun handleLipMatchCandidate(
    candidate: SubsequenceDtwMatcher.MatchCandidate,
    l: AdaptivePatternLearner,
    engine: FusionEngine,
  ) {
    if (overlapsRejectedAudio(candidate.startNs, candidate.endNs)) {
      lastVetoReason = "phrase_mismatch"
      return
    }
    val results = engine.onMatch(
      FusionMatch(
        modality = Modality.LIP,
        startNs = candidate.startNs,
        endNs = candidate.endNs,
        confidence = candidate.confidence,
        durationMs = candidate.durationMs,
      )
    )
    val countedLip = results.any { it is FusionResult.Counted && it.source == CountSource.LIP }
    if (countedLip) {
      val nowNs = SystemClock.elapsedRealtimeNanos()
      if (candidate.distance <= currentLipThreshold * 0.80f) {
        val samples = lipHistory.filter { it.timestampNs in candidate.startNs..candidate.endNs }
        if (samples.size >= 2) {
          val meanMotion = samples.map { it.frame.lipMotionRms }.average().toFloat()
          l.queueRefinement(
            modality = Modality.LIP,
            vectors = samples.map { it.frame.features.copyOf() },
            durationMs = candidate.durationMs,
            observedDistance = candidate.distance,
            meanMotion = meanMotion,
            nowNs = nowNs,
          )
          templateDirty = true
        }
      }
      maybeRescueAudioFromLip(candidate, l, nowNs)
    }
    handleFusionResults(results)
  }

  /** Symmetric near-miss rescue: high-confidence lip count + narrow audio miss. */
  private fun maybeRescueAudioFromLip(
    candidate: SubsequenceDtwMatcher.MatchCandidate,
    l: AdaptivePatternLearner,
    nowNs: Long,
  ) {
    if (!l.audioReady) return
    if (candidate.confidence < 0.85f) return
    if (lastAudioDistNs == 0L || nowNs - lastAudioDistNs > 500_000_000L) return
    val dist = lastAudioDist
    if (!dist.isFinite() || dist <= currentAudioThreshold) return
    if (dist > currentAudioThreshold * 1.35f) return
    if (meanVad(candidate.startNs, candidate.endNs) < 0.35f) return
    val frames = audioFrameHistory.filter {
      it.timestampNs in candidate.startNs..candidate.endNs && it.vector.isNotEmpty()
    }
    if (frames.size < 2) return
    val vectors = frames.map {
      TemplateBuilder.TimedVector(it.timestampNs, it.vector.copyOf())
    }
    if (l.rescueAudio(vectors, candidate.durationMs, dist, nowNs)) {
      templateDirty = true
    }
  }

  private fun handleFusionResults(results: List<FusionResult>) {
    for (result in results) {
      when (result) {
        is FusionResult.Counted -> {
          lastVetoReason = null
          val modalities = when (result.source) {
            CountSource.AUDIO -> setOf(Modality.AUDIO)
            CountSource.LIP -> setOf(Modality.LIP)
            CountSource.AUDIO_PLUS_LIP -> setOf(Modality.AUDIO, Modality.LIP)
          }
          val nowNs = SystemClock.elapsedRealtimeNanos()
          lastAutoCountNs = nowNs
          lastAutoCountModalities = modalities
          learner?.noteAutoCount(modalities, nowNs)
          sendEvent(
            "onCount",
            mapOf(
              "eventId" to result.eventId,
              "tasbihId" to tasbihId,
              "timestampMs" to result.timestampMs.toDouble(),
              "source" to result.source.wire,
              "confidence" to result.confidence.toDouble(),
              "durationMs" to result.durationMs.toDouble(),
            )
          )
        }
        is FusionResult.Confirmed -> {
          val nowNs = SystemClock.elapsedRealtimeNanos()
          val modalities = setOf(Modality.AUDIO, Modality.LIP)
          lastAutoCountNs = nowNs
          lastAutoCountModalities = modalities
          learner?.noteAutoCount(modalities, nowNs)
          sendEvent(
            "onCountConfirmed",
            mapOf(
              "eventId" to result.eventId,
              "source" to result.source,
              "confidence" to result.confidence.toDouble(),
            )
          )
        }
        is FusionResult.Vetoed -> {
          lastVetoReason = result.reason
        }
      }
    }
    if (results.isNotEmpty()) {
      maybeEmitDiagnostic(force = true)
    }
  }

  // ----------------------------------------------------------- enrollment

  private fun startEnrollmentInternal(targetReps: Int) {
    stopInternal(emitStatus = false)
    clearEnrollmentBuffers()
    enrollmentActive = true
    enrollmentRecording = false
    enrollmentTargetReps = targetReps.coerceAtLeast(1)
    enrollmentRepsAudio.clear()
    enrollmentRepsLip.clear()
    enrollLipsReady = false
    enrollAlignReadySinceNs = 0L
    enrollActiveRep = false
    enrollVoiceRunCount = 0
    enrollLastSpeechNs = 0L
    enrollSilenceRunCount = 0
    lastEnrollErrorMessage = null
    lastEnrollErrorUntilMs = 0L
    modeStr = "auto"
    VolumeKeyDispatcher.activeSession = false

    lipExtractor = LipLandmarkExtractor()
    artifactFilter = LipArtifactFilter()
    fusionEngine = null
    audioMatcher = null
    lipMatcher = null
    template = null

    startAudioPipeline()
    startCameraPipeline()
    emitEnrollmentProgress("aligning")
  }

  private fun clearEnrollmentBuffers() {
    enrollBufferedAudio.clear()
    enrollBufferedLip.clear()
    vadHistory.clear()
  }

  private fun handleEnrollmentLipFrameInternal(
    timestampNs: Long,
    frame: LipLandmarkExtractor.LipFeatureFrame,
    qQuality: Float,
    poseOk: Boolean,
    lumaScore: Float,
  ) {
    enrollBufferedLip.addLast(EnrollLipSample(timestampNs, frame.features.copyOf(), frame.lipMotionRms))
    while (enrollBufferedLip.size > 500) enrollBufferedLip.removeFirst() // ~20 s at 25 fps

    val lumaOk = lumaScore >= 0.5f
    val nowLipsReady = poseOk && lumaOk
    if (nowLipsReady != enrollLipsReady) {
      enrollLipsReady = nowLipsReady
      if (!enrollmentRecording) emitEnrollmentProgress("aligning")
    }

    if (!enrollmentRecording) {
      if (nowLipsReady) {
        if (enrollAlignReadySinceNs == 0L) enrollAlignReadySinceNs = timestampNs
        if (timestampNs - enrollAlignReadySinceNs >= 1_000_000_000L) {
          enrollmentRecording = true
          emitEnrollmentProgress("recording")
        }
      } else {
        enrollAlignReadySinceNs = 0L
      }
      maybeEmitEnrollmentLive()
      return
    }

    maybeEmitEnrollmentLive()
  }

  private fun updateEnrollmentWithVad(timestampNs: Long, prob: Float) {
    if (!enrollmentActive || !enrollmentRecording) return

    if (!enrollActiveRep) {
      if (prob >= 0.45f) {
        if (enrollVoiceRunCount == 0) enrollVoiceRunStartNs = timestampNs
        enrollVoiceRunCount++
        if (enrollVoiceRunCount >= 2) { // >= 64 ms
          enrollActiveRep = true
          enrollRepStartNs = enrollVoiceRunStartNs - 120_000_000L // 120 ms lead-in
          enrollLastSpeechNs = timestampNs
          enrollSilenceRunCount = 0
          enrollVoiceRunCount = 0
        }
      } else {
        enrollVoiceRunCount = 0
      }
    } else {
      if (prob < 0.32f) {
        enrollSilenceRunCount++
        if (enrollSilenceRunCount >= 8) { // >= 256 ms
          // End near the end of speech + 120 ms tail.
          val repEndNs = minOf(timestampNs, enrollLastSpeechNs + 120_000_000L)
          finishEnrollmentRep(enrollRepStartNs, repEndNs)
          enrollActiveRep = false
          enrollSilenceRunCount = 0
          enrollVoiceRunCount = 0
        }
      } else {
        enrollSilenceRunCount = 0
        enrollLastSpeechNs = timestampNs
        if (timestampNs - enrollRepStartNs > 6_000_000_000L) {
          enrollActiveRep = false
          enrollVoiceRunCount = 0
          emitEnrollmentProgress("recording", errorMessage = "Pause briefly between repetitions")
        }
      }
    }
  }

  private fun finishEnrollmentRep(startNs: Long, endNs: Long) {
    val durationMs = (endNs - startNs) / 1_000_000.0
    if (durationMs < 120.0) return // cough/click rejected silently
    if (durationMs > 6000.0) {
      emitEnrollmentProgress("recording", errorMessage = "Repetition too long — pause between reps")
      return
    }

    val audioSlice = enrollBufferedAudio
      .filter { it.timestampNs in startNs..endNs }
      .map { it.copy(vector = it.vector.copyOf()) }
    val lipSlice = enrollBufferedLip
      .filter { it.timestampNs in startNs..endNs }
      .map { TemplateBuilder.TimedVector(it.timestampNs, it.features.copyOf(), it.motionRms) }

    if (audioSlice.size < 2) {
      emitEnrollmentProgress("recording", errorMessage = "Recitation too short — speak a little longer and try again")
      return
    }
    if (lipSlice.size < 2) {
      emitEnrollmentProgress("recording", errorMessage = "Keep your face in the oval while reciting — try again")
      return
    }

    enrollmentRepsAudio.add(audioSlice)
    enrollmentRepsLip.add(lipSlice)
    emitEnrollmentProgress("recording", lastRepDurationMs = durationMs.toLong())

    if (enrollmentRepsAudio.size >= enrollmentTargetReps) {
      buildEnrollmentTemplate()
    }
  }

  private fun buildEnrollmentTemplate() {
    enrollmentRecording = false
    emitEnrollmentProgress("building")
    try {
      val built = TemplateBuilder.build(
        audioReps = enrollmentRepsAudio,
        lipReps = enrollmentRepsLip,
        audioFrameMs = 80f,
        lipFrameMs = 40f,
      )
      val tpl = TemplateSerializer.fromBuilt(built, "oww_v1")
      val templateMap = templateToMap(tpl)
      // Raw buffers are discarded immediately after template construction.
      clearEnrollmentBuffers()
      enrollmentRepsAudio.clear()
      enrollmentRepsLip.clear()
      stopAudioPipeline()
      stopCameraPipeline()
      enrollmentActive = false
      VolumeKeyDispatcher.activeSession = running
      sendEvent(
        "onEnrollmentProgress",
        mapOf(
          "state" to "completed",
          "lipsReady" to true,
          "repsCaptured" to enrollmentTargetReps,
          "targetReps" to enrollmentTargetReps,
          "liveVadProb" to lastVadProbNow.toDouble(),
          "liveLipMotion" to lastLipMotion.toDouble(),
          "template" to templateMap,
        )
      )
    } catch (e: Throwable) {
      enrollmentActive = false
      stopAudioPipeline()
      stopCameraPipeline()
      emitEnrollmentProgress("error", errorMessage = e.message ?: "Template build failed")
    }
  }

  private fun cancelEnrollmentInternal() {
    enrollmentActive = false
    enrollmentRecording = false
    clearEnrollmentBuffers()
    enrollmentRepsAudio.clear()
    enrollmentRepsLip.clear()
    stopAudioPipeline()
    stopCameraPipeline()
    lipExtractor = null
    artifactFilter = null
    VolumeKeyDispatcher.activeSession = running
  }

  private fun emitEnrollmentProgress(
    state: String,
    lastRepDurationMs: Long? = null,
    errorMessage: String? = null,
  ) {
    val nowMs = SystemClock.elapsedRealtime()
    if (errorMessage != null) {
      lastEnrollErrorMessage = errorMessage
      lastEnrollErrorUntilMs = nowMs + 2_500L
    } else if (lastRepDurationMs != null || state == "building" || state == "completed") {
      lastEnrollErrorMessage = null
      lastEnrollErrorUntilMs = 0L
    }
    val activeError = if (state == "error") {
      errorMessage ?: lastEnrollErrorMessage
    } else if (lastEnrollErrorMessage != null && nowMs < lastEnrollErrorUntilMs) {
      lastEnrollErrorMessage
    } else {
      lastEnrollErrorMessage = null
      null
    }
    val payload = HashMap<String, Any?>()
    payload["state"] = state
    payload["lipsReady"] = enrollLipsReady
    payload["repsCaptured"] = enrollmentRepsAudio.size
    payload["targetReps"] = enrollmentTargetReps
    if (lastRepDurationMs != null) payload["lastRepDurationMs"] = lastRepDurationMs.toDouble()
    payload["liveVadProb"] = lastVadProbNow.toDouble()
    payload["liveLipMotion"] = lastLipMotion.toDouble()
    if (activeError != null) payload["errorMessage"] = activeError
    sendEvent("onEnrollmentProgress", payload)
    lastEnrollProgressEmitMs = nowMs
  }

  private fun maybeEmitEnrollmentLive() {
    val nowMs = SystemClock.elapsedRealtime()
    if (nowMs - lastEnrollProgressEmitMs < 100) return
    if (!enrollmentActive) return
    val state = if (enrollmentRecording) "recording" else "aligning"
    emitEnrollmentProgress(state)
  }

  // ------------------------------------------------------- status & diag

  private fun maybeEmitStatus() {
    val nowMs = SystemClock.elapsedRealtime()
    val lipsState = computeLipsState()
    val thermal = cameraController?.isThermalThrottled ?: false
    val key = "$running|$modeStr|$lipsState|$thermal"
    if (key != lastStatusKey || nowMs - lastStatusEmitMs >= 250) {
      lastStatusKey = key
      lastStatusEmitMs = nowMs
      sendStatusEvent(lipsState)
    }
  }

  private fun emitStatusNow() {
    lastStatusEmitMs = SystemClock.elapsedRealtime()
    lastStatusKey = "$running|$modeStr|${computeLipsState()}|${cameraController?.isThermalThrottled ?: false}"
    sendStatusEvent()
  }

  private fun computeLipsState(): String {
    if (enrollmentActive) {
      return if (enrollLipsReady) "locked" else "no_face"
    }
    if (modeStr == "mic" && !alignmentActive) return "disabled"
    if ((!running && !alignmentActive) || cameraController?.isRunning != true) return "disabled"
    val nowNs = SystemClock.elapsedRealtimeNanos()
    if (lastFaceSeenNs == 0L || nowNs - lastFaceSeenNs > 1_500_000_000L) return "no_face"
    if (!lastPoseOk) return "angled"
    if (lastLowLight) return "low_light"
    return "locked"
  }

  private fun sendStatusEvent(lipsState: String = computeLipsState()) {
    val payload = HashMap<String, Any?>()
    payload["running"] = (running || enrollmentActive)
    payload["mode"] = modeStr
    payload["lipsState"] = lipsState
    payload["audioQuality"] = lastAudioQuality.toDouble()
    payload["visualQuality"] = lastVisualQuality.toDouble()
    payload["cameraFps"] = (cameraController?.currentFps() ?: 0f).toDouble()
    payload["thermalThrottled"] = (cameraController?.isThermalThrottled ?: false)
    payload["lowLight"] = lastLowLight
    val camErr = lastCameraError
    if (!camErr.isNullOrEmpty()) payload["cameraError"] = camErr
    runCatching { sendEvent("onStatus", payload) }
  }

  private fun maybeEmitDiagnostic(force: Boolean = false) {
    if (!diagnosticsEnabled) return
    val nowMs = SystemClock.elapsedRealtime()
    if (!force && nowMs - lastDiagEmitMs < 100) return // <= 10 Hz
    lastDiagEmitMs = nowMs
    val payload = HashMap<String, Any?>()
    payload["timestampMs"] = System.currentTimeMillis().toDouble()
    payload["vadProb"] = (vadHistory.lastOrNull()?.prob ?: 0f).toDouble()
    payload["audioDtwDist"] = lastAudioDist.toDouble()
    payload["audioThreshold"] = currentAudioThreshold.toDouble()
    payload["lipDtwDist"] = lastLipDist.toDouble()
    payload["lipThreshold"] = currentLipThreshold.toDouble()
    payload["lipMotionRms"] = lastLipMotion.toDouble()
    payload["lipActivity"] = (lipCounter?.lastActivity ?: 0f).toDouble()
    payload["lipOnset"] = (lipCounter?.lastEffectiveOnset ?: 0f).toDouble()
    payload["lipMode"] = if (learner?.lipReady == true) "dtw" else "learn"
    payload["audioMode"] = if (learner?.audioReady == true) "dtw" else "learn"
    payload["lipSamples"] = learner?.lipSamples ?: 0
    payload["audioSamples"] = learner?.audioSamples ?: 0
    payload["headYawDeg"] = lastYaw.toDouble()
    payload["headPitchDeg"] = lastPitch.toDouble()
    payload["luma"] = lastLuma.toDouble()
    val veto = lastVetoReason ?: fusionEngine?.lastVetoReason
    if (!veto.isNullOrEmpty()) payload["lastVetoReason"] = veto
    runCatching { sendEvent("onDiagnostic", payload) }
  }

  private fun meanVad(startNs: Long, endNs: Long): Float {
    var sum = 0f
    var count = 0
    for (v in vadHistory) {
      if (v.timestampNs in startNs..endNs) {
        sum += v.prob
        count++
      }
    }
    return if (count > 0) sum / count else 0f
  }

  // ----------------------------------------------------- template helpers

  private fun parseTemplate(value: Any?): TemplateSerializer.TemplateV1? {
    if (value == null) return null
    if (value is String) {
      return runCatching { TemplateSerializer.fromJson(value) }.getOrNull()
    }
    val map = value as? Map<*, *> ?: return null
    return runCatching {
      fun has(key: String): Boolean = map.containsKey(key) && map[key] != null
      fun f(key: String): Float = (map[key] as? Number)?.toFloat()
        ?: (map[key] as? String)?.toFloatOrNull() ?: 0f
      fun i(key: String): Int = (map[key] as? Number)?.toInt()
        ?: (map[key] as? String)?.toIntOrNull() ?: 0
      fun d(key: String, fallback: Float): Float = if (has(key)) f(key) else fallback
      fun s(key: String): String = map[key] as? String ?: ""
      fun bool(key: String): Boolean = (map[key] as? Boolean) ?: (map[key] as? String) == "true"
      fun floats(v: Any?): FloatArray {
        val list = v as? List<*> ?: return FloatArray(0)
        return FloatArray(list.size) { idx -> (list[idx] as? Number)?.toFloat() ?: 0f }
      }
      fun matrix(v: Any?): Array<FloatArray> {
        val list = v as? List<*> ?: return emptyArray()
        return Array(list.size) { idx -> floats(list[idx]) }
      }
      TemplateSerializer.TemplateV1(
        version = if (map.containsKey("version")) i("version") else 1,
        extractorId = s("extractorId").ifEmpty { "oww_v1" },
        durationMs = f("durationMs"),
        audioFrameMs = d("audioFrameMs", 80f),
        lipFrameMs = d("lipFrameMs", 40f),
        audioDim = i("audioDim"),
        lipDim = i("lipDim"),
        audioTemplate = matrix(map["audioTemplate"]),
        audioWeights = floats(map["audioWeights"]),
        audioThresholdBal = f("audioThresholdBal"),
        lipTemplate = matrix(map["lipTemplate"]),
        lipWeights = floats(map["lipWeights"]),
        lipThresholdBal = f("lipThresholdBal"),
        lipMeanMotion = f("lipMeanMotion"),
        selfDistanceAudio = f("selfDistanceAudio"),
        selfDistanceLip = f("selfDistanceLip"),
        sampleCountAudio = i("sampleCountAudio"),
        sampleCountLip = i("sampleCountLip"),
        audioDistMean = f("audioDistMean"),
        audioDistStd = f("audioDistStd"),
        lipDistMean = f("lipDistMean"),
        lipDistStd = f("lipDistStd"),
        autoLearned = bool("autoLearned"),
        audioDurationMs = f("audioDurationMs"),
        lipDurationMs = f("lipDurationMs"),
      )
    }.getOrNull()
  }

  private fun templateToMap(tpl: TemplateSerializer.TemplateV1): Map<String, Any?> {
    fun listOfFloats(values: FloatArray): List<Double> = values.map { it.toDouble() }
    fun listOfMatrix(matrix: Array<FloatArray>): List<List<Double>> = matrix.map { listOfFloats(it) }
    return mapOf(
      "version" to tpl.version,
      "extractorId" to tpl.extractorId,
      "durationMs" to tpl.durationMs.toDouble(),
      "audioFrameMs" to tpl.audioFrameMs.toDouble(),
      "lipFrameMs" to tpl.lipFrameMs.toDouble(),
      "audioDim" to tpl.audioDim,
      "lipDim" to tpl.lipDim,
      "audioTemplate" to listOfMatrix(tpl.audioTemplate),
      "audioWeights" to listOfFloats(tpl.audioWeights),
      "audioThresholdBal" to tpl.audioThresholdBal.toDouble(),
      "lipTemplate" to listOfMatrix(tpl.lipTemplate),
      "lipWeights" to listOfFloats(tpl.lipWeights),
      "lipThresholdBal" to tpl.lipThresholdBal.toDouble(),
      "lipMeanMotion" to tpl.lipMeanMotion.toDouble(),
      "selfDistanceAudio" to tpl.selfDistanceAudio.toDouble(),
      "selfDistanceLip" to tpl.selfDistanceLip.toDouble(),
      "sampleCountAudio" to tpl.sampleCountAudio,
      "sampleCountLip" to tpl.sampleCountLip,
      "audioDistMean" to tpl.audioDistMean.toDouble(),
      "audioDistStd" to tpl.audioDistStd.toDouble(),
      "lipDistMean" to tpl.lipDistMean.toDouble(),
      "lipDistStd" to tpl.lipDistStd.toDouble(),
      "autoLearned" to tpl.autoLearned,
      "audioDurationMs" to tpl.audioDurationMs.toDouble(),
      "lipDurationMs" to tpl.lipDurationMs.toDouble(),
    )
  }
}

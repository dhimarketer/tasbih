# Tasbih — Software Architecture & Implementation Specification

> **Document Role**: Implementation-grade architectural blueprint intended to be executed directly by a coding agent. Every external library, open-source model, native interface, DSP formula, state machine, database schema, and verification gate is specified below so the coding agent does not have to guess.

---

## 1. Product Vision, Confirmed Scope & Non-Goals

### 1.1 Vision
A **100% offline, on-device Android mobile app** that counts repeated daily tasbih recitations hands-free while driving — whether recited **out loud**, **whispered**, or **silently by moving the lips** — without requiring the driver to look at or touch the phone.

### 1.2 Confirmed Requirements
- **Phrase profile**: Primarily short phrases (**1–2 seconds**, e.g. *SubhanAllah*, *Alhamdulillah*, *Allahu Akbar*, *Astaghfirullah*, *SubhanAllahi wa bihamdihi*), often recited back-to-back continuously with little or no pause.
- **Profiles & tracking**: Multiple saved tasbih profiles, optional per-tasbih targets (`33`, `100`, or custom), persistent daily counts, streaks, and session logs in SQLite.
- **Detection modes**: **Auto-Fusion** default for calibrated tasbihs (microphone + front camera active simultaneously; seamlessly counts audible OR silent recitations with **zero double-counting**), plus one-tap manual override (`Auto` / `Mic Only` / `Lips Only`).
- **Uncalibrated mode**: Works out of the box without calibration for any saved tasbih. `Auto`, `Mic Only`, and `Lips Only` use generic voice VAD/RMS and lip-motion burst counters immediately; optional 3-rep enrollment unlocks phrase-specific DTW matching.
- **Headless camera & privacy**: Front camera focuses strictly on lip articulation using headless frame analysis (**no live video preview is rendered during counting**; preview exists *only* during enrollment and an optional 5-second alignment check). Raw video frames and raw audio are **never saved to disk** or transmitted off-device.
- **Driving UX**: True AMOLED-black (`#000000`) screen, massive high-contrast tabular counter, small color-coded **lips-detected status dot**, and subtle chime or voice callout on milestones (`33`, `100`, target reached).
- **Calibration**: Optional quick guided **3-repetition enrollment (~10 seconds)** recited aloud while facing the camera, capturing synchronized audio and lip templates in a single pass. Short 1–2 syllable phrases are accepted (120 ms minimum rep, ≥2 audio frames, ≥2 lip frames).
- **Platform & build conventions**: Matches existing sibling mobile apps (`quranbyheart`, `taxilogs`, `fitapp`) — **Expo (~58) + React Native (0.88) + TypeScript (~6.0) + `expo-router` + `expo-sqlite`**, prebuilt `android/`, custom local **Kotlin Expo Native Module** (`modules/tasbih-detector`), and local `./build.sh` building sideloadable Android APKs into `dist/`.

### 1.3 Explicit Non-Goals (Do Not Build)
- No cloud APIs, user accounts, telemetry uploads, or remote inference.
- No open-vocabulary speech-to-text / Arabic ASR transcription (we do personalized few-shot audio+visual template spotting for user-enrolled phrases, which works in *any* language and pronunciation).
- No iOS native module in v1 (keep TypeScript/Expo UI clean and portable, with a web/iOS stub in `TasbihDetectorModule.ts` so `tsc` stays clean).
- No continuous video preview rendered while driving.

---

## 2. Adopted Open-Source Technologies & Bill of Materials

Instead of reinventing brittle computer-vision or audio-ML primitives from scratch, adopt these proven, lightweight, offline open-source components (**total bundled ML footprint ~7.6 MB**):

| Component | Open-Source Project / Artifact | Version / Source | License | Role in Tasbih |
|---|---|---|---|---|
| **Face & Lip Landmarks + Blendshapes** | **Google MediaPipe Tasks Vision** (`com.google.mediapipe:tasks-vision`) + `face_landmarker.task` (~3.6 MB) | Maven Central (pin latest stable `0.10.x` or `1.x` resolved by Gradle) · Model: `https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/latest/face_landmarker.task` · Ref: [`google-ai-edge/mediapipe-samples`](https://github.com/google-ai-edge/mediapipe-samples) | Apache-2.0 | Real-time 478 3D face landmarks + 52 pose-normalized ARKit facial blendshapes (`jawOpen`, `mouthPucker`, `mouthFunnel`, etc.) + 4×4 head-pose matrix. |
| **Neural Voice Activity Detection (Car-Noise VAD)** | **Silero VAD v5** (`snakers4/silero-vad`) · `silero_vad.onnx` (~1.8 MB) | `https://github.com/snakers4/silero-vad/raw/master/src/silero_vad/data/silero_vad.onnx` | MIT | Sub-millisecond neural speech-vs-car-noise probability at 16 kHz. Drives `audioQuality`, enrollment rep segmentation, and noise gating. |
| **Noise-Robust Neural Speech Embeddings** | **openWakeWord Shared Backbone** (`dscripka/openWakeWord`) · `melspectrogram.onnx` (~1.0 MB) + `embedding_model.onnx` (~1.2 MB) · Kotlin ref: [`Re-MENTIA/openwakeword-android-kt`](https://github.com/Re-MENTIA/openwakeword-android-kt) | `https://github.com/dscripka/openWakeWord/releases/download/v0.5.1/melspectrogram.onnx` & `.../embedding_model.onnx` | Code: Apache-2.0 · Pre-trained weights: CC-BY-NC-SA 4.0 *(see licensing note below)* | Converts 16 kHz audio into 96-dim noise-invariant neural speech embeddings every 80 ms (12.5 Hz) trained on noisy real-world speech — vastly outperforms raw MFCCs across car engine/AC/room changes. |
| **On-Device ML Runtime** | **ONNX Runtime Android** (`com.microsoft.onnxruntime:onnxruntime-android`) | Maven Central (`1.20+` / latest stable compatible with Android minSdk 26) | MIT | Runs `silero_vad.onnx`, `melspectrogram.onnx`, and `embedding_model.onnx` natively on CPU inside Kotlin with zero JS bridge overhead. |
| **Headless Front Camera** | **AndroidX CameraX** (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`) | Maven Central (`1.4.x`) | Apache-2.0 | Headless `ImageAnalysis` pipeline during driving (`Preview` unbound); `PreviewView` bound only inside `FramingPreviewView` during enrollment. |
| **Lip Feature Engineering Reference** | [`emrecigil/lip-reading-recognition`](https://github.com/emrecigil/lip-reading-recognition) | GitHub reference pattern | Open-Source | Validated mouth-centroid + scale normalization over MediaPipe inner/outer lip landmarks for short-word silent speech spotting. |
| **Optional Stage-0 Denoiser (Phase 5 fallback)** | Android `android.media.audiofx.NoiseSuppressor` (built-in) or [`k2-fsa/sherpa-onnx`](https://github.com/k2-fsa/sherpa-onnx) `gtcrn_simple.onnx` | Built-in Android SDK / Apache-2.0 | Apache-2.0 | Optional pre-denoiser if highway field tests need additional stationary noise removal. |

> **Architectural Licensing Guardrail**: Wrap the audio embedding extractor behind an `AudioFeatureExtractor` interface. Default implementation is `OpenWakeWordEmbeddingExtractor` (ideal for personal/sideloaded use — note its pre-trained weights are `CC-BY-NC-SA 4.0`). Also implement a small pure-Kotlin `MfccCmvnFeatureExtractor` (100% Apache/MIT, zero external weights) as an alternate backend selectable via config flag if commercial distribution is ever needed.

---

## 3. System Architecture & Concurrency Model

All real-time camera processing, audio capture, ONNX inference, Subsequence-DTW matching, and audio-visual fusion execute **entirely inside Kotlin** (`modules/tasbih-detector`). React Native is strictly a lightweight control, persistence, and rendering layer.

### 3.1 High-Level Dataflow

```
┌──────────────────────────────────────────────────────────────────────────────┐
│                        React Native / Expo Router UI                         │
│   Counter (AMOLED)  ·  Tasbihs  ·  Enroll Modal  ·  History  ·  Settings     │
│   SQLite (expo-sqlite): tasbihs, templates, daily_counts, sessions, settings │
└───────────────────────────────▲───────────────────────┬──────────────────────┘
                                │ Throttled JS Events   │ Async Commands
                                │ (onCount, onStatus,   │ (startSession,
                                │  onEnrollProgress)    │  enroll, setMode)
┌───────────────────────────────┴───────────────────────▼──────────────────────┐
│                  modules/tasbih-detector (Android Kotlin)                    │
│                                                                              │
│  [Thread 1: CameraAnalysisExecutor]     [Thread 2: AudioCaptureThread]       │
│  CameraX ImageAnalysis (480x360)        AudioRecord 16kHz Mono PCM           │
│    (headless, adaptive 25/5 FPS)          (VOICE_RECOGNITION + optional NS)  │
│           │                                       │                          │
│           ▼                                       ▼                          │
│  MediaPipe FaceLandmarker               [Thread 3: AudioDspExecutor]         │
│    (LIVE_STREAM, 478 pts + 52 BS)       180Hz 2nd-Order Butterworth HPF      │
│           │                                  ├──► Silero VAD v5 (512 smp)    │
│           ▼                                  └──► melspectrogram.onnx (1280) │
│  LipLandmarkExtractor (24-dim)                    → (x/10)+2, 76f/8f stride  │
│  + LipArtifactFilter (pose/yawn/luma)             → embedding_model.onnx(96d)│
│           │                                       │                          │
│           ▼                                       ▼                          │
│  [Thread 4: Single-Threaded Matching & Fusion Actor]                         │
│    • Lip Subsequence-DTW (25 Hz, ~25–50 template frames)                     │
│    • Audio Subsequence-DTW (12.5 Hz, ~12–25 template frames)                 │
│    • EnrollmentRepSegmenter + DBA TemplateBuilder (during enrollment mode)   │
│    • FusionEngine (monotonic clock, merge window, still-lips veto, cooldown) │
│    • MilestoneAnnouncer (chime / TTS + automatic audio self-mute window)     │
└──────────────────────────────────────────────────────────────────────────────┘
```

### 3.2 Threading & Memory Invariants (Mandatory)
1. **Zero UI-thread DSP/ML**: Never run ONNX, MediaPipe, DTW, or PCM reads on `Dispatchers.Main`.
2. **Single-threaded Fusion Actor**: All DTW state, ring buffers, and fusion timers live on one dedicated single-threaded `ExecutorService("tasbih-fusion")` — eliminates lock contention and race conditions between audio and camera callbacks.
3. **Strict native resource cleanup**:
   - Every CameraX `ImageProxy` **must** be closed in a `finally` block.
   - Every `OnnxTensor` and `OrtSession.Result` **must** be closed immediately after extracting primitive `FloatArray` values (`use {}` blocks) to prevent native C++ heap leaks.
4. **Throttled JS events**: Emit `onStatus` at most every `250 ms` (or immediately on state transitions); emit `onDiagnostic` only when diagnostics mode is explicitly enabled (`<= 10 Hz`).

---

## 4. Detailed Algorithm & Signal Processing Specifications

### 4.1 Visual Lip-Sync Pipeline (`camera/`)

#### A. Headless CameraX Capture (`HeadlessCameraController.kt`)
- **Use cases during counting**: Bind **only** `ImageAnalysis` to the Activity's `LifecycleOwner` using `CameraSelector.DEFAULT_FRONT_CAMERA`. Do **not** bind `Preview`.
- **Resolution & format**:
  - `ResolutionSelector` preferring `480×360` (fallback `640×480`).
  - `OUTPUT_IMAGE_FORMAT_RGBA_8888` (simplifies direct `Bitmap`/`MPImage` wrap for MediaPipe; keep `STRATEGY_KEEP_ONLY_LATEST`).
  - Extract `rotationDegrees = imageProxy.imageInfo.rotationDegrees` and pass it via `ImageProcessingOptions.builder().setRotationDegrees(rotationDegrees).build()` so portrait and landscape dashboard mounts produce upright coordinates.
- **Adaptive FPS & Thermal Protection**:
  - Track `lastProcessedNs` using `SystemClock.elapsedRealtimeNanos()`. Drop frames arriving sooner than `minFrameIntervalNs`:
    - Face locked & normal thermal: `40 ms` (`25 FPS`).
    - No face detected for `> 3.0 s`: `200 ms` (`5 FPS`) until a face reappears, then immediately restore `40 ms`.
    - `PowerManager.getCurrentThermalStatus() >= THERMAL_STATUS_SEVERE` (API 29+): `66 ms` (`15 FPS`) and emit `thermalThrottled = true` in status.
    - `mode == MIC_ONLY`: unbind CameraX completely (`0 FPS`).
- **Facial luminance estimation**: Sample mean luminance `Y = 0.299R + 0.587G + 0.114B` across a 16×16 grid inside the face bounding box (or center frame when face absent). If `luma < 28f / 255f`, flag `lowLight = true` and degrade visual quality $Q_v$.

#### B. MediaPipe Face Landmarker Configuration (`LipLandmarkExtractor.kt`)
- Model asset: `face_landmarker.task` bundled in `modules/tasbih-detector/android/src/main/assets/`.
- Options:
  - `runningMode = RunningMode.LIVE_STREAM`
  - `numFaces = 1`
  - `minFaceDetectionConfidence = 0.5f`
  - `minFacePresenceConfidence = 0.5f`
  - `minTrackingConfidence = 0.5f`
  - `outputFaceBlendshapes = true`
  - `outputFacialTransformationMatrixes = true`
  - Prefer `Delegate.CPU` as default for deterministic low-heat stability on mid-range Android devices (with optional GPU delegate flag if benchmarked faster/cooler).

#### C. Pose- & Distance-Invariant 24-Dim Lip Feature Vector
Using verified MediaPipe 478-mesh indices:
- **Reference anchors**:
  - Left eye outer corner `L_EYE = 33`, Right eye outer corner `R_EYE = 263`
  - Inter-ocular distance `IOD = hypot(R_EYE.x - L_EYE.x, R_EYE.y - L_EYE.y)` (guard `IOD >= 1e-4f`)
  - Eye-line roll angle `theta = atan2(R_EYE.y - L_EYE.y, R_EYE.x - L_EYE.x)`
  - Rotate all lip/anchor coordinates by `-theta` around mouth centroid `C = midpoint(78, 308)` and divide by `IOD`. This makes features invariant to mount distance, screen position, and head roll!
- **Key lip indices**:
  - Inner upper/lower center: `13`, `14`; inner left/right corners: `78`, `308`
  - Inner left-mid pair: `82` (upper) / `87` (lower); inner right-mid pair: `312` (upper) / `317` (lower)
  - Outer upper/lower center: `0`, `17`; outer corners: `61`, `291`
  - Nose tip `1`, Chin bottom `152`
- **Vector layout (24 floats/frame)**:
  - **Dims 0–7 (Geometric normalized ratios)**:
    - `0`: `MAR_inner = dist(13, 14) / IOD`
    - `1`: `MAR_outer = dist(0, 17) / IOD`
    - `2`: `MWR_inner = dist(78, 308) / IOD`
    - `3`: `MWR_outer = dist(61, 291) / IOD`
    - `4`: `LAR = MAR_inner / max(MWR_inner, 0.05f)`
    - `5`: `MAR_left = dist(82, 87) / IOD`
    - `6`: `MAR_right = dist(312, 317) / IOD`
    - `7`: `jawDrop = dist(1, 152) / IOD`
  - **Dims 8–17 (MediaPipe speech blendshapes, already `[0, 1]` pose-normalized)**:
    - `8`: `jawOpen`
    - `9`: `mouthClose`
    - `10`: `mouthFunnel`
    - `11`: `mouthPucker`
    - `12`: `0.5 * (mouthPressLeft + mouthPressRight)`
    - `13`: `0.5 * (mouthStretchLeft + mouthStretchRight)`
    - `14`: `mouthRollUpper`
    - `15`: `mouthRollLower`
    - `16`: `0.5 * (mouthLowerDownLeft + mouthLowerDownRight)`
    - `17`: `0.5 * (mouthUpperUpLeft + mouthUpperUpRight)`
  - **Dims 18–23 (Velocity $\Delta$ of the 6 primary articulators over $\Delta t$)**:
    - Finite differences `(v[t] - v[t-1])` for dims `0 (MAR_inner)`, `2 (MWR_inner)`, `8 (jawOpen)`, `10 (mouthFunnel)`, `11 (mouthPucker)`, `12 (mouthPress)`.
- **Smoothing & Neutral Baseline**:
  - Apply 3-frame smoothing `[0.25, 0.50, 0.25]` to dims `0..17` before computing $\Delta$ dims `18..23`.
  - Maintain a slow exponential moving baseline `restingMean[0..17]` updated **only** during low-motion idle frames (`lipMotionRms < 0.015f`) with $\alpha = 0.02$. Subtract `restingMean` from dims `0..17` so a user whose natural resting mouth is slightly open or closed yields clean zero-centered articulation curves.

#### D. Visual Quality $Q_v$ & Non-Speech Artifact Rejection (`LipArtifactFilter.kt`)
- **Head pose**: Extract yaw & pitch from MediaPipe's 4×4 `facialTransformationMatrixes` (`yaw = atan2(-m[2], m[0])`, `pitch = asin(clamp(m[6], -1, 1))` — verify row/column-major layout in unit test!).
  - If `|yaw| > 35°` or `|pitch| > 30°`, set `Q_v = 0f` and pause lip matching (do not flush valid partial history for brief <400ms mirror glances; reset DTW if away >600ms).
- **Luma quality**: Smooth ramp `lumaScore = clamp((luma - 0.08f) / 0.14f, 0f, 1f)`.
- **Combined visual quality**: `Q_v = facePresent * poseScore * lumaScore`.
- **Lip motion energy**: `lipMotionRms` = RMS of $\Delta$ dims `18..23` over the last 320 ms (8 frames).
- **Artifact vetoes** (reject candidate lip matches when any holds):
  1. **Yawn veto**: `jawOpen > 0.55f` continuously for `>= 650 ms` while `MAR_inner` velocity has `< 2` sign changes during the segment.
  2. **Smile/Laugh veto**: mean `0.5 * (mouthSmileLeft + mouthSmileRight) > 0.55f` across the candidate segment while `MAR_inner` variance is below minimum speech threshold.
  3. **Flat-line veto**: segment `mean(lipMotionRms) < max(0.012f, 0.22f * templateMeanMotion)`.

---

### 4.2 Noise-Robust Audio Pipeline (`audio/`)

#### A. PCM Capture (`AudioCaptureController.kt`)
- `AudioRecord` config: `16000 Hz`, `CHANNEL_IN_MONO`, `ENCODING_PCM_16BIT`, `MediaRecorder.AudioSource.VOICE_RECOGNITION`.
- Buffer size: `max(minBufferSize * 2, 4096)` bytes; read in `512`-sample (`32 ms`) blocks (`ShortArray(512)`).
- Attach `android.media.audiofx.NoiseSuppressor.create(audioRecord.audioSessionId)` when `NoiseSuppressor.isAvailable()` (toggleable via settings in case an OEM suppressor over-aggressively clips whispers).
- Timestamp each 512-sample chunk at end-of-read using `SystemClock.elapsedRealtimeNanos()`.

#### B. 180 Hz High-Pass Pre-Filter (`SignalDsp.kt`)
- 2nd-order Butterworth high-pass biquad at $f_c = 180\text{ Hz}, f_s = 16000\text{ Hz}$:
  - Strips car engine rumble (40–160 Hz) and road-bump thumps while preserving speech formants.
  - Precompute biquad coefficients once using standard bilinear transform ($K = \tan(\pi f_c / f_s)$, $Q = 1/\sqrt{2}$).

#### C. Neural VAD — Silero VAD v5 (`SileroVadEngine.kt`)
- Model: `silero_vad.onnx` (MIT license, 16 kHz).
- Input conversion: `floatSample = filteredShort / 32768.0f` (normalized `[-1.0f, 1.0f]`).
- Exact v5 streaming contract per `512`-sample chunk:
  - Prepend `64` context samples from the end of the previous chunk → `input` tensor shape `[1, 576]` (`Float32`).
  - `state` tensor shape `[2, 1, 128]` (`Float32`, initialized to zeros; updated from output `stateN` every step; reset on session start or >10s silence).
  - `sr` tensor shape `[1]` (`Int64`, value `16000L` — auto-inspect model input metadata on load in case an export expects `Float32` vs `Int64`).
  - Output: `speechProb = output[0][0] in [0f, 1f]`.
- Compute `audioQuality` $Q_a \in [0, 1]$ from rolling 400 ms max/mean `speechProb` combined with clipped-mic check (if >5% samples saturate at ±32767, slightly penalize).

#### D. Noise-Invariant Neural Speech Embeddings (`OpenWakeWordEmbeddingExtractor.kt`)
- Models: `melspectrogram.onnx` + `embedding_model.onnx` running via `OrtEnvironment` / `OrtSession`.
- **CRITICAL SCALING INVARIANT** (classic openWakeWord pitfall — must be verified by unit test!):
  - Unlike Silero VAD (`[-1.0f, 1.0f]`), `openWakeWord`'s `melspectrogram.onnx` expects **raw int16-scale `Float32` samples in `[-32768f, 32767f]`** (`filteredShort.toFloat()`).
  - Accumulate incoming 512-sample chunks into a FIFO ring; every time `1280` samples (`80 ms`) are available:
    1. Run `melspectrogram.onnx` with shape `[1, 1280]` (`Float32`).
    2. Apply exact required post-transform to every mel output bin:
       $$\text{mel}_{\text{norm}} = \frac{\text{mel}_{\text{raw}}}{10.0} + 2.0$$
    3. Append output mel frames (5 frames of 32 mel bins per 1280 samples; confirm exact output shape from model metadata on load, typically `[1, 1, 5, 32]`) into a rolling `melBuffer` (capacity 200 frames).
    4. Whenever `>= 8` new mel frames have accumulated and `melBuffer.size >= 76`:
       - Slice the newest `76 × 32` window into `[1, 76, 32, 1]` (`Float32`).
       - Run `embedding_model.onnx` → extract `96`-float embedding vector.
       - **L2-normalize** the 96-dim vector (`v / max(||v||_2, 1e-6f)`).
       - Emit `AudioFeatureFrame(timestampNs, vector96, vadProb)` at **12.5 Hz (every 80 ms)**!
- **Swappable Fallback (`MfccCmvnFeatureExtractor.kt`)**:
  - Implements the same `AudioFeatureExtractor` interface using pure Kotlin: 25ms Hann window / 20ms hop → 512-pt Radix-2 FFT → adaptive minimum-statistics spectral subtraction → 26-band Mel (200–7000 Hz) → DCT → 13 MFCC + 13 $\Delta$ → 3s sliding-window CMVN → L2-normalized 26-dim vector.

#### E. Uncalibrated Voice-Only Counter (`VoiceUtteranceCounter.kt`)
When a tasbih has no stored template, `template = null` still supports `Auto` / `Mic` / `Lips` (camera is only accessed in Auto/Lips). Each 32 ms (512-sample) chunk after the 180 Hz HPF is classified by Silero VAD v5 + normalized RMS energy through `VoiceUtteranceCounter`, and `OpenWakeWordEmbeddingExtractor` runs in parallel for automatic phrase-pattern learning (§4.2G):
- **Hysteresis state machine**: an utterance starts when `vadProb >= onsetVad` and `rms >= 0.5 * minPeakRms` for `onsetChunks`; it ends after `vadProb < offsetVad` for `offsetChunks` of silence. Emit a match only if duration ∈ `[minDurationMs, maxDurationMs]` and `peakRms >= minPeakRms`.
- **Monologue abort**: if an utterance exceeds `maxDurationMs` (4.5–5.0 s), abort it and stay disarmed until `offsetChunks` of silence, so radio/conversations are not sliced into counts.
- **Sensitivity presets**:
  | Preset | onsetVad | offsetVad | onsetChunks | offsetChunks | minDurationMs | maxDurationMs | minPeakRms |
  |---|---|---|---|---|---|---|---|
  | `strict` | 0.65 | 0.30 | 3 (96 ms) | 8 (256 ms) | 340 | 4500 | 0.015 |
  | `balanced` | 0.50 | 0.30 | 3 (96 ms) | 6 (192 ms) | 240 | 4500 | 0.008 |
  | `relaxed` | 0.38 | 0.25 | 2 (64 ms) | 5 (160 ms) | 180 | 5000 | 0.004 |
- **Fusion**: matches are passed to `FusionEngine` (`durationMs = 650f`, `templateMeanMotion = 0f`); `FusionEngine.muteAudioFor(...)` still suppresses self-chimes/TTS.
- **Requires a brief pause** (`offsetChunks`) between repetitions; continuous zero-pause splitting without calibration is roadmap item §12.2 #3.

#### F. Uncalibrated Lips-Only Counter (`LipUtteranceCounter.kt`)
When no template is stored, lips-only and silent Auto counting use a zero-calibration, FPS-independent mouth-articulation burst counter over `LipLandmarkExtractor` frames:
- **Lip-only activity signal (v0.1.7)**: `LipLandmarkExtractor` uses a focused 9-channel lip/speech set (`0 marInner, 1 marOuter, 4 LAR, 8 jawOpen ×0.75, 10 mouthFunnel, 11 mouthPucker, 12 mouthPress, 16 mouthLowerDown, 17 mouthUpperUp`) with **top-3 mean** of abs time-normalized deltas (`instantMotionRms`) and abs baseline-centered displacement. A single low-lag 2-frame `[0.30, 0.70]` raw smoothing is applied (no second EMA); `articulationActivity = max(lipVelocity, 0.70 * lipTop3Displacement)`. `lipMotionRms` is a time-bounded ~300 ms RMS of `lipVelocity`. Resting baseline uses time-normalized `alpha = 1 - exp(-dt/tau)` (400 ms warmup over first 1.5 s of low-velocity idle frames, then 3000 ms drift while idle) and is frozen by `setSpeechActive(...)` during active utterances. Head pose uses proper rotation decomposition (`atan2(-r20, √(r00²+r10²))`, `atan2(r21, r22)`) with relaxed yaw 48° / pitch 42° limits. Camera analysis prefers `640×480`, confidence `0.45/0.35/0.35`, and `lumaScore = ((luma - 0.04) / 0.14)`.
- **Additive noise floor**: a rolling ~2.5 s window of strictly idle samples (`!inUtterance && !aborted && activity < effectiveOnset`) yields a 25th-percentile resting floor; effective onset = `max(onsetActivity, floor + onsetMargin)`, effective offset = `max(offsetActivity, floor + offsetMargin)`, effective min peak = `max(minPeakMotion, floor + peakMargin)`. v0.1.9 cold-start burst detector (active only until 3 consistent lip reps lock streaming DTW) uses balanced margins `0.008 / 0.005 / 0.012` and closed lips alone no longer count as rest (`|| marCentered <= 0.015` removed; bilabial closure requires a real dip after ≥420 ms).
- **Time-based hysteresis + closure valley splitter**: onset when `articulationActivity >= effectiveOnset` while `quality >= minVisualQuality * 0.7`; hold/end windows are time-based. While active and elapsed ≥420 ms, an 80 ms+ lip closure valley (`activity <= 1.25 * effectiveOffset` or `|features[0]| <= 0.015`) followed by rising activity finalizes and emits the completed repetition and starts the next one, so back-to-back silent recitations with 100–120 ms closures count 5-for-5 instead of merging into `long_speech`.
- **Calibrated sessions too**: generic lip-burst counting is also used when a template exists, so silent lip reading does not silently fail on stale/mismatched lip templates. In uncalibrated AUTO, a rejected spoken phrase suppresses overlapping lip counts only when it was loud speech (`confidence >= 0.75 && peakRms >= 0.04`), never for soft whispers/noise.
- **Artifact vetoes**: completed segments run through `LipArtifactFilter.evaluateWithQuality(...)` to reject yawns, static smiles, flat-line motion, and low visual quality; peak energy includes `articulationActivity` so slow silent mouthing is not rejected as flat-line. Segments `< minDurationMs` or `> maxDurationMs` are rejected, and long continuous movement aborts until lips return to rest.
- **Sensitivity presets**:
  | Preset | onsetActivity | offsetActivity | onsetHoldMs | offsetHoldMs | minDurationMs | maxDurationMs | minPeakMotion | minVisualQuality |
  |---|---|---|---|---|---|---|---|---|
  | `strict` | 0.028 | 0.014 | 90 | 190 | 300 | 3000 | 0.020 | 0.30 |
  | `balanced` | 0.018 | 0.010 | 60 | 150 | 220 | 3000 | 0.012 | 0.20 |
  | `relaxed` | 0.012 | 0.007 | 40 | 120 | 160 | 4000 | 0.008 | 0.12 |
- **Fusion**: emitted as `Modality.LIP` matches; in `AUTO`, overlapping audible + lip bursts merge to one `audio+lip` count, and audio matches still use the still-lips veto via `lipHistory`. Camera luma falls back to the last computed frame value instead of `0f` when metadata is briefly missing, preventing visual-quality blackout.

#### G. Zero-Calibration Auto Phrase Pattern Matcher (`AutoPhraseMatcher.kt`)
Even without calibration, spoken tasbihs are verified against the phrase pattern the user is reciting:
- The first **3** voice utterances of a session are accepted and stored as openWakeWord embedding references; `TemplateBuilder.buildAudioReference` builds a DBA-averaged audio template with tightened threshold `clamp(0.10 + selfDistance * 1.0, 0.16, 0.32)`.
- Later utterances must pass a tightened duration ratio check (`0.65×–1.55×` template frames) and `normalizedDtwDistance <= threshold`; otherwise they are ignored with `lastVetoReason = "phrase_mismatch"` / `"phrase_duration"` (e.g. reciting *Astaghfirullah* while the learned phrase is *SubhanAllah*).
- In uncalibrated `AUTO`, a lip match overlapping a rejected voiced utterance within ±250 ms is suppressed when `confidence >= 0.60` and (`peakRms >= 0.012` or `duration >= 300 ms`), so unrelated spoken words cannot bypass the phrase check through lip counting.
- The UI running hint tells the user: *"first 3 reps learn the phrase pattern"*. Pause/Start starts a fresh learning session.

---

### 4.3 Streaming Subsequence-DTW Matcher (`matching/SubsequenceDtw.kt`)

Both Audio (12.5 Hz, 96-dim embeddings, $M_a \approx 12\text{–}25$ frames for a 1–2s phrase) and Visual (25 Hz, 24-dim lip features, $M_v \approx 25\text{–}50$ frames) share the **exact same generic `SubsequenceDtwMatcher` class**!

#### Exact Mathematical Recurrence
Given canonical template $T[0 \dots M-1]$ with per-frame weights $w[0 \dots M-1]$ (mean $1.0$), incoming feature frame $x_t$ at frame index $t$:

- **Per-frame local distance $c(i, t)$**:
  - For Audio (L2-normalized embeddings): Cosine distance $c(i, t) = 1.0 - \langle T[i], x_t \rangle \in [0, 2]$.
  - For Visual (lip feature vectors): Weighted combined distance $c(i, t) = 0.6 \cdot (1 - \cos(T[i], x_t)) + 0.4 \cdot \frac{\|T[i] - x_t\|_2}{\sqrt{D}}$ (retains both direction *and* amplitude so tiny micro-twitches don't match full speech!).
- **Incremental DP state** (only two arrays of length $M$ kept in memory — $O(M)$ memory, <0.15 ms/frame!):
  - Track `cost[i]`, `len[i]` (warping steps), `startFrame[i]` (input frame index where optimal subsequence began), and `vRun[i]` / `hRun[i]` (consecutive vertical/horizontal steps to enforce realistic speaking speed!).
  - **Free subsequence start** (allows zero-pause continuous back-to-back recitations):
    - `currCost[0] = w[0] * c(0, t)`, `currLen[0] = 1`, `currStart[0] = t`.
  - **Transitions for $i = 1 \dots M-1$** (symmetric Sakoe-Chiba / Itakura-like slope limit: forbid $> 2$ consecutive horizontal or $> 2$ consecutive vertical steps so 1 syllable can never stretch into an entire phrase):
    - Diagonal `(i-1, t-1)` (preferred, step weight `1.0`)
    - Horizontal `(i, t-1)` (slower speech, only if `hRun < 2`, step weight `1.05`)
    - Vertical `(i-1, t)` (faster speech, only if `vRun < 2`, step weight `1.05`)
    - Pick predecessor minimizing `(predCost + w[i] * stepWeight * c(i, t)) / (predLen + 1)`.
  - **Normalized match score at frame $t$**:
    $$D(t) = \frac{\text{currCost}[M - 1]}{\text{currLen}[M - 1]}$$
    with matched input span `spanFrames = t - currStart[M - 1] + 1` and matched duration `spanMs = spanFrames * framePeriodMs`.

#### Local-Minimum Peak Picker & Guards
A candidate `MatchEvent(modality, startNs, endNs, distance, confidence, durationMs)` is emitted when ALL hold:
1. **Duration bound**: `spanMs in [0.50 * L0_ms, 1.75 * L0_ms]` (computed from actual elapsed timestamps, not a hardcoded FPS).
2. **Threshold check**: `D(t) <= threshold`.
3. **Local minimum confirmation**: Hold the best valley `(t_best, D_best)` until `lookaheadMs` (`160 ms`) elapses without a lower `D(t)` (prevents firing prematurely halfway through the last syllable!).
4. **Modality activity gate**:
   - Audio: mean Silero `vadProb` across `[startNs, endNs]` `>= 0.25f`.
   - Visual: `LipArtifactFilter` passes (no yawn/smile/flat-line) and mean `Q_v >= 0.45f`.
5. **Non-overlapping refractory guard**: `startNs >= lastEmittedEndNs - 150ms` AND `endNs - lastEmittedEndNs >= 0.55 * L0_ms`.
6. **Confidence mapping**: `confidence = clamp(1.0f - (D_best / (threshold * 1.25f)), 0f, 1f)`.

---

### 4.4 Guided 3-Rep Enrollment & DBA Template Builder (`matching/TemplateBuilder.kt`)

1. **Capture**: During enrollment, BOTH `AudioCaptureController` and `HeadlessCameraController` (plus `FramingPreviewView`) run simultaneously on the shared monotonic clock.
2. **Automatic Rep Segmentation**:
   - Prompt user: *"Recite your tasbih aloud 3 times at a natural pace, pausing briefly between each. Short phrases only need a moment."*
   - Lock recording after 1.0 s of valid face/light (`lumaScore >= 0.5f`), then segment each repetition using Silero VAD hysteresis:
     - Rep starts when `vadProb >= 0.45f` for `>= 64 ms` (prepend `120 ms` lead-in for initial plosives/lip-prep!).
     - Rep ends when `vadProb < 0.32f` for `>= 256 ms` (end at `lastSpeechNs + 120 ms` tail for final lip closure!).
     - Reject segments `< 120 ms` silently (cough/click) or `> 6000 ms` (ask user to pause slightly between reps).
   - Slice BOTH the audio embedding sequence `A_k` and the exact timestamp-aligned lip feature sequence `V_k` for each rep $k \in \{1..3\}$. Accept a rep when `audioSlice.size >= 2` and `lipSlice.size >= 2` (short phrases like *SubhanAllah* count with a few frames).
   - Emit `onEnrollmentProgress(repsCaptured = k, targetReps = 3, lastDurationMs)` after each rep; support `redoLastRep()` if the user sneezed/stumbled.
3. **Canonical Template Construction via DTW Barycenter Averaging (DBA)**:
   - Choose the rep with median length as initial barycenter $T^{(0)}$ (length $M$).
   - Run **3 iterations of DBA**: DTW-align every rep $k \in \{1..3\}$ to $T^{(r)}$, average all aligned vectors at each template index $i$, re-normalize (L2 for audio embeddings).
   - Compute per-frame consistency weight $w[i] = \text{clamp}(1 / (0.15 + \text{std}_k(i)), 0.5, 2.0)$ normalized to mean `1.0` (automatically prioritizes the most repeatable syllables/lip movements!).
   - Compute median duration $L_0$, mean lip motion energy `templateMeanMotion`, and **intra-enrollment self-distance** $d_{\text{self}} = \text{mean}_{k=1..3}\text{DTW}(R_k, T)$.
4. **Auto-Calibrated Personal Thresholds**:
   - Base balanced thresholds:
     - $\theta_{a,\text{bal}} = \text{clamp}(d_{\text{self},a} \times 1.65, \; 0.18, \; 0.52)$
     - $\theta_{v,\text{bal}} = \text{clamp}(d_{\text{self},v} \times 1.65, \; 0.14, \; 0.45)$
   - Sensitivity multipliers applied at runtime without re-enrolling:
     - `STRICT`: `0.82×` · `BALANCED`: `1.00×` · `RELAXED`: `1.18×`
5. **Template Size**: ~20 × 96 floats (audio) + ~40 × 24 floats (lip) = ~2,900 floats ≈ **12–20 KB** serialized JSON/base64 in SQLite. Raw audio & video frames are discarded immediately on completion.

---

### 4.5 Audio-Visual Fusion State Machine (`matching/FusionEngine.kt`)

| Case | Condition | Action | Count Delta | Emitted `source` |
|---|---|---|---|---|
| **1. Self-Chime Mute** | `nowNs <= audioMutedUntilNs` & modality is `AUDIO` | Drop audio match (lip matcher remains active!) | `0` | — |
| **2. Cross-Modal Merge (Deduplication)** | New match from modality $B$ overlaps existing counted event from modality $A$ within `[A.start - 150ms, A.end + max(350ms, 0.45 * L0)]` | Absorb & upgrade existing event metadata (do NOT double-count!) | `0` | *(upgrade to `audio+lip`)* |
| **3. Still-Lips Anti-Radio Veto** | `mode == AUTO` AND modality is `AUDIO` AND `Q_v >= 0.70f` across the audio span AND `maxLipMotionRms < max(0.010f, 0.18f * templateMeanMotion)` | **VETO** (driver's lips clearly did not move — likely car radio or passenger!) | `0` | *(diagnostic log: `veto_still_lips`)* |
| **4. Refractory Guard** | `match.endNs - lastCountEndNs < 0.55 * L0_ms` | Ignore duplicate tail trigger | `0` | — |
| **5. Valid Audible Count** | Modality is `AUDIO`, passes gates 1–4 (`mode in {AUTO, MIC_ONLY}`) | Increment counter, open merge window for `LIP` | `+1` | `"audio"` |
| **6. Valid Silent Lip Count** | Modality is `LIP`, passes gates 2 & 4 (`mode in {AUTO, LIP_ONLY}`) | Increment counter, open merge window for `AUDIO` | `+1` | `"lip"` |

> **Latency & UX Note**: Emit `+1` immediately when the first modality confirms (~160 ms after phrase ends) rather than waiting for the slower modality; if the second modality confirms within the merge window, emit an optional lightweight `onCountConfirmed(countId, source = "audio+lip")` update without incrementing the counter.

---

### 4.6 Milestone Audio & TTS Engine (`feedback/MilestoneAnnouncer.kt`)
- Supports 4 user settings: `chime`, `voice` (Android `TextToSpeech` announcing `"33"`, `"66"`, `"100, target complete"`), `haptic`, or `silent`.
- Default milestone triggers: every `33`, every `100`, and when `count == targetCount` (configurable per tasbih/globally).
- **Car-Bluetooth-safe audio focus**: Request `AudioFocusRequest` with `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` and `USAGE_ASSISTANCE_SONIFICATION` (chime) / `USAGE_ASSISTANT` (TTS), abandoning focus immediately on completion so navigation or podcasts duck smoothly and resume.
- **Self-count prevention**: Before playing sound, call `fusionEngine.muteAudioFor(durationMs + 350L)` so the microphone never mistakes the app's chime or TTS for a recitation!

---

## 5. Native ↔ JavaScript Bridge Contract

File: `modules/tasbih-detector/src/TasbihDetector.types.ts`

```ts
export type DetectorMode = 'auto' | 'mic' | 'lip';
export type SensitivityPreset = 'strict' | 'balanced' | 'relaxed';
export type CountSource = 'audio' | 'lip' | 'audio+lip';
export type LipsLockState = 'locked' | 'angled' | 'low_light' | 'no_face' | 'disabled';
export type FeedbackType = 'chime' | 'voice' | 'haptic' | 'silent';

export interface TasbihTemplateV1 {
  version: 1;
  extractorId: 'oww_v1' | 'mfcc_cmvn_v1';
  durationMs: number;            // L0 median phrase duration
  audioFrameMs: number;          // 80 for oww_v1
  lipFrameMs: number;            // 40 (25 FPS)
  audioDim: number;              // 96 for oww_v1
  lipDim: number;                // 24
  audioTemplate: number[][];     // [M_a][audioDim]
  audioWeights: number[];        // [M_a]
  audioThresholdBal: number;     // calibrated balanced threshold
  lipTemplate: number[][];       // [M_v][lipDim]
  lipWeights: number[];          // [M_v]
  lipThresholdBal: number;       // calibrated balanced threshold
  lipMeanMotion: number;         // baseline speech lip RMS
  selfDistanceAudio: number;
  selfDistanceLip: number;
}

export interface StartSessionOptions {
  tasbihId: string;
  template?: TasbihTemplateV1 | null; // null/omitted = uncalibrated mic-only voice counting
  mode: DetectorMode;
  sensitivity: SensitivityPreset;
  useHardwareNoiseSuppressor: boolean;
  diagnosticsEnabled: boolean;
}

export interface CountEvent {
  eventId: string;
  tasbihId: string;
  timestampMs: number;
  source: CountSource;
  confidence: number;            // 0..1
  durationMs: number;
}

export interface CountConfirmedEvent {
  eventId: string;
  source: 'audio+lip';
  confidence: number;
}

export interface DetectorStatusEvent {
  running: boolean;
  mode: DetectorMode;
  lipsState: LipsLockState;
  audioQuality: number;          // 0..1
  visualQuality: number;         // 0..1
  cameraFps: number;
  thermalThrottled: boolean;
  lowLight: boolean;
  cameraError?: string;
}

export interface EnrollmentProgressEvent {
  state: 'aligning' | 'recording' | 'building' | 'completed' | 'error';
  lipsReady: boolean;
  repsCaptured: number;
  targetReps: number;
  lastRepDurationMs?: number;
  liveVadProb: number;
  liveLipMotion: number;
  template?: TasbihTemplateV1;
  errorMessage?: string;
}

export interface DiagnosticEvent {
  timestampMs: number;
  vadProb: number;
  audioDtwDist: number;
  audioThreshold: number;
  lipDtwDist: number;
  lipThreshold: number;
  lipMotionRms: number;
  headYawDeg: number;
  headPitchDeg: number;
  luma: number;
  lastVetoReason?: string;
}

export interface HardwareAdjustEvent {
  delta: 1 | -1;
}

export interface TasbihDetectorEvents {
  onCount(event: CountEvent): void;
  onCountConfirmed(event: CountConfirmedEvent): void;
  onStatus(event: DetectorStatusEvent): void;
  onEnrollmentProgress(event: EnrollmentProgressEvent): void;
  onDiagnostic(event: DiagnosticEvent): void;
  onHardwareAdjust(event: HardwareAdjustEvent): void;
}
```

### Native Module Methods (`TasbihDetectorModule`)
- `startSession(options: StartSessionOptions): Promise<void>` (with `template` null/omitted → uncalibrated mic-only voice counting, forced `mic` mode, no camera pipeline and no openWakeWord load)
- `stopSession(): Promise<void>`
- `setMode(mode: DetectorMode): Promise<void>`
- `setSensitivity(sensitivity: SensitivityPreset): Promise<void>`
- `setDiagnosticsEnabled(enabled: boolean): Promise<void>`
- `startEnrollment(targetReps: number): Promise<void>` (default `4`)
- `redoLastRep(): Promise<void>`
- `cancelEnrollment(): Promise<void>`
- `announceMilestone(type: FeedbackType, text?: string): Promise<void>` (automatically triggers `fusionEngine.muteAudioFor(...)`)
- `setVolumeButtonIntercept(enabled: boolean): Promise<void>` (emits `onHardwareAdjust({ delta: +1 | -1 })` when enabled during active sessions)
- Native View Export: `TasbihFramingPreviewView` (used **only** inside `enroll/[id].tsx` and the optional 5-second `FramingCheckModal.tsx`).

---

## 6. Database Schema (`src/db/schema.ts`, `expo-sqlite`)

```sql
CREATE TABLE IF NOT EXISTS schema_meta (
  key TEXT PRIMARY KEY NOT NULL,
  value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS tasbihs (
  id TEXT PRIMARY KEY NOT NULL,
  name TEXT NOT NULL,
  arabic_label TEXT,
  target_count INTEGER,                     -- NULL = open counter; e.g. 33, 100
  sensitivity TEXT NOT NULL DEFAULT 'balanced',
  template_json TEXT,                       -- NULL until calibrated
  enrolled_at INTEGER,                      -- epoch ms
  sort_order INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS daily_counts (
  date_key TEXT NOT NULL,                   -- local YYYY-MM-DD
  tasbih_id TEXT NOT NULL,
  count INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (date_key, tasbih_id),
  FOREIGN KEY (tasbih_id) REFERENCES tasbihs(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS sessions (
  id TEXT PRIMARY KEY NOT NULL,
  tasbih_id TEXT NOT NULL,
  started_at INTEGER NOT NULL,
  ended_at INTEGER,
  total_count INTEGER NOT NULL DEFAULT 0,
  audio_count INTEGER NOT NULL DEFAULT 0,
  lip_count INTEGER NOT NULL DEFAULT 0,
  fused_count INTEGER NOT NULL DEFAULT 0,
  manual_adjust INTEGER NOT NULL DEFAULT 0,
  mode TEXT NOT NULL DEFAULT 'auto',
  FOREIGN KEY (tasbih_id) REFERENCES tasbihs(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS settings (
  key TEXT PRIMARY KEY NOT NULL,
  value TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_started_at ON sessions(started_at DESC);
CREATE INDEX IF NOT EXISTS idx_daily_counts_date ON daily_counts(date_key DESC);
```

### Pre-Seeded Starter Tasbihs (Inserted on First Launch, Uncalibrated)
1. **SubhanAllah** (`سُبْحَانَ اللَّهِ`, default target `33`)
2. **Alhamdulillah** (`الْحَمْدُ لِلَّهِ`, default target `33`)
3. **Allahu Akbar** (`اللَّهُ أَكْبَرُ`, default target `33`)
4. **Astaghfirullah** (`أَسْتَغْفِرُ اللَّهَ`, default target `100`)
5. **SubhanAllahi wa bihamdihi** (`سُبْحَانَ اللَّهِ وَبِحَمْدِهِ`, default target `100`)

### Persistence Durability Rule
Every `+1` count (or `-1` undo) executes an **immediate SQLite transaction** updating `daily_counts` (atomic `INSERT ... ON CONFLICT DO UPDATE`) and `sessions` so an OS kill or battery drain mid-drive loses zero counts.

---

## 7. UI/UX & Driving Safety Specification

### 7.1 Design Tokens (AMOLED Dark-First)
- Background: `#000000` (true black to eliminate nighttime windshield glare and save OLED battery).
- Elevated cards: `#0D110F` with hairline border `#1E2923`.
- Primary counter text: `#F4FBF7` (`fontVariant: ['tabular-nums']`, `144–172px`, bold).
- Accent emerald: `#10B981` (lips locked, progress arc, active state).
- Amber warning: `#F59E0B` (low light / head angled — audio still active).
- Muted slate: `#64748B` (face absent / mic-only mode).

### 7.2 Screens & Key Behaviors
1. **Counter Tab (`src/app/(tabs)/index.tsx`)**
   - Top bar: Active tasbih selector pill (disabled/locked behind confirmation while actively running so bumps don't switch tasbihs) + tiny `Align` icon (opens 5s `FramingCheckModal` when parked).
   - Center hero: Huge tabular count inside a minimal thin SVG progress ring (when target is set) + subtitle `Today: 132 · Target: 100`.
   - Fleeting source pulse: Small icon (`🎤` / `👄` / `🎤+👄`) fades in for `600 ms` on each count, then disappears.
   - Status row (zero video preview!):
     - **Lips Status Dot** (`10px` circle + 1-word label: `Lips Ready` / `Dim Light` / `Turned` / `No Face` / `Mic Only`).
     - **Mode pill**: Cycles `Auto` → `Mic` → `Lips` for both calibrated and uncalibrated tasbihs (uncalibrated modes use generic VAD/RMS + lip-burst counters).
   - Bottom controls: Giant full-width **Start / Pause** button (`64px` height, haptic feedback) that is always available — uncalibrated tasbihs label it **`Start (Voice)`** and show a secondary **`Calibrate`** button beside `-1` / `Reset` when paused. `-1` / `Reset` are shown cleanly when paused (or `-1` via Volume Down while driving if enabled).
   - Keep screen awake (`useKeepAwake()` from `expo-keep-awake`) while running; optional auto-dim after 30s (renders an extra dark overlay keeping the counter readable at ~30% luminance; tap anywhere to brighten).
   - Optional **Night-Assist Glow** toggle: thin soft-white `12px` low-glare top bezel glow (~12% opacity) *only* when user enables it and `lowLight` triggers.

2. **Tasbihs Tab (`src/app/(tabs)/tasbihs.tsx`)**
   - Lists saved tasbihs with Arabic label, today's total, target pill, calibrated/uncalibrated badge, and one-tap **Calibrate** or **Select**.
   - `+ Custom Tasbih` modal (Name, optional Arabic text, Target preset `33` / `100` / `None` / Custom).
   - Context actions: Re-calibrate, Edit Target, Delete.

3. **Guided Enrollment Screen (`src/app/enroll/[id].tsx`)**
   - Step 1 (**Align**, 2s): Mounts `TasbihFramingPreviewView` inside a centered oval with live `"Lips Ready ✓"` badge.
   - Step 2 (**Record 3 Reps**, ~8s): Shows 3 large progress circles (`1 / 3 → 3 / 3`), real-time mic+lip activity bar, and a `Redo Last` button. Automatically transitions when rep 3 finishes. Calibration is optional — short phrases already work out of the box without enrollment.
   - Step 3 (**Quick Verification**, optional/skippable): Runs the newly built template live — *"Say it once out loud, then once silently with your lips!"* — with live `Strict` / `Balanced` / `Relaxed` segmented control and `Save & Drive` button.

4. **History Tab (`src/app/(tabs)/history.tsx`)**
   - Today's aggregate count + active streak days + 7-day bar chart (`react-native-svg`).
   - Per-tasbih daily breakdown & chronological session list (timestamp, tasbih name, count, duration, audible vs silent ratio).

5. **Settings Tab (`src/app/(tabs)/settings.tsx`)**
   - Default mode (`Auto` / `Mic` / `Lips`), global default sensitivity (`Strict` / `Balanced` / `Relaxed`).
   - Milestone interval (`Every 33`, `Every 100`, `Target Only`, `Off`) & Feedback style (`Chime`, `Voice/TTS`, `Haptic`, `Silent`) + `Test Sound` button.
   - Driving ergonomics: Auto-dim screen after 30s, Volume-Down `-1` / Volume-Up `+1` while active, Night-Assist subtle glow, Hardware Noise Suppressor toggle.
   - **Developer / Car-Tuning Diagnostics**: Toggle `Diagnostic HUD` overlay on Counter screen (shows live `vadProb`, `audioDtwDist/thresh`, `lipDtwDist/thresh`, `lipMotionRms`, `yaw/pitch`, `luma`, and `lastVetoReason`).

---

## 8. Complete Repository Layout

```
tasbih/
├── AGENTS.md
├── PLAN.md
├── app.json
├── app.config.js
├── package.json
├── tsconfig.json
├── build.sh
├── scripts/
│   └── fetch-models.sh                        # Downloads + SHA256-verifies 4 offline models
├── assets/
│   ├── images/                                # icon.png, adaptive icons, splash-icon.png
│   └── audio/
│       └── milestone_chime.wav                # Gentle short (~300ms) chime bundled into raw/
├── android/                                   # Prebuilt Android project (managed via build.sh)
├── modules/
│   └── tasbih-detector/
│       ├── expo-module.config.json
│       ├── index.ts
│       ├── src/
│       │   ├── TasbihDetector.types.ts
│       │   ├── TasbihDetectorModule.ts
│       │   ├── TasbihDetectorModule.web.ts
│       │   └── TasbihFramingPreviewView.tsx
│       └── android/
│           ├── build.gradle                   # CameraX, MediaPipe Tasks Vision, ONNX Runtime, JUnit
│           └── src/
│               ├── main/
│               │   ├── AndroidManifest.xml
│               │   ├── assets/                # Gitignored large binaries fetched by fetch-models.sh
│               │   │   ├── face_landmarker.task
│               │   │   ├── silero_vad.onnx
│               │   │   ├── melspectrogram.onnx
│               │   │   └── embedding_model.onnx
│               │   └── java/expo/modules/tasbihdetector/
│               │       ├── TasbihDetectorModule.kt
│               │       ├── FramingPreviewView.kt
│               │       ├── VolumeKeyDispatcher.kt
│               │       ├── camera/
│               │       │   ├── HeadlessCameraController.kt
│               │       │   ├── LipLandmarkExtractor.kt
│               │       │   ├── LipArtifactFilter.kt
│               │       │   └── LipUtteranceCounter.kt
│               │       ├── audio/
│               │       │   ├── AudioCaptureController.kt
│               │       │   ├── BiquadHighPassFilter.kt
│               │       │   ├── SileroVadEngine.kt
│               │       │   ├── AudioFeatureExtractor.kt
│               │       │   ├── OpenWakeWordEmbeddingExtractor.kt
│               │       │   ├── MfccCmvnFeatureExtractor.kt
│               │       │   └── VoiceUtteranceCounter.kt
│               │       ├── matching/
│               │       │   ├── SubsequenceDtwMatcher.kt
│               │       │   ├── TemplateBuilder.kt
│               │       │   ├── AutoPhraseMatcher.kt
│               │       │   ├── TemplateSerializer.kt
│               │       │   └── FusionEngine.kt
│               │       └── feedback/
│               │           └── MilestoneAnnouncer.kt
│               └── test/java/expo/modules/tasbihdetector/
│                   ├── BiquadHighPassFilterTest.kt
│                   ├── LipLandmarkExtractorTest.kt
│                   ├── LipArtifactFilterTest.kt
│                   ├── SubsequenceDtwMatcherTest.kt
│                   ├── TemplateBuilderTest.kt
│                   ├── FusionEngineTest.kt
│                   ├── VoiceUtteranceCounterTest.kt
│                   ├── LipUtteranceCounterTest.kt
│                   └── AutoPhraseMatcherTest.kt
├── src/
│   ├── app/
│   │   ├── _layout.tsx
│   │   ├── (tabs)/
│   │   │   ├── _layout.tsx
│   │   │   ├── index.tsx
│   │   │   ├── tasbihs.tsx
│   │   │   ├── history.tsx
│   │   │   └── settings.tsx
│   │   └── enroll/[id].tsx
│   ├── db/
│   │   ├── schema.ts
│   │   ├── client.ts
│   │   └── repository.ts
│   ├── store/
│   │   └── useTasbihStore.ts
│   ├── services/
│   │   ├── detectorBridge.ts
│   │   └── milestones.ts
│   └── components/
│       ├── CounterDisplay.tsx
│       ├── StatusIndicator.tsx
│       ├── DiagnosticOverlay.tsx
│       └── FramingCheckModal.tsx
└── tests/
    ├── repository.test.ts
    └── milestones.test.ts
```

---

## 9. Build, Model Provisioning & Conventions (`AGENTS.md`, `build.sh`, `scripts/fetch-models.sh`)

Follow the exact conventions established in `taxilogs` and `quranbyheart`:
1. **`scripts/fetch-models.sh`**:
   - Idempotently downloads `face_landmarker.task`, `silero_vad.onnx`, `melspectrogram.onnx`, and `embedding_model.onnx` into `modules/tasbih-detector/android/src/main/assets/` if missing, records/verifies SHA-256 checksums, and exits non-zero if any file is missing or truncated.
   - Called automatically at the start of `./build.sh`.
2. **`build.sh`**:
   - Modes: default incremental release APK (`dist/tasbih-<version>-release.apk`), `--fast` / `--replace`, `--debug`, `--clean`, `--clean-only`, `--keep-old`, `--install` (`adb install -r`).
   - Signs sideloadable release APKs with a persistent debug keystore backed up in `~/.config/tasbih/debug.keystore` so subsequent builds install cleanly as upgrades over previous APKs without uninstalling user SQLite data.
   - Ensures `android/app/build.gradle` sets `androidResources { noCompress += ["task", "onnx"] }` so MediaPipe and ONNX Runtime can memory-map bundled model assets without decompression overhead!
3. **`AGENTS.md`**:
   - Document: always use `./build.sh` (not raw Gradle) for APK builds; bump version in `package.json`, `app.json`, and `android/app/build.gradle` before new release builds (or pass `--fast`); run `npm run typecheck`, `npm test`, and Kotlin JVM tests before claiming completion.
4. **Permissions (`app.json` + `app.config.js`)**:
   - Required permissions: `android.permission.CAMERA`, `android.permission.RECORD_AUDIO`, `android.permission.VIBRATE`.
   - Block unnecessary inherited permissions (`SYSTEM_ALERT_WINDOW`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`) via `app.config.js` just like `taxilogs`.

---

## 10. Phased Implementation Plan & Exit Gates (For the Coding Agent)

Execute phases strictly in order. Do not advance to the next phase until every exit gate for the current phase passes.

### Phase 1 — Project Scaffold, Model Asset Pipeline & Build System
- **Deliverables**:
  - Initialize Expo (~58) + RN (0.88) + TypeScript (~6.0) + `expo-router` + `expo-sqlite` + `expo-keep-awake` + `expo-haptics` + `react-native-svg` + `zustand` (matching sibling `taxilogs`/`fitapp` dependency pins).
  - Create `app.json`, `app.config.js`, `AGENTS.md`, `scripts/fetch-models.sh`, and `build.sh`.
  - Run `scripts/fetch-models.sh` and verify all 4 offline models download cleanly and are readable.
  - Scaffold `modules/tasbih-detector` (Expo module config, Kotlin stub, TS types from §5) and run `expo prebuild --platform android` once to generate `android/`.
  - Configure `noCompress += ["task", "onnx"]` in `android/app/build.gradle` and add CameraX, MediaPipe Tasks Vision, and ONNX Runtime Android dependencies in `modules/tasbih-detector/android/build.gradle`.
- **Exit Gate**:
  - `npm run typecheck` passes with 0 errors.
  - `./build.sh --debug` succeeds and outputs `dist/tasbih-0.1.0-debug.apk`.

### Phase 2 — Pure Kotlin DSP, Lip Geometry, Subsequence-DTW & Fusion Engine (TDD)
- **Deliverables**:
  - Implement `BiquadHighPassFilter.kt`, `LipLandmarkExtractor.kt`, `LipArtifactFilter.kt`, `SubsequenceDtwMatcher.kt`, `TemplateBuilder.kt`, `TemplateSerializer.kt`, `FusionEngine.kt`, and `MfccCmvnFeatureExtractor.kt`.
  - Write unit tests in `modules/tasbih-detector/android/src/test/`:
    - `BiquadHighPassFilterTest`: 80 Hz sine attenuated `> 12 dB`, 1000 Hz sine preserved `within 1 dB`.
    - `LipLandmarkExtractorTest`: rotating landmarks by ±20° and scaling by 0.5×–2.0× produces identical geometric ratios within `1e-3`.
    - `LipArtifactFilterTest`: sustained open mouth (yawn) and wide static smile are rejected; oscillating speech passes.
    - `SubsequenceDtwMatcherTest`: detects 5 back-to-back zero-pause repetitions at `0.8×`, `1.0×`, and `1.3×` speeds with 0 false positives on random noise vectors.
    - `TemplateBuilderTest`: 4 slightly time-warped synthetic reps produce accurate DBA template, valid `L0`, and sane self-calibrated thresholds.
    - `FusionEngineTest`:
      - Simultaneous audio + lip within ±250 ms emits **exactly 1 count** (upgraded to `audio+lip`).
      - Audio firing while `Q_v = 0.9` and `lipMotionRms = 0.002` is **vetoed** (`veto_still_lips`) in `AUTO` mode, but **accepted** in `MIC_ONLY` mode.
      - Audio firing during `muteAudioFor(1500)` is dropped while lip firing still counts.
      - Two triggers closer than `0.55 * L0` are deduplicated.
- **Exit Gate**:
  - `(cd android && ./gradlew :tasbih-detector:testDebugUnitTest)` passes 100%.

### Phase 3 — Native Hardware Integration (CameraX, MediaPipe, AudioRecord, ONNX, Enrollment & Announcer)
- **Deliverables**:
  - Implement `SileroVadEngine.kt` and `OpenWakeWordEmbeddingExtractor.kt` (dynamically verifying tensor names/shapes on session init and closing every native tensor/result).
  - Implement `AudioCaptureController.kt` (high-priority thread, optional hardware `NoiseSuppressor`, clean start/stop lifecycle).
  - Implement `HeadlessCameraController.kt` (headless `ImageAnalysis`, MediaPipe `LIVE_STREAM`, rotation handling, adaptive 25/5 FPS, thermal throttling, luma extraction) and `FramingPreviewView.kt` (enrollment/alignment preview only).
  - Implement `MilestoneAnnouncer.kt` (bundled chime + Android `TextToSpeech` + `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` + `fusionEngine.muteAudioFor(...)`).
  - Wire full enrollment state machine, live session lifecycle, `VolumeKeyDispatcher.kt` (hooked cleanly in `MainActivity.kt`), and throttled event emission in `TasbihDetectorModule.kt`.
- **Exit Gate**:
  - `npm run typecheck` passes.
  - `./build.sh --debug` compiles native Kotlin + ONNX + MediaPipe + CameraX cleanly with zero warnings/errors.

### Phase 4 — SQLite Layer, AMOLED Driving UI, Guided Enrollment & History
- **Deliverables**:
  - Implement `src/db/schema.ts`, `client.ts`, `repository.ts` (including starter tasbih seeding and atomic daily/session upserts) + `src/services/milestones.ts` + `src/services/detectorBridge.ts` + `src/store/useTasbihStore.ts`.
  - Write TypeScript unit tests (`tests/repository.test.ts`, `tests/milestones.test.ts`) runnable via `npm test` (`node --import tsx --test tests/*.test.ts`).
  - Build all 5 screens (`Counter`, `Tasbihs`, `Enroll/[id]`, `History`, `Settings`) and components (`CounterDisplay`, `StatusIndicator`, `DiagnosticOverlay`, `FramingCheckModal`) matching §7 design tokens and safety rules.
  - Handle runtime permission requests (`CAMERA`, `RECORD_AUDIO`) gracefully: if camera is denied, allow `Mic Only` mode with clear prompt; if mic is denied, allow `Lips Only` mode.
- **Exit Gate**:
  - `npm run typecheck` passes.
  - `npm test` passes.
  - `(cd android && ./gradlew :tasbih-detector:testDebugUnitTest)` passes.
  - `./build.sh` builds a signed release APK (`dist/tasbih-0.1.0-release.apk`).

### Phase 5 — On-Device Validation & Calibration Tuning Checklist
Run on a physical Android device (`./build.sh --install`) with Diagnostic HUD enabled:
1. **Enrollment sanity**: Enroll *SubhanAllah* (3 reps) in ~8–10 seconds; verify `audioThresholdBal` and `lipThresholdBal` are non-zero and reasonable; verify instant test screen ticks on 1 aloud + 1 silent rep.
2. **Zero double-count test (`Auto`, quiet)**: Recite 33× out loud while facing front camera → counter reads `33` (±1), majority tagged `audio+lip`.
3. **Silent lip-sync test (`Auto` & `Lips Only`)**: Recite 33× moving lips silently → counter reads `33` (±2); yawn 3×, smile 3×, turn head left/right 3× → `0` false counts.
4. **Noisy environment test (`Auto` & `Mic Only`)**: Play car cabin/highway/AC noise nearby (or test in moving car) while reciting aloud → audio still tracks; drop voice to silent lips → lip engine continues counting seamlessly.
5. **Anti-radio veto test (`Auto`)**: Play someone else's speech / radio loud near phone while keeping driver lips still facing camera → `0` false counts (`lastVetoReason = veto_still_lips`).
6. **Self-chime immunity**: Reach `33` with Voice/TTS milestone enabled → app announces `"33"` and does **not** jump to `34`.
7. **Low-light & thermal check**: Cover front camera / dim room → status dot turns amber (`Dim Light`), audio continues counting; run 20-minute session → check device temperature & memory stability.
8. **Uncalibrated zero-calibration startup**: On a fresh/uncalibrated tasbih, confirm `Auto` / `Mic Only` / `Lips Only` all work immediately without calibration (audible voice via VAD/RMS, silent lips via motion bursts, and fused `audio+lip` counts with no double-counting), and that optional Calibrate accepts short phrases in 3 reps.
9. **Align / Calibrate preview & regression checks**: Tapping **Align** shows a live mirrored front-camera oval with status updates and auto-closes after 5 s; **Calibrate** advances after the 1.0 s lock, captures 3 reps (including short phrases like *SubhanAllah*), completes Step 3, and calibrating a **2nd** tasbih starts from a clean state; switching modes mid-session requests any missing permission; calibrating during an active session properly closes the prior SQLite session (`ended_at` set).

---

## 11. Critical Pitfalls & Guardrails for the Coding Agent

1. **Audio Input Scaling Mismatch**: Silero VAD v5 expects `Float32` in `[-1.0f, 1.0f]`; `openWakeWord`'s `melspectrogram.onnx` expects `Float32` in **`[-32768f, 32767f]`** (`short.toFloat()`). Mixing these silently breaks detection!
2. **Mandatory Mel Normalization**: Always apply `(mel / 10.0f) + 2.0f` to `melspectrogram.onnx` output before feeding `embedding_model.onnx`. Without it, embeddings collapse.
3. **Silero VAD v5 64-Sample Context**: Do NOT pass raw 512 samples directly to Silero VAD v5; prepend the last 64 samples of the previous chunk to form `[1, 576]` (and verify `sr` tensor type from `ortSession.inputInfo["sr"]`).
4. **Compressed APK Assets Break Native Memory-Mapping**: Ensure `noCompress += ["task", "onnx"]` is set in `android/app/build.gradle`.
5. **ONNX & CameraX Native Leaks**: Always `.close()` every `OnnxTensor`, `OrtSession.Result`, and `ImageProxy` in `try/finally` or Kotlin `.use {}`.
6. **Camera Rotation**: Never assume portrait sensor orientation — always forward `imageProxy.imageInfo.rotationDegrees` to MediaPipe `ImageProcessingOptions`.
7. **Never Mount Preview While Driving**: Keep `TasbihFramingPreviewView` strictly inside enrollment and the optional 5s alignment modal; during counting, CameraX must run `ImageAnalysis`-only.
8. **Self-Counting Chimes/TTS**: Every call to `MilestoneAnnouncer` must invoke `fusionEngine.muteAudioFor(durationMs + 350L)` *before* audio playback begins.
9. **openWakeWord 480-Sample Mel Overlap**: `melspectrogram.onnx` uses valid-padded 512-sample STFT framing with 160-sample hop. Feeding `[1, 1280]` with zero overlap drops 30 ms per 80 ms (5 mel frames instead of 8) and shifts embedding cadence from 80 ms (12.5 Hz) to 128 ms (7.8 Hz). Always keep a 480-sample overlap prefix (`[1, 1760]` → exact 8 mel frames per 80 ms).
10. **ExpoView + CameraX PreviewView Layout**: In React Native Fabric (`newArchEnabled=true`), `ExpoView` subclasses `LinearLayout` with `shouldUseAndroidLayout = false`. Any native view embedding CameraX `PreviewView` **must** set `override val shouldUseAndroidLayout = true` and explicitly measure/layout `previewView` in `onLayout`/`onSizeChanged` (plus `invalidateOutline()`), otherwise `PreviewView` remains `0×0` (black screen).

---

## 12. Audit Findings, Applied Fixes (v0.1.2–v0.1.7) & Further Development Roadmap

### 12.1 Post-Install Device Audit Findings & Fixes Already Applied in `0.1.2`–`0.1.7`

An on-device review after `0.1.0` / `0.1.1` / `0.1.2` identified the following real-world issues — all of which have been implemented through `0.1.3` (do **not** revert these changes). Pure-Kotlin components (`VoiceUtteranceCounter`, `LipUtteranceCounter`, `LipLandmarkExtractor`, `SubsequenceDtwMatcher`, `TemplateBuilder`) have unit-test coverage; camera, module lifecycle, and UI fixes are verified by build/typecheck and the on-device checklist rather than automated tests.

| Area | Root Cause Found | Fix Applied |
|---|---|---|
| **Black camera preview in Align & Calibrate** | `FramingPreviewView` did not override `shouldUseAndroidLayout = true`, used `FrameLayout.LayoutParams` inside `ExpoView : LinearLayout`, and never measured/laid out `PreviewView` in `onLayout` (leaving its `TextureView` at `0×0`). | Updated `FramingPreviewView.kt` (`shouldUseAndroidLayout = true`, `LinearLayout.LayoutParams`, explicit `onLayout`/`onSizeChanged` measure+layout, `invalidateOutline()`, `oval` prop wired) and simplified `TasbihFramingPreviewView.tsx` to render the native view directly. |
| **Voice-only counting blocked without calibration** | Counter screen hid the `Start` button until a 4-rep camera+mic template existed, preventing immediate voice-only use or operation when camera is unavailable. | Added `VoiceUtteranceCounter.kt` (Silero VAD v5 + HPF RMS hysteresis counter with `strict`/`balanced`/`relaxed` presets, cough/click rejection, intra-word gap tolerance, 4.5–5.0 s monologue abort depending on sensitivity, and `FusionEngine` self-mute). Made `template` optional in `startSession` (mic-only, zero camera permission/access, skips loading openWakeWord ONNX). Counter screen now always allows **Start (Voice)** immediately, with a secondary **Calibrate** button when paused. |
| **Audio embedding cadence & speech drop bug** | `OpenWakeWordEmbeddingExtractor.kt` fed `[1, 1280]` with 0 overlap → `melspectrogram.onnx` emitted 5 mel frames (50 ms) instead of 8 (80 ms), dropping 37.5% of speech and running at 128 ms/frame while `SubsequenceDtwMatcher` assumed `80 ms/frame`. | Maintained a 480-sample overlap (`[1, 1760]` → bit-exact 8 mel frames per 80 ms, verified `0.0` max diff against continuous audio in ONNX Runtime) for true 12.5 Hz embeddings. |
| **Lip feature baseline drift** | `LipLandmarkExtractor.hasRestingMean` was declared but never read/set, so `restingMean` started at `0` and took ~6s to converge — putting enrollment (1.5s align) and live sessions in shifted feature spaces. | Initialized `restingMean` on frame 0 via `hasRestingMean` and updated `LipLandmarkExtractorTest.kt`. |
| **Camera stop/start race & native close crash risk** | `HeadlessCameraController.stop()` posted `unbindAll()` asynchronously without a generation check (racing with immediate `start()` on enrollment→verification), closed `FaceLandmarker` off `cameraExecutor` concurrently with `detectAsync()`, allocated ~35 MB/s of `Bitmap`s, sampled frame center instead of face ROI, and `OnDestroy` never called `cameraController.release()`. | Added monotonic `generation` guard, serialized `faceLandmarker.close()` on `cameraExecutor`, added 3-slot reusable `Bitmap` ring, sampled luma inside inverse-rotated face bounding box, surfaced `cameraError` in `onStatus`, and called `cameraController?.release()` in `OnDestroy`. |
| **Lips-Only status dot & HUD frozen** | `TasbihDetectorModule.handleFaceFrame()` never emitted `onStatus` or `onDiagnostic` during active counting sessions (and returned early on `!q.poseOk`). | Emitted `maybeEmitStatus()` and `maybeEmitDiagnostic()` from `handleFaceFrame()` (including angled-head frames). |
| **2nd tasbih calibration race & lost sensitivity** | `enrollment.progress` was never cleared after saving, so calibrating a 2nd tasbih triggered `startVerification` on mount with the previous template; Step 3 sensitivity was never saved; enrollment warnings vanished after 100 ms; screen could sleep mid-enrollment; volume keys were eaten during enrollment. | Cleared enrollment state on start/save/cancel/unmount, saved Step 3 `sensitivity` via `updateTasbihAction`, persisted enrollment warnings for 2.5 s, added `keep-awake` to `enroll/[id].tsx`, and kept `VolumeKeyDispatcher.activeSession = false` during enrollment. |
| **Settings sensitivity ignored & mode-switch permissions** | `tasbihs.sensitivity` is `NOT NULL DEFAULT 'balanced'`, so `tasbih.sensitivity ?? settings.sensitivity` always ignored Settings; `setMode()` didn't request missing permissions mid-session; calibrating during an active session left `ended_at = NULL` in History. | Applied `settings.sensitivity` unless a calibrated tasbih has a custom override, forwarded Settings sensitivity live to native, requested permissions in `setMode()`, and closed active SQLite sessions before starting enrollment. |
| **Alignment modal, TTS mute, VAD reset & UI polish** | `FramingCheckModal` never auto-closed at 0s and could leak camera if closed during permission prompt; first-time TTS init could outlast the initial audio mute window; `SileroVadEngine` never reset state after >10s silence; `AudioCaptureController` passed partial reads `<512`; duplicated non-dismissible error banner; `DiagnosticOverlay` overlapped Start/Pause; hardcoded 320px chart / 296px ring. | Fixed all of the above (`FramingCheckModal.tsx`, `MilestoneAnnouncer.kt`, `FusionEngine.kt`, `SileroVadEngine.kt`, `AudioCaptureController.kt`, `_layout.tsx`, `DiagnosticOverlay.tsx`, `history.tsx`, `index.tsx`). |
| **Calibration-free lip-sync & Auto-Fusion (`0.1.3`)** | Uncalibrated tasbihs were forced into mic-only mode, so users could not use silent lip-sync or Auto-Fusion without completing a calibration session first. | Added `LipUtteranceCounter.kt` (time-based, FPS-independent lip articulation burst detector with `LipArtifactFilter` yawn/smile/quality vetoes) + time-bounded `lipMotionRms` / `instantMotionRms` / `articulationActivity` in `LipLandmarkExtractor.kt`. Uncalibrated sessions now support `Auto`, `Mic`, and `Lips` out of the box with zero double-counting and still-lips anti-radio veto (`TasbihDetectorModule.kt`, `useTasbihStore.ts`, `index.tsx`, `tasbihs.tsx` `"Ready"` badge). |
| **Short-phrase enrollment failure & low-FPS lip DTW rejection (`0.1.3`)** | Short phrases like *SubhanAllah* failed enrollment with `"Repetition too short"` (`duration < 350 ms`, `audioSlice < 4`, `lipSlice < 8` on ~10–15 FPS Android cameras), and `SubsequenceDtwMatcher` computed `spanMs = spanFrames * 40f` (hardcoded 25 FPS), rejecting valid lip matches on slower cameras. | Lowered enrollment to **3 reps**, 1.0 s align lock (`lumaScore >= 0.5`), 120 ms minimum rep duration, `>= 2` audio & `>= 2` lip frames, and `45%/32%` VAD hysteresis; updated `TemplateBuilder.kt` to measure actual `lipFrameMs` from timestamps and `SubsequenceDtwMatcher.kt` to compute `spanMs` from actual elapsed timestamps (`0.50×–1.75×` bounds). |
| **Silent lip detection too strict / audio pattern mismatch (`0.1.4`)** | Lips Only/Auto missed real subtle mouthing: `articulationActivity` could trigger onset while peak energy only used velocity, the resting baseline could fail to converge when first frame was offset, camera luma fell back to `0f` on missing metadata, and lip thresholds were tuned too conservatively. Uncalibrated voice counted any VAD speech burst without verifying phrase identity. | Lowered `LipUtteranceCounter` activity/quality thresholds, included `articulationActivity` in peak energy, fixed baseline convergence (`lipMotionRms < 0.015`), added luma fallback, and surfaced `lipMotionRms` activity + lip veto reason in diagnostics. Added `AutoPhraseMatcher.kt`: first 2 uncalibrated voice reps learn a DBA audio reference, later utterances must match within threshold/duration (`phrase_mismatch` / `phrase_duration` veto), and overlapping lip counts are suppressed for rejected audio phrases in AUTO. |
| **"Turned" false rejects & exaggerated whole-face lip activity (`0.1.5`–`0.1.6`)** | `PoseEstimator` used `asin(m[6])` / `atan2(-m[2], m[0])` which distorted combined yaw+pitch, and 35°/30° limits rejected natural car-mount angles as "Turned". Lip activity included `jawOpen`/`jawDrop` and whole-face dimensions, per-frame deltas were FPS-dependent, and single-frame spikes inflated activity. Silent lip detection also silently used calibrated lip DTW templates that could mismatch. | Corrected pose decomposition (`atan2(-r20, √(r00²+r10²))`, `atan2(r21, r22)`) and relaxed limits to yaw 48° / pitch 42°. Reworked `LipLandmarkExtractor` activity to lip-only dims (excluding jaw/chin/mouth-width), normalized deltas by frame `dt`, EMA-smoothed activity, and used generic `LipUtteranceCounter` for calibrated templates too. Added adaptive 10th-percentile resting noise floor, lower thresholds, visible camera permission/error handling, "No Camera" status and `cam fps` in Diagnostic HUD. |

---

### 12.2 Further Development Roadmap (For Next Coding Agent)

Prioritized tasks for the next development & field-testing iterations:

#### P0 — On-Device Verification & Real-Car Tuning
1. **Zero-Calibration Lip-Sync & Auto-Fusion Field Tuning (`LipUtteranceCounter.kt` & `VoiceUtteranceCounter.kt`)**:
   - Install `dist/tasbih-0.1.3-release.apk` on a physical Android phone and verify **without calibrating**:
     - **Auto mode**: speak *SubhanAllah* 10× aloud → counts 10 with zero double-counts; drop to silent lip movement 10× → continues counting cleanly; yawn / smile / look away → `0` false counts.
     - **Lips Only mode**: move lips silently on short phrases (*SubhanAllah*, *Allahu Akbar*) at real camera FPS (check `lipMotionRms`, `yaw`/`pitch`, and `luma` in the Diagnostic HUD; check `cameraFps` in status logs if needed). If subtle silent lip motion misses counts or ambient jaw movement false-triggers, tune `onsetActivity`, `offsetActivity`, `offsetHoldMs`, and `minPeakMotion` in `LipUtteranceCounter.kt`.
     - **Mic Only mode**: test in quiet room and moving car (AC on, highway speed); tune `onsetVad`, `offsetVad`, `offsetChunks`, and `minPeakRms` in `VoiceUtteranceCounter.kt` if needed.
2. **Optional 3-Rep Calibration & Calibrated DTW Verification**:
   - Verify **Align** opens the live front-camera oval, updates status, and auto-closes after 5s.
   - Verify **Calibrate** locks quickly, accepts short *SubhanAllah* reps cleanly across 3 reps, completes Step 3 verification (1 aloud + 1 silent), and cleanly resets when calibrating a **2nd** tasbih.
   - Verify calibrated `audioThresholdBal` / `lipThresholdBal` and FPS-adaptive `SubsequenceDtwMatcher` across ≥3 phrases (adjust `1.65×` multiplier or clamps if needed).

#### P1 — Driving & Usability Enhancements
3. **Continuous Back-to-Back Splitting in Uncalibrated Voice Mode**:
   - Currently `VoiceUtteranceCounter` requires a brief ~160–192 ms pause/breath dip between repetitions. Add an optional **rhythmic/energy-dip peak splitter** (or adaptive phrase-cadence estimator after the first 2–3 repetitions) so users who recite continuously without pausing in uncalibrated voice-only mode still get accurate counts.
4. **Background / Navigation-Friendly Counting (Android Foreground Service)**:
   - Drivers frequently switch to Google Maps / Waze or turn off the screen. Add an optional Android `ForegroundService` (`foregroundServiceType="microphone"`, plus manifest permissions `FOREGROUND_SERVICE_MICROPHONE` for Android 14+ and `POST_NOTIFICATIONS` for Android 13+) with a persistent media-style notification showing live count + `+1` / `-1` / `Pause` actions so voice counting survives app backgrounding and screen lock. Camera must remain foreground-only per Android privacy rules: when the app backgrounds in calibrated `Auto` mode, explicitly degrade to mic-only/voice counting (and define whether the still-lips veto is skipped with no lip frames), then restore the camera + fusion mode on return to foreground.
5. **Instant Pause/Resume (Cache ONNX Sessions)**:
   - Currently `stopAudioPipeline()` closes `SileroVadEngine` and `OpenWakeWordEmbeddingExtractor` on every Pause and reloads ~4.6 MB of audio ONNX models from assets on Resume (plus ~3.8 MB `face_landmarker.task` in calibrated Auto mode). Keep sessions warm across Pause/Resume (only calling `.reset()` on pause and `.close()` in `OnDestroy` or on low-memory trim) for instantaneous start/pause response.
6. **Per-Tasbih Sensitivity & Calibration Diagnostics UI**:
   - Expose per-tasbih sensitivity editing (`Default` / `Strict` / `Balanced` / `Relaxed`) in the **Tasbihs** tab edit modal (matching the DB column `tasbihs.sensitivity`) and show enrollment quality metadata (phrase duration, audio/lip self-distance) so users know when re-calibrating in quieter conditions will improve accuracy.
7. **Optional Stage-0 Neural Denoiser for Highway Driving**:
   - If real highway testing shows uncalibrated voice or openWakeWord embeddings degrading under strong AC/wind noise, wire `gtcrn_simple.onnx` (`k2-fsa/sherpa-onnx`, Apache-2.0) as an optional toggleable pre-denoiser in the `TasbihDetectorModule` audio pipeline (`handleRawAudioChunk`, on `audioDspExecutor`) before VAD/mel extraction (keep `BiquadHighPassFilter` as default lightweight path). Also update `scripts/fetch-models.sh` + SHA-256 checksums and the §2 bill-of-materials footprint (~7.6 MB → ~9 MB) if adopted.

#### P2 — Reliability, Backup & Release Hardening
8. **Offline Backup / Export & Restore**:
   - Add a local JSON export/import in Settings (via Android Storage Access Framework / share sheet, 100% offline) to back up tasbih profiles, enrolled templates, daily counts, and session history across phone changes.
9. **R8 / ProGuard Keep Rules for Minified Releases**:
    - `build.sh` currently passes `-Pandroid.enableMinifyInReleaseBuilds=false` (overriding `android.enableMinifyInReleaseBuilds=true` in `gradle.properties`) to avoid stripping JNI/reflection classes. Add verified keep rules for `com.google.mediapipe.**`, `ai.onnxruntime.**`, `androidx.camera.**`, and `expo.modules.tasbihdetector.**`. Because `/android/` is gitignored and regenerated by `expo prebuild`, store the canonical rules in a tracked file and copy/patch them into `android/app/proguard-rules.pro` from `build.sh` (or via an Expo config plugin) so they survive clean prebuilds; then remove the build.sh override to safely re-enable R8 minification + resource shrinking.
10. **Automated Native Pipeline Integration Tests**:
    - Add JVM/instrumented tests covering:
      - `OpenWakeWordEmbeddingExtractor` 480-sample overlap continuity (bit-exact 8 mel frames per 80 ms step).
      - `TasbihDetectorModule` uncalibrated vs calibrated session lifecycles and enrollment rep segmentation.
      - `MilestoneAnnouncer` self-mute ordering on first-time delayed TTS initialization.

---

### 12.3 Lip-Reading Reliability Redesign (Implemented in v0.1.7)

Field testing after the head-pose fix (`atan2` + 48°/42° limits) and lip-only activity filter showed that **lip reading still misses most silent lip movements**. A full audit of `LipLandmarkExtractor.kt`, `LipUtteranceCounter.kt`, `LipArtifactFilter.kt`, `HeadlessCameraController.kt`, and `TasbihDetectorModule.kt` identified **6 specific root causes**, all implemented in `v0.1.7` with new regression tests (subtle movement over jitter, 5 back-to-back short-closure reps, frame-0 open-mouth baseline convergence, yawn/smile/flat-line rejections):

#### Root Causes Identified
1. **~8× Signal Dilution + Double Smoothing + Missing `jawOpen` (`LipLandmarkExtractor.kt`)**:
   - `lipDisplacementDims` computes RMS across **14 dimensions**, diluting the 3–4 dimensions that actually move during a short silent tasbih by `√14 = 3.74×`, and then multiplies by `0.45f` (**~8.3× total attenuation**).
   - Two stacked low-pass filters — 3-frame FIR `[0.25, 0.50, 0.25]` *before* deltas AND `0.45/0.55` EMA *after* deltas — introduce ~150–250 ms of lag and flatten fast syllables (*SubhanAllah* is ~150 ms/syllable).
   - Excluding `jawOpen` removed MediaPipe's cleanest, highest-SNR pose-normalized blendshape for open Arabic vowels (`/a/`, `/aa/` in *Sub-haa-nal-lah*, *Al-laa-hu Ak-bar*). MediaPipe's `jawOpen` is already 3D pose-normalized (head nodding does not trigger it), and yawns are already caught by `LipArtifactFilter`.
2. **Adaptive Noise Floor Self-Suppression (`LipUtteranceCounter.kt`)**:
   - `effOnset = max(p.onsetActivity, floor * 2.2f)` and `effOffset = max(p.offsetActivity, floor * 1.6f)` inflate thresholds 2–3× above `p.onsetActivity` whenever resting landmark jitter is `0.008–0.012`, pushing `effOnset` to `0.018–0.026` — above the attenuated gentle lip-movement peak!
3. **Slow, Non-Time-Normalized `restingMean` Convergence & Drift (`LipLandmarkExtractor.kt`)**:
   - Frame 0 locks `restingMean` to whatever the mouth is doing at the moment Start is pressed (often parted/smiling). At per-frame `alpha = 0.02f` (not scaled by `dtMs`), convergence at 10–12 FPS takes **12–15 seconds**, keeping `articulationDev` artificially high so `LipUtteranceCounter` hits `maxDurationMs` → `long_speech` abort → zero counts.
   - Conversely, gentle silent mouthing with `lipMotionRms < 0.015f` pulls `restingMean` *toward* the moving mouth, shrinking the signal further.
4. **Back-to-Back Silent Recitations Merge Into `long_speech` Abort (`LipUtteranceCounter.kt`)**:
   - Silent lip reciters typically pause only **80–180 ms** between repetitions. With EMA decay lag (~150 ms) + `offsetHoldMs = 200 ms`, consecutive *SubhanAllah*s merge into a single segment, exceed `maxDurationMs = 4500 ms`, and trigger `abortedLongSpeech` → **0 counts**.
5. **Low Resolution, Strict Face Tracking Confidence & Dim-Cabin `lumaScore` (`HeadlessCameraController.kt`, `LipArtifactFilter.kt`)**:
   - `480×360` at dashboard distance (~60 cm) leaves only ~2–6 px between inner lips (`13`/`14`); MediaPipe crops the face ROI internally so **`640×480`** gives ~1.8× more lip pixels at virtually the same inference cost.
   - `minFacePresenceConfidence = 0.5f` / `minTrackingConfidence = 0.5f` flickers to `onNoFace` under mild car shadows or dashboard angles, resetting `lipCounter` mid-phrase.
   - `lumaScore = ((luma - 0.08f) / 0.14f)` drops `quality` below `minVisualQuality` in shaded car interiors (`luma ≈ 0.09–0.11`) even when MediaPipe landmarks are solid.
6. **Whisper / Noise `phrase_mismatch` Collaterally Vetoing Valid Lip Counts in `Auto` Mode (`TasbihDetectorModule.kt`)**:
   - `overlapsRejectedAudio` vetoes a valid `LipUtteranceCounter` count whenever `autoPhraseMatcher` rejects an overlapping audio snippet. Soft whispers or cabin noise that trip VAD fail audio matching and then silently kill the real lip count too.

#### Concrete Implementation Plan for the Coding Agent
1. **High-SNR, Un-Diluted Lip Activity Signal (`LipLandmarkExtractor.kt`)**:
   - Use a focused **8-channel speech-articulator set** (pose-normalized):
     `0: marInner`, `1: marOuter`, `4: lar`, `8: jawOpen (weight 0.75f)`, `10: mouthFunnel`, `11: mouthPucker`, `12: mouthPress`, `16: mouthLowerDown` (+ `17: mouthUpperUp`).
   - Replace 14-dim RMS with **top-3 mean** (`topKMean(abs(centered), k = 3)` for displacement and `topKMean(abs(timeNormalizedDelta), k = 3)` for velocity) so moving 2–3 articulators produces full un-diluted amplitude.
   - Remove the double low-pass stack: keep **only** a single light smoothing stage (e.g. 2-frame `[0.30, 0.70]` on raw dims OR light EMA `0.65 * raw + 0.35 * prev` on activity, not both).
   - Compute `lipActivity = max(lipVelocity, 0.70f * lipDisplacement)`.
   - Make `restingMean` **time-normalized** (`alpha = 1 - exp(-dtMs / tauMs)`): fast warmup (`tau = 400 ms`) during the first 1.5 s of low-velocity frames, then slow drift tracking (`tau = 3000 ms`) **only** when idle (`lipVelocity < idleVelThresh`), and freeze `restingMean` while `LipUtteranceCounter` is inside an active utterance so slow silent mouthing never pulls the baseline toward the open mouth.
2. **Additive Noise-Floor & Closure-Valley Splitting (`LipUtteranceCounter.kt`)**:
   - Only push strictly idle samples (`!inUtterance && activity < effOnset`) into the rolling noise-floor buffer (use 25th percentile / median of idle samples).
   - Replace multiplicative `floor * 2.2f` with an **additive margin** above the resting floor:
     - `effOnset = max(p.onsetActivity, floor + p.onsetMargin)`
     - `effOffset = max(p.offsetActivity, floor + p.offsetMargin)`
     - `effMinPeak = max(p.minPeakMotion, floor + p.peakMargin)`
     *(Starting defaults — `balanced`: `onsetActivity = 0.015`, `onsetMargin = 0.008`, `offsetActivity = 0.008`, `offsetMargin = 0.004`, `peakMargin = 0.010`, `offsetHoldMs = 130 ms`; `relaxed`: margins `~0.65×`, `offsetHoldMs = 100 ms`; `strict`: margins `~1.4×`, `offsetHoldMs = 170 ms`.)*
   - **Lip-closure valley splitter for continuous silent recitation**: while `inUtterance` and elapsed `>= 420 ms`, if `activity` dips to a clear local trough (`<= effOffset * 1.25f` or `marInner` returns within `0.015` of resting `marInner`) for `>= 80 ms` and then rises back above `effOnset`, **finalize and emit the completed repetition at the trough** and immediately start the next repetition — preventing back-to-back silent recitations from merging into `long_speech`.
   - Only trigger `abortedLongSpeech` if activity stays continuously high *without any closure valleys* for `> 4.5 s`.
3. **Sharper Camera Input & Steadier Tracking (`HeadlessCameraController.kt`, `LipArtifactFilter.kt`)**:
   - Bump `ImageAnalysis` preferred resolution from `Size(480, 360)` → `Size(640, 480)`.
   - Lower `minFaceDetectionConfidence = 0.45f`, `minFacePresenceConfidence = 0.35f`, `minTrackingConfidence = 0.35f`.
   - Relax `lumaScore(luma)` ramp to `((luma - 0.04f) / 0.14f).coerceIn(0f, 1f)` so dim cabin lighting does not falsely zero out visual quality when landmarks are valid.
4. **Fix Collateral `phrase_mismatch` Lip Veto (`TasbihDetectorModule.kt`)**:
   - Only apply `overlapsRejectedAudio` to suppress an overlapping lip count when the rejected audio segment was **clearly loud speech** (e.g., `meanVad >= 0.75f && peakRms >= 0.04f`), never for soft whispers or low-energy noise.
5. **Diagnostic HUD Observability (`TasbihDetectorModule.kt`, `DiagnosticOverlay.tsx`)**:
   - Expose live `lipAct / effOnset` (actual `articulationActivity` vs effective threshold), `cameraFps`, and `lastVetoReason` in the Diagnostic HUD so on-device tuning takes seconds instead of guesswork.
6. **Unit Tests (`LipLandmarkExtractorTest.kt`, `LipUtteranceCounterTest.kt`)**:
   - Add regression tests for:
     - Subtle silent lip movement on top of realistic resting jitter (`floor = 0.010`) still counting cleanly.
     - Back-to-back silent *SubhanAllah*s with only `100–120 ms` lip closures counting 5-for-5 (no merge / no `long_speech` abort).
     - Frame-0 open-mouth start converging rapidly within `< 1.5 s` instead of locking into `long_speech`.
     - Yawn, smile, and continuous flat chewing still rejected.

---

### 12.4 Continuous Self-Learning Audio + Lip Pattern Architecture (Implemented in v0.1.9)

Field testing through `v0.1.8` proved a fundamental limit of scalar motion-threshold lip counting (`LipUtteranceCounter`): lowering scalar thresholds causes false counts on twitches/swallows (`v0.1.7`), while raising them (`v0.1.8`: `onsetActivity = 0.026`, `minPeakMotion = 0.018`) makes lip reading miss gentle silent recitations again. Meanwhile, the current codebase has **5 architectural gaps** that prevent lip & audio detection from learning and improving over use:

**Review outcome (v0.1.9 implementation):** agreed with all 5 audited gaps and implemented the `AdaptivePatternLearner` architecture with these concrete choices:
- All three immediate bug fixes are in: `LipUtteranceCounter` no longer treats closed lips alone as rest (bilabial pause requires a real activity dip after ≥420 ms); cold-start balanced thresholds are lowered (`0.018 / 0.008 / 0.012`); loud-rejected-speech lip veto now requires `confidence >= 0.72 && peakRms >= 0.035 && durationMs >= 300`; and `SubsequenceDtwMatcher.visualDistance` projects 24-dim lip features onto the focused 15-dim lip-speech subspace (9 centered articulator dims + 6 delta dims).
- `AdaptivePatternLearner.kt` owns both modalities: 6-candidate outlier-resistant seed clustering (`>=3` mutually consistent reps, duration ratio `0.65–1.55`, pairwise DTW `<= 0.36` audio / `<= 0.34` lip), locked streaming `SubsequenceDtwMatcher` for both audio and lips (blind `LipUtteranceCounter` counts are disabled once the lip pattern locks), cross-modal audio→lip teacher and lip→audio near-miss rescue, decaying EMA-DBA refinement with Welford distance statistics (`threshold = clamp(mu + 2.2 sigma, 0.18–0.46 audio, 0.16–0.46 lip)`), and a 5 s deferred refinement buffer so manual `-1` can discard the just-counted exemplar and tighten the triggering modality by ×0.94 (down to floors 0.12 audio / 0.10 lip).
- `AutoPhraseMatcher` is kept as a backward-compatible facade over the learner.
- Patterns persist automatically to `tasbihs.template_json` via `onTemplateUpdated` (partial audio-only / lip-only V1 templates supported; `parseTemplate()` accepts either non-empty array), `saveLearnedTemplate` preserves `enrolled_at`, the Tasbihs tab shows learned rep status + one-tap **Reset Pattern**, and a running `-1` button feeds manual undo while driving.
- Seven JVM tests in `AdaptivePatternLearnerTest.kt` cover outlier rejection, audio→lip teaching + zero-pause streaming DTW, unsupervised lip learning, online refinement, near-miss resilience, manual undo, and partial-template JSON round-trip.

#### Audit of Current Gaps in `v0.1.8`
1. **Lip templates are dead code — lips never learn or use DTW (`TasbihDetectorModule.kt`)**:
   - Even when a tasbih has a stored `lipTemplate`, `handleFaceFrame()` ignores `lipMatcher` (`SubsequenceDtwMatcher`) completely and always falls back to blind `LipUtteranceCounter` scalar bursts.
   - `AutoPhraseMatcher.kt` learns **audio only**, never captures synchronized lip trajectories, freezes after rep 3 (never refines across reps 4..100+), performs no pairwise consistency check on reps 1–3 (a single cough/radio snippet can poison the template), and throws everything away on Pause/Start.
2. **Premature bilabial valley bug (`LipUtteranceCounter.kt:183`)**:
   - `val inValley = activity <= effOffset * 1.25f || marCentered <= 0.015f` treats any closed-lip consonant/pucker frame (`Sub-`, `/b/`, `/m/`, `/f/` where `marInner ≈ 0`) as rest whenever `activity < effOnset`, chopping off subtle silent phrases and rejecting them as `duration` / `low_motion`.
3. **Collateral whisper/noise lip veto bug (`TasbihDetectorModule.kt:714`)**:
   - `val loudRejectedSpeech = match.confidence >= 0.60f && (match.peakRms >= 0.012f || match.durationMs >= 300f)` uses `||` instead of `&&`, so *any* 300 ms+ soft whisper/breath still sets `lastPhraseMismatchStartNs/EndNs` and vetoes simultaneous valid lip counts in `Auto` mode.
4. **No cross-modal teaching (Audio → Lips or Lips → Audio)**:
   - When the user recites aloud 3–10× in `Auto` mode, we have exact ground-truth timestamps `[startNs, endNs]` for every spoken repetition **and** the synchronized lip frames in `lipHistory`, yet we discard those lip trajectories instead of using them to automatically teach and sharpen the lip pattern!
5. **No persistence of learned patterns or user-correction feedback (`-1` undo)**:
   - Learned patterns are not saved to `tasbihs.template_json` in SQLite, so every drive starts cold, and manual `-1` corrections are ignored by the detector instead of tightening false-positive thresholds.

---

#### Corrective Architecture: Online Self-Learning Audio-Visual Pattern Engine (`AdaptivePatternLearner.kt`)

Because a user repeats the **same 1–2 s tasbih 33×–100×** across sessions, both audio and lip detection should **automatically learn the phrase's temporal waveform during normal use, switch to streaming `SubsequenceDtwMatcher` once learned, continuously refine on every trusted repetition, and persist across sessions in SQLite** — with **zero required calibration screen**.

##### 1. Immediate Bug Fixes in `v0.1.8` (Do First)
- **`LipUtteranceCounter.kt`**: Remove `|| marCentered <= 0.015f` from `inValley` (line 183). Only check `activity <= effOffset * 1.25f` for rest/valley detection (use `marCentered <= 0.015f` *only* alongside a real activity dip `activity < effOnset * 0.75f` after `>= 420 ms` in the closure splitter). Lower cold-start `balanced` thresholds slightly (`onsetActivity = 0.018f`, `onsetMargin = 0.008f`, `minPeakMotion = 0.012f`) since cold-start burst detection will only run until 3 consistent lip reps lock the DTW pattern!
- **`TasbihDetectorModule.kt`**: Fix line 714 to require **both** high confidence and loud RMS (`match.confidence >= 0.72f && match.peakRms >= 0.035f && match.durationMs >= 300f`) before setting `lastPhraseMismatchStartNs/EndNs`.
- **Focused Lip DTW Feature Vector**: When computing visual DTW distances in `TemplateBuilder` / `SubsequenceDtwMatcher`, weight or project onto the focused lip-speech channels (the 9 centered articulator dims `LIP_ACTIVITY_DIMS` + their 6 time-normalized velocity dims = **15 dims** — or per-dim weights zeroing noisy `mwrOuter`/`jawDrop`/`mouthStretch` in `visualDistance`) so subtle silent lip shapes aren't drowned out by whole-face/width jitter.

##### 2. Two-Stage Automatic Learning Lifecycle (Per Tasbih, Both Audio & Lips Independently)
Each tasbih maintains an **audio pattern** and a **lip pattern** that can be learned **independently or together**:

- **Stage 0 — Cold Start (`sampleCount < 3`, no saved template for that modality yet)**:
  - **Audio**: `VoiceUtteranceCounter` counts spoken reps and feeds `(startNs, endNs, audioSpan)` into `AdaptivePatternLearner.observeAudioCandidate(...)`.
  - **Cross-Modal Teacher (Audio → Lips)**: Whenever an audio count is accepted *and* `lipHistory[startNs - 120ms .. endNs + 120ms]` has `>= 4` valid face frames (`meanVisualQuality >= 0.35`, `maxLipMotion >= 0.012`), automatically feed that lip trajectory as a **labeled lip exemplar** into `AdaptivePatternLearner.observeLipExemplar(...)`! After just 3 spoken reps facing the phone, **silent lip-sync is automatically trained without ever opening Calibrate**.
  - **Unsupervised Silent Lip Discovery (Lips Only / Silent Start)**: When counting silently with no audio, `LipUtteranceCounter` segments candidate lip bursts and feeds their feature trajectories into `AdaptivePatternLearner.observeLipCandidate(...)`.
  - **Outlier-Resistant Seed Clustering (Fixes Poisoning)**: Keep up to `6` recent candidate exemplars before locking. Lock the initial DBA template **only when a mutually consistent cluster of `>= 3` candidates exists** where every pair has duration ratio in `[0.65, 1.55]` and normalized DTW distance `<= maxSeedDist` (`0.36` audio / `0.34` lip). Any single cough, radio snippet, or random mouth twitch is automatically left out of the cluster and never poisons the template!

- **Stage 1 — Pattern-Locked Streaming DTW (`sampleCount >= 3`, or loaded immediately from SQLite on session start)**:
  - **Activate streaming `SubsequenceDtwMatcher` for BOTH Audio AND Lips** (`audioMatcher` and `lipMatcher`) in `TasbihDetectorModule.kt`!
    - **Why this fixes lip-sync fundamentally**:
      1. Streaming `SubsequenceDtwMatcher` has **free subsequence start**, natively counting **zero-pause back-to-back silent recitations** without needing artificial pauses or fragile valley splits.
      2. Cosine + amplitude DTW matches the **exact multi-syllable lip waveform** (*Sub-haa-nal-lah*), catching gentle silent lip movements even when scalar amplitude is small, while rejecting twitches, swallowing, smiles, yawns, and other words.
      3. Once `lipMatcher` is active, **disable blind `LipUtteranceCounter` count emission** (keep `LipUtteranceCounter` only as a diagnostic / speech-active hint for `restingMean` freezing) — eliminating the threshold vs false-positive tradeoff!
    - **Audio dual-path during early Stage 1**: Run streaming `audioMatcher` (handles zero-pause continuous speech) alongside `VoiceUtteranceCounter` (verified by `audioTemplate` DTW, deduplicated by `FusionEngine`) so both paused and back-to-back audio recitations are caught seamlessly.

##### 3. Continuous Online Refinement Over Use (Improves from Rep 3 → 33 → 100+)
Every session should make the tasbih's audio and lip models sharper and better adapted to the user's real voice, lighting, and car mount:

- **Trusted Online DBA Update (`AdaptivePatternLearner.refine(...)`)**:
  - Trigger refinement **only on trusted exemplars** (never on borderline/noisy hits):
    1. **Cross-modal confirmed counts (`audio+lip`)** — highest trust (both mic and camera independently agreed).
    2. **High-confidence single-modality matches** (`distance <= 0.80 * threshold`, duration within `[0.75, 1.30] * L0`, passing VAD / `LipArtifactFilter`).
    3. **Cross-modal rescue learning (Near-Miss Adaptation)**:
       - If **Audio** counts cleanly while the face is clearly visible (`meanVisualQuality >= 0.50`, `maxLipMotion >= 0.012`), and **`lipMatcher` narrowly missed** (`lipDist in (threshold, 1.40 * threshold]`): feed the synchronized lip span into the lip updater as a trusted exemplar and gently adapt `lipThresholdBal` upward toward the observed distance (within safe clamp `[0.16, 0.48]`). This automatically adapts silent lip-sync to new lighting, beard/glasses, or a different dashboard mount!
       - Symmetrically, if **Lips** count with high confidence while VAD detected speech that narrowly missed `audioThreshold` (`audioDist in (threshold, 1.35 * threshold]`), adapt `audioTemplate` / `audioThresholdBal` to the new cabin noise profile!
  - **Decaying EMA-DBA Blend** (runs on `fusionExecutor` every 3–5 trusted counts or on pause, `< 2 ms`):
    - DTW-align the new exemplar sequence $X$ to the current template $T$, then blend each frame:
      $$T_{\text{new}}[i] = (1 - \beta) \, T_{\text{old}}[i] + \beta \, \text{aligned}(X)[i], \qquad \beta = \max\!\left(0.05, \; \frac{1}{n + 2}\right)$$
      (L2-renormalize each frame for audio embeddings).
    - Increment `sampleCountAudio` / `sampleCountLip`, update running Welford mean/std of trusted match distances $(\mu_d, \sigma_d)$, update median duration $L_0$ and `lipMeanMotion`, and recompute balanced threshold:
      $$\theta_{\text{bal}} = \text{clamp}(\mu_d + 2.2\,\sigma_d, \; \theta_{\min}, \; \theta_{\max})$$
      (`audio`: `[0.18, 0.46]`; `lip`: `[0.16, 0.46]`), then hot-update `audioMatcher` / `lipMatcher` thresholds immediately!
- **Negative Feedback from Manual `-1` Undo**:
  - Add a native method `notifyManualAdjust(delta: Int)` (called from `useTasbihStore.manualAdjust(-1)` during an active session).
  - If `-1` occurs within `5 s` of the most recent automatic count:
    1. Discard that event from any pending online exemplar buffer (do not learn from it!).
    2. Gently tighten the triggering modality's balanced threshold (`threshold *= 0.94f`, clamped above floor) so repeated false triggers self-correct automatically.

##### 4. Automatic Persistence Across Sessions (SQLite) & Simple UX
- **Backward-compatible `TasbihTemplateV1` metadata extension** (`TasbihDetector.types.ts` + `TemplateSerializer.kt`):
  - Add optional fields (defaulting cleanly when absent in existing V1 JSON):
    - `sampleCountAudio?: number` (0 if audio not yet learned)
    - `sampleCountLip?: number` (0 if lip not yet learned)
    - `audioDistMean?: number`, `audioDistStd?: number`
    - `lipDistMean?: number`, `lipDistStd?: number`
    - `autoLearned?: boolean`
  - Allow **partial templates** (e.g., `audioTemplate` populated while `lipTemplate` is still empty if the user only used `Mic Only` so far, or `lipTemplate` populated while `audioTemplate` is empty if the user only used `Lips Only`!). Update `parseTemplate()` in `detectorBridge.ts` and `TasbihDetectorModule.kt` so either modality can be non-empty independently.
- **Native → JS Persistence Event (`onTemplateUpdated`)**:
  - Emit `onTemplateUpdated({ tasbihId, template })` whenever a modality first locks (rep 3), every ~5–10 trusted refinements, and on `stopSession()` if updated.
  - `useTasbihStore` saves it directly into `tasbihs.template_json` in SQLite (no UI interruption!). Next session loads it immediately so **detection starts accurate from Rep #1 and improves every drive**.
- **UI Clarity (`tasbihs.tsx`, `index.tsx`, `DiagnosticOverlay.tsx`)**:
  - On each tasbih card in `Tasbihs` tab: show concise learned status — e.g. `Ready (Auto-learns)` → `Voice · 12 reps` / `Voice + Lips · 38 reps` — plus a one-tap **`Reset Pattern`** button (clears `template_json = NULL`) if the user wants to re-learn from scratch. Keep manual `Calibrate` purely optional.
  - In `DiagnosticOverlay.tsx`: show `lipMode` (`learn` vs `dtw`), `lipSamples` / `audSamples`, `lDtw / lThr`, `aDtw / aThr`, `lipAct`, `fps`, and `veto` so real-device behavior is 100% transparent.

##### 5. Required Unit Tests & Acceptance Criteria
- **`AdaptivePatternLearnerTest.kt`** (new JVM JUnit suite):
  1. **Outlier rejection on cold start**: Feed 1 random/cough rep + 3 consistent *SubhanAllah* reps → outlier is discarded, template locks on the 3 consistent reps, and a 4th *SubhanAllah* matches while a different phrase is rejected.
  2. **Cross-modal Audio → Lip teaching**: 3 spoken reps with synchronized lip trajectories automatically produce a ready `lipTemplate`; subsequent silent lip-only frames match via streaming `SubsequenceDtwMatcher` even with **zero pause** between reps.
  3. **Unsupervised silent Lip → Lip learning**: 3 consistent silent lip bursts lock a `lipTemplate` without any audio; a random twitch/yawn does not lock or match.
  4. **Online improvement over use**: Starting from a slightly noisy 3-rep template, feeding 10 clean repetitions narrows self-distance and improves separation between target phrase and non-target phrase.
  5. **Near-miss cross-modal adaptation**: An audio-confirmed repetition whose lip trajectory slightly exceeds `lipThreshold` updates the lip template/threshold so the next silent repetition matches.
  6. **Manual `-1` undo feedback**: Calling `notifyFalsePositive()` within 5 s discards the buffered exemplar and tightens the triggering modality's threshold.
  7. **Partial template serialization round-trip**: Audio-only and lip-only learned templates serialize/deserialize cleanly through `TemplateSerializer` and `parseTemplate()`.

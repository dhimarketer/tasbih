export type DetectorMode = 'auto' | 'mic' | 'lip';
export type SensitivityPreset = 'strict' | 'balanced' | 'relaxed';
export type CountSource = 'audio' | 'lip' | 'audio+lip';
export type LipsLockState = 'locked' | 'angled' | 'low_light' | 'no_face' | 'disabled';
export type FeedbackType = 'chime' | 'voice' | 'haptic' | 'silent';

export interface TasbihTemplateV1 {
  version: 1;
  extractorId: 'oww_v1' | 'mfcc_cmvn_v1';
  durationMs: number; // L0 median phrase duration
  audioFrameMs: number; // 80 for oww_v1
  lipFrameMs: number; // 40 (25 FPS)
  audioDim: number; // 96 for oww_v1
  lipDim: number; // 24
  audioTemplate: number[][]; // [M_a][audioDim]
  audioWeights: number[]; // [M_a]
  audioThresholdBal: number; // calibrated balanced threshold
  lipTemplate: number[][]; // [M_v][lipDim]
  lipWeights: number[]; // [M_v]
  lipThresholdBal: number; // calibrated balanced threshold
  lipMeanMotion: number; // baseline speech lip RMS
  selfDistanceAudio: number;
  selfDistanceLip: number;
  // Online-learning metadata (optional, backward compatible with older V1 JSON).
  sampleCountAudio?: number;
  sampleCountLip?: number;
  audioDistMean?: number;
  audioDistStd?: number;
  lipDistMean?: number;
  lipDistStd?: number;
  autoLearned?: boolean;
  audioDurationMs?: number;
  lipDurationMs?: number;
}

export interface StartSessionOptions {
  tasbihId: string;
  template?: TasbihTemplateV1 | null;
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
  confidence: number; // 0..1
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
  audioQuality: number; // 0..1
  visualQuality: number; // 0..1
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
  lipActivity?: number;
  lipOnset?: number;
  lipMode?: 'learn' | 'dtw';
  audioMode?: 'learn' | 'dtw';
  lipSamples?: number;
  audioSamples?: number;
  headYawDeg: number;
  headPitchDeg: number;
  luma: number;
  lastVetoReason?: string;
}

export interface TemplateUpdatedEvent {
  tasbihId: string;
  template: TasbihTemplateV1;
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
  onTemplateUpdated(event: TemplateUpdatedEvent): void;
}

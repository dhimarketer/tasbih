import { NativeModule, requireOptionalNativeModule } from 'expo';
import { Platform } from 'react-native';

import type {
  DetectorMode,
  EnrollmentProgressEvent,
  FeedbackType,
  SensitivityPreset,
  StartSessionOptions,
  TasbihDetectorEvents,
} from './TasbihDetector.types';

type DetectorEventsMap = TasbihDetectorEvents & Record<string, (...args: any[]) => void>;

declare class TasbihDetectorNativeModule extends NativeModule<DetectorEventsMap> {
  startSession(options: StartSessionOptions): Promise<void>;
  stopSession(): Promise<void>;
  setMode(mode: DetectorMode): Promise<void>;
  setSensitivity(sensitivity: SensitivityPreset): Promise<void>;
  setDiagnosticsEnabled(enabled: boolean): Promise<void>;
  notifyManualAdjust(delta: number): Promise<void>;
  startEnrollment(targetReps: number): Promise<void>;
  redoLastRep(): Promise<void>;
  cancelEnrollment(): Promise<void>;
  announceMilestone(type: FeedbackType, text?: string): Promise<void>;
  setVolumeButtonIntercept(enabled: boolean): Promise<void>;
  startAlignmentPreview(): Promise<void>;
  stopAlignmentPreview(): Promise<void>;
}

/**
 * No-op stand-in used on web/iOS (and in tests) so the TypeScript app stays
 * portable. Event listeners are accepted and ignored.
 */
function createStubModule(): TasbihDetectorNativeModule {
  const stub = {
    startSession: async () => {},
    stopSession: async () => {},
    setMode: async () => {},
    setSensitivity: async () => {},
    setDiagnosticsEnabled: async () => {},
    notifyManualAdjust: async (_delta: number) => {},
    startEnrollment: async (_targetReps: number) => {},
    redoLastRep: async () => {},
    cancelEnrollment: async () => {},
    announceMilestone: async (_type: FeedbackType, _text?: string) => {},
    setVolumeButtonIntercept: async (_enabled: boolean) => {},
    startAlignmentPreview: async () => {},
    stopAlignmentPreview: async () => {},
    addListener: () => ({ remove: () => {} }),
    removeAllListeners: () => {},
    emit: () => {},
  };
  return stub as unknown as TasbihDetectorNativeModule;
}

const nativeModule =
  Platform.OS === 'android'
    ? requireOptionalNativeModule<TasbihDetectorNativeModule>('TasbihDetector')
    : null;

const TasbihDetector =
  Platform.OS === 'android' && nativeModule ? nativeModule : createStubModule();

export const isTasbihDetectorAvailable = Platform.OS === 'android' && nativeModule != null;

export type { EnrollmentProgressEvent };
export default TasbihDetector;

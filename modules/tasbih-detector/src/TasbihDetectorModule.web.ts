import { NativeModule, registerWebModule } from 'expo';

import type { TasbihDetectorEvents } from './TasbihDetector.types';

type DetectorEventsMap = TasbihDetectorEvents & Record<string, (...args: any[]) => void>;

// Re-exported web placeholder: all commands resolve without doing anything.
class TasbihDetectorWebModule extends NativeModule<DetectorEventsMap> {
  async startSession(): Promise<void> {}
  async stopSession(): Promise<void> {}
  async setMode(): Promise<void> {}
  async setSensitivity(): Promise<void> {}
  async setDiagnosticsEnabled(): Promise<void> {}
  async notifyManualAdjust(): Promise<void> {}
  async startEnrollment(): Promise<void> {}
  async redoLastRep(): Promise<void> {}
  async cancelEnrollment(): Promise<void> {}
  async announceMilestone(): Promise<void> {}
  async setVolumeButtonIntercept(): Promise<void> {}
  async startAlignmentPreview(): Promise<void> {}
  async stopAlignmentPreview(): Promise<void> {}
}

export default registerWebModule(TasbihDetectorWebModule, 'TasbihDetector');

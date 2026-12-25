import { PermissionsAndroid, Platform } from 'react-native';

import TasbihDetector from '../../modules/tasbih-detector';
import type {
  CountConfirmedEvent,
  CountEvent,
  DetectorMode,
  DetectorStatusEvent,
  DiagnosticEvent,
  EnrollmentProgressEvent,
  HardwareAdjustEvent,
  TasbihTemplateV1,
} from '../../modules/tasbih-detector';

export { TasbihDetector };

export interface DetectorEventHandlers {
  onCount?: (event: CountEvent) => void;
  onCountConfirmed?: (event: CountConfirmedEvent) => void;
  onStatus?: (event: DetectorStatusEvent) => void;
  onEnrollmentProgress?: (event: EnrollmentProgressEvent) => void;
  onDiagnostic?: (event: DiagnosticEvent) => void;
  onHardwareAdjust?: (event: HardwareAdjustEvent) => void;
}

/** Subscribes to all native detector events; returns an unsubscribe function. */
export function subscribeDetectorEvents(handlers: DetectorEventHandlers): () => void {
  const noop = () => {};
  const subs = [
    TasbihDetector.addListener('onCount', handlers.onCount ?? noop),
    TasbihDetector.addListener('onCountConfirmed', handlers.onCountConfirmed ?? noop),
    TasbihDetector.addListener('onStatus', handlers.onStatus ?? noop),
    TasbihDetector.addListener('onEnrollmentProgress', handlers.onEnrollmentProgress ?? noop),
    TasbihDetector.addListener('onDiagnostic', handlers.onDiagnostic ?? noop),
    TasbihDetector.addListener('onHardwareAdjust', handlers.onHardwareAdjust ?? noop),
  ];
  return () => {
    for (const sub of subs) {
      try {
        sub.remove();
      } catch {
        // ignore
      }
    }
  };
}

export function parseTemplate(json: string | null | undefined): TasbihTemplateV1 | null {
  if (!json) return null;
  try {
    const parsed = JSON.parse(json) as Partial<TasbihTemplateV1>;
    if (!parsed || parsed.version !== 1) return null;
    if (!Array.isArray(parsed.audioTemplate) || parsed.audioTemplate.length === 0) return null;
    if (!Array.isArray(parsed.lipTemplate) || parsed.lipTemplate.length === 0) return null;
    if (!Array.isArray(parsed.audioWeights) || !Array.isArray(parsed.lipWeights)) return null;
    if (typeof parsed.durationMs !== 'number' || parsed.durationMs <= 0) return null;
    return parsed as TasbihTemplateV1;
  } catch {
    return null;
  }
}

export interface PermissionResult {
  granted: boolean;
  effectiveMode: DetectorMode;
  error?: string;
}

async function requestPermission(permission: string, title: string, message: string): Promise<boolean> {
  if (Platform.OS !== 'android') return true;
  try {
    const result = await PermissionsAndroid.request(permission as any, {
      title,
      message,
      buttonPositive: 'Allow',
      buttonNegative: 'Deny',
    });
    return result === PermissionsAndroid.RESULTS.GRANTED;
  } catch {
    return false;
  }
}

/**
 * Requests CAMERA/RECORD_AUDIO as required by the requested mode and degrades
 * gracefully: if camera is denied in Auto mode we fall back to Mic Only; if the
 * mic is denied we fall back to Lips Only. Returns granted=false only when the
 * mode cannot operate at all.
 */
export async function ensureDetectorPermissions(mode: DetectorMode): Promise<PermissionResult> {
  if (Platform.OS !== 'android') {
    return { granted: true, effectiveMode: mode };
  }

  const needMic = mode !== 'lip';
  const needCamera = mode !== 'mic';

  const micGranted = needMic
    ? await requestPermission(
        PermissionsAndroid.PERMISSIONS.RECORD_AUDIO,
        'Microphone access',
        'Tasbih listens for your recitation on-device. Audio is never saved or uploaded.'
      )
    : false;
  const cameraGranted = needCamera
    ? await requestPermission(
        PermissionsAndroid.PERMISSIONS.CAMERA,
        'Front camera access',
        'Tasbih reads lip movement on-device. No video is saved or uploaded.'
      )
    : false;

  if (mode === 'mic') {
    return micGranted
      ? { granted: true, effectiveMode: 'mic' }
      : { granted: false, effectiveMode: 'auto', error: 'Microphone permission is required for Mic Only mode.' };
  }
  if (mode === 'lip') {
    return cameraGranted
      ? { granted: true, effectiveMode: 'lip' }
      : {
          granted: false,
          effectiveMode: 'auto',
          error: 'Camera permission is required for Lips Only mode. Enable Camera in Android Settings.',
        };
  }

  if (micGranted && cameraGranted) return { granted: true, effectiveMode: 'auto' };
  if (micGranted) {
    return {
      granted: true,
      effectiveMode: 'mic',
      error: 'Camera permission unavailable — lip reading is off. Enable Camera in Android Settings.',
    };
  }
  if (cameraGranted) return { granted: true, effectiveMode: 'lip' };
  return {
    granted: false,
    effectiveMode: 'auto',
    error: 'Camera and microphone permissions were denied. Enable at least one in Android Settings.',
  };
}

export async function ensureEnrollmentPermissions(): Promise<PermissionResult> {
  if (Platform.OS !== 'android') return { granted: true, effectiveMode: 'auto' };
  const micGranted = await requestPermission(
    PermissionsAndroid.PERMISSIONS.RECORD_AUDIO,
    'Microphone access',
    'Enrollment records your recitation briefly on-device to build a template. Raw audio is never saved.'
  );
  const cameraGranted = await requestPermission(
    PermissionsAndroid.PERMISSIONS.CAMERA,
    'Front camera access',
    'Enrollment tracks lip movement on-device to build a template. Raw video is never saved.'
  );
  if (micGranted && cameraGranted) return { granted: true, effectiveMode: 'auto' };
  return {
    granted: false,
    effectiveMode: 'auto',
    error: 'Both camera and microphone permissions are required for enrollment.',
  };
}

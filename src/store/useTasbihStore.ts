import { create } from 'zustand';

import type {
  CountConfirmedEvent,
  CountEvent,
  CountSource,
  DetectorMode,
  DetectorStatusEvent,
  DiagnosticEvent,
  EnrollmentProgressEvent,
  FeedbackType,
  SensitivityPreset,
  TasbihTemplateV1,
  TemplateUpdatedEvent,
} from '../../modules/tasbih-detector';
import { getDb } from '@/db/client';
import {
  addDaysToDateKey,
  adjustDailyOnly,
  clearTemplate,
  confirmFusedCount,
  createSession,
  createTasbih,
  deleteTasbih,
  endSession,
  getAllSettings,
  getDailyTotalsByTasbih,
  getDailyTotalsRange,
  getDailyCount,
  getStreakDays,
  getTotalForDate,
  listSessions,
  listTasbihs,
  localDateKey,
  recordCount,
  resetDailyCount,
  saveLearnedTemplate,
  saveTemplate,
  setSetting,
  updateTasbih,
  type CreateTasbihInput,
  type DetectorMode as DbDetectorMode,
  type SessionRow,
  type TasbihRow,
  type UpdateTasbihPatch,
} from '@/db/repository';
import {
  ensureDetectorPermissions,
  ensureEnrollmentPermissions,
  parseTemplate,
  subscribeDetectorEvents,
  TasbihDetector,
} from '@/services/detectorBridge';
import {
  formatMilestoneSpeech,
  shouldTriggerMilestone,
  type MilestoneInterval,
} from '@/services/milestones';

export interface AppSettings {
  defaultMode: DetectorMode;
  sensitivity: SensitivityPreset;
  milestoneInterval: MilestoneInterval;
  feedbackType: FeedbackType;
  autoDim: boolean;
  volumeKeysEnabled: boolean;
  nightAssistGlow: boolean;
  hardwareNoiseSuppressor: boolean;
  diagnosticsEnabled: boolean;
  activeTasbihId: string | null;
}

export const DEFAULT_SETTINGS: AppSettings = {
  defaultMode: 'auto',
  sensitivity: 'balanced',
  milestoneInterval: '33',
  feedbackType: 'chime',
  autoDim: true,
  volumeKeysEnabled: false,
  nightAssistGlow: false,
  hardwareNoiseSuppressor: true,
  diagnosticsEnabled: false,
  activeTasbihId: null,
};

export interface HistorySummary {
  todayTotal: number;
  streakDays: number;
  last7Days: Array<{ dateKey: string; label: string; total: number }>;
  perTasbih: Array<{ tasbihId: string; name: string; count: number }>;
  sessions: Array<SessionRow & { tasbihName: string }>;
}

export const EMPTY_HISTORY: HistorySummary = {
  todayTotal: 0,
  streakDays: 0,
  last7Days: [],
  perTasbih: [],
  sessions: [],
};

export const DEFAULT_STATUS: DetectorStatusEvent = {
  running: false,
  mode: 'auto',
  lipsState: 'disabled',
  audioQuality: 0,
  visualQuality: 0,
  cameraFps: 0,
  thermalThrottled: false,
  lowLight: false,
};

interface EnrollmentState {
  active: boolean;
  progress: EnrollmentProgressEvent | null;
}

interface TasbihState {
  ready: boolean;
  error: string | null;
  tasbihs: TasbihRow[];
  todayTotals: Record<string, number>;
  activeTasbihId: string;
  todayCount: number;
  running: boolean;
  sessionId: string | null;
  verificationMode: boolean;
  verificationTemplate: TasbihTemplateV1 | null;
  verificationCount: number;
  mode: DetectorMode;
  lastCountPulse: { source: CountSource; seq: number } | null;
  status: DetectorStatusEvent;
  diagnostics: DiagnosticEvent | null;
  settings: AppSettings;
  enrollment: EnrollmentState;
  history: HistorySummary;

  initialize: () => Promise<void>;
  refreshTasbihs: () => Promise<void>;
  refreshTodayCounts: () => Promise<void>;
  selectTasbih: (id: string) => Promise<void>;
  createCustomTasbih: (input: CreateTasbihInput) => Promise<TasbihRow | null>;
  updateTasbihAction: (id: string, patch: UpdateTasbihPatch) => Promise<void>;
  deleteTasbihAction: (id: string) => Promise<void>;
  saveTemplateForTasbih: (id: string, template: TasbihTemplateV1) => Promise<void>;
  resetTemplateForTasbih: (id: string) => Promise<void>;
  handleTemplateUpdated: (event: TemplateUpdatedEvent) => Promise<void>;
  startSession: () => Promise<boolean>;
  stopSession: () => Promise<void>;
  setMode: (mode: DetectorMode) => Promise<void>;
  setSensitivity: (sensitivity: SensitivityPreset) => Promise<void>;
  manualAdjust: (delta: 1 | -1) => Promise<void>;
  resetToday: () => Promise<void>;
  updateSettings: (patch: Partial<AppSettings>) => Promise<void>;
  loadHistory: () => Promise<void>;
  startEnrollment: (tasbihId: string, targetReps?: number) => Promise<void>;
  redoLastRep: () => Promise<void>;
  cancelEnrollment: () => Promise<void>;
  clearEnrollment: () => void;
  clearError: () => void;
  startVerification: (template: TasbihTemplateV1, sensitivity: SensitivityPreset) => Promise<void>;
  handleNativeCount: (event: CountEvent) => Promise<void>;
  handleNativeCountConfirmed: (event: CountConfirmedEvent) => Promise<void>;
}

const SETTING_KEYS: Array<keyof AppSettings> = [
  'defaultMode',
  'sensitivity',
  'milestoneInterval',
  'feedbackType',
  'autoDim',
  'volumeKeysEnabled',
  'nightAssistGlow',
  'hardwareNoiseSuppressor',
  'diagnosticsEnabled',
  'activeTasbihId',
];

let subscribed = false;
const sourceByEventId = new Map<string, 'audio' | 'lip'>();

function errorText(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

export const useTasbihStore = create<TasbihState>((set, get) => ({
  ready: false,
  error: null,
  tasbihs: [],
  todayTotals: {},
  activeTasbihId: '',
  todayCount: 0,
  running: false,
  sessionId: null,
  verificationMode: false,
  verificationTemplate: null,
  verificationCount: 0,
  mode: 'auto',
  lastCountPulse: null,
  status: DEFAULT_STATUS,
  diagnostics: null,
  settings: DEFAULT_SETTINGS,
  enrollment: { active: false, progress: null },
  history: EMPTY_HISTORY,

  initialize: async () => {
    try {
      const db = await getDb();
      const rawSettings = await getAllSettings(db as any);
      const settings: AppSettings = { ...DEFAULT_SETTINGS };
      for (const key of SETTING_KEYS) {
        const raw = rawSettings[key];
        if (raw === undefined) continue;
        try {
          (settings as any)[key] = JSON.parse(raw);
        } catch {
          // ignore malformed value
        }
      }

      const tasbihs = await listTasbihs(db as any);
      const todayTotals = await getDailyTotalsByTasbih(db as any);
      let activeTasbihId = settings.activeTasbihId ?? '';
      if (!tasbihs.some((t) => t.id === activeTasbihId)) {
        activeTasbihId = tasbihs[0]?.id ?? '';
      }
      settings.activeTasbihId = activeTasbihId || null;

      set({
        settings,
        tasbihs,
        todayTotals,
        activeTasbihId,
        todayCount: todayTotals[activeTasbihId] ?? 0,
        mode: settings.defaultMode,
      });

      await TasbihDetector.setVolumeButtonIntercept(settings.volumeKeysEnabled).catch(() => {});
      await TasbihDetector.setDiagnosticsEnabled(settings.diagnosticsEnabled).catch(() => {});

      if (!subscribed) {
        subscribed = true;
        subscribeDetectorEvents({
          onCount: (event) => {
            void get().handleNativeCount(event);
          },
          onCountConfirmed: (event) => {
            void get().handleNativeCountConfirmed(event);
          },
          onStatus: (event) => {
            set({ status: event });
          },
          onEnrollmentProgress: (event) => {
            set({
              enrollment: {
                active: event.state !== 'completed' && event.state !== 'error',
                progress: event,
              },
            });
          },
          onDiagnostic: (event) => {
            set({ diagnostics: event });
          },
          onHardwareAdjust: (event) => {
            if (get().running) void get().manualAdjust(event.delta);
          },
          onTemplateUpdated: (event) => {
            void get().handleTemplateUpdated(event);
          },
        });
      }

      set({ ready: true, error: null });
    } catch (e) {
      set({ ready: true, error: errorText(e) });
    }
  },

  refreshTasbihs: async () => {
    const db = await getDb();
    const tasbihs = await listTasbihs(db as any);
    const todayTotals = await getDailyTotalsByTasbih(db as any);
    let activeTasbihId = get().activeTasbihId;
    if (!tasbihs.some((t) => t.id === activeTasbihId)) {
      activeTasbihId = tasbihs[0]?.id ?? '';
    }
    set({
      tasbihs,
      todayTotals,
      activeTasbihId,
      todayCount: todayTotals[activeTasbihId] ?? 0,
    });
  },

  refreshTodayCounts: async () => {
    const db = await getDb();
    const todayTotals = await getDailyTotalsByTasbih(db as any);
    set({
      todayTotals,
      todayCount: todayTotals[get().activeTasbihId] ?? 0,
    });
  },

  selectTasbih: async (id) => {
    if (get().running) return;
    const db = await getDb();
    const todayTotals = await getDailyTotalsByTasbih(db as any);
    set((s) => ({
      activeTasbihId: id,
      todayCount: todayTotals[id] ?? 0,
      todayTotals,
      settings: { ...s.settings, activeTasbihId: id },
    }));
    await setSetting(db as any, 'activeTasbihId', JSON.stringify(id)).catch(() => {});
  },

  createCustomTasbih: async (input) => {
    try {
      const db = await getDb();
      const row = await createTasbih(db as any, input);
      await get().refreshTasbihs();
      await get().selectTasbih(row.id);
      return row;
    } catch (e) {
      set({ error: errorText(e) });
      return null;
    }
  },

  updateTasbihAction: async (id, patch) => {
    try {
      const db = await getDb();
      await updateTasbih(db as any, id, patch);
      await get().refreshTasbihs();
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  deleteTasbihAction: async (id) => {
    try {
      const db = await getDb();
      await deleteTasbih(db as any, id);
      await get().refreshTasbihs();
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  saveTemplateForTasbih: async (id, template) => {
    try {
      const db = await getDb();
      await saveTemplate(db as any, id, JSON.stringify(template), Date.now());
      await get().refreshTasbihs();
      set({ enrollment: { active: false, progress: null } });
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  resetTemplateForTasbih: async (id) => {
    if (get().running) return;
    try {
      const db = await getDb();
      await clearTemplate(db as any, id);
      await get().refreshTasbihs();
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  handleTemplateUpdated: async (event) => {
    const state = get();
    if (state.verificationMode) return;
    if (!event || !event.tasbihId || event.tasbihId === 'verification') return;
    const template = event.template;
    if (
      !template ||
      !Array.isArray(template.audioTemplate) ||
      !Array.isArray(template.lipTemplate)
    ) {
      return;
    }
    if (template.audioTemplate.length === 0 && template.lipTemplate.length === 0) return;
    try {
      const db = await getDb();
      const json = JSON.stringify(template);
      await saveLearnedTemplate(db as any, event.tasbihId, json);
      const now = Date.now();
      set((s) => ({
        tasbihs: s.tasbihs.map((t) =>
          t.id === event.tasbihId ? { ...t, templateJson: json, updatedAt: now } : t
        ),
      }));
    } catch {
      // Auto-learning persistence failures are non-fatal; the session keeps going.
    }
  },

  startSession: async () => {
    const state = get();
    if (state.running) return true;
    const tasbih = state.tasbihs.find((t) => t.id === state.activeTasbihId);
    if (!tasbih) {
      set({ error: 'Select a tasbih first.' });
      return false;
    }
    const template = parseTemplate(tasbih.templateJson);
    const calibrated = template != null;

    // Both calibrated and uncalibrated tasbihs support auto / mic / lip modes.
    const desiredMode: DetectorMode = state.mode ?? state.settings.defaultMode;
    const perms = await ensureDetectorPermissions(desiredMode);
    if (!perms.granted) {
      set({ error: perms.error ?? 'Permissions are required.' });
      return false;
    }
    const effectiveMode: DetectorMode = perms.effectiveMode;
    const effectiveSensitivity = (
      calibrated && tasbih.sensitivity !== 'balanced'
        ? tasbih.sensitivity
        : state.settings.sensitivity
    ) as SensitivityPreset;

    try {
      const db = await getDb();
      const sessionId = `sess-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 7)}`;
      await createSession(db as any, {
        id: sessionId,
        tasbihId: tasbih.id,
        mode: effectiveMode as DbDetectorMode,
        startedAt: Date.now(),
      });

      await TasbihDetector.setVolumeButtonIntercept(state.settings.volumeKeysEnabled);
      await TasbihDetector.setDiagnosticsEnabled(state.settings.diagnosticsEnabled);
      await TasbihDetector.setMode(effectiveMode);
      await TasbihDetector.startSession({
        tasbihId: tasbih.id,
        template: template ?? null,
        mode: effectiveMode,
        sensitivity: effectiveSensitivity,
        useHardwareNoiseSuppressor: state.settings.hardwareNoiseSuppressor,
        diagnosticsEnabled: state.settings.diagnosticsEnabled,
      });

      set({
        running: true,
        sessionId,
        mode: effectiveMode,
        verificationMode: false,
        verificationTemplate: null,
        verificationCount: 0,
        error: perms.error ?? null,
      });
      return true;
    } catch (e) {
      set({ error: errorText(e) });
      return false;
    }
  },

  stopSession: async () => {
    const state = get();
    if (!state.running && !state.verificationMode && !state.sessionId) return;
    try {
      await TasbihDetector.stopSession();
    } catch {
      // ignore native stop failures
    }
    if (state.verificationMode) {
      set({
        verificationMode: false,
        verificationTemplate: null,
        verificationCount: 0,
        running: false,
      });
      return;
    }
    if (state.sessionId) {
      try {
        const db = await getDb();
        await endSession(db as any, state.sessionId, Date.now());
      } catch {
        // ignore
      }
    }
    set({ running: false, sessionId: null, mode: state.settings.defaultMode });
  },

  setMode: async (mode) => {
    // Request any missing permissions immediately when a mode containing the
    // camera/mic is selected (even while paused) so the prompt is visible and
    // Lips/Auto never silently stay in voice-only mode.
    const perms = await ensureDetectorPermissions(mode);
    if (!perms.granted) {
      set({ error: perms.error ?? 'Required permission was denied.' });
      return;
    }
    const targetMode = perms.effectiveMode;

    set({ mode: targetMode, error: perms.error ?? null });
    await TasbihDetector.setMode(targetMode).catch(() => {});
  },

  setSensitivity: async (sensitivity) => {
    await TasbihDetector.setSensitivity(sensitivity).catch(() => {});
  },

  manualAdjust: async (delta) => {
    const state = get();
    if (state.verificationMode) {
      set({ verificationCount: Math.max(0, state.verificationCount + delta) });
      return;
    }
    const tasbihId = state.activeTasbihId;
    if (!tasbihId) return;
    try {
      const db = await getDb();
      const dateKey = localDateKey();
      let dailyCount: number;
      if (state.sessionId && state.running) {
        const res = await recordCount(db as any, {
          sessionId: state.sessionId,
          tasbihId,
          dateKey,
          source: 'manual',
          delta,
        });
        dailyCount = res.dailyCount;
        if (delta < 0) {
          // Feed manual corrections back to the native self-learning detector
          // (ignored when the last automatic count is older than 5 s).
          await TasbihDetector.notifyManualAdjust(delta).catch(() => {});
        }
      } else {
        dailyCount = await adjustDailyOnly(db as any, tasbihId, delta, dateKey);
      }
      set((s) => ({
        todayCount: dailyCount,
        todayTotals: { ...s.todayTotals, [tasbihId]: dailyCount },
      }));
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  resetToday: async () => {
    const state = get();
    if (state.verificationMode) {
      set({ verificationCount: 0 });
      return;
    }
    const tasbihId = state.activeTasbihId;
    if (!tasbihId || state.running) return;
    try {
      const db = await getDb();
      await resetDailyCount(db as any, tasbihId, localDateKey());
      set((s) => ({
        todayCount: 0,
        todayTotals: { ...s.todayTotals, [tasbihId]: 0 },
      }));
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  updateSettings: async (patch) => {
    const next = { ...get().settings, ...patch };
    set({ settings: next });
    try {
      const db = await getDb();
      for (const key of Object.keys(patch) as Array<keyof AppSettings>) {
        await setSetting(db as any, key, JSON.stringify(next[key]));
      }
    } catch (e) {
      set({ error: errorText(e) });
    }
    if (patch.sensitivity !== undefined) {
      await TasbihDetector.setSensitivity(patch.sensitivity).catch(() => {});
    }
    if (patch.volumeKeysEnabled !== undefined) {
      await TasbihDetector.setVolumeButtonIntercept(patch.volumeKeysEnabled).catch(() => {});
    }
    if (patch.diagnosticsEnabled !== undefined) {
      await TasbihDetector.setDiagnosticsEnabled(patch.diagnosticsEnabled).catch(() => {});
      if (!patch.diagnosticsEnabled) set({ diagnostics: null });
    }
    if (patch.defaultMode !== undefined && !get().running) {
      set({ mode: patch.defaultMode });
    }
    if (patch.activeTasbihId !== undefined && patch.activeTasbihId) {
      set({ activeTasbihId: patch.activeTasbihId });
    }
  },

  loadHistory: async () => {
    try {
      const db = await getDb();
      const today = localDateKey();
      const todayTotal = await getTotalForDate(db as any, today);
      const streakDays = await getStreakDays(db as any, today);
      const start = addDaysToDateKey(today, -6);
      const totals = await getDailyTotalsRange(db as any, start, today);
      const last7Days: HistorySummary['last7Days'] = [];
      for (let i = 6; i >= 0; i--) {
        const key = addDaysToDateKey(today, -i);
        const [, m, d] = key.split('-');
        last7Days.push({ dateKey: key, label: `${parseInt(d, 10)}/${parseInt(m, 10)}`, total: totals[key] ?? 0 });
      }
      const tasbihs = await listTasbihs(db as any);
      const perToday = await getDailyTotalsByTasbih(db as any, today);
      const perTasbih = tasbihs.map((t) => ({
        tasbihId: t.id,
        name: t.name,
        count: perToday[t.id] ?? 0,
      }));
      const sessionsRaw = await listSessions(db as any, 60);
      const nameById = new Map(tasbihs.map((t) => [t.id, t.name]));
      const sessions = sessionsRaw.map((s) => ({
        ...s,
        tasbihName: nameById.get(s.tasbihId) ?? 'Deleted tasbih',
      }));
      set({
        history: { todayTotal, streakDays, last7Days, perTasbih, sessions },
      });
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  startEnrollment: async (tasbihId, targetReps = 3) => {
    try {
      const prevSessionId = get().sessionId;
      await TasbihDetector.stopSession().catch(() => {});
      if (prevSessionId) {
        try {
          const db = await getDb();
          await endSession(db as any, prevSessionId, Date.now());
        } catch {
          // ignore
        }
      }
      const perms = await ensureEnrollmentPermissions();
      if (!perms.granted) {
        set({
          enrollment: {
            active: false,
            progress: {
              state: 'error',
              lipsReady: false,
              repsCaptured: 0,
              targetReps,
              liveVadProb: 0,
              liveLipMotion: 0,
              errorMessage: perms.error,
            },
          },
        });
        return;
      }
      set({
        activeTasbihId: tasbihId,
        running: false,
        sessionId: null,
        verificationMode: false,
        enrollment: {
          active: true,
          progress: {
            state: 'aligning',
            lipsReady: false,
            repsCaptured: 0,
            targetReps,
            liveVadProb: 0,
            liveLipMotion: 0,
          },
        },
      });
      await TasbihDetector.startEnrollment(targetReps);
    } catch (e) {
      set({
        enrollment: {
          active: false,
          progress: {
            state: 'error',
            lipsReady: false,
            repsCaptured: 0,
            targetReps,
            liveVadProb: 0,
            liveLipMotion: 0,
            errorMessage: errorText(e),
          },
        },
      });
    }
  },

  redoLastRep: async () => {
    await TasbihDetector.redoLastRep().catch(() => {});
  },

  cancelEnrollment: async () => {
    await TasbihDetector.cancelEnrollment().catch(() => {});
    await TasbihDetector.stopAlignmentPreview().catch(() => {});
    set({ enrollment: { active: false, progress: null }, error: null });
  },

  clearEnrollment: () => {
    set({ enrollment: { active: false, progress: null } });
  },

  clearError: () => {
    set({ error: null });
  },

  startVerification: async (template, sensitivity) => {
    try {
      await TasbihDetector.stopSession().catch(() => {});
      const perms = await ensureDetectorPermissions('auto');
      if (!perms.granted) {
        set({ error: perms.error ?? 'Permissions are required.' });
        return;
      }
      await TasbihDetector.setMode(perms.effectiveMode);
      await TasbihDetector.setSensitivity(sensitivity);
      await TasbihDetector.setDiagnosticsEnabled(false);
      await TasbihDetector.startSession({
        tasbihId: 'verification',
        template,
        mode: perms.effectiveMode,
        sensitivity,
        useHardwareNoiseSuppressor: get().settings.hardwareNoiseSuppressor,
        diagnosticsEnabled: false,
      });
      set({
        verificationMode: true,
        verificationTemplate: template,
        verificationCount: 0,
        running: true,
        mode: perms.effectiveMode,
        sessionId: null,
        error: null,
      });
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  handleNativeCount: async (event) => {
    const state = get();
    if (state.verificationMode) {
      set((s) => ({
        verificationCount: s.verificationCount + 1,
        lastCountPulse: { source: event.source, seq: (s.lastCountPulse?.seq ?? 0) + 1 },
      }));
      return;
    }
    const tasbihId = event.tasbihId || state.activeTasbihId;
    if (!tasbihId) return;
    try {
      const db = await getDb();
      const dateKey = localDateKey();
      const res = await recordCount(db as any, {
        sessionId: state.sessionId,
        tasbihId,
        dateKey,
        source: event.source,
        delta: 1,
      });
      if (event.source === 'audio' || event.source === 'lip') {
        sourceByEventId.set(event.eventId, event.source);
      }
      set((s) => ({
        todayCount: tasbihId === s.activeTasbihId ? res.dailyCount : s.todayCount,
        todayTotals: { ...s.todayTotals, [tasbihId]: res.dailyCount },
        lastCountPulse: { source: event.source, seq: (s.lastCountPulse?.seq ?? 0) + 1 },
      }));

      // Milestones: every 33/100 or target reached per settings.
      const tasbih = state.tasbihs.find((t) => t.id === tasbihId);
      const target = tasbih?.targetCount ?? null;
      const trigger = shouldTriggerMilestone(res.dailyCount, target, state.settings.milestoneInterval);
      if (trigger.announce && trigger.kind) {
        const feedback = state.settings.feedbackType;
        if (feedback !== 'silent') {
          const text = formatMilestoneSpeech(res.dailyCount, target, trigger.kind);
          await TasbihDetector.announceMilestone(feedback, text).catch(() => {});
        }
      }
    } catch (e) {
      set({ error: errorText(e) });
    }
  },

  handleNativeCountConfirmed: async (event) => {
    const state = get();
    if (state.verificationMode) return;
    const original = sourceByEventId.get(event.eventId);
    if (!original || !state.sessionId) return;
    try {
      const db = await getDb();
      await confirmFusedCount(db as any, state.sessionId, original);
      set((s) => ({
        lastCountPulse: s.lastCountPulse
          ? { source: 'audio+lip', seq: s.lastCountPulse.seq }
          : s.lastCountPulse,
      }));
    } catch {
      // ignore confirmation persistence failures
    }
  },
}));

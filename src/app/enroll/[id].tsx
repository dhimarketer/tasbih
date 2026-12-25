import { activateKeepAwakeAsync, deactivateKeepAwake } from 'expo-keep-awake';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import {
  ActivityIndicator,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { colors, radius, spacing } from '@/constants/theme';
import { useTasbihStore } from '@/store/useTasbihStore';
import { TasbihFramingPreviewView } from '../../../modules/tasbih-detector';
import type { SensitivityPreset } from '../../../modules/tasbih-detector';

const TARGET_REPS = 3;

export default function EnrollScreen() {
  const router = useRouter();
  const params = useLocalSearchParams<{ id: string }>();
  const tasbihId = Array.isArray(params.id) ? params.id[0] : params.id;

  const tasbihs = useTasbihStore((s) => s.tasbihs);
  const settings = useTasbihStore((s) => s.settings);
  const enrollment = useTasbihStore((s) => s.enrollment);
  const verificationMode = useTasbihStore((s) => s.verificationMode);
  const verificationCount = useTasbihStore((s) => s.verificationCount);
  const error = useTasbihStore((s) => s.error);
  const startEnrollment = useTasbihStore((s) => s.startEnrollment);
  const redoLastRep = useTasbihStore((s) => s.redoLastRep);
  const cancelEnrollment = useTasbihStore((s) => s.cancelEnrollment);
  const clearEnrollment = useTasbihStore((s) => s.clearEnrollment);
  const startVerification = useTasbihStore((s) => s.startVerification);
  const stopSession = useTasbihStore((s) => s.stopSession);
  const saveTemplateForTasbih = useTasbihStore((s) => s.saveTemplateForTasbih);
  const updateTasbihAction = useTasbihStore((s) => s.updateTasbihAction);
  const setSensitivityAction = useTasbihStore((s) => s.setSensitivity);

  const [sensitivity, setSensitivity] = useState<SensitivityPreset>(settings.sensitivity);
  const [flowReady, setFlowReady] = useState(false);
  const startedRef = useRef(false);
  const finishedRef = useRef(false);
  const verificationStartedRef = useRef(false);

  const tasbih = tasbihs.find((t) => t.id === tasbihId) ?? null;
  const progress = flowReady ? enrollment.progress : null;
  const state = progress?.state ?? 'aligning';
  const template = progress?.template ?? null;

  useEffect(() => {
    activateKeepAwakeAsync('tasbih-enroll').catch(() => {});
    return () => {
      deactivateKeepAwake('tasbih-enroll').catch(() => {});
    };
  }, []);

  useEffect(() => {
    if (!tasbihId || startedRef.current) return;
    startedRef.current = true;
    // Clear any stale progress from a previous tasbih before starting.
    clearEnrollment();
    setFlowReady(true);
    void startEnrollment(tasbihId, TARGET_REPS);
    return () => {
      // Best-effort cleanup if the user leaves mid-flow.
      if (finishedRef.current) return;
      const store = useTasbihStore.getState();
      if (store.enrollment.active) {
        void store.cancelEnrollment();
      } else if (store.verificationMode) {
        void store.stopSession();
      }
      store.clearEnrollment();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tasbihId]);

  // Start live verification session once enrollment completes.
  useEffect(() => {
    if (!flowReady) return;
    if (state === 'completed' && template && !verificationStartedRef.current) {
      verificationStartedRef.current = true;
      void startVerification(template, sensitivity);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [flowReady, state, template]);

  const handleSave = async () => {
    if (!tasbihId || !template) return;
    finishedRef.current = true;
    await stopSession();
    await updateTasbihAction(tasbihId, { sensitivity });
    await saveTemplateForTasbih(tasbihId, template);
    router.replace('/');
  };

  const handleSkip = async () => {
    if (!tasbihId || !template) return;
    finishedRef.current = true;
    await stopSession();
    await updateTasbihAction(tasbihId, { sensitivity });
    await saveTemplateForTasbih(tasbihId, template);
    router.replace('/');
  };

  const handleBack = async () => {
    finishedRef.current = true;
    await stopSession();
    if (enrollment.active) await cancelEnrollment();
    clearEnrollment();
    router.back();
  };

  const handleRetry = () => {
    startedRef.current = true;
    verificationStartedRef.current = false;
    clearEnrollment();
    setFlowReady(true);
    if (tasbihId) void startEnrollment(tasbihId, TARGET_REPS);
  };

  const repsCaptured = progress?.repsCaptured ?? 0;
  const targetReps = progress?.targetReps ?? TARGET_REPS;
  const liveVad = Math.max(0, Math.min(1, progress?.liveVadProb ?? 0));
  const liveLip = Math.max(0, Math.min(1, (progress?.liveLipMotion ?? 0) * 8));

  return (
    <SafeAreaView style={styles.safe} edges={['top', 'left', 'right', 'bottom']}>
      <View style={styles.header}>
        <Text style={styles.title}>{tasbih?.name ?? 'Enroll'}</Text>
        {tasbih?.arabicLabel ? <Text style={styles.arabic}>{tasbih.arabicLabel}</Text> : null}
      </View>

      <ScrollView contentContainerStyle={styles.content}>
        {(state === 'aligning' || state === 'recording') && (
          <>
            <View style={[styles.oval, state === 'recording' && styles.ovalSmall]}>
              <TasbihFramingPreviewView
                style={StyleSheet.absoluteFill}
                active
                oval
              />
            </View>
            <View style={styles.badge}>
              <View
                style={[
                  styles.badgeDot,
                  { backgroundColor: progress?.lipsReady ? colors.accent : colors.warning },
                ]}
              />
              <Text
                style={[
                  styles.badgeText,
                  { color: progress?.lipsReady ? colors.accent : colors.warning },
                ]}>
                {progress?.lipsReady ? 'Lips Ready ✓' : 'Align face in oval'}
              </Text>
            </View>
          </>
        )}

        {state === 'aligning' && (
          <View style={styles.section}>
            <Text style={styles.stepTitle}>Step 1 · Align</Text>
            <Text style={styles.helper}>
              Face the front camera in good light while parked. Holding the phone at
              dashboard height works best. Calibration starts automatically once your
              face is locked.
            </Text>
          </View>
        )}

        {state === 'recording' && (
          <View style={styles.section}>
            <Text style={styles.stepTitle}>Step 2 · Recite {targetReps} times</Text>
            <Text style={styles.helper}>
              Say your tasbih aloud naturally and pause briefly between each repetition.
              Short phrases like SubhanAllah only need a moment — no rush.
            </Text>

            <View style={styles.circlesRow}>
              {Array.from({ length: targetReps }).map((_, i) => {
                const filled = i < repsCaptured;
                const active = i === repsCaptured;
                return (
                  <View
                    key={i}
                    style={[
                      styles.repCircle,
                      filled && styles.repCircleFilled,
                      active && styles.repCircleActive,
                    ]}>
                    <Text
                      style={[
                        styles.repCircleText,
                        filled && { color: colors.onAccent },
                      ]}>
                      {filled ? '✓' : i + 1}
                    </Text>
                  </View>
                );
              })}
            </View>
            <Text style={styles.repCount}>
              {repsCaptured} / {targetReps}
              {progress?.lastRepDurationMs
                ? ` · last ${(progress.lastRepDurationMs / 1000).toFixed(1)}s`
                : ''}
            </Text>

            <View style={styles.activityBlock}>
              <View style={styles.activityRow}>
                <Text style={styles.activityLabel}>Mic</Text>
                <View style={styles.activityTrack}>
                  <View style={[styles.activityFill, { width: `${liveVad * 100}%`, backgroundColor: colors.accent }]} />
                </View>
              </View>
              <View style={styles.activityRow}>
                <Text style={styles.activityLabel}>Lips</Text>
                <View style={styles.activityTrack}>
                  <View style={[styles.activityFill, { width: `${liveLip * 100}%`, backgroundColor: colors.warning }]} />
                </View>
              </View>
            </View>

            {progress?.errorMessage ? (
              <Text style={styles.warnText}>{progress.errorMessage}</Text>
            ) : null}

            <Pressable
              style={[styles.secondaryBtn, repsCaptured === 0 && { opacity: 0.4 }]}
              disabled={repsCaptured === 0}
              onPress={() => void redoLastRep()}>
              <Text style={styles.secondaryBtnText}>Redo Last</Text>
            </Pressable>
          </View>
        )}

        {state === 'building' && (
          <View style={styles.buildingWrap}>
            <ActivityIndicator size="large" color={colors.accent} />
            <Text style={styles.stepTitle}>Building your personal template…</Text>
            <Text style={styles.helper}>Aligning all {targetReps} repetitions on-device.</Text>
          </View>
        )}

        {state === 'error' && (
          <View style={styles.section}>
            <Text style={[styles.stepTitle, { color: colors.danger }]}>Enrollment failed</Text>
            <Text style={styles.helper}>{progress?.errorMessage ?? 'Something went wrong.'}</Text>
            <Pressable style={styles.primaryBtn} onPress={handleRetry}>
              <Text style={styles.primaryBtnText}>Try Again</Text>
            </Pressable>
          </View>
        )}

        {state === 'completed' && template && (
          <View style={styles.section}>
            <Text style={styles.stepTitle}>Step 3 · Quick Verification</Text>
            <Text style={styles.helper}>
              Say it once out loud, then once silently with your lips!
            </Text>

            <View style={styles.verifyCountWrap}>
              <Text style={styles.verifyCount}>{verificationCount}</Text>
              <Text style={styles.verifyLabel}>
                {verificationMode ? 'live detections' : 'starting microphone & camera…'}
              </Text>
            </View>

            <Text style={styles.optionLabel}>Sensitivity</Text>
            <View style={styles.segmentRow}>
              {(['strict', 'balanced', 'relaxed'] as SensitivityPreset[]).map((s) => {
                const active = sensitivity === s;
                return (
                  <Pressable
                    key={s}
                    style={[styles.segment, active && styles.segmentActive]}
                    onPress={() => {
                      setSensitivity(s);
                      void setSensitivityAction(s);
                    }}>
                    <Text style={[styles.segmentText, active && styles.segmentTextActive]}>
                      {s === 'strict' ? 'Strict' : s === 'balanced' ? 'Balanced' : 'Relaxed'}
                    </Text>
                  </Pressable>
                );
              })}
            </View>

            {error ? <Text style={styles.warnText}>{error}</Text> : null}

            <Pressable style={styles.primaryBtn} onPress={handleSave}>
              <Text style={styles.primaryBtnText}>Save &amp; Drive</Text>
            </Pressable>
            <Pressable style={styles.secondaryBtn} onPress={handleSkip}>
              <Text style={styles.secondaryBtnText}>Skip Verification &amp; Save</Text>
            </Pressable>
          </View>
        )}

        <Pressable style={styles.backBtn} onPress={handleBack}>
          <Text style={styles.backBtnText}>{state === 'completed' ? 'Discard & Back' : 'Cancel'}</Text>
        </Pressable>
      </ScrollView>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  safe: {
    flex: 1,
    backgroundColor: colors.background,
  },
  header: {
    paddingHorizontal: spacing.lg,
    paddingTop: spacing.md,
    paddingBottom: spacing.xs,
  },
  title: {
    color: colors.text,
    fontSize: 24,
    fontWeight: '800',
  },
  arabic: {
    color: colors.muted,
    fontSize: 18,
    marginTop: 2,
    writingDirection: 'rtl',
  },
  content: {
    padding: spacing.lg,
    alignItems: 'center',
    paddingBottom: 40,
  },
  oval: {
    width: 230,
    height: 290,
    borderRadius: 160,
    overflow: 'hidden',
    backgroundColor: colors.surface,
    borderWidth: 2,
    borderColor: colors.border,
    marginTop: spacing.md,
  },
  ovalSmall: {
    width: 120,
    height: 150,
    borderRadius: 90,
  },
  badge: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    marginTop: spacing.md,
  },
  badgeDot: {
    width: 10,
    height: 10,
    borderRadius: 99,
  },
  badgeText: {
    fontSize: 14,
    fontWeight: '800',
  },
  section: {
    width: '100%',
    marginTop: spacing.lg,
    alignItems: 'center',
  },
  stepTitle: {
    color: colors.text,
    fontSize: 19,
    fontWeight: '800',
    textAlign: 'center',
  },
  helper: {
    color: colors.muted,
    fontSize: 13,
    textAlign: 'center',
    marginTop: 6,
    lineHeight: 19,
    paddingHorizontal: spacing.md,
  },
  circlesRow: {
    flexDirection: 'row',
    gap: 14,
    marginTop: spacing.lg,
  },
  repCircle: {
    width: 52,
    height: 52,
    borderRadius: 99,
    borderWidth: 2,
    borderColor: colors.border,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: colors.surface,
  },
  repCircleFilled: {
    backgroundColor: colors.accent,
    borderColor: colors.accent,
  },
  repCircleActive: {
    borderColor: colors.accent,
  },
  repCircleText: {
    color: colors.text,
    fontSize: 17,
    fontWeight: '800',
  },
  repCount: {
    color: colors.muted,
    fontSize: 13,
    fontWeight: '600',
    marginTop: spacing.sm,
    fontVariant: ['tabular-nums'],
  },
  activityBlock: {
    width: '100%',
    marginTop: spacing.lg,
    gap: 8,
  },
  activityRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
  },
  activityLabel: {
    color: colors.muted,
    fontSize: 11,
    fontWeight: '700',
    width: 32,
  },
  activityTrack: {
    flex: 1,
    height: 8,
    borderRadius: 99,
    backgroundColor: colors.surface,
    overflow: 'hidden',
  },
  activityFill: {
    height: '100%',
    borderRadius: 99,
  },
  warnText: {
    color: colors.warning,
    fontSize: 12,
    marginTop: spacing.md,
    textAlign: 'center',
  },
  buildingWrap: {
    alignItems: 'center',
    marginTop: 80,
    gap: spacing.md,
  },
  verifyCountWrap: {
    alignItems: 'center',
    marginVertical: spacing.lg,
  },
  verifyCount: {
    color: colors.accent,
    fontSize: 72,
    fontWeight: '800',
    fontVariant: ['tabular-nums'],
  },
  verifyLabel: {
    color: colors.muted,
    fontSize: 12,
  },
  optionLabel: {
    color: colors.muted,
    fontSize: 12,
    fontWeight: '700',
    alignSelf: 'flex-start',
    marginBottom: 8,
  },
  segmentRow: {
    flexDirection: 'row',
    gap: 8,
    alignSelf: 'flex-start',
  },
  segment: {
    borderWidth: 1,
    borderColor: colors.border,
    backgroundColor: colors.surfaceAlt,
    borderRadius: radius.pill,
    paddingHorizontal: 16,
    paddingVertical: 8,
  },
  segmentActive: {
    borderColor: colors.accent,
    backgroundColor: colors.accentDim,
  },
  segmentText: {
    color: colors.muted,
    fontSize: 13,
    fontWeight: '700',
  },
  segmentTextActive: {
    color: colors.accent,
  },
  primaryBtn: {
    width: '100%',
    height: 56,
    borderRadius: radius.lg,
    backgroundColor: colors.accent,
    alignItems: 'center',
    justifyContent: 'center',
    marginTop: spacing.lg,
  },
  primaryBtnText: {
    color: colors.onAccent,
    fontSize: 18,
    fontWeight: '800',
  },
  secondaryBtn: {
    minWidth: 160,
    paddingHorizontal: 20,
    paddingVertical: 12,
    borderRadius: radius.md,
    borderWidth: 1,
    borderColor: colors.border,
    backgroundColor: colors.surface,
    alignItems: 'center',
    marginTop: spacing.md,
  },
  secondaryBtnText: {
    color: colors.text,
    fontWeight: '700',
    fontSize: 14,
  },
  backBtn: {
    paddingVertical: 12,
    marginTop: spacing.lg,
  },
  backBtnText: {
    color: colors.muted,
    fontWeight: '700',
  },
});

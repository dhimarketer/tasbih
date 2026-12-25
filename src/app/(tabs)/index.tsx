import * as Haptics from 'expo-haptics';
import { activateKeepAwakeAsync, deactivateKeepAwake } from 'expo-keep-awake';
import { useRouter } from 'expo-router';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Alert,
  Animated,
  Modal,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  useWindowDimensions,
  View,
} from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { CounterDisplay } from '@/components/CounterDisplay';
import { DiagnosticOverlay } from '@/components/DiagnosticOverlay';
import { FramingCheckModal } from '@/components/FramingCheckModal';
import { nextMode, StatusIndicator } from '@/components/StatusIndicator';
import { colors, radius, spacing } from '@/constants/theme';
import { parseTemplate } from '@/services/detectorBridge';
import { useTasbihStore } from '@/store/useTasbihStore';

const SOURCE_ICON: Record<string, string> = {
  audio: '🎤',
  lip: '👄',
  'audio+lip': '🎤+👄',
};

export default function CounterScreen() {
  const router = useRouter();
  const tasbihs = useTasbihStore((s) => s.tasbihs);
  const activeTasbihId = useTasbihStore((s) => s.activeTasbihId);
  const todayCount = useTasbihStore((s) => s.todayCount);
  const running = useTasbihStore((s) => s.running);
  const mode = useTasbihStore((s) => s.mode);
  const status = useTasbihStore((s) => s.status);
  const diagnostics = useTasbihStore((s) => s.diagnostics);
  const settings = useTasbihStore((s) => s.settings);
  const lastCountPulse = useTasbihStore((s) => s.lastCountPulse);
  const startSession = useTasbihStore((s) => s.startSession);
  const stopSession = useTasbihStore((s) => s.stopSession);
  const setMode = useTasbihStore((s) => s.setMode);
  const selectTasbih = useTasbihStore((s) => s.selectTasbih);
  const manualAdjust = useTasbihStore((s) => s.manualAdjust);
  const resetToday = useTasbihStore((s) => s.resetToday);
  const refreshTodayCounts = useTasbihStore((s) => s.refreshTodayCounts);

  const { height: windowHeight } = useWindowDimensions();
  const activeTasbih = tasbihs.find((t) => t.id === activeTasbihId) ?? null;
  const calibrated = parseTemplate(activeTasbih?.templateJson) != null;
  const effectiveMode = mode;
  const counterSize = Math.max(210, Math.min(296, Math.round(windowHeight * 0.34)));

  const [selectorOpen, setSelectorOpen] = useState(false);
  const [framingOpen, setFramingOpen] = useState(false);
  const [dimmed, setDimmed] = useState(false);

  const pulseOpacity = useRef(new Animated.Value(0)).current;
  const [pulseSource, setPulseSource] = useState<string>('audio');
  const dimTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  // Keep screen awake while a session is running.
  useEffect(() => {
    if (!running) return;
    activateKeepAwakeAsync('tasbih-session').catch(() => {});
    return () => {
      deactivateKeepAwake('tasbih-session').catch(() => {});
    };
  }, [running]);

  // Refresh today's totals when screen mounts.
  useEffect(() => {
    refreshTodayCounts().catch(() => {});
  }, [refreshTodayCounts]);

  const bumpDimTimer = useCallback(() => {
    if (dimTimer.current) clearTimeout(dimTimer.current);
    if (!running || !settings.autoDim) return;
    dimTimer.current = setTimeout(() => setDimmed(true), 30_000);
  }, [running, settings.autoDim]);

  useEffect(() => {
    if (!running || !settings.autoDim) {
      setDimmed(false);
      if (dimTimer.current) clearTimeout(dimTimer.current);
      return;
    }
    bumpDimTimer();
    return () => {
      if (dimTimer.current) clearTimeout(dimTimer.current);
    };
  }, [running, settings.autoDim, bumpDimTimer]);

  // Fleeting source pulse (600 ms).
  useEffect(() => {
    if (!lastCountPulse) return;
    setPulseSource(lastCountPulse.source);
    bumpDimTimer();
    pulseOpacity.stopAnimation();
    pulseOpacity.setValue(0);
    Animated.sequence([
      Animated.timing(pulseOpacity, { toValue: 1, duration: 120, useNativeDriver: true }),
      Animated.delay(350),
      Animated.timing(pulseOpacity, { toValue: 0, duration: 130, useNativeDriver: true }),
    ]).start();
  }, [lastCountPulse, pulseOpacity, bumpDimTimer]);

  const handleToggleRunning = async () => {
    bumpDimTimer();
    Haptics.impactAsync(Haptics.ImpactFeedbackStyle.Medium).catch(() => {});
    if (running) {
      await stopSession();
    } else {
      const ok = await startSession();
      if (ok) Haptics.notificationAsync(Haptics.NotificationFeedbackType.Success).catch(() => {});
    }
  };

  const handleSelect = async (id: string) => {
    if (id === activeTasbihId) {
      setSelectorOpen(false);
      return;
    }
    if (running) {
      Alert.alert('Stop session?', 'Switching tasbihs stops the current session.', [
        { text: 'Cancel', style: 'cancel' },
        {
          text: 'Stop & Switch',
          style: 'destructive',
          onPress: async () => {
            await stopSession();
            await selectTasbih(id);
            setSelectorOpen(false);
          },
        },
      ]);
      return;
    }
    await selectTasbih(id);
    setSelectorOpen(false);
  };

  const handleCloseFraming = useCallback(() => setFramingOpen(false), []);

  const target = activeTasbih?.targetCount ?? null;
  const subtitle = target != null ? `Today: ${todayCount} · Target: ${target}` : `Today: ${todayCount} · Open`;

  return (
    <SafeAreaView style={styles.safe} edges={['top', 'left', 'right']}>
      {settings.nightAssistGlow && status.lowLight ? <View style={styles.nightGlow} /> : null}

      <View style={styles.topBar}>
        <Pressable
          style={styles.selectorPill}
          onPress={() => setSelectorOpen(true)}
          accessibilityLabel="Select tasbih">
          <Text style={styles.selectorName} numberOfLines={1}>
            {activeTasbih?.name ?? 'Select tasbih'}
          </Text>
          <Text style={styles.chevron}>▾</Text>
        </Pressable>
        <Pressable
          style={[styles.alignBtn, running && { opacity: 0.35 }]}
          disabled={running}
          onPress={() => setFramingOpen(true)}
          accessibilityLabel="Alignment check">
          <Text style={styles.alignText}>Align</Text>
        </Pressable>
      </View>

      <View style={styles.hero}>
        <CounterDisplay count={todayCount} targetCount={target} size={counterSize} />
        <Animated.View style={[styles.pulse, { opacity: pulseOpacity }]} pointerEvents="none">
          <Text style={styles.pulseText}>{SOURCE_ICON[pulseSource] ?? '🎤'}</Text>
        </Animated.View>
        <Text style={styles.subtitle}>{subtitle}</Text>
        {activeTasbih?.arabicLabel ? (
          <Text style={styles.arabic}>{activeTasbih.arabicLabel}</Text>
        ) : null}
      </View>

      <View style={styles.statusWrap}>
        <StatusIndicator
          status={status}
          mode={effectiveMode}
          onCycleMode={() => {
            const next = nextMode(effectiveMode);
            void setMode(next);
            Haptics.selectionAsync().catch(() => {});
          }}
        />
        {status.cameraError ? (
          <Text style={styles.cameraErrorText} numberOfLines={2}>
            Camera: {status.cameraError}
          </Text>
        ) : null}
      </View>

      <View style={styles.controls}>
        <Pressable
          style={[
            styles.bigButton,
            running
              ? { backgroundColor: colors.surfaceAlt, borderColor: colors.accent, borderWidth: 1 }
              : { backgroundColor: colors.accent },
          ]}
          onPress={handleToggleRunning}>
          <Text style={[styles.bigButtonText, { color: running ? colors.accent : colors.onAccent }]}>
            {running ? 'Pause' : !calibrated && effectiveMode === 'mic' ? 'Start (Voice)' : 'Start'}
          </Text>
        </Pressable>
        {!running ? (
          <View style={styles.secondaryRow}>
            <Pressable
              style={styles.secondaryBtn}
              onPress={() => {
                Haptics.impactAsync(Haptics.ImpactFeedbackStyle.Light).catch(() => {});
                void manualAdjust(-1);
              }}>
              <Text style={styles.secondaryText}>-1</Text>
            </Pressable>
            <Pressable
              style={styles.secondaryBtn}
              onPress={() => {
                Alert.alert('Reset today?', `Set today's count for ${activeTasbih?.name ?? 'this tasbih'} to 0?`, [
                  { text: 'Cancel', style: 'cancel' },
                  {
                    text: 'Reset',
                    style: 'destructive',
                    onPress: () => {
                      void resetToday();
                    },
                  },
                ]);
              }}>
              <Text style={styles.secondaryText}>Reset</Text>
            </Pressable>
            {!calibrated && activeTasbih ? (
              <Pressable
                style={[styles.secondaryBtn, styles.calibrateBtn]}
                onPress={() => router.push(`/enroll/${activeTasbih.id}`)}>
                <Text style={styles.calibrateBtnText}>Calibrate</Text>
              </Pressable>
            ) : null}
          </View>
        ) : (
          <View style={styles.runningHint}>
            <View style={styles.runningHintRow}>
              <Text style={styles.runningHintText}>
                {effectiveMode === 'mic'
                  ? calibrated
                    ? 'Voice counting active · learns and improves as you recite'
                    : 'Voice counting · first 3 reps learn the pattern'
                  : effectiveMode === 'lip'
                    ? calibrated
                      ? 'Silent lip counting active · learns and improves over use'
                      : 'Silent lip counting · first 3 reps learn the pattern'
                    : calibrated
                      ? 'Hands-free counting active · voice + lips learn and improve'
                      : 'Auto counting · first 3 reps learn voice + lips'}
              </Text>
              <Pressable
                style={styles.undoBtn}
                onPress={() => {
                  Haptics.impactAsync(Haptics.ImpactFeedbackStyle.Light).catch(() => {});
                  void manualAdjust(-1);
                }}
                accessibilityLabel="Undo last count">
                <Text style={styles.undoBtnText}>-1</Text>
              </Pressable>
            </View>
            <Text style={styles.runningHintSub}>
              Wrong word counted? Tap -1 within 5s to tighten detection.
            </Text>
          </View>
        )}
      </View>

      {settings.diagnosticsEnabled ? (
        <DiagnosticOverlay
          diagnostic={diagnostics}
          audioThreshold={0.4}
          lipThreshold={0.35}
          cameraFps={status.cameraFps}
        />
      ) : null}

      {dimmed ? (
        <Pressable
          style={styles.dimOverlay}
          onPress={() => {
            setDimmed(false);
            bumpDimTimer();
          }}>
          <Text style={styles.dimHint}>Tap to brighten</Text>
        </Pressable>
      ) : null}

      <FramingCheckModal visible={framingOpen} onClose={handleCloseFraming} />

      <Modal visible={selectorOpen} transparent animationType="fade" onRequestClose={() => setSelectorOpen(false)}>
        <Pressable style={styles.modalBackdrop} onPress={() => setSelectorOpen(false)}>
          <View style={styles.modalCard}>
            <Text style={styles.modalTitle}>Choose Tasbih</Text>
            <ScrollView style={{ maxHeight: 420 }}>
              {tasbihs.map((t) => {
                const isActive = t.id === activeTasbihId;
                return (
                  <Pressable
                    key={t.id}
                    style={[styles.tasbihOption, isActive && styles.tasbihOptionActive]}
                    onPress={() => handleSelect(t.id)}>
                    <View style={{ flex: 1 }}>
                      <Text style={styles.optionName}>{t.name}</Text>
                      <Text style={styles.optionMeta}>
                        {t.arabicLabel ? `${t.arabicLabel} · ` : ''}
                        {t.targetCount != null ? `Target ${t.targetCount}` : 'Open counter'}
                      </Text>
                    </View>
                    {isActive ? <Text style={styles.check}>✓</Text> : null}
                  </Pressable>
                );
              })}
            </ScrollView>
            <Pressable style={styles.modalClose} onPress={() => setSelectorOpen(false)}>
              <Text style={styles.modalCloseText}>Close</Text>
            </Pressable>
          </View>
        </Pressable>
      </Modal>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  safe: {
    flex: 1,
    backgroundColor: colors.background,
  },
  nightGlow: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    height: 12,
    backgroundColor: 'rgba(255,255,255,0.12)',
    zIndex: 5,
  },
  topBar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: spacing.lg,
    paddingTop: spacing.md,
    gap: spacing.md,
  },
  selectorPill: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: radius.pill,
    paddingHorizontal: spacing.lg,
    paddingVertical: 9,
    flexShrink: 1,
    gap: 8,
  },
  selectorName: {
    color: colors.text,
    fontWeight: '700',
    fontSize: 15,
    flexShrink: 1,
  },
  chevron: {
    color: colors.muted,
    fontSize: 14,
  },
  alignBtn: {
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: radius.pill,
    paddingHorizontal: 16,
    paddingVertical: 9,
    backgroundColor: colors.surface,
  },
  alignText: {
    color: colors.accent,
    fontWeight: '700',
    fontSize: 13,
  },
  hero: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: spacing.lg,
  },
  pulse: {
    marginTop: 8,
    height: 30,
    justifyContent: 'center',
  },
  pulseText: {
    fontSize: 20,
  },
  subtitle: {
    color: colors.muted,
    fontSize: 15,
    fontWeight: '600',
    marginTop: 6,
    fontVariant: ['tabular-nums'],
  },
  arabic: {
    color: colors.faint,
    fontSize: 20,
    marginTop: 8,
    writingDirection: 'rtl',
  },
  errorText: {
    color: colors.danger,
    fontSize: 12,
    marginTop: 8,
    textAlign: 'center',
    paddingHorizontal: 20,
  },
  statusWrap: {
    paddingVertical: spacing.lg,
    alignItems: 'center',
    gap: 6,
  },
  cameraErrorText: {
    color: colors.warning,
    fontSize: 11,
    fontWeight: '600',
    textAlign: 'center',
    paddingHorizontal: spacing.lg,
  },
  controls: {
    paddingHorizontal: spacing.lg,
    paddingBottom: spacing.lg,
    gap: spacing.md,
  },
  bigButton: {
    height: 64,
    borderRadius: radius.lg,
    alignItems: 'center',
    justifyContent: 'center',
  },
  bigButtonText: {
    fontSize: 22,
    fontWeight: '800',
    letterSpacing: 0.5,
  },
  bigButtonTextDark: {
    color: colors.onAccent,
    fontSize: 20,
    fontWeight: '800',
  },
  secondaryRow: {
    flexDirection: 'row',
    gap: spacing.md,
  },
  secondaryBtn: {
    flex: 1,
    height: 44,
    borderRadius: radius.md,
    borderWidth: 1,
    borderColor: colors.border,
    backgroundColor: colors.surface,
    alignItems: 'center',
    justifyContent: 'center',
  },
  secondaryText: {
    color: colors.text,
    fontWeight: '700',
    fontSize: 15,
  },
  calibrateBtn: {
    borderColor: colors.accent,
    backgroundColor: colors.accentDim,
  },
  calibrateBtnText: {
    color: colors.accent,
    fontWeight: '700',
    fontSize: 14,
  },
  runningHint: {
    alignItems: 'center',
    gap: 4,
  },
  runningHintRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.sm,
    paddingHorizontal: spacing.md,
  },
  runningHintText: {
    color: colors.muted,
    fontSize: 12,
    flexShrink: 1,
    textAlign: 'center',
  },
  runningHintSub: {
    color: colors.faint,
    fontSize: 10,
    textAlign: 'center',
  },
  undoBtn: {
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: radius.md,
    backgroundColor: colors.surface,
    paddingHorizontal: 10,
    paddingVertical: 5,
  },
  undoBtnText: {
    color: colors.text,
    fontSize: 12,
    fontWeight: '700',
  },
  dimOverlay: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    bottom: 0,
    backgroundColor: 'rgba(0,0,0,0.72)',
    alignItems: 'center',
    justifyContent: 'flex-end',
    paddingBottom: 90,
    zIndex: 20,
  },
  dimHint: {
    color: 'rgba(244,251,247,0.55)',
    fontSize: 13,
  },
  modalBackdrop: {
    flex: 1,
    backgroundColor: 'rgba(0,0,0,0.8)',
    justifyContent: 'center',
    padding: spacing.lg,
  },
  modalCard: {
    backgroundColor: colors.surface,
    borderRadius: radius.lg,
    borderWidth: 1,
    borderColor: colors.border,
    padding: spacing.lg,
  },
  modalTitle: {
    color: colors.text,
    fontSize: 18,
    fontWeight: '800',
    marginBottom: spacing.md,
  },
  tasbihOption: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: spacing.md,
    paddingHorizontal: spacing.md,
    borderRadius: radius.md,
    marginBottom: 6,
  },
  tasbihOptionActive: {
    backgroundColor: colors.accentDim,
  },
  optionName: {
    color: colors.text,
    fontSize: 15,
    fontWeight: '700',
  },
  optionMeta: {
    color: colors.muted,
    fontSize: 12,
    marginTop: 2,
  },
  check: {
    color: colors.accent,
    fontSize: 18,
    fontWeight: '800',
  },
  modalClose: {
    marginTop: spacing.sm,
    alignItems: 'center',
    paddingVertical: spacing.md,
  },
  modalCloseText: {
    color: colors.muted,
    fontWeight: '700',
  },
});

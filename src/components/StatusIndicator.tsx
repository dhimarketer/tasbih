import { Pressable, StyleSheet, Text, View } from 'react-native';

import { colors, radius } from '@/constants/theme';

import type { DetectorMode, DetectorStatusEvent, LipsLockState } from '../../modules/tasbih-detector';

const LIPS_LABELS: Record<LipsLockState, string> = {
  locked: 'Lips Ready',
  low_light: 'Dim Light',
  angled: 'Turned',
  no_face: 'No Face',
  disabled: 'Mic Only',
};

const MODE_LABELS: Record<DetectorMode, string> = {
  auto: 'Auto',
  mic: 'Mic',
  lip: 'Lips',
};

export function lipsLabel(state: LipsLockState): string {
  return LIPS_LABELS[state] ?? 'No Face';
}

export function lipsColor(state: LipsLockState): string {
  if (state === 'locked') return colors.accent;
  if (state === 'low_light' || state === 'angled') return colors.warning;
  return colors.muted;
}

export function nextMode(current: DetectorMode): DetectorMode {
  if (current === 'auto') return 'mic';
  if (current === 'mic') return 'lip';
  return 'auto';
}

interface StatusIndicatorProps {
  status: DetectorStatusEvent;
  mode: DetectorMode;
  onCycleMode: () => void;
  modeLocked?: boolean;
}

export function StatusIndicator({ status, mode, onCycleMode, modeLocked }: StatusIndicatorProps) {
  const dotColor = lipsColor(status.lipsState);
  return (
    <View style={styles.row}>
      <View style={styles.lipsWrap}>
        <View style={[styles.dot, { backgroundColor: dotColor }]} />
        <Text style={styles.lipsText}>
          {status.lipsState === 'disabled' && mode !== 'mic' ? 'No Camera' : lipsLabel(status.lipsState)}
        </Text>
      </View>
      <Pressable
        onPress={modeLocked ? undefined : onCycleMode}
        disabled={modeLocked}
        style={({ pressed }) => [
          styles.modePill,
          { opacity: modeLocked ? 0.45 : pressed ? 0.7 : 1 },
        ]}>
        <Text style={styles.modePillText}>{MODE_LABELS[mode]}</Text>
      </Pressable>
    </View>
  );
}

const styles = StyleSheet.create({
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 16,
  },
  lipsWrap: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    minWidth: 120,
  },
  dot: {
    width: 10,
    height: 10,
    borderRadius: radius.pill,
  },
  lipsText: {
    color: colors.text,
    fontSize: 13,
    fontWeight: '600',
  },
  modePill: {
    borderWidth: 1,
    borderColor: colors.border,
    backgroundColor: colors.surface,
    paddingHorizontal: 14,
    paddingVertical: 6,
    borderRadius: radius.pill,
  },
  modePillText: {
    color: colors.accent,
    fontSize: 13,
    fontWeight: '700',
    letterSpacing: 0.3,
  },
});

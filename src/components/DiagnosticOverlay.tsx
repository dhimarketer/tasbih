import { StyleSheet, Text, View } from 'react-native';

import { colors, radius } from '@/constants/theme';

import type { DiagnosticEvent } from '../../modules/tasbih-detector';

interface DiagnosticOverlayProps {
  diagnostic: DiagnosticEvent | null;
  lipThreshold: number;
  audioThreshold: number;
  cameraFps?: number;
}

function fmt(n: number, digits = 2): string {
  if (!Number.isFinite(n)) return '--';
  return n.toFixed(digits);
}

export function DiagnosticOverlay({
  diagnostic,
  lipThreshold,
  audioThreshold,
  cameraFps,
}: DiagnosticOverlayProps) {
  const d = diagnostic;
  return (
    <View style={styles.panel} pointerEvents="none">
      <Text style={styles.title}>DIAGNOSTIC HUD</Text>
      <View style={styles.grid}>
        <Text style={styles.cell}>cam {fmt(cameraFps ?? 0, 0)} fps</Text>
        <Text style={styles.cell}>vad {fmt(d?.vadProb ?? 0)}</Text>
        <Text style={styles.cell}>
          aDtw {fmt(d?.audioDtwDist ?? 0)}/{fmt(d?.audioThreshold ?? audioThreshold)}
        </Text>
        <Text style={styles.cell}>
          lDtw {fmt(d?.lipDtwDist ?? 0)}/{fmt(d?.lipThreshold ?? lipThreshold)}
        </Text>
        <Text style={styles.cell}>lipMotion {fmt(d?.lipMotionRms ?? 0, 3)}</Text>
        <Text style={styles.cell}>
          lipAct {fmt(d?.lipActivity ?? 0, 3)}/{fmt(d?.lipOnset ?? 0, 3)}
        </Text>
        <Text style={styles.cell}>
          lip {d?.lipMode ?? 'learn'} · L{d?.lipSamples ?? 0} A{d?.audioSamples ?? 0}
        </Text>
        <Text style={styles.cell}>
          yaw {fmt(d?.headYawDeg ?? 0, 0)}° pitch {fmt(d?.headPitchDeg ?? 0, 0)}°
        </Text>
        <Text style={styles.cell}>luma {fmt(d?.luma ?? 0, 2)}</Text>
      </View>
      {d?.lastVetoReason ? (
        <Text style={styles.veto}>veto: {d.lastVetoReason}</Text>
      ) : (
        <Text style={styles.vetoMuted}>veto: —</Text>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  panel: {
    position: 'absolute',
    left: 12,
    right: 12,
    top: 72,
    backgroundColor: 'rgba(13,17,15,0.92)',
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: radius.md,
    padding: 10,
    zIndex: 30,
  },
  title: {
    color: colors.accent,
    fontSize: 10,
    fontWeight: '800',
    letterSpacing: 1.2,
    marginBottom: 4,
  },
  grid: {
    flexDirection: 'row',
    flexWrap: 'wrap',
  },
  cell: {
    width: '50%',
    color: colors.text,
    fontSize: 11,
    fontVariant: ['tabular-nums'],
    paddingVertical: 1,
  },
  veto: {
    color: colors.warning,
    fontSize: 11,
    marginTop: 4,
  },
  vetoMuted: {
    color: colors.muted,
    fontSize: 11,
    marginTop: 4,
  },
});

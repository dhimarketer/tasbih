import { useEffect, useRef, useState } from 'react';
import { Modal, Pressable, StyleSheet, Text, View } from 'react-native';

import { colors, radius } from '@/constants/theme';
import { TasbihDetector } from '@/services/detectorBridge';
import { useTasbihStore } from '@/store/useTasbihStore';
import { TasbihFramingPreviewView } from '../../modules/tasbih-detector';

import { lipsColor, lipsLabel } from './StatusIndicator';

interface FramingCheckModalProps {
  visible: boolean;
  onClose: () => void;
}

/** Optional 5-second alignment check — only shown while parked (session stopped). */
export function FramingCheckModal({ visible, onClose }: FramingCheckModalProps) {
  const status = useTasbihStore((s) => s.status);
  const running = useTasbihStore((s) => s.running);
  const [remaining, setRemaining] = useState(5);
  const timerRef = useRef<ReturnType<typeof setInterval> | null>(null);

  useEffect(() => {
    if (!visible) return;
    if (running) {
      onClose();
      return;
    }
    setRemaining(5);
    void TasbihDetector.startAlignmentPreview().catch(() => {});
    timerRef.current = setInterval(() => {
      setRemaining((r) => (r <= 1 ? 0 : r - 1));
    }, 1000);
    return () => {
      if (timerRef.current) clearInterval(timerRef.current);
      timerRef.current = null;
      void TasbihDetector.stopAlignmentPreview().catch(() => {});
    };
  }, [visible, running, onClose]);

  const label = lipsLabel(status.lipsState);
  const dot = lipsColor(status.lipsState);
  const ready = status.lipsState === 'locked';

  return (
    <Modal visible={visible} animationType="fade" transparent onRequestClose={onClose}>
      <View style={styles.backdrop}>
        <View style={styles.card}>
          <Text style={styles.title}>Alignment Check</Text>
          <Text style={styles.subtitle}>Mount the phone and face the camera while parked.</Text>
          <View style={styles.oval}>
            <TasbihFramingPreviewView style={StyleSheet.absoluteFill} active={visible} oval />
          </View>
          <View style={styles.badgeRow}>
            <View style={[styles.dot, { backgroundColor: dot }]} />
            <Text style={[styles.badgeText, ready && { color: colors.accent }]}>
              {ready ? 'Lips Ready ✓' : label}
            </Text>
          </View>
          <Text style={styles.countdown}>
            {remaining > 0 ? `${remaining}s remaining` : 'Alignment check complete'}
          </Text>
          <Pressable style={styles.closeBtn} onPress={onClose}>
            <Text style={styles.closeBtnText}>Close</Text>
          </Pressable>
        </View>
      </View>
    </Modal>
  );
}

const styles = StyleSheet.create({
  backdrop: {
    flex: 1,
    backgroundColor: 'rgba(0,0,0,0.88)',
    alignItems: 'center',
    justifyContent: 'center',
    padding: 20,
  },
  card: {
    width: '100%',
    maxWidth: 380,
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: radius.lg,
    padding: 20,
    alignItems: 'center',
  },
  title: {
    color: colors.text,
    fontSize: 20,
    fontWeight: '800',
    marginBottom: 4,
  },
  subtitle: {
    color: colors.muted,
    fontSize: 13,
    textAlign: 'center',
    marginBottom: 16,
  },
  oval: {
    width: 220,
    height: 280,
    borderRadius: 160,
    overflow: 'hidden',
    backgroundColor: '#000',
    borderWidth: 2,
    borderColor: colors.border,
  },
  badgeRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    marginTop: 16,
  },
  dot: {
    width: 10,
    height: 10,
    borderRadius: 99,
  },
  badgeText: {
    color: colors.text,
    fontSize: 15,
    fontWeight: '700',
  },
  countdown: {
    color: colors.muted,
    fontSize: 13,
    marginTop: 6,
  },
  closeBtn: {
    marginTop: 16,
    paddingHorizontal: 28,
    paddingVertical: 10,
    borderRadius: radius.pill,
    borderWidth: 1,
    borderColor: colors.border,
  },
  closeBtnText: {
    color: colors.text,
    fontWeight: '700',
  },
});

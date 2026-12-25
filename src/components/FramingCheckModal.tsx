import { useEffect, useRef, useState } from 'react';
import { Modal, Pressable, StyleSheet, Text, View } from 'react-native';

import { colors, radius } from '@/constants/theme';
import { ensureDetectorPermissions, TasbihDetector } from '@/services/detectorBridge';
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
  const [permError, setPermError] = useState<string | null>(null);
  const timerRef = useRef<ReturnType<typeof setInterval> | null>(null);

  useEffect(() => {
    if (!visible) return;
    if (running) {
      onClose();
      return;
    }

    let cancelled = false;
    setRemaining(5);
    setPermError(null);

    void ensureDetectorPermissions('lip')
      .then(async (res) => {
        if (cancelled) return;
        if (!res.granted) {
          setPermError(res.error ?? 'Camera permission is required for alignment preview.');
          return;
        }
        await TasbihDetector.startAlignmentPreview();
        if (cancelled) {
          await TasbihDetector.stopAlignmentPreview().catch(() => {});
          return;
        }
        timerRef.current = setInterval(() => {
          setRemaining((r) => {
            if (r <= 1) {
              if (timerRef.current) clearInterval(timerRef.current);
              timerRef.current = null;
              return 0;
            }
            return r - 1;
          });
        }, 1000);
      })
      .catch((e) => {
        if (!cancelled) setPermError(String(e));
      });

    return () => {
      cancelled = true;
      if (timerRef.current) clearInterval(timerRef.current);
      timerRef.current = null;
      void TasbihDetector.stopAlignmentPreview().catch(() => {});
    };
  }, [visible, running, onClose]);

  // Auto-close once the 5-second check finishes cleanly.
  useEffect(() => {
    if (visible && remaining === 0 && !permError && !status.cameraError) {
      const id = setTimeout(onClose, 600);
      return () => clearTimeout(id);
    }
  }, [visible, remaining, permError, status.cameraError, onClose]);

  const errorText = permError ?? status.cameraError ?? null;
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
            <TasbihFramingPreviewView style={StyleSheet.absoluteFill} active={visible && !errorText} oval />
          </View>
          {errorText ? (
            <Text style={styles.errorText}>{errorText}</Text>
          ) : (
            <>
              <View style={styles.badgeRow}>
                <View style={[styles.dot, { backgroundColor: dot }]} />
                <Text style={[styles.badgeText, ready && { color: colors.accent }]}>
                  {ready ? 'Lips Ready ✓' : label}
                </Text>
              </View>
              <Text style={styles.countdown}>
                {remaining > 0 ? `${remaining}s remaining` : 'Alignment check complete'}
              </Text>
            </>
          )}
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
  errorText: {
    color: colors.warning,
    fontSize: 13,
    textAlign: 'center',
    marginTop: 14,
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

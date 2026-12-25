import { useFocusEffect, useRouter } from 'expo-router';
import { useCallback, useState } from 'react';
import {
  Alert,
  Modal,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  View,
} from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { colors, radius, spacing } from '@/constants/theme';
import { parseTemplate } from '@/services/detectorBridge';
import { useTasbihStore } from '@/store/useTasbihStore';
import type { TasbihRow } from '@/db/repository';
import type { TasbihTemplateV1 } from '../../../modules/tasbih-detector';

type TargetPreset = '33' | '100' | 'none' | 'custom';

/** Human-readable learned state from optional auto-learning metadata. */
function learnedLabel(tpl: TasbihTemplateV1 | null): string {
  if (!tpl) return 'Auto-learns';
  const hasAudio = Array.isArray(tpl.audioTemplate) && tpl.audioTemplate.length > 0;
  const hasLip = Array.isArray(tpl.lipTemplate) && tpl.lipTemplate.length > 0;
  if (!hasAudio && !hasLip) return 'Auto-learns';
  if (!tpl.autoLearned) return 'Custom Profile';
  const kind = hasAudio && hasLip ? 'Voice + Lips' : hasAudio ? 'Voice' : 'Lips';
  const reps = Math.max(tpl.sampleCountAudio ?? 0, tpl.sampleCountLip ?? 0);
  return reps > 0 ? `${kind} · ${reps} reps` : kind;
}

function targetFromPreset(preset: TargetPreset, custom: string): number | null {
  if (preset === '33') return 33;
  if (preset === '100') return 100;
  if (preset === 'none') return null;
  const n = parseInt(custom, 10);
  return Number.isFinite(n) && n > 0 ? n : null;
}

function presetForTarget(target: number | null): TargetPreset {
  if (target === null) return 'none';
  if (target === 33) return '33';
  if (target === 100) return '100';
  return 'custom';
}

export default function TasbihsScreen() {
  const router = useRouter();
  const tasbihs = useTasbihStore((s) => s.tasbihs);
  const todayTotals = useTasbihStore((s) => s.todayTotals);
  const activeTasbihId = useTasbihStore((s) => s.activeTasbihId);
  const running = useTasbihStore((s) => s.running);
  const refreshTasbihs = useTasbihStore((s) => s.refreshTasbihs);
  const refreshTodayCounts = useTasbihStore((s) => s.refreshTodayCounts);
  const selectTasbih = useTasbihStore((s) => s.selectTasbih);
  const stopSession = useTasbihStore((s) => s.stopSession);
  const createCustomTasbih = useTasbihStore((s) => s.createCustomTasbih);
  const updateTasbihAction = useTasbihStore((s) => s.updateTasbihAction);
  const deleteTasbihAction = useTasbihStore((s) => s.deleteTasbihAction);
  const resetTemplateForTasbih = useTasbihStore((s) => s.resetTemplateForTasbih);

  const [createOpen, setCreateOpen] = useState(false);
  const [name, setName] = useState('');
  const [arabic, setArabic] = useState('');
  const [preset, setPreset] = useState<TargetPreset>('33');
  const [customTarget, setCustomTarget] = useState('');

  const [editing, setEditing] = useState<TasbihRow | null>(null);
  const [editPreset, setEditPreset] = useState<TargetPreset>('33');
  const [editCustom, setEditCustom] = useState('');

  useFocusEffect(
    useCallback(() => {
      refreshTasbihs().catch(() => {});
      refreshTodayCounts().catch(() => {});
    }, [refreshTasbihs, refreshTodayCounts])
  );

  const handleSelect = async (t: TasbihRow) => {
    if (running) {
      Alert.alert('Stop session?', 'Switching tasbihs stops the current session.', [
        { text: 'Cancel', style: 'cancel' },
        {
          text: 'Stop & Switch',
          style: 'destructive',
          onPress: async () => {
            await stopSession();
            await selectTasbih(t.id);
            router.push('/');
          },
        },
      ]);
      return;
    }
    await selectTasbih(t.id);
    router.push('/');
  };

  const openEdit = (t: TasbihRow) => {
    setEditing(t);
    setEditPreset(presetForTarget(t.targetCount));
    setEditCustom(t.targetCount != null && presetForTarget(t.targetCount) === 'custom' ? String(t.targetCount) : '');
  };

  const submitCreate = async () => {
    if (!name.trim()) return;
    await createCustomTasbih({
      name: name.trim(),
      arabicLabel: arabic.trim() || null,
      targetCount: targetFromPreset(preset, customTarget),
    });
    setName('');
    setArabic('');
    setPreset('33');
    setCustomTarget('');
    setCreateOpen(false);
  };

  const submitEdit = async () => {
    if (!editing) return;
    await updateTasbihAction(editing.id, {
      targetCount: targetFromPreset(editPreset, editCustom),
    });
    setEditing(null);
  };

  const confirmDelete = (t: TasbihRow) => {
    if (running) {
      Alert.alert('Session running', 'Pause the session before deleting a tasbih.');
      return;
    }
    Alert.alert('Delete tasbih?', `Delete "${t.name}" and its history?`, [
      { text: 'Cancel', style: 'cancel' },
      {
        text: 'Delete',
        style: 'destructive',
        onPress: () => {
          void deleteTasbihAction(t.id);
        },
      },
    ]);
  };

  const confirmResetPattern = (t: TasbihRow) => {
    if (running) {
      Alert.alert('Session running', 'Pause the session before resetting a pattern.');
      return;
    }
    Alert.alert(
      'Reset learned pattern?',
      `Clear the learned voice/lip pattern for "${t.name}"? It will re-learn from your next 3 repetitions.`,
      [
        { text: 'Cancel', style: 'cancel' },
        {
          text: 'Reset Pattern',
          style: 'destructive',
          onPress: () => {
            void resetTemplateForTasbih(t.id);
          },
        },
      ]
    );
  };

  const renderPresetPicker = (
    value: TargetPreset,
    onChange: (v: TargetPreset) => void,
    customValue: string,
    onCustomChange: (v: string) => void
  ) => (
    <View>
      <View style={styles.presetRow}>
        {(['33', '100', 'none', 'custom'] as TargetPreset[]).map((p) => (
          <Pressable
            key={p}
            style={[styles.presetChip, value === p && styles.presetChipActive]}
            onPress={() => onChange(p)}>
            <Text style={[styles.presetText, value === p && styles.presetTextActive]}>
              {p === 'none' ? 'None' : p === 'custom' ? 'Custom' : p}
            </Text>
          </Pressable>
        ))}
      </View>
      {value === 'custom' ? (
        <TextInput
          style={styles.input}
          value={customValue}
          onChangeText={onCustomChange}
          keyboardType="number-pad"
          placeholder="Enter target count"
          placeholderTextColor={colors.muted}
        />
      ) : null}
    </View>
  );

  return (
    <SafeAreaView style={styles.safe} edges={['top', 'left', 'right']}>
      <View style={styles.header}>
        <Text style={styles.title}>Tasbihs</Text>
        <Pressable
          style={styles.addBtn}
          onPress={() => {
            setCreateOpen(true);
          }}>
          <Text style={styles.addBtnText}>+ Custom Tasbih</Text>
        </Pressable>
      </View>

      <ScrollView contentContainerStyle={styles.list}>
        {tasbihs.map((t) => {
          const parsedTemplate = parseTemplate(t.templateJson);
          const calibrated = parsedTemplate != null;
          const patternLabel = learnedLabel(parsedTemplate);
          const count = todayTotals[t.id] ?? 0;
          const isActive = t.id === activeTasbihId;
          return (
            <View key={t.id} style={[styles.card, isActive && styles.cardActive]}>
              <View style={styles.cardTop}>
                <View style={{ flex: 1 }}>
                  <Text style={styles.cardName}>{t.name}</Text>
                  {t.arabicLabel ? <Text style={styles.cardArabic}>{t.arabicLabel}</Text> : null}
                </View>
                <View style={styles.cardCountWrap}>
                  <Text style={styles.cardCount}>{count}</Text>
                  <Text style={styles.cardCountLabel}>today</Text>
                </View>
              </View>

              <View style={styles.badgeRow}>
                <View style={styles.targetPill}>
                  <Text style={styles.targetPillText}>
                    {t.targetCount != null ? `Target ${t.targetCount}` : 'Open'}
                  </Text>
                </View>
                <View style={[styles.calBadge, calibrated ? styles.calBadgeOk : styles.targetPill]}>
                  <Text style={[styles.calBadgeText, { color: calibrated ? colors.accent : colors.muted }]}>
                    {patternLabel}
                  </Text>
                </View>
                {isActive ? (
                  <View style={styles.activePill}>
                    <Text style={styles.activePillText}>Active</Text>
                  </View>
                ) : null}
              </View>

              <View style={styles.actionRow}>
                <Pressable style={[styles.actionBtn, styles.selectBtn]} onPress={() => handleSelect(t)}>
                  <Text style={styles.selectText}>Select</Text>
                </Pressable>
                <Pressable
                  style={styles.actionBtn}
                  onPress={() => router.push(`/enroll/${t.id}`)}>
                  <Text style={styles.actionText}>{calibrated ? 'Re-calibrate' : 'Calibrate'}</Text>
                </Pressable>
                <Pressable style={styles.actionBtn} onPress={() => openEdit(t)}>
                  <Text style={styles.actionText}>Target</Text>
                </Pressable>
                {calibrated ? (
                  <Pressable
                    style={[styles.actionBtn, styles.resetBtn]}
                    onPress={() => confirmResetPattern(t)}>
                    <Text style={styles.actionText}>Reset Pattern</Text>
                  </Pressable>
                ) : null}
                <Pressable style={[styles.actionBtn, styles.deleteBtn]} onPress={() => confirmDelete(t)}>
                  <Text style={styles.deleteText}>Delete</Text>
                </Pressable>
              </View>
            </View>
          );
        })}
      </ScrollView>

      {/* Create custom tasbih modal */}
      <Modal visible={createOpen} transparent animationType="fade" onRequestClose={() => setCreateOpen(false)}>
        <View style={styles.modalBackdrop}>
          <View style={styles.modalCard}>
            <Text style={styles.modalTitle}>Custom Tasbih</Text>
            <Text style={styles.label}>Name</Text>
            <TextInput
              style={styles.input}
              value={name}
              onChangeText={setName}
              placeholder="e.g. La ilaha illallah"
              placeholderTextColor={colors.muted}
            />
            <Text style={styles.label}>Arabic label (optional)</Text>
            <TextInput
              style={styles.input}
              value={arabic}
              onChangeText={setArabic}
              placeholder="لَا إِلَٰهَ إِلَّا اللَّهُ"
              placeholderTextColor={colors.muted}
            />
            <Text style={styles.label}>Target</Text>
            {renderPresetPicker(preset, setPreset, customTarget, setCustomTarget)}
            <View style={styles.modalActions}>
              <Pressable style={styles.modalCancel} onPress={() => setCreateOpen(false)}>
                <Text style={styles.modalCancelText}>Cancel</Text>
              </Pressable>
              <Pressable
                style={[styles.modalSave, !name.trim() && { opacity: 0.4 }]}
                disabled={!name.trim()}
                onPress={submitCreate}>
                <Text style={styles.modalSaveText}>Create</Text>
              </Pressable>
            </View>
          </View>
        </View>
      </Modal>

      {/* Edit target modal */}
      <Modal visible={editing != null} transparent animationType="fade" onRequestClose={() => setEditing(null)}>
        <View style={styles.modalBackdrop}>
          <View style={styles.modalCard}>
            <Text style={styles.modalTitle}>Edit Target · {editing?.name}</Text>
            {renderPresetPicker(editPreset, setEditPreset, editCustom, setEditCustom)}
            <View style={styles.modalActions}>
              <Pressable style={styles.modalCancel} onPress={() => setEditing(null)}>
                <Text style={styles.modalCancelText}>Cancel</Text>
              </Pressable>
              <Pressable style={styles.modalSave} onPress={submitEdit}>
                <Text style={styles.modalSaveText}>Save</Text>
              </Pressable>
            </View>
          </View>
        </View>
      </Modal>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  safe: {
    flex: 1,
    backgroundColor: colors.background,
  },
  header: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: spacing.lg,
    paddingTop: spacing.md,
    paddingBottom: spacing.sm,
  },
  title: {
    color: colors.text,
    fontSize: 26,
    fontWeight: '800',
  },
  addBtn: {
    backgroundColor: colors.accentDim,
    borderColor: colors.accent,
    borderWidth: 1,
    borderRadius: radius.pill,
    paddingHorizontal: 14,
    paddingVertical: 8,
  },
  addBtnText: {
    color: colors.accent,
    fontWeight: '700',
    fontSize: 13,
  },
  list: {
    padding: spacing.lg,
    gap: spacing.md,
    paddingBottom: 40,
  },
  card: {
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: radius.lg,
    padding: spacing.lg,
  },
  cardActive: {
    borderColor: colors.accent,
  },
  cardTop: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: spacing.md,
  },
  cardName: {
    color: colors.text,
    fontSize: 18,
    fontWeight: '800',
  },
  cardArabic: {
    color: colors.muted,
    fontSize: 17,
    marginTop: 4,
    writingDirection: 'rtl',
  },
  cardCountWrap: {
    alignItems: 'flex-end',
  },
  cardCount: {
    color: colors.accent,
    fontSize: 24,
    fontWeight: '800',
    fontVariant: ['tabular-nums'],
  },
  cardCountLabel: {
    color: colors.muted,
    fontSize: 11,
  },
  badgeRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 8,
    marginTop: spacing.md,
  },
  targetPill: {
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: radius.pill,
    paddingHorizontal: 10,
    paddingVertical: 4,
  },
  targetPillText: {
    color: colors.muted,
    fontSize: 11,
    fontWeight: '700',
  },
  calBadge: {
    borderWidth: 1,
    borderRadius: radius.pill,
    paddingHorizontal: 10,
    paddingVertical: 4,
  },
  calBadgeOk: {
    borderColor: colors.accentDim,
    backgroundColor: colors.accentDim,
  },
  calBadgeWarn: {
    borderColor: '#4A3512',
    backgroundColor: '#2A1E0A',
  },
  calBadgeText: {
    fontSize: 11,
    fontWeight: '700',
  },
  activePill: {
    borderRadius: radius.pill,
    paddingHorizontal: 10,
    paddingVertical: 4,
    backgroundColor: colors.accent,
  },
  activePillText: {
    color: colors.onAccent,
    fontSize: 11,
    fontWeight: '800',
  },
  actionRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 8,
    marginTop: spacing.md,
  },
  actionBtn: {
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: radius.md,
    paddingHorizontal: 12,
    paddingVertical: 8,
    backgroundColor: colors.surfaceAlt,
  },
  selectBtn: {
    borderColor: colors.accent,
  },
  selectText: {
    color: colors.accent,
    fontSize: 12,
    fontWeight: '800',
  },
  actionText: {
    color: colors.text,
    fontSize: 12,
    fontWeight: '700',
  },
  resetBtn: {
    borderColor: '#4A3512',
  },
  deleteBtn: {
    borderColor: '#4C1D1D',
  },
  deleteText: {
    color: colors.danger,
    fontSize: 12,
    fontWeight: '700',
  },
  modalBackdrop: {
    flex: 1,
    backgroundColor: 'rgba(0,0,0,0.82)',
    justifyContent: 'center',
    padding: spacing.lg,
  },
  modalCard: {
    backgroundColor: colors.surface,
    borderRadius: radius.lg,
    borderColor: colors.border,
    borderWidth: 1,
    padding: spacing.lg,
  },
  modalTitle: {
    color: colors.text,
    fontSize: 18,
    fontWeight: '800',
    marginBottom: spacing.md,
  },
  label: {
    color: colors.muted,
    fontSize: 12,
    fontWeight: '700',
    marginBottom: 6,
    marginTop: spacing.sm,
  },
  input: {
    backgroundColor: colors.surfaceAlt,
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: radius.sm,
    paddingHorizontal: 12,
    paddingVertical: 10,
    color: colors.text,
    fontSize: 15,
    marginTop: 6,
  },
  presetRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 8,
  },
  presetChip: {
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: radius.pill,
    paddingHorizontal: 14,
    paddingVertical: 8,
    backgroundColor: colors.surfaceAlt,
  },
  presetChipActive: {
    borderColor: colors.accent,
    backgroundColor: colors.accentDim,
  },
  presetText: {
    color: colors.muted,
    fontSize: 13,
    fontWeight: '700',
  },
  presetTextActive: {
    color: colors.accent,
  },
  modalActions: {
    flexDirection: 'row',
    justifyContent: 'flex-end',
    gap: 12,
    marginTop: spacing.lg,
  },
  modalCancel: {
    paddingHorizontal: 18,
    paddingVertical: 10,
    borderRadius: radius.md,
  },
  modalCancelText: {
    color: colors.muted,
    fontWeight: '700',
  },
  modalSave: {
    paddingHorizontal: 18,
    paddingVertical: 10,
    borderRadius: radius.md,
    backgroundColor: colors.accent,
  },
  modalSaveText: {
    color: colors.onAccent,
    fontWeight: '800',
  },
});

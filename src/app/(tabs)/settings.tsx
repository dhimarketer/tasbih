import { Pressable, ScrollView, StyleSheet, Switch, Text, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { colors, radius, spacing } from '@/constants/theme';
import { TasbihDetector } from '@/services/detectorBridge';
import { useTasbihStore, type AppSettings } from '@/store/useTasbihStore';
import type { DetectorMode, FeedbackType, SensitivityPreset } from '../../../modules/tasbih-detector';
import type { MilestoneInterval } from '@/services/milestones';

function OptionRow<T extends string>({
  label,
  value,
  options,
  onChange,
}: {
  label: string;
  value: T;
  options: Array<{ value: T; label: string }>;
  onChange: (v: T) => void;
}) {
  return (
    <View style={styles.optionBlock}>
      <Text style={styles.optionLabel}>{label}</Text>
      <View style={styles.segmentRow}>
        {options.map((opt) => {
          const active = opt.value === value;
          return (
            <Pressable
              key={opt.value}
              style={[styles.segment, active && styles.segmentActive]}
              onPress={() => onChange(opt.value)}>
              <Text style={[styles.segmentText, active && styles.segmentTextActive]}>
                {opt.label}
              </Text>
            </Pressable>
          );
        })}
      </View>
    </View>
  );
}

function ToggleRow({
  label,
  description,
  value,
  onChange,
}: {
  label: string;
  description?: string;
  value: boolean;
  onChange: (v: boolean) => void;
}) {
  return (
    <View style={styles.toggleRow}>
      <View style={{ flex: 1, marginRight: 12 }}>
        <Text style={styles.toggleLabel}>{label}</Text>
        {description ? <Text style={styles.toggleDesc}>{description}</Text> : null}
      </View>
      <Switch
        value={value}
        onValueChange={onChange}
        trackColor={{ false: colors.border, true: colors.accentDim }}
        thumbColor={value ? colors.accent : colors.muted}
      />
    </View>
  );
}

export default function SettingsScreen() {
  const settings = useTasbihStore((s) => s.settings);
  const updateSettings = useTasbihStore((s) => s.updateSettings);

  const patch = (p: Partial<AppSettings>) => {
    void updateSettings(p);
  };

  return (
    <SafeAreaView style={styles.safe} edges={['top', 'left', 'right']}>
      <ScrollView contentContainerStyle={styles.content}>
        <Text style={styles.title}>Settings</Text>

        <View style={styles.card}>
          <Text style={styles.sectionTitle}>Detection</Text>
          <OptionRow<DetectorMode>
            label="Default mode"
            value={settings.defaultMode}
            onChange={(v) => patch({ defaultMode: v })}
            options={[
              { value: 'auto', label: 'Auto' },
              { value: 'mic', label: 'Mic Only' },
              { value: 'lip', label: 'Lips Only' },
            ]}
          />
          <OptionRow<SensitivityPreset>
            label="Default sensitivity"
            value={settings.sensitivity}
            onChange={(v) => patch({ sensitivity: v })}
            options={[
              { value: 'strict', label: 'Strict' },
              { value: 'balanced', label: 'Balanced' },
              { value: 'relaxed', label: 'Relaxed' },
            ]}
          />
          <ToggleRow
            label="Hardware Noise Suppressor"
            description="Use Android's noise suppressor on the microphone input."
            value={settings.hardwareNoiseSuppressor}
            onChange={(v) => patch({ hardwareNoiseSuppressor: v })}
          />
        </View>

        <View style={styles.card}>
          <Text style={styles.sectionTitle}>Milestones</Text>
          <OptionRow<MilestoneInterval>
            label="Milestone interval"
            value={settings.milestoneInterval}
            onChange={(v) => patch({ milestoneInterval: v })}
            options={[
              { value: '33', label: 'Every 33' },
              { value: '100', label: 'Every 100' },
              { value: 'target_only', label: 'Target Only' },
              { value: 'off', label: 'Off' },
            ]}
          />
          <OptionRow<FeedbackType>
            label="Feedback style"
            value={settings.feedbackType}
            onChange={(v) => patch({ feedbackType: v })}
            options={[
              { value: 'chime', label: 'Chime' },
              { value: 'voice', label: 'Voice' },
              { value: 'haptic', label: 'Haptic' },
              { value: 'silent', label: 'Silent' },
            ]}
          />
          <Pressable
            style={styles.testBtn}
            onPress={() => {
              void TasbihDetector.announceMilestone(settings.feedbackType, '33').catch(() => {});
            }}>
            <Text style={styles.testBtnText}>Test Sound</Text>
          </Pressable>
        </View>

        <View style={styles.card}>
          <Text style={styles.sectionTitle}>Driving Ergonomics</Text>
          <ToggleRow
            label="Auto-dim screen after 30s"
            description="Dims the display while counting; tap to brighten."
            value={settings.autoDim}
            onChange={(v) => patch({ autoDim: v })}
          />
          <ToggleRow
            label="Volume keys ±1 while active"
            description="Volume Up adds +1 and Volume Down subtracts -1 during a session."
            value={settings.volumeKeysEnabled}
            onChange={(v) => patch({ volumeKeysEnabled: v })}
          />
          <ToggleRow
            label="Night-Assist subtle glow"
            description="Adds a low-glare top glow when low light is detected."
            value={settings.nightAssistGlow}
            onChange={(v) => patch({ nightAssistGlow: v })}
          />
        </View>

        <View style={styles.card}>
          <Text style={styles.sectionTitle}>Developer / Car-Tuning</Text>
          <ToggleRow
            label="Diagnostic HUD"
            description="Shows live VAD, DTW distances, lip motion, pose and luma on the Counter screen."
            value={settings.diagnosticsEnabled}
            onChange={(v) => patch({ diagnosticsEnabled: v })}
          />
        </View>

        <Text style={styles.footer}>
          Tasbih runs 100% offline. Raw audio and camera frames never leave your device.
        </Text>
      </ScrollView>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  safe: {
    flex: 1,
    backgroundColor: colors.background,
  },
  content: {
    padding: spacing.lg,
    paddingBottom: 48,
    gap: spacing.md,
  },
  title: {
    color: colors.text,
    fontSize: 26,
    fontWeight: '800',
    marginBottom: 4,
  },
  card: {
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: radius.lg,
    padding: spacing.lg,
    gap: 10,
  },
  sectionTitle: {
    color: colors.text,
    fontSize: 16,
    fontWeight: '800',
    marginBottom: 4,
  },
  optionBlock: {
    marginTop: 6,
  },
  optionLabel: {
    color: colors.muted,
    fontSize: 12,
    fontWeight: '700',
    marginBottom: 8,
  },
  segmentRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 8,
  },
  segment: {
    borderWidth: 1,
    borderColor: colors.border,
    backgroundColor: colors.surfaceAlt,
    borderRadius: radius.pill,
    paddingHorizontal: 14,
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
  toggleRow: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 8,
    borderBottomColor: colors.border,
    borderBottomWidth: StyleSheet.hairlineWidth,
  },
  toggleLabel: {
    color: colors.text,
    fontSize: 14,
    fontWeight: '700',
  },
  toggleDesc: {
    color: colors.muted,
    fontSize: 12,
    marginTop: 2,
  },
  testBtn: {
    marginTop: 8,
    alignSelf: 'flex-start',
    borderWidth: 1,
    borderColor: colors.accent,
    backgroundColor: colors.accentDim,
    borderRadius: radius.pill,
    paddingHorizontal: 18,
    paddingVertical: 9,
  },
  testBtnText: {
    color: colors.accent,
    fontWeight: '800',
    fontSize: 13,
  },
  footer: {
    color: colors.muted,
    fontSize: 12,
    textAlign: 'center',
    marginTop: spacing.md,
  },
});

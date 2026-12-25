import { useFocusEffect } from 'expo-router';
import { useCallback } from 'react';
import { ScrollView, StyleSheet, Text, useWindowDimensions, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';
import Svg, { Rect } from 'react-native-svg';

import { colors, radius, spacing } from '@/constants/theme';
import { useTasbihStore } from '@/store/useTasbihStore';

function formatDuration(startedAt: number, endedAt: number | null): string {
  const end = endedAt ?? Date.now();
  const totalSec = Math.max(0, Math.round((end - startedAt) / 1000));
  const mins = Math.floor(totalSec / 60);
  const secs = totalSec % 60;
  return `${mins}:${secs < 10 ? '0' : ''}${secs}`;
}

function formatTimestamp(ts: number): string {
  const d = new Date(ts);
  const date = `${d.getMonth() + 1}/${d.getDate()}`;
  const hh = d.getHours();
  const mm = d.getMinutes();
  return `${date} ${hh}:${mm < 10 ? '0' : ''}${mm}`;
}

export default function HistoryScreen() {
  const history = useTasbihStore((s) => s.history);
  const loadHistory = useTasbihStore((s) => s.loadHistory);

  useFocusEffect(
    useCallback(() => {
      loadHistory().catch(() => {});
    }, [loadHistory])
  );

  const { width: windowWidth } = useWindowDimensions();
  const maxBar = Math.max(1, ...history.last7Days.map((d) => d.total));
  const chartWidth = Math.max(220, Math.min(360, Math.round(windowWidth - spacing.lg * 4)));
  const chartHeight = 120;
  const barSlot = history.last7Days.length > 0 ? chartWidth / history.last7Days.length : 0;
  const barWidth = Math.max(8, barSlot * 0.5);

  return (
    <SafeAreaView style={styles.safe} edges={['top', 'left', 'right']}>
      <ScrollView contentContainerStyle={styles.content}>
        <Text style={styles.title}>History</Text>

        <View style={styles.summaryRow}>
          <View style={styles.summaryCard}>
            <Text style={styles.summaryValue}>{history.todayTotal}</Text>
            <Text style={styles.summaryLabel}>Today</Text>
          </View>
          <View style={styles.summaryCard}>
            <Text style={[styles.summaryValue, { color: colors.accent }]}>
              {history.streakDays}
            </Text>
            <Text style={styles.summaryLabel}>Day streak</Text>
          </View>
        </View>

        <View style={styles.card}>
          <Text style={styles.cardTitle}>Last 7 Days</Text>
          <Svg width={chartWidth} height={chartHeight} style={{ alignSelf: 'center' }}>
            {history.last7Days.map((day, i) => {
              const h = Math.max(2, (day.total / maxBar) * (chartHeight - 10));
              const x = i * barSlot + (barSlot - barWidth) / 2;
              return (
                <Rect
                  key={day.dateKey}
                  x={x}
                  y={chartHeight - h}
                  width={barWidth}
                  height={h}
                  rx={4}
                  fill={day.total > 0 ? colors.accent : colors.border}
                />
              );
            })}
          </Svg>
          <View style={styles.chartLabels}>
            {history.last7Days.map((day) => (
              <View key={day.dateKey} style={{ width: `${100 / Math.max(1, history.last7Days.length)}%`, alignItems: 'center' }}>
                <Text style={styles.chartLabel}>{day.label}</Text>
                <Text style={styles.chartTotal}>{day.total > 0 ? day.total : ''}</Text>
              </View>
            ))}
          </View>
        </View>

        <View style={styles.card}>
          <Text style={styles.cardTitle}>Today by Tasbih</Text>
          {history.perTasbih.length === 0 ? (
            <Text style={styles.empty}>No tasbihs yet.</Text>
          ) : (
            history.perTasbih.map((t) => (
              <View key={t.tasbihId} style={styles.breakdownRow}>
                <Text style={styles.breakdownName}>{t.name}</Text>
                <Text style={styles.breakdownCount}>{t.count}</Text>
              </View>
            ))
          )}
        </View>

        <View style={styles.card}>
          <Text style={styles.cardTitle}>Sessions</Text>
          {history.sessions.length === 0 ? (
            <Text style={styles.empty}>No sessions recorded yet.</Text>
          ) : (
            history.sessions.map((s) => {
              const audible = s.audioCount + s.fusedCount;
              const silent = s.lipCount;
              return (
                <View key={s.id} style={styles.sessionRow}>
                  <View style={{ flex: 1 }}>
                    <Text style={styles.sessionName}>{s.tasbihName}</Text>
                    <Text style={styles.sessionMeta}>
                      {formatTimestamp(s.startedAt)} · {formatDuration(s.startedAt, s.endedAt)} · {s.mode}
                    </Text>
                    <Text style={styles.sessionMeta}>
                      Audible {audible} · Silent {silent} · Fused {s.fusedCount}
                      {s.manualAdjust !== 0 ? ` · Manual ${s.manualAdjust > 0 ? '+' : ''}${s.manualAdjust}` : ''}
                    </Text>
                  </View>
                  <Text style={styles.sessionCount}>{s.totalCount}</Text>
                </View>
              );
            })
          )}
        </View>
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
  summaryRow: {
    flexDirection: 'row',
    gap: spacing.md,
  },
  summaryCard: {
    flex: 1,
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: radius.lg,
    padding: spacing.lg,
    alignItems: 'center',
  },
  summaryValue: {
    color: colors.text,
    fontSize: 32,
    fontWeight: '800',
    fontVariant: ['tabular-nums'],
  },
  summaryLabel: {
    color: colors.muted,
    fontSize: 12,
    fontWeight: '600',
    marginTop: 2,
  },
  card: {
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: radius.lg,
    padding: spacing.lg,
  },
  cardTitle: {
    color: colors.text,
    fontSize: 16,
    fontWeight: '800',
    marginBottom: spacing.md,
  },
  chartLabels: {
    flexDirection: 'row',
    marginTop: 6,
  },
  chartLabel: {
    color: colors.muted,
    fontSize: 10,
  },
  chartTotal: {
    color: colors.text,
    fontSize: 11,
    fontWeight: '700',
    fontVariant: ['tabular-nums'],
  },
  empty: {
    color: colors.muted,
    fontSize: 13,
  },
  breakdownRow: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    paddingVertical: 8,
    borderBottomColor: colors.border,
    borderBottomWidth: StyleSheet.hairlineWidth,
  },
  breakdownName: {
    color: colors.text,
    fontSize: 14,
    fontWeight: '600',
    flex: 1,
    marginRight: 12,
  },
  breakdownCount: {
    color: colors.accent,
    fontSize: 15,
    fontWeight: '800',
    fontVariant: ['tabular-nums'],
  },
  sessionRow: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 10,
    borderBottomColor: colors.border,
    borderBottomWidth: StyleSheet.hairlineWidth,
    gap: 12,
  },
  sessionName: {
    color: colors.text,
    fontSize: 14,
    fontWeight: '700',
  },
  sessionMeta: {
    color: colors.muted,
    fontSize: 11,
    marginTop: 2,
  },
  sessionCount: {
    color: colors.accent,
    fontSize: 20,
    fontWeight: '800',
    fontVariant: ['tabular-nums'],
  },
});

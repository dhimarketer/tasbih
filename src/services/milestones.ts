export type MilestoneInterval = '33' | '100' | 'target_only' | 'off';
export type FeedbackType = 'chime' | 'voice' | 'haptic' | 'silent';

export interface MilestoneTrigger {
  announce: boolean;
  kind: 'interval' | 'target' | null;
}

export function shouldTriggerMilestone(
  count: number,
  targetCount: number | null,
  interval: MilestoneInterval
): MilestoneTrigger {
  if (count <= 0 || interval === 'off') return { announce: false, kind: null };

  const targetReached = targetCount != null && count === targetCount;

  switch (interval) {
    case '33':
      if (targetReached) return { announce: true, kind: 'target' };
      if (count % 33 === 0) return { announce: true, kind: 'interval' };
      return { announce: false, kind: null };
    case '100':
      if (targetReached) return { announce: true, kind: 'target' };
      if (count % 100 === 0) return { announce: true, kind: 'interval' };
      return { announce: false, kind: null };
    case 'target_only':
      if (targetReached) return { announce: true, kind: 'target' };
      return { announce: false, kind: null };
    default:
      return { announce: false, kind: null };
  }
}

export function formatMilestoneSpeech(
  count: number,
  targetCount: number | null,
  kind: 'interval' | 'target'
): string {
  if (kind === 'target' || (targetCount != null && count === targetCount)) {
    return `${count}, target complete`;
  }
  return `${count}`;
}

export function nextMilestoneHint(
  count: number,
  targetCount: number | null,
  interval: MilestoneInterval
): number | null {
  if (interval === 'off') return null;
  if (interval === 'target_only') {
    if (targetCount == null) return null;
    return count < targetCount ? targetCount : null;
  }
  const step = interval === '33' ? 33 : 100;
  const nextInterval = (Math.floor(count / step) + 1) * step;
  if (targetCount != null && count < targetCount && targetCount < nextInterval) {
    return targetCount;
  }
  return nextInterval;
}

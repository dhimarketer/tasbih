import { StyleSheet, Text, View } from 'react-native';
import Svg, { Circle } from 'react-native-svg';

import { colors } from '@/constants/theme';

interface CounterDisplayProps {
  count: number;
  targetCount: number | null;
  size?: number;
}

export function CounterDisplay({ count, targetCount, size = 300 }: CounterDisplayProps) {
  const strokeWidth = 4;
  const radius = (size - strokeWidth * 2) / 2;
  const circumference = 2 * Math.PI * radius;
  const progress = targetCount && targetCount > 0 ? Math.min(count / targetCount, 1) : 0;
  const dashOffset = circumference * (1 - progress);

  return (
    <View style={[styles.wrap, { width: size, height: size }]}>
      {targetCount != null ? (
        <Svg width={size} height={size} style={StyleSheet.absoluteFill}>
          <Circle
            cx={size / 2}
            cy={size / 2}
            r={radius}
            stroke={colors.border}
            strokeWidth={strokeWidth}
            fill="none"
          />
          <Circle
            cx={size / 2}
            cy={size / 2}
            r={radius}
            stroke={colors.accent}
            strokeWidth={strokeWidth}
            strokeLinecap="round"
            strokeDasharray={`${circumference} ${circumference}`}
            strokeDashoffset={dashOffset}
            fill="none"
            transform={`rotate(-90 ${size / 2} ${size / 2})`}
          />
        </Svg>
      ) : (
        <View style={[styles.openRing, { width: size, height: size, borderRadius: size / 2 }]} />
      )}
      <Text
        style={[styles.count, { fontSize: size * 0.47, lineHeight: size * 0.54 }]}
        numberOfLines={1}
        adjustsFontSizeToFit
        minimumFontScale={0.5}>
        {count}
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  wrap: {
    alignItems: 'center',
    justifyContent: 'center',
    alignSelf: 'center',
  },
  openRing: {
    position: 'absolute',
    borderWidth: 4,
    borderColor: colors.border,
  },
  count: {
    color: colors.text,
    fontWeight: '800',
    fontVariant: ['tabular-nums'],
    textAlign: 'center',
    letterSpacing: -2,
    includeFontPadding: false,
  },
});

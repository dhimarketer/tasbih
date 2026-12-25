import Svg, { Circle, Path, Rect } from 'react-native-svg';

interface TabIconProps {
  name: 'counter' | 'tasbihs' | 'history' | 'settings';
  color: string;
}

export function TabIcon({ name, color }: TabIconProps) {
  if (name === 'counter') {
    return (
      <Svg width={22} height={22} viewBox="0 0 24 24" fill="none">
        <Circle cx={12} cy={12} r={9} stroke={color} strokeWidth={2} />
        <Circle cx={12} cy={12} r={2.2} fill={color} />
      </Svg>
    );
  }
  if (name === 'tasbihs') {
    return (
      <Svg width={22} height={22} viewBox="0 0 24 24" fill="none">
        <Circle cx={6} cy={8} r={2} stroke={color} strokeWidth={1.8} />
        <Circle cx={12} cy={5} r={2} stroke={color} strokeWidth={1.8} />
        <Circle cx={18} cy={8} r={2} stroke={color} strokeWidth={1.8} />
        <Path d="M5 10 C 6 17, 18 17, 19 10" stroke={color} strokeWidth={1.8} strokeLinecap="round" />
        <Circle cx={12} cy={18} r={2} fill={color} />
      </Svg>
    );
  }
  if (name === 'history') {
    return (
      <Svg width={22} height={22} viewBox="0 0 24 24" fill="none">
        <Rect x={4} y={12} width={3.4} height={8} rx={1} fill={color} />
        <Rect x={10.3} y={7} width={3.4} height={13} rx={1} fill={color} />
        <Rect x={16.6} y={4} width={3.4} height={16} rx={1} fill={color} />
      </Svg>
    );
  }
  return (
    <Svg width={22} height={22} viewBox="0 0 24 24" fill="none">
      <Circle cx={12} cy={12} r={3} stroke={color} strokeWidth={2} />
      <Path
        d="M12 3v2.2M12 18.8V21M3 12h2.2M18.8 12H21M5.6 5.6l1.6 1.6M16.8 16.8l1.6 1.6M18.4 5.6l-1.6 1.6M7.2 16.8l-1.6 1.6"
        stroke={color}
        strokeWidth={2}
        strokeLinecap="round"
      />
    </Svg>
  );
}

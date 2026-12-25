import type { ComponentType } from 'react';
import { View, type StyleProp, type ViewStyle } from 'react-native';

let NativeFramingPreview: ComponentType<any> | null = null;
try {
  // eslint-disable-next-line @typescript-eslint/no-require-imports
  const expo = require('expo') as { requireNativeView?: (module: string, view: string) => ComponentType<any> };
  if (typeof expo.requireNativeView === 'function') {
    NativeFramingPreview = expo.requireNativeView('TasbihDetector', 'TasbihFramingPreviewView');
  }
} catch {
  NativeFramingPreview = null;
}

export interface TasbihFramingPreviewViewProps {
  style?: StyleProp<ViewStyle>;
  active?: boolean;
  oval?: boolean;
  onFaceStatus?: (event: { lipsReady: boolean; luma: number; yawDeg: number; pitchDeg: number }) => void;
}

/**
 * Native front-camera framing preview. Intended ONLY for the enrollment screen
 * and the optional 5-second alignment check modal — never rendered while
 * driving/counting.
 */
export function TasbihFramingPreviewView({
  style,
  active = true,
  oval = true,
}: TasbihFramingPreviewViewProps) {
  if (!NativeFramingPreview) {
    return (
      <View
        style={[
          style,
          { backgroundColor: '#0D110F', alignItems: 'center', justifyContent: 'center' },
        ]}
      />
    );
  }
  const Native = NativeFramingPreview;
  return <Native style={style} active={active} oval={oval} />;
}

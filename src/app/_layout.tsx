import { Stack } from 'expo-router';
import * as SplashScreen from 'expo-splash-screen';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';

import { colors, spacing } from '@/constants/theme';
import { useTasbihStore } from '@/store/useTasbihStore';

SplashScreen.preventAutoHideAsync().catch(() => {});

export default function RootLayout() {
  const ready = useTasbihStore((s) => s.ready);
  const error = useTasbihStore((s) => s.error);
  const initialize = useTasbihStore((s) => s.initialize);
  const clearError = useTasbihStore((s) => s.clearError);
  const [fatalError, setFatalError] = useState<string | null>(null);

  useEffect(() => {
    if (!error) return;
    const id = setTimeout(clearError, 6000);
    return () => clearTimeout(id);
  }, [error, clearError]);

  useEffect(() => {
    initialize()
      .catch((e) => setFatalError(String(e)))
      .finally(() => {
        SplashScreen.hideAsync().catch(() => {});
      });
  }, [initialize]);

  if (!ready && !fatalError) return null;

  if (fatalError) {
    return (
      <View style={styles.center}>
        <Text style={styles.errorTitle}>Could not open Tasbih</Text>
        <Text style={styles.errorBody}>{fatalError}</Text>
      </View>
    );
  }

  return (
    <SafeAreaProvider>
      <StatusBar style="light" />
      {error ? (
        <Pressable style={styles.errorBanner} onPress={clearError}>
          <Text style={styles.errorBannerText} numberOfLines={2}>
            {error}
          </Text>
        </Pressable>
      ) : null}
      <Stack
        screenOptions={{
          headerShown: false,
          contentStyle: { backgroundColor: colors.background },
          animation: 'slide_from_right',
        }}>
        <Stack.Screen name="(tabs)" />
        <Stack.Screen name="enroll/[id]" options={{ animation: 'slide_from_bottom' }} />
      </Stack>
    </SafeAreaProvider>
  );
}

const styles = StyleSheet.create({
  center: {
    flex: 1,
    backgroundColor: colors.background,
    alignItems: 'center',
    justifyContent: 'center',
    padding: spacing.xl,
  },
  errorTitle: {
    color: colors.text,
    fontSize: 20,
    fontWeight: '800',
    marginBottom: spacing.sm,
  },
  errorBody: {
    color: colors.muted,
    fontSize: 14,
    textAlign: 'center',
  },
  errorBanner: {
    position: 'absolute',
    top: 36,
    left: 12,
    right: 12,
    zIndex: 100,
    backgroundColor: '#3B0D0D',
    borderColor: colors.danger,
    borderWidth: 1,
    borderRadius: 10,
    paddingHorizontal: 12,
    paddingVertical: 8,
  },
  errorBannerText: {
    color: '#FECACA',
    fontSize: 12,
    fontWeight: '600',
  },
});

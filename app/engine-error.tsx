import React, { useCallback, useMemo, useState } from 'react';
import { Platform, StyleSheet, View } from 'react-native';
import * as Clipboard from 'expo-clipboard';
import { Screen, EmptyBlock } from '../components/ui';
import { useMaglevEngine } from '../context/EngineContext';
import { useTheme } from '../context/ThemeContext';
import { ThemeColors } from '../constants/theme';
import { empty } from '../constants/copy';
import { maglevEngine } from 'maglev-engine';
import { START_ENGINE_LABEL, engineFailureAction } from '../utils/addErrorNotice';

export default function EngineErrorScreen() {
  const { colors } = useTheme();
  const styles = useMemo(() => makeStyles(colors), [colors]);
  const { engineStatus, retryEngine } = useMaglevEngine();
  const [copied, setCopied] = useState(false);
  const failure = engineFailureAction(engineStatus.kind === 'unavailable' ? engineStatus.code : undefined);
  const message = engineStatus.kind === 'starting'
    ? 'The downloader took too long to start.'
    : engineStatus.message || "The downloader didn't say why.";

  const copyDetails = useCallback(async () => {
    const details = [
      empty.engineError.title,
      message,
      `Platform: ${Platform.OS} ${String(Platform.Version)}`,
      `Engine state: ${engineStatus.kind}`,
      engineStatus.kind === 'unavailable' && engineStatus.code ? `Engine error code: ${engineStatus.code}` : '',
      `Captured at: ${new Date().toISOString()}`,
    ].filter(Boolean);
    try {
      const crashRecords = await maglevEngine.getCrashRecords().catch(() => null);
      if (crashRecords?.ok && crashRecords.text.trim()) {
        details.push('\n== Newly captured crash records ==\n' + crashRecords.text);
      }
      const debugLog = await maglevEngine.exportDebugLog().catch(() => null);
      if (debugLog?.ok && debugLog.copyText) {
        details.push('\n== Redacted app debug log (bounded for clipboard) ==\n' + debugLog.copyText);
      } else {
        details.push(`\nDebug log unavailable: ${debugLog?.ok === false ? debugLog.code : 'native bridge did not return log text'}`);
      }
      await Clipboard.setStringAsync(details.join('\n'));
      setCopied(true);
    } catch {
      // Keep the screen open; if log export fails, still copy the basic timeout details.
      try {
        await Clipboard.setStringAsync(details.join('\n'));
        setCopied(true);
      } catch {
        // Clipboard unavailable; nothing else to do.
      }
    }
  }, [engineStatus, message]);

  // Pick folder again: choose a folder (it is persisted as the target), then start the engine.
  const primaryPress = useCallback(async () => {
    if (failure.action === 'pickFolder') {
      try {
        await maglevEngine.pickDownloadFolder();
      } catch {
        // The picker failed; starting again below still reports the real reason.
      }
    }
    await retryEngine();
  }, [failure.action, retryEngine]);

  return (
    <Screen edges={['top', 'bottom', 'left', 'right']} testID="engine-error">
      <View style={styles.center}>
        <EmptyBlock
          icon="warning"
          error
          title={empty.engineError.title}
          body={message}
          primary={{ label: failure.label, onPress: primaryPress }}
          secondary={
            failure.action === 'pickFolder'
              ? { label: START_ENGINE_LABEL, onPress: () => void retryEngine() }
              : { label: copied ? 'Copied' : 'Copy details', onPress: copyDetails }
          }
        />
      </View>
    </Screen>
  );
}

const makeStyles = (_c: ThemeColors) => StyleSheet.create({ center: { flex: 1, justifyContent: 'center' } });

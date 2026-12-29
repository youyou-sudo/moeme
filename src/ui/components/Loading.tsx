// The Material 3 Expressive loading overlay covering the grid until photographs are measured.
// Unmounted once ready so the morphing shape indicator runs zero background rAF frames at rest.

import { Text, token, View } from "nsh";
import { ContainedLoadingIndicator, M3 } from "nsh-m3";
import { langSignal, readySignal } from "../../grid/engine";
import { strings } from "../../i18n";

export function Loading() {
  return (
    <If when={!readySignal()}>
      <View
        style={{
          position: "absolute",
          left: 0,
          top: 0,
          right: 0,
          bottom: 0,
          alignItems: "center",
          justifyContent: "center",
          gap: 14,
          backgroundColor: token("m3-surface"),
          pointerEvents: "none",
        }}
      >
        <ContainedLoadingIndicator
          size={38}
          accessibilityLabel={strings(langSignal()).loading}
        />
        <Text
          style={{
            ...M3.typography("bodyMedium"),
            color: token("m3-on-surface-variant"),
          }}
        >
          {strings(langSignal()).loading}
        </Text>
      </View>
    </If>
  );
}

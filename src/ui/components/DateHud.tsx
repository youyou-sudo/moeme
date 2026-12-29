// Non-interactive floating Material 3 category pill over the grid.
// Fully touch-transparent so scrolling and tapping pass straight through to the grid.
// Isolated in its own hardware layer so label updates never trigger measure/layout on the grid tree.

import { colorScheme, Text, token, View } from "nsh";
import { Icon, M3 } from "nsh-m3";
import { SELL } from "nsh-m3/icons/outlined";
import { hudSignal, langSignal } from "../../grid/engine";
import { chromeMs } from "../../motion/transitions";
import { currentCategoryLabelForRecord, effectiveSeedColor, schemeSignal } from "../state";

function pillBackgroundColor(): string {
  const dark = colorScheme() === "dark";
  const palette = M3.theme({
    seed: effectiveSeedColor(),
    scheme: schemeSignal(),
  }).cssVars[dark ? "dark" : "light"];
  const hex = (palette["m3-surface-container-low"] ?? token("m3-surface-container-low")).trim();
  if (hex.startsWith("#") && (hex.length === 7 || hex.length === 9)) {
    const r = Number.parseInt(hex.slice(1, 3), 16);
    const g = Number.parseInt(hex.slice(3, 5), 16);
    const b = Number.parseInt(hex.slice(5, 7), 16);
    if (Number.isFinite(r) && Number.isFinite(g) && Number.isFinite(b)) {
      return `rgba(${r},${g},${b},0.7)`;
    }
  }
  return dark ? "rgba(29,27,32,0.7)" : "rgba(247,242,250,0.7)";
}

export function DateHud() {
  return (
    <View
      style={{
        position: "absolute",
        left: 0,
        top: 0,
        right: 0,
        bottom: 0,
        pointerEvents: "none",
      }}
    >
      <View
        style={{
          position: "absolute",
          top: 12,
          left: 16,
          opacity: hudSignal().morphing ? 0 : 1,
          pointerEvents: "none",
          transform: [{ perspective: 1000 }, { translateY: hudSignal().morphing ? -5 : 0 }],
          backfaceVisibility: "hidden",
          transitionProperty: "opacity, transform",
          transitionDuration: chromeMs(200),
        }}
      >
        <View
          testID="category-hud-pill"
          style={{
            flexDirection: "row",
            alignItems: "center",
            gap: 6,
            height: 32,
            paddingLeft: 12,
            paddingRight: 14,
            borderRadius: 9999,
            backgroundColor: pillBackgroundColor(),
            pointerEvents: "none",
          }}
        >
          <Icon source={SELL} size={16} color="primary" />
          <Text
            style={{
              ...M3.typography("labelLargeEmphasized"),
              color: token("m3-primary"),
              minWidth: 64,
              textAlign: "center",
            }}
          >
            {currentCategoryLabelForRecord(hudSignal().dateIndex, langSignal())}
          </Text>
        </View>
      </View>
    </View>
  );
}

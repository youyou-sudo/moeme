// The gradient that fades the grid's bottom edge smoothly into the active Material 3 surface,
// dynamically tracking both light/dark color schemes and seed palette changes.

import { colorScheme, token, View } from "nsh";
import { M3 } from "nsh-m3";
import { effectiveSeedColor, schemeSignal } from "./state";

function surfaceRgbTriple(): string {
  // Track colorScheme(), effectiveSeedColor(), and schemeSignal() so the gradient
  // recomputes synchronously on light/dark, seed color, or scheme variant changes.
  const dark = colorScheme() === "dark";
  const palette = M3.theme({
    seed: effectiveSeedColor(),
    scheme: schemeSignal(),
  }).cssVars[dark ? "dark" : "light"];
  const hex = (palette["m3-surface"] ?? token("m3-surface")).trim();
  if (hex.startsWith("#") && (hex.length === 7 || hex.length === 9)) {
    const r = Number.parseInt(hex.slice(1, 3), 16);
    const g = Number.parseInt(hex.slice(3, 5), 16);
    const b = Number.parseInt(hex.slice(5, 7), 16);
    if (Number.isFinite(r) && Number.isFinite(g) && Number.isFinite(b)) {
      return `${r},${g},${b}`;
    }
  }
  return dark ? "20,18,24" : "253,247,255";
}

function surfaceGradient(): string {
  const rgb = surfaceRgbTriple();
  return `linear-gradient(to bottom, rgba(${rgb},0), rgba(${rgb},0.22) 38%, rgba(${rgb},0.88))`;
}

export function Shade() {
  return (
    <View
      style={{
        position: "absolute",
        left: 0,
        right: 0,
        bottom: 0,
        height: 116,
        pointerEvents: "none",
        backgroundImage: surfaceGradient(),
      }}
    />
  );
}

import { cleanup, colorScheme, effect, lifecycle, mount, platform, setTheme, View } from "nsh";
import { Window } from "nsh/desktop";
import { M3, ThemeProvider, ThemeReveal } from "nsh-m3";
import { langSignal } from "./src/grid/engine";
import { strings } from "./src/i18n";
import { initMediaLibrary } from "./src/library/store";
import { floatingRunningSignal } from "./src/overlay/floating";
import {
  colorModeSignal,
  initAppSettings,
  isApplyingSettingsFromDb,
  pollSettingsVersionIfChanged,
  saveColorMode,
  settingsReadySignal,
} from "./src/settings/store";
import { effectiveSeedColor, isOverlaySurface, schemeSignal } from "./src/ui/state";
import { Frame, OverlaySurface, Surface } from "./src/ui/Surface";

/** The Material 3 Expressive photo grid: phone frame on desktop, full screen on phone, or Home-only inside the floating panel. */
function App() {
  const overlay = isOverlaySurface();
  void initAppSettings(overlay);
  void initMediaLibrary();

  if (!overlay) {
    let seenFirstScheme = false;
    let colorModeTimer = 0;
    effect(() => {
      const mode = colorScheme();
      if (!settingsReadySignal() || isApplyingSettingsFromDb()) return;
      if (!seenFirstScheme) {
        seenFirstScheme = true;
        return;
      }
      if (colorModeSignal() === "system") return;
      if (colorModeTimer) clearTimeout(colorModeTimer);
      colorModeTimer = setTimeout(() => {
        colorModeTimer = 0;
        if (colorModeSignal() === "system") return;
        void saveColorMode(mode, false);
      }, 420);
    });

    effect(() => {
      if (lifecycle() === "active" && settingsReadySignal()) {
        void pollSettingsVersionIfChanged(false, false);
      }
    });

    let syncPollTimer = 0;
    effect(() => {
      const shouldPoll =
        platform.os === "android" && floatingRunningSignal() && settingsReadySignal();
      if (syncPollTimer) {
        clearInterval(syncPollTimer);
        syncPollTimer = 0;
      }
      if (shouldPoll) {
        syncPollTimer = setInterval(() => {
          void pollSettingsVersionIfChanged(false, true);
        }, 350);
      }
    });
    cleanup(() => {
      if (colorModeTimer) {
        clearTimeout(colorModeTimer);
        colorModeTimer = 0;
      }
      if (syncPollTimer) {
        clearInterval(syncPollTimer);
        syncPollTimer = 0;
      }
    });
  }

  effect(() => {
    setTheme(
      M3.theme({
        seed: effectiveSeedColor(),
        scheme: schemeSignal(),
      }),
    );
  });
  cleanup(() => setTheme(null));

  return (
    <ThemeReveal>
      <ThemeProvider
        seed={effectiveSeedColor()}
        scheme={schemeSignal()}
        containerColor={!overlay && platform.desktop ? "surfaceContainer" : "surface"}
        style={{ flex: 1 }}
      >
        {overlay ? (
          <OverlaySurface />
        ) : (
          <Frame>
            <Surface />
          </Frame>
        )}
      </ThemeProvider>
    </ThemeReveal>
  );
}

mount(() =>
  platform.desktop
    ? <Window id="main" title={strings(langSignal()).title}>{App}</Window>
    : <View style={{ flex: 1 }}>{App}</View>,
);

// The Material 3 Expressive app surface: 3-tab NavigationBar, keep-alive Home photo grid,
// Categories & Settings pages, FAB quick-actions sheet, M3 overlays, and floating window Home surface.

import { cleanup, colorScheme, effect, host, lifecycle, safeAreaInsets, signal, Text, token, View, type JSX } from "nsh";
import { BackHandler } from "nsh/mobile";
import {
  Button,
  Card,
  Divider,
  Icon,
  IconButton,
  M3,
  NavigationRail,
  NavigationRailItem,
  Shape,
  SnackbarHost,
  Tab,
  Tabs,
  type SnackbarHostRef,
} from "nsh-m3";
import {
  APPS,
  CLOSE,
  EXTENSION,
  MENU,
  MENU_OPEN,
  PHOTO_LIBRARY,
  SELL,
  SETTINGS,
  TUNE,
} from "nsh-m3/icons/outlined";
import { PerformanceOverlay } from "../debug/PerformanceOverlay";
import {
  announceSignal,
  closeViewer,
  emptySignal,
  engine,
  langSignal,
  primaryIndexMapSignal,
  setPrimaryTileTapListener,
  setTileDragSelectHandlers,
  viewerSignal,
} from "../grid/engine";
import { Grid } from "../grid/Grid";
import { strings } from "../i18n";
import {
  archivePasswordPromptSignal,
  cancelArchivePassword,
  cancelImportCategoryPrompt,
  checkPendingSharedImages,
  flushDeferredRecentUpdates,
  importBusySignal,
  importCategoryPromptSignal,
  importToastSignal,
  saveStickerToSlot,
  setOverlayOpenForRecent,
} from "../library/store";
import { chromeMs } from "../motion/transitions";
import {
  applyPushedSetting,
  KEY_LIBRARY_REV,
  persistSetting,
  pollSettingsVersionIfChanged,
  slotFolderSignal,
  tabAnimationSignal,
  type TabAnimation,
} from "../settings/store";
import {
  applyForegroundAppPayload,
  applyPushedAppFormatRules,
  effectiveOverlayFormat,
  KEY_APP_FORMAT_RULES,
  loadAppFormatRules,
} from "../rules/store";
import { CategoriesPage } from "./pages/CategoriesPage";
import { DateHud } from "./components/DateHud";
import { GestureHint } from "./components/GestureHint";
import { CategoryStrip, Header, HomeSearchOverlay, OverlayTopBar } from "./components/Header";
import { ArchivePasswordDialog, ImportCategoryDialog, ImportFabMenu } from "./components/ImportDialogs";
import { Loading } from "./components/Loading";
import { PhotoViewer } from "./components/PhotoViewer";
import {
  SelectionBottomBar,
  SelectionMoreMenuOverlay,
} from "./components/SelectionBar";
import {
  beginDragSelection,
  endDragSelection,
  exitSelectionMode,
  selectionModeSignal,
  selectionMoreOpenSignal,
  togglePhotoSelection,
  updateDragSelection,
} from "../library/selection";
import { PluginsPage } from "./pages/PluginsPage";
import { RulesPage } from "./pages/RulesPage";
import { SettingsPage } from "./pages/SettingsPage";
import {
  checkPendingSharedText,
  hasPluginSources,
  loadPluginsState,
  matchSharedTextPlugin,
} from "../plugins/store";
import type { MoemoPlugin, PluginLaunchPayload } from "../plugins/types";
import {
  activeTabSignal,
  addSheetOpenSignal,
  categoryDetailSignal,
  closeCategoryDetail,
  closePluginSubPage,
  closeSettingsSubPage,
  effectiveSeedColor,
  pluginSubPageSignal,
  schemeSignal,
  searchOpenSignal,
  settingsSubPageSignal,
  type TabId,
} from "./state";

/** The gesture surface: the mosaic and the M3 loading overlay. */
function Viewport(props: { active: () => boolean }) {
  return (
    <View
      ref={engine.attachMeasure}
      style={{
        flex: 1,
        position: "relative",
        overflow: "hidden",
        backgroundColor: token("m3-surface"),
      }}
      onLayout={(e) => {
        engine.setViewport(e.bounds.size.width, e.bounds.size.height);
        engine.measureNow();
      }}
      onStartShouldSetResponder={() => true}
      onResponderGrant={() => true}
      onResponderTerminationRequest={() => false}
      onTouchStart={engine.touchStart}
      onTouchMove={engine.touchMove}
      onTouchEnd={engine.touchEnd}
      onTouchCancel={engine.touchCancel}
      onWheel={engine.onWheel}
      onPinch={engine.onPinch}
      role="image"
      accessibilityLabel={strings(langSignal()).viewport}
    >
      <Grid indexMap={primaryIndexMapSignal()} active={props.active} />
      <Loading />
    </View>
  );
}

/** Announces the density as it changes. */
function LiveRegion() {
  return (
    <View
      accessibilityLiveRegion="polite"
      style={{ position: "absolute", left: -1000, top: 0, width: 1, height: 1, overflow: "hidden" }}
    >
      <Text>{announceSignal()}</Text>
    </View>
  );
}

/** Shared Home page rendered in both the main 3-tab shell and the Android floating overlay window. */
export function HomePage(props: { overlay?: boolean; active?: () => boolean }) {
  const isOverlay = props.overlay === true;
  const isActive =
    props.active ?? (() => activeTabSignal() === "home" && viewerSignal() === null);

  return (
    <View style={{ flex: 1, flexDirection: "column", minWidth: 0, minHeight: 0 }}>
      <Header showCategoryStrip={!isOverlay} overlay={isOverlay} />
      <View
        style={{
          flex: 1,
          minWidth: 0,
          minHeight: 0,
          position: "relative",
          backgroundColor: token("m3-surface"),
        }}
      >
        <Viewport active={isActive} />
        <GestureHint bottom={20} />
        <View
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
            pointerEvents: "box-none",
          }}
        >
          <DateHud />
        </View>
        <If when={emptySignal()}>
          <View
            style={{
              position: "absolute",
              left: 0,
              top: 0,
              right: 0,
              bottom: 0,
              alignItems: "center",
              justifyContent: "center",
              pointerEvents: "none",
            }}
          >
            <Card
              variant="filled"
              shape="extraLarge"
              containerColor="surfaceContainerLow"
              style={{ padding: 24, alignItems: "center", gap: 12 }}
            >
              <Shape
                shape="softBurst"
                size={64}
                containerColor="secondaryContainer"
                contentColor="onSecondaryContainer"
              >
                <Icon source={PHOTO_LIBRARY} size={28} />
              </Shape>
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).empty}
              </Text>
            </Card>
          </View>
        </If>

        {!isOverlay ? (
          <If when={!selectionModeSignal()}>
            <ImportFabMenu
              open={() => addSheetOpenSignal()}
              onOpenChange={(open) => addSheetOpenSignal.set(open)}
            />
          </If>
        ) : null}

        <LiveRegion />
        <PerformanceOverlay />
      </View>
      {isOverlay ? <CategoryStrip position="bottom" /> : null}
    </View>
  );
}

/** Converts CSS `#RRGGBBAA` (emitted by `M3.theme().cssVars`) to opaque `#RRGGBB` for Android. */
function toOpaqueHex(cssColor: string | undefined, fallback: string): string {
  if (!cssColor) return fallback;
  const trimmed = cssColor.trim();
  if (/^#[0-9a-fA-F]{8}$/.test(trimmed)) {
    return trimmed.slice(0, 7);
  }
  if (/^#[0-9a-fA-F]{6}$/.test(trimmed)) {
    return trimmed;
  }
  return fallback;
}

/**
 * `host.params.surface === "overlay"`: renders the current project's Home page directly inside
 * the Android floating panel window (`PanelFrame`), syncing search keyboard focus and panel visibility.
 */
export function OverlaySurface() {
  engine.start();
  void loadAppFormatRules();
  const panelVisibleSignal = signal(true);
  setOverlayOpenForRecent(true);

  effect(() => {
    const open = searchOpenSignal();
    if (host.available()) {
      host.post("panel_focus", open);
    }
  });

  const pushPanelTheme = (): void => {
    const dark = colorScheme() === "dark";
    const theme = M3.theme({
      seed: effectiveSeedColor(),
      scheme: schemeSignal(),
    });
    const palette = dark ? theme.cssVars.dark : theme.cssVars.light;
    const bg = toOpaqueHex(palette["m3-surface-container-low"], dark ? "#1D1B20" : "#F7F2FA");
    const fg = toOpaqueHex(palette["m3-on-surface"], dark ? "#E6E0E9" : "#1D1B20");
    const divider = toOpaqueHex(palette["m3-outline-variant"], dark ? "#49454F" : "#CAC4D0");
    const accent = toOpaqueHex(palette["m3-primary"], dark ? "#D0BCFF" : "#6750A4");
    if (host.available()) {
      host.post("panel_theme", { bg, fg, divider, accent });
    }
  };

  // Sync the active Material 3 surface/on-surface colors to the native PanelFrame top bar.
  effect(() => {
    pushPanelTheme();
  });

  let snackbarRef: SnackbarHostRef | null = null;

  setPrimaryTileTapListener((photoIndex) => {
    const folder = slotFolderSignal().trim();
    if (!folder) return false;
    void saveStickerToSlot(photoIndex, folder, effectiveOverlayFormat(), {
      deferRecentRefresh: true,
    }).then((result) => {
      if (!result || !snackbarRef) return;
      void snackbarRef.show({
        id: "slot-save",
        message: result.message,
        tone: result.kind === "error" ? "error" : "inverse",
        durationMs: result.kind === "error" ? 4000 : 2200,
      });
    });
    return true;
  });

  const offForegroundApp = host.on("foreground_app", (payload) => {
    applyForegroundAppPayload(payload);
  });

  const offVisible = host.on("panel_visible", (payload) => {
    if (payload === true) {
      setOverlayOpenForRecent(true);
      panelVisibleSignal.set(true);
      void loadAppFormatRules();
      void pollSettingsVersionIfChanged(true, false).then(() => {
        pushPanelTheme();
      });
    } else {
      setOverlayOpenForRecent(false);
      panelVisibleSignal.set(false);
      engine.flushSettledZoom();
      searchOpenSignal.set(false);
      addSheetOpenSignal.set(false);
      snackbarRef?.clear();
      closeViewer();
      // Apply deferred "Recent" ordering only after the floating window closes.
      void flushDeferredRecentUpdates();
    }
  });
  const offSettings = host.on("settings_changed", (payload) => {
    if (payload && typeof payload === "object") {
      const record = payload as Record<string, unknown>;
      if (typeof record.key === "string" && typeof record.value === "string") {
        if (record.key === KEY_APP_FORMAT_RULES) {
          applyPushedAppFormatRules(record.value);
        } else {
          applyPushedSetting(record.key, record.value, true);
        }
      }
    }
  });
  const offOverlayBack = host.on("panel_back", () => {
    if (searchOpenSignal()) {
      searchOpenSignal.set(false);
      return;
    }
    if (viewerSignal() !== null) {
      closeViewer();
      return;
    }
    if (host.available()) {
      host.post("panel_close");
    }
  });
  cleanup(() => {
    offForegroundApp();
    offVisible();
    offSettings();
    offOverlayBack();
    setPrimaryTileTapListener(null);
  });

  return (
    <View
      testID="overlay-home-surface"
      style={{
        flex: 1,
        position: "relative",
        borderRadius: 18,
        overflow: "hidden",
        backgroundColor: token("m3-surface"),
      }}
    >
      <HomePage overlay active={() => panelVisibleSignal() && viewerSignal() === null} />
      <PhotoViewer containerTransform={false} />
      <SnackbarHost
        testID="overlay-snackbar-host"
        placement="bottomCenter"
        maxVisible={1}
        ref={(r) => {
          snackbarRef = r;
        }}
      />
      <If when={searchOpenSignal()}>
        <HomeSearchOverlay />
      </If>
    </View>
  );
}

/**
 * `host.params.surface === "share_plugin"`: renders the matching plugin's sub-page inside a
 * floating overlay window directly over the source app (e.g., X / Twitter) without switching
 * away to the main moemo Activity.
 */
export function SharePluginSurface() {
  const initialShared =
    typeof host.params.sharedText === "string" ? host.params.sharedText : "";
  const sharedTextSignal = signal(initialShared);
  const pluginsLoadedSignal = signal(false);
  const matchedTargetSignal = signal<{
    plugin: MoemoPlugin;
    payload: PluginLaunchPayload;
  } | null>(null);
  let shareNonce = 0;

  const resolveSharedText = (rawText: string): void => {
    sharedTextSignal.set(rawText);
    const matched = matchSharedTextPlugin(rawText);
    if (matched) {
      const nextTarget = {
        plugin: matched.plugin,
        payload: {
          source: "share" as const,
          rawText: matched.rawText,
          matchedUrl: matched.matchedUrl,
          autoScan: true,
          nonce: ++shareNonce,
        },
      };
      if (matchedTargetSignal() !== null) {
        matchedTargetSignal.set(null);
        setTimeout(() => matchedTargetSignal.set(nextTarget), 0);
      } else {
        matchedTargetSignal.set(nextTarget);
      }
    } else {
      matchedTargetSignal.set(null);
    }
  };

  void loadPluginsState().then(() => {
    pluginsLoadedSignal.set(true);
    resolveSharedText(sharedTextSignal());
  });

  const pushPanelTheme = (): void => {
    const dark = colorScheme() === "dark";
    const theme = M3.theme({
      seed: effectiveSeedColor(),
      scheme: schemeSignal(),
    });
    const palette = dark ? theme.cssVars.dark : theme.cssVars.light;
    const bg = toOpaqueHex(palette["m3-surface-container-low"], dark ? "#1D1B20" : "#F7F2FA");
    const fg = toOpaqueHex(palette["m3-on-surface"], dark ? "#E6E0E9" : "#1D1B20");
    const divider = toOpaqueHex(palette["m3-outline-variant"], dark ? "#49454F" : "#CAC4D0");
    const accent = toOpaqueHex(palette["m3-primary"], dark ? "#D0BCFF" : "#6750A4");
    if (host.available()) {
      host.post("panel_theme", { bg, fg, divider, accent });
    }
  };

  effect(() => {
    pushPanelTheme();
  });

  const closeFloating = (): void => {
    if (host.available()) {
      host.post("panel_close", true);
    }
  };

  const openInMainApp = (): void => {
    if (host.available()) {
      host.post("open_main", sharedTextSignal());
    }
  };

  const offShareText = host.on("share_text", (payload) => {
    if (typeof payload === "string" && payload.trim().length > 0) {
      if (pluginsLoadedSignal()) {
        resolveSharedText(payload);
      } else {
        sharedTextSignal.set(payload);
      }
    }
  });

  const offBack = host.on("panel_back", () => {
    const categoryPrompt = importCategoryPromptSignal();
    if (categoryPrompt !== null) {
      if (!categoryPrompt.submitting) {
        cancelImportCategoryPrompt();
      }
      return;
    }
    closeFloating();
  });

  cleanup(() => {
    offShareText();
    offBack();
  });

  return (
    <View
      testID="share-plugin-surface"
      style={{
        flex: 1,
        flexDirection: "column",
        position: "relative",
        borderRadius: 18,
        overflow: "hidden",
        backgroundColor: token("m3-surface"),
      }}
    >
      <OverlayTopBar
        title={
          matchedTargetSignal()?.plugin.name(langSignal())
            ?? strings(langSignal()).brand
        }
        onOpenMain={openInMainApp}
        onClose={closeFloating}
      />
      <Divider />
      <View style={{ flex: 1, minWidth: 0, minHeight: 0, position: "relative" }}>
        <If when={matchedTargetSignal() !== null}>
          {(() => {
            const target = matchedTargetSignal();
            if (!target) return <View style={{ flex: 1 }} />;
            return target.plugin.renderSubPage({
              payload: target.payload,
              onBack: closeFloating,
              floating: true,
              onOpenMain: openInMainApp,
            });
          })()}
        </If>

        <If when={pluginsLoadedSignal() && matchedTargetSignal() === null}>
          <View
            testID="share-plugin-no-match"
            style={{
              flex: 1,
              alignItems: "center",
              justifyContent: "center",
              padding: 24,
              gap: 14,
              backgroundColor: token("m3-surface"),
            }}
          >
            <Shape
              shape="softBurst"
              size={56}
              containerColor="secondaryContainer"
              contentColor="onSecondaryContainer"
            >
              <Icon source={EXTENSION} size={26} />
            </Shape>
            <Text
              style={{
                ...M3.typography("titleMedium"),
                color: token("m3-on-surface"),
                textAlign: "center",
              }}
            >
              {strings(langSignal()).pluginShareNoMatchTitle}
            </Text>
            <Text
              style={{
                ...M3.typography("bodySmall"),
                color: token("m3-on-surface-variant"),
                textAlign: "center",
              }}
            >
              {strings(langSignal()).pluginShareNoMatchDesc}
            </Text>
            <View style={{ flexDirection: "row", gap: 10, paddingTop: 4 }}>
              <Button variant="outlined" size="small" onPress={closeFloating}>
                <View style={{ flexDirection: "row", alignItems: "center", gap: 4 }}>
                  <Icon source={CLOSE} size={16} />
                  <Text style={M3.typography("labelLarge")}>
                    {strings(langSignal()).floatingClose}
                  </Text>
                </View>
              </Button>
              <Button variant="filled" size="small" onPress={openInMainApp}>
                <Text style={M3.typography("labelLarge")}>
                  {strings(langSignal()).pluginShareOpenApp}
                </Text>
              </Button>
            </View>
          </View>
        </If>
      </View>

      <ImportCategoryDialog />
    </View>
  );
}

/**
 * `host.params.surface === "share_images"`: borderless, transparent overlay showing ONLY the
 * Material 3 `ImportCategoryDialog` directly over the source app when images are shared to moemo.
 */
export function ShareImagesSurface() {
  let openedPrompt = false;
  let closed = false;

  const closeFloating = (toastMessage = ""): void => {
    if (closed) return;
    closed = true;
    if (host.available()) {
      host.post("panel_close", toastMessage);
    }
  };

  void checkPendingSharedImages().then(() => {
    if (importCategoryPromptSignal() !== null) {
      openedPrompt = true;
    } else if (!importBusySignal()) {
      closeFloating("");
    }
  });

  effect(() => {
    const prompt = importCategoryPromptSignal();
    const busy = importBusySignal();
    if (prompt !== null) {
      openedPrompt = true;
      return;
    }
    if (openedPrompt && !busy) {
      const toast = importToastSignal();
      if (toast?.kind === "success") {
        void persistSetting(KEY_LIBRARY_REV, String(Date.now()));
      }
      closeFloating(toast?.message ?? "");
    }
  });

  const offShareImages = host.on("share_images", () => {
    closed = false;
    void checkPendingSharedImages();
  });

  const offBack = host.on("panel_back", () => {
    const prompt = importCategoryPromptSignal();
    if (prompt !== null) {
      if (!prompt.submitting) {
        cancelImportCategoryPrompt();
      }
      return;
    }
    if (!importBusySignal()) {
      closeFloating("");
    }
  });

  cleanup(() => {
    offShareImages();
    offBack();
  });

  return (
    <View
      testID="share-images-surface"
      style={{
        flex: 1,
        position: "relative",
        backgroundColor: "transparent",
      }}
    >
      <ImportCategoryDialog />
      <If when={importBusySignal()}>
        <View
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
            alignItems: "center",
            justifyContent: "center",
            backgroundColor: "rgba(0,0,0,0.28)",
          }}
        >
          <Card
            variant="elevated"
            shape="extraLarge"
            containerColor="surfaceContainerHigh"
            style={{
              paddingHorizontal: 20,
              paddingVertical: 14,
              flexDirection: "row",
              alignItems: "center",
              gap: 10,
            }}
          >
            <Icon source={PHOTO_LIBRARY} size={20} color="primary" />
            <Text style={{ ...M3.typography("labelLarge"), color: token("m3-on-surface") }}>
              {strings(langSignal()).importingBusy}
            </Text>
          </Card>
        </View>
      </If>
    </View>
  );
}

/** Material 3 adaptive breakpoints: <600 compact (bottom tabs), 600..839 collapsed rail, >=840 expanded rail. */
const RAIL_BREAKPOINT = 600;
const RAIL_EXPANDED_BREAKPOINT = 840;
const TAB_ORDER: Record<TabId, number> = { home: 0, categories: 1, rules: 2, plugins: 3, settings: 4 };
const TAB_TRANSITION_MS = 240;

/** The whole app inside its Material 3 surface with adaptive bottom Tabs / left NavigationRail. */
export function Surface() {
  engine.start();
  const insets = safeAreaInsets();
  const surfaceWidth = signal(0);
  const railManualExpanded = signal<boolean | null>(null);
  let lastAutoExpanded: boolean | null = null;
  const useRail = () => surfaceWidth() >= RAIL_BREAKPOINT;
  const autoExpanded = () => surfaceWidth() >= RAIL_EXPANDED_BREAKPOINT;
  const railExpanded = () => railManualExpanded() ?? autoExpanded();
  const inSubPage = () =>
    (activeTabSignal() === "categories" && categoryDetailSignal() !== null)
    || (activeTabSignal() === "plugins" && pluginSubPageSignal() !== null)
    || (activeTabSignal() === "settings" && settingsSubPageSignal() !== null);

  // Workaround for nsh-m3 0.3.0 Tabs: `.indicator_style` captures a static
  // `theme().adaptive(|c| c.primary)` snapshot on mount instead of a reactive closure.
  // Remount <Tabs> after seed/scheme changes (deferred one tick so ThemeProvider flushes)
  // while keeping normal tab switching mounted for native spring indicator animation.
  const tabsThemeTick = signal(0);
  let lastThemeKey = `${effectiveSeedColor()}:${schemeSignal()}:${hasPluginSources() ? 1 : 0}`;
  let remountTimer: ReturnType<typeof setTimeout> | undefined;
  effect(() => {
    const key = `${effectiveSeedColor()}:${schemeSignal()}:${hasPluginSources() ? 1 : 0}`;
    if (key === lastThemeKey) return;
    lastThemeKey = key;
    if (remountTimer !== undefined) {
      clearTimeout(remountTimer);
    }
    remountTimer = setTimeout(() => {
      remountTimer = undefined;
      tabsThemeTick.set(tabsThemeTick() + 1);
    }, 0);
  });
  effect(() => {
    void useRail();
    void railExpanded();
    if (activeTabSignal() === "home") {
      setTimeout(() => engine.measureNow(), 0);
    }
  });
  // Hydrate installed plugin states and check for shared images or non-media links
  // (e.g. Twitter/X post links routed to installed plugins) on startup and resume.
  void loadPluginsState().then(() => {
    void checkPendingSharedText();
  });
  void loadAppFormatRules();
  void checkPendingSharedImages();
  effect(() => {
    if (lifecycle() === "active") {
      void pollSettingsVersionIfChanged(false, false);
      void loadAppFormatRules();
      void checkPendingSharedImages();
      void checkPendingSharedText();
    }
  });
  // Tab transition animation state ("slide" or "fade", configured in Theme settings).
  const contentWidth = signal(0);
  const leavingTab = signal<TabId | null>(null);
  const tabAnimProgress = signal(1);
  const tabAnimDir = signal<1 | -1>(1);
  const tabAnimMode = signal<TabAnimation>(tabAnimationSignal());
  let prevTab: TabId = activeTabSignal();
  let tabAnimRaf = 0;

  const stopTabAnim = (): void => {
    if (tabAnimRaf) {
      cancelAnimationFrame(tabAnimRaf);
      tabAnimRaf = 0;
    }
  };

  effect(() => {
    const nextTab = activeTabSignal();
    if (nextTab === prevTab) return;
    const fromTab = prevTab;
    prevTab = nextTab;
    stopTabAnim();

    const duration = chromeMs(TAB_TRANSITION_MS);
    if (duration <= 0) {
      leavingTab.set(null);
      tabAnimProgress.set(1);
      return;
    }

    const dir: 1 | -1 = TAB_ORDER[nextTab] >= TAB_ORDER[fromTab] ? 1 : -1;
    tabAnimMode.set(tabAnimationSignal());
    tabAnimDir.set(dir);
    leavingTab.set(fromTab);
    tabAnimProgress.set(0);

    const startTime = Date.now();
    const tick = (): void => {
      const elapsed = Date.now() - startTime;
      const raw = Math.min(1, Math.max(0, elapsed / duration));
      const eased = 1 - Math.pow(1 - raw, 3);
      tabAnimProgress.set(eased);
      if (raw < 1) {
        tabAnimRaf = requestAnimationFrame(tick);
      } else {
        tabAnimRaf = 0;
        tabAnimProgress.set(1);
        leavingTab.set(null);
      }
    };
    tabAnimRaf = requestAnimationFrame(tick);
  });

  const tabLayerStyle = (tab: TabId) => {
    const active = activeTabSignal();
    const leaving = leavingTab();
    const p = tabAnimProgress();
    const mode = tabAnimMode();
    const dir = tabAnimDir();
    const slideDist = Math.max(contentWidth() || surfaceWidth() || 360, 1);

    if (tab === active) {
      if (p < 1) {
        return {
          transform: [{ translateX: mode === "slide" ? Math.round(dir * slideDist * (1 - p)) : 0 }],
          opacity: mode === "slide" ? 1 : p,
          pointerEvents: "auto" as const,
          zIndex: 2,
        };
      }
      return {
        transform: [{ translateX: 0 }],
        opacity: 1,
        pointerEvents: "auto" as const,
        zIndex: 2,
      };
    }

    if (tab === leaving && p < 1) {
      return {
        transform: [{ translateX: mode === "slide" ? Math.round(-dir * slideDist * p) : 0 }],
        opacity: mode === "slide" ? 1 : 1 - p,
        pointerEvents: "none" as const,
        zIndex: 1,
      };
    }

    return {
      transform: [{ translateX: -99999 }],
      opacity: 1,
      pointerEvents: "none" as const,
      zIndex: 0,
    };
  };

  const offBack = BackHandler.on("press", () => {
    const archivePrompt = archivePasswordPromptSignal();
    if (archivePrompt !== null) {
      if (!archivePrompt.submitting) {
        cancelArchivePassword();
      }
      return true;
    }
    const categoryPrompt = importCategoryPromptSignal();
    if (categoryPrompt !== null) {
      if (!categoryPrompt.submitting) {
        cancelImportCategoryPrompt();
      }
      return true;
    }
    if (searchOpenSignal()) {
      searchOpenSignal.set(false);
      return true;
    }
    if (viewerSignal() !== null) {
      engine.closeViewer();
      return true;
    }
    if (selectionMoreOpenSignal()) {
      selectionMoreOpenSignal.set(false);
      return true;
    }
    if (selectionModeSignal()) {
      exitSelectionMode();
      return true;
    }
    if (addSheetOpenSignal()) {
      addSheetOpenSignal.set(false);
      return true;
    }
    if (activeTabSignal() === "categories" && categoryDetailSignal() !== null) {
      closeCategoryDetail();
      return true;
    }
    if (activeTabSignal() === "plugins" && pluginSubPageSignal() !== null) {
      closePluginSubPage();
      return true;
    }
    if (activeTabSignal() === "settings" && settingsSubPageSignal() !== null) {
      closeSettingsSubPage();
      return true;
    }
    return false;
  });

  setTileDragSelectHandlers({
    isActive: () => selectionModeSignal(),
    onBegin: (globalIdx) => {
      if (viewerSignal() !== null || searchOpenSignal()) return false;
      return beginDragSelection(globalIdx);
    },
    onMove: (globalIdx) => {
      updateDragSelection(globalIdx);
    },
    onEnd: () => {
      endDragSelection();
    },
    onTap: (globalIdx) => {
      if (!selectionModeSignal()) return false;
      togglePhotoSelection(globalIdx);
      return true;
    },
  });

  cleanup(() => {
    setTileDragSelectHandlers(null);
    exitSelectionMode();
    offBack();
    stopTabAnim();
    if (remountTimer !== undefined) {
      clearTimeout(remountTimer);
    }
  });

  const handleSelectHome = () => {
    exitSelectionMode();
    activeTabSignal.set("home");
  };
  const handleSelectCategories = () => {
    exitSelectionMode();
    if (activeTabSignal() === "categories") {
      closeCategoryDetail();
    } else {
      activeTabSignal.set("categories");
    }
  };
  const handleSelectRules = () => {
    exitSelectionMode();
    activeTabSignal.set("rules");
  };
  const handleSelectPlugins = () => {
    exitSelectionMode();
    if (activeTabSignal() === "plugins") {
      closePluginSubPage();
    } else {
      activeTabSignal.set("plugins");
    }
  };
  const handleSelectSettings = () => {
    exitSelectionMode();
    if (activeTabSignal() === "settings") {
      closeSettingsSubPage();
    } else {
      activeTabSignal.set("settings");
    }
  };

  const railDestinations = () => {
    const items = [
      {
        testID: "nav-home",
        label: strings(langSignal()).tabHome,
        icon: APPS,
        selected: activeTabSignal() === "home",
        onPress: handleSelectHome,
      },
      {
        testID: "nav-categories",
        label: strings(langSignal()).tabCategories,
        icon: SELL,
        selected: activeTabSignal() === "categories",
        onPress: handleSelectCategories,
      },
      {
        testID: "nav-rules",
        label: strings(langSignal()).tabRules,
        icon: TUNE,
        selected: activeTabSignal() === "rules",
        onPress: handleSelectRules,
      },
    ];
    if (hasPluginSources()) {
      items.push({
        testID: "nav-plugins",
        label: strings(langSignal()).tabPlugins,
        icon: EXTENSION,
        selected: activeTabSignal() === "plugins",
        onPress: handleSelectPlugins,
      });
    }
    items.push({
      testID: "nav-settings",
      label: strings(langSignal()).tabSettings,
      icon: SETTINGS,
      selected: activeTabSignal() === "settings",
      onPress: handleSelectSettings,
    });
    return items;
  };

  const renderBottomTabs = () => {
    const showPlugins = hasPluginSources();
    return (
      <Tabs
        testID="moemo-navbar"
        variant="primary"
        accessibilityLabel={strings(langSignal()).navBarLabel}
      >
        <Tab
          testID="nav-home"
          label={strings(langSignal()).tabHome}
          icon={<Icon source={APPS} size={22} />}
          selected={activeTabSignal() === "home"}
          onPress={handleSelectHome}
        />
        <Tab
          testID="nav-categories"
          label={strings(langSignal()).tabCategories}
          icon={<Icon source={SELL} size={22} />}
          selected={activeTabSignal() === "categories"}
          onPress={handleSelectCategories}
        />
        <Tab
          testID="nav-rules"
          label={strings(langSignal()).tabRules}
          icon={<Icon source={TUNE} size={22} />}
          selected={activeTabSignal() === "rules"}
          onPress={handleSelectRules}
        />
        {showPlugins ? (
          <Tab
            testID="nav-plugins"
            label={strings(langSignal()).tabPlugins}
            icon={<Icon source={EXTENSION} size={22} />}
            selected={activeTabSignal() === "plugins"}
            onPress={handleSelectPlugins}
          />
        ) : null}
        <Tab
          testID="nav-settings"
          label={strings(langSignal()).tabSettings}
          icon={<Icon source={SETTINGS} size={22} />}
          selected={activeTabSignal() === "settings"}
          onPress={handleSelectSettings}
        />
      </Tabs>
    );
  };

  return (
    <View
      style={{ flex: 1, backgroundColor: token("m3-surface") }}
      onLayout={(e) => {
        const w = e.bounds.size.width;
        if (w > 0 && w !== surfaceWidth()) {
          const nextAuto = w >= RAIL_EXPANDED_BREAKPOINT;
          if (lastAutoExpanded !== null && nextAuto !== lastAutoExpanded) {
            railManualExpanded.set(null);
          }
          lastAutoExpanded = nextAuto;
          surfaceWidth.set(w);
        }
      }}
    >
      <View
        style={{
          flex: 1,
          minWidth: 0,
          minHeight: 0,
          flexDirection: useRail() ? "row" : "column",
          backgroundColor: token("m3-surface-container-low"),
          paddingTop: insets().top,
        }}
      >
        {/* Left Material 3 Expressive NavigationRail on medium/expanded widths */}
        <If when={useRail()}>
          <View
            style={{
              flexDirection: "row",
              backgroundColor: token("m3-surface-container-low"),
              paddingLeft: insets().left,
              paddingBottom: insets().bottom,
            }}
          >
            <NavigationRail
              testID="moemo-navbar"
              expanded={railExpanded()}
              containerColor="surfaceContainerLow"
              accessibilityLabel={strings(langSignal()).navBarLabel}
              header={
                <View style={{ width: 56, alignItems: "center" }}>
                  <IconButton
                    testID="nav-rail-toggle"
                    variant="text"
                    size="small"
                    accessibilityLabel={strings(langSignal()).navRailToggle}
                    onPress={() => railManualExpanded.set(!railExpanded())}
                  >
                    <Icon source={railExpanded() ? MENU_OPEN : MENU} size={22} />
                  </IconButton>
                </View>
              }
            >
              {railDestinations().map((item) => (
                <NavigationRailItem
                  testID={item.testID}
                  label={item.label}
                  icon={<Icon source={item.icon} size={22} />}
                  selected={item.selected}
                  onPress={item.onPress}
                />
              ))}
            </NavigationRail>
            <View style={{ width: 1, backgroundColor: token("m3-outline-variant") }} />
          </View>
        </If>

        {/* Main content area */}
        <View style={{ flex: 1, minWidth: 0, minHeight: 0, flexDirection: "column" }}>
        <View
          style={{ flex: 1, minWidth: 0, minHeight: 0, position: "relative", overflow: "hidden" }}
          onLayout={(e) => {
            const w = e.bounds.size.width;
            if (w > 0 && w !== contentWidth()) {
              contentWidth.set(w);
            }
          }}
        >
          {/* Keep Home mounted with real layout bounds (never display: "none" / View.GONE)
              so switching tabs preserves grid scroll/zoom and Android ImageViews never skip layout. */}
          <View
            style={{
              position: "absolute",
              left: 0,
              top: 0,
              right: 0,
              bottom: 0,
              flexDirection: "column",
              ...tabLayerStyle("home"),
            }}
          >
            <HomePage />
          </View>

          <If when={activeTabSignal() === "categories" || leavingTab() === "categories"}>
            <View
              style={{
                position: "absolute",
                left: 0,
                top: 0,
                right: 0,
                bottom: 0,
                flexDirection: "column",
                ...tabLayerStyle("categories"),
              }}
            >
              <CategoriesPage />
            </View>
          </If>

          <If when={activeTabSignal() === "rules" || leavingTab() === "rules"}>
            <View
              style={{
                position: "absolute",
                left: 0,
                top: 0,
                right: 0,
                bottom: 0,
                flexDirection: "column",
                ...tabLayerStyle("rules"),
              }}
            >
              <RulesPage />
            </View>
          </If>

          <If when={activeTabSignal() === "plugins" || leavingTab() === "plugins"}>
            <View
              style={{
                position: "absolute",
                left: 0,
                top: 0,
                right: 0,
                bottom: 0,
                flexDirection: "column",
                ...tabLayerStyle("plugins"),
              }}
            >
              <PluginsPage />
            </View>
          </If>

          <If when={activeTabSignal() === "settings" || leavingTab() === "settings"}>
            <View
              style={{
                position: "absolute",
                left: 0,
                top: 0,
                right: 0,
                bottom: 0,
                flexDirection: "column",
                ...tabLayerStyle("settings"),
              }}
            >
              <SettingsPage />
            </View>
          </If>
        </View>
        </View>

        {/* Bottom bar: gallery multi-select menu bar when selecting, otherwise primary tabs */}
        <If when={selectionModeSignal()}>
          <SelectionBottomBar />
        </If>
        <If when={!selectionModeSignal() && !useRail() && !inSubPage()}>
          <View
            style={{
              backgroundColor: token("m3-surface-container"),
              paddingBottom: insets().bottom,
            }}
          >
            {tabsThemeTick() % 2 === 0 ? renderBottomTabs() : renderBottomTabs()}
          </View>
        </If>
      </View>

      {/* Floating 3-dot overflow submenu for multi-select actions */}
      <SelectionMoreMenuOverlay />

      {/* Full-screen PhotoViewer shared by Home and CategoryDetailPage */}
      <PhotoViewer />

      {/* Modals / Sheets */}
      <If when={searchOpenSignal()}>
        <HomeSearchOverlay />
      </If>
      <ImportCategoryDialog />
      <ArchivePasswordDialog />
    </View>
  );
}

/** Full-window Material 3 container that adapts dynamically to the viewport width on all platforms. */
export function Frame(props: { children?: JSX.Element }) {
  return (
    <View style={{ flex: 1, minWidth: 0, minHeight: 0, backgroundColor: token("m3-surface") }}>
      {props.children}
    </View>
  );
}

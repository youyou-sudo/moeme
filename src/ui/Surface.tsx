// The Material 3 Expressive app surface: 3-tab NavigationBar, keep-alive Home photo grid,
// Categories & Settings pages, FAB quick-actions sheet, M3 overlays, and floating window Home surface.

import { cleanup, colorScheme, effect, host, platform, safeAreaInsets, signal, Text, token, View, type JSX } from "nsh";
import {
  Card,
  FabMenu,
  FabMenuItem,
  Icon,
  M3,
  Shape,
  Tab,
  Tabs,
} from "nsh-m3";
import {
  ADD_PHOTO_ALTERNATE,
  APPS,
  CATEGORY,
  DRIVE_FOLDER_UPLOAD,
  FOLDER_ZIP,
  PHOTO_LIBRARY,
  SCHEDULE,
  SELL,
  SETTINGS,
  TRANSLATE,
} from "nsh-m3/icons/outlined";
import { PerformanceOverlay } from "../debug/PerformanceOverlay";
import {
  announceSignal,
  closeViewer,
  emptySignal,
  engine,
  langSignal,
  viewerSignal,
} from "../grid/engine";
import { Grid } from "../grid/Grid";
import { strings } from "../i18n";
import {
  runImportArchive,
  runImportFolder,
  runImportImages,
} from "../library/store";
import {
  applyPushedSetting,
  pollSettingsVersionIfChanged,
  saveLang,
} from "../settings/store";
import { CategoriesPage } from "./CategoriesPage";
import { DateHud } from "./DateHud";
import { datePanelSignal } from "./DatePicker";
import { GestureHint } from "./GestureHint";
import { CategoryStrip, Header, HomeSearchOverlay } from "./Header";
import { ArchivePasswordDialog, ImportStatusBanner } from "./ImportDialogs";
import { Loading } from "./Loading";
import { PhotoViewer } from "./PhotoViewer";
import { SettingsPage } from "./SettingsPage";
import {
  activeTabSignal,
  addSheetOpenSignal,
  closeCategoryDetail,
  effectiveSeedColor,
  schemeSignal,
  searchOpenSignal,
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
      <Grid active={props.active} />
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
          <>
            {/* Tap-outside scrim to close expanded FAB menu */}
            <If when={addSheetOpenSignal()}>
              <View
                style={{
                  position: "absolute",
                  left: 0,
                  top: 0,
                  right: 0,
                  bottom: 0,
                }}
                onPress={() => addSheetOpenSignal.set(false)}
              />
            </If>

            {/* Bottom-right Material 3 Expressive FAB Menu */}
            <View
              style={{
                position: "absolute",
                right: 16,
                bottom: 16,
                pointerEvents: "box-none",
              }}
            >
              <FabMenu
                testID="moemo-fab"
                open={addSheetOpenSignal()}
                variant="primary"
                accessibilityLabel={strings(langSignal()).addSticker}
                onToggle={(e) => addSheetOpenSignal.set(e.open)}
              >
                <FabMenuItem
                  testID="fab-menu-import-images"
                  label={strings(langSignal()).importImages}
                  icon={<Icon source={ADD_PHOTO_ALTERNATE} size={20} />}
                  onPress={() => {
                    addSheetOpenSignal.set(false);
                    void runImportImages();
                  }}
                />
                <FabMenuItem
                  testID="fab-menu-import-folder"
                  label={strings(langSignal()).importFolder}
                  icon={<Icon source={DRIVE_FOLDER_UPLOAD} size={20} />}
                  onPress={() => {
                    addSheetOpenSignal.set(false);
                    void runImportFolder();
                  }}
                />
                <FabMenuItem
                  testID="fab-menu-import-archive"
                  label={strings(langSignal()).importArchive}
                  icon={<Icon source={FOLDER_ZIP} size={20} />}
                  onPress={() => {
                    addSheetOpenSignal.set(false);
                    void runImportArchive();
                  }}
                />
                <FabMenuItem
                  testID="fab-menu-album"
                  label={strings(langSignal()).addFromAlbum}
                  icon={<Icon source={CATEGORY} size={20} />}
                  onPress={() => {
                    addSheetOpenSignal.set(false);
                    activeTabSignal.set("categories");
                  }}
                />
                <FabMenuItem
                  testID="fab-menu-category"
                  label={strings(langSignal()).addJumpDate}
                  icon={<Icon source={SCHEDULE} size={20} />}
                  onPress={() => {
                    addSheetOpenSignal.set(false);
                    datePanelSignal.set(true);
                  }}
                />
                <FabMenuItem
                  testID="fab-menu-lang"
                  label={strings(langSignal()).addCreateCategory}
                  icon={<Icon source={TRANSLATE} size={20} />}
                  onPress={() => {
                    addSheetOpenSignal.set(false);
                    void saveLang(langSignal() === "zh" ? "en" : "zh");
                  }}
                />
              </FabMenu>
            </View>
            <ImportStatusBanner />
          </>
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
  const panelVisibleSignal = signal(true);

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
    if (host.available()) {
      host.post("panel_theme", { bg, fg, divider });
    }
  };

  // Sync the active Material 3 surface/on-surface colors to the native PanelFrame top bar.
  effect(() => {
    pushPanelTheme();
  });

  const offVisible = host.on("panel_visible", (payload) => {
    if (payload === true) {
      panelVisibleSignal.set(true);
      void pollSettingsVersionIfChanged(true, false).then(() => {
        pushPanelTheme();
      });
    } else {
      panelVisibleSignal.set(false);
      engine.flushSettledZoom();
      searchOpenSignal.set(false);
      addSheetOpenSignal.set(false);
      datePanelSignal.set(false);
      closeViewer();
    }
  });
  const offSettings = host.on("settings_changed", (payload) => {
    if (payload && typeof payload === "object") {
      const record = payload as Record<string, unknown>;
      if (typeof record.key === "string" && typeof record.value === "string") {
        applyPushedSetting(record.key, record.value, true);
      }
    }
  });
  cleanup(() => {
    offVisible();
    offSettings();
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
      <PhotoViewer />
      <If when={searchOpenSignal()}>
        <HomeSearchOverlay />
      </If>
    </View>
  );
}

/** The whole app inside its Material 3 surface with bottom NavigationBar. */
export function Surface() {
  engine.start();
  const insets = safeAreaInsets();

  // Workaround for nsh-m3 0.3.0 Tabs: `.indicator_style` captures a static
  // `theme().adaptive(|c| c.primary)` snapshot on mount instead of a reactive closure.
  // Remount <Tabs> after seed/scheme changes (deferred one tick so ThemeProvider flushes)
  // while keeping normal tab switching mounted for native spring indicator animation.
  const tabsThemeTick = signal(0);
  let lastThemeKey = `${effectiveSeedColor()}:${schemeSignal()}`;
  let remountTimer: ReturnType<typeof setTimeout> | undefined;
  effect(() => {
    const key = `${effectiveSeedColor()}:${schemeSignal()}`;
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
    if (activeTabSignal() === "home") {
      setTimeout(() => engine.measureNow(), 0);
    }
  });
  cleanup(() => {
    if (remountTimer !== undefined) {
      clearTimeout(remountTimer);
    }
  });

  const renderBottomTabs = () => (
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
        onPress={() => activeTabSignal.set("home")}
      />
      <Tab
        testID="nav-categories"
        label={strings(langSignal()).tabCategories}
        icon={<Icon source={SELL} size={22} />}
        selected={activeTabSignal() === "categories"}
        onPress={() => {
          if (activeTabSignal() === "categories") {
            closeCategoryDetail();
          } else {
            activeTabSignal.set("categories");
          }
        }}
      />
      <Tab
        testID="nav-settings"
        label={strings(langSignal()).tabSettings}
        icon={<Icon source={SETTINGS} size={22} />}
        selected={activeTabSignal() === "settings"}
        onPress={() => activeTabSignal.set("settings")}
      />
    </Tabs>
  );

  return (
    <View style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      <View
        style={{
          flex: 1,
          backgroundColor: token("m3-surface-container-low"),
          paddingTop: insets().top,
        }}
      >
        {/* Main content area above the bottom NavigationBar */}
        <View style={{ flex: 1, minWidth: 0, minHeight: 0, position: "relative", overflow: "hidden" }}>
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
              transform: [{ translateX: activeTabSignal() === "home" ? 0 : -99999 }],
              pointerEvents: activeTabSignal() === "home" ? "auto" : "none",
            }}
          >
            <HomePage />
          </View>

          <If when={activeTabSignal() === "categories"}>
            <CategoriesPage />
          </If>

          <If when={activeTabSignal() === "settings"}>
            <SettingsPage />
          </If>
        </View>

        {/* Bottom Material 3 Primary Tabs */}
        <View
          style={{
            backgroundColor: token("m3-surface-container"),
            paddingBottom: insets().bottom,
          }}
        >
          {tabsThemeTick() % 2 === 0 ? renderBottomTabs() : renderBottomTabs()}
        </View>
      </View>

      {/* Full-screen PhotoViewer shared by Home and CategoryDetailPage */}
      <PhotoViewer />

      {/* Modals / Sheets */}
      <If when={searchOpenSignal()}>
        <HomeSearchOverlay />
      </If>
      <ArchivePasswordDialog />
    </View>
  );
}

/** The Material 3 phone-shaped elevated card on a desktop, the whole screen on a phone. */
export function Frame(props: { children?: JSX.Element }) {
  if (!platform.desktop) {
    return <View style={{ flex: 1, backgroundColor: token("m3-surface") }}>{props.children}</View>;
  }
  return (
    <View
      style={{
        flex: 1,
        backgroundColor: token("m3-surface-container"),
        alignItems: "center",
        justifyContent: "center",
        paddingTop: 20,
        paddingBottom: 14,
        paddingLeft: 16,
        paddingRight: 16,
        gap: 12,
      }}
    >
      <Card
        variant="elevated"
        shape="extraLarge"
        elevation="level3"
        containerColor="surface"
        style={{
          width: "100%",
          maxWidth: 440,
          flex: 1,
          maxHeight: 908,
          overflow: "hidden",
        }}
      >
        {props.children}
      </Card>
      <Card
        variant="filled"
        shape="full"
        containerColor="surfaceContainerHigh"
        style={{
          paddingTop: 6,
          paddingBottom: 6,
          paddingLeft: 16,
          paddingRight: 16,
        }}
      >
        <Text
          style={{
            ...M3.typography("labelMedium"),
            color: token("m3-on-surface-variant"),
            textAlign: "center",
          }}
        >
          {strings(langSignal()).help}
        </Text>
      </Card>
    </View>
  );
}

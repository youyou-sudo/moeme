// Material 3 Expressive Settings page for appearance, language, floating window, grid diagnostics, and app info.

import { accentColor, effect, Image, lifecycle, platform, Scroll, signal, Text, token, View } from "nsh";
import { ColorArea, ColorPicker, ColorSlider, ColorSwatch } from "nsh/base";
import {
  AppBar,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  Card,
  Dialog,
  Divider,
  Icon,
  List,
  ListItem,
  M3,
  Slider,
  Switch,
  TextField,
  ThemeToggleButton,
  type SchemeVariant,
  type SliderValue,
} from "nsh-m3";
import {
  CHECK,
  CLOSE,
  COLORIZE,
  CONTRAST,
  GRID_VIEW,
  INFO,
  PALETTE,
  PICTURE_IN_PICTURE_MOBILE,
  RESIZE,
  ROUNDED_CORNER,
  SPEED,
  TRANSLATE,
  WALLPAPER,
} from "nsh-m3/icons/outlined";
import { debugSignal } from "../debug/metrics";
import { langSignal } from "../grid/engine";
import { strings } from "../i18n";
import {
  colorModeSignal,
  floatingCloseOnOutsideSignal,
  saveColorMode,
  saveCustomSeedColor,
  saveFloatingCloseOnOutside,
  saveLang,
  savePerfOverlay,
  saveScheme,
  saveSeedColor,
  saveSyncColumns,
  syncColumnsSignal,
  type ColorMode,
} from "../settings/store";
import {
  canDrawFloatingOverlay,
  clampFloatingRadius,
  clampFloatingSize,
  FLOATING_RADIUS_MAX,
  FLOATING_RADIUS_MIN,
  FLOATING_SIZE_MAX,
  FLOATING_SIZE_MIN,
  floatingIconSignal,
  floatingRadiusInDp,
  floatingRadiusSignal,
  floatingRunningSignal,
  floatingSizeSignal,
  previewFloating,
  refreshFloatingRunning,
  requestFloatingPermission,
  saveFloatingRadius,
  saveFloatingSize,
  startFloatingOverlay,
  stopFloatingOverlay,
} from "../overlay/floating";
import { customSeedColorSignal, schemeSignal, seedColorSignal } from "./state";

const COLOR_MODES: readonly ColorMode[] = ["system", "light", "dark"];

const SCHEMES: readonly SchemeVariant[] = [
  "vibrant",
  "expressive",
  "fidelity",
  "tonalSpot",
];

interface BrightColorPreset {
  hex: string;
  labelZh: string;
  labelEn: string;
}

const BRIGHT_COLOR_PRESETS: readonly BrightColorPreset[] = [
  { hex: "#FF4D8D", labelZh: "樱花粉", labelEn: "Rose" },
  { hex: "#FF6D00", labelZh: "活力橙", labelEn: "Orange" },
  { hex: "#F5B700", labelZh: "明亮黄", labelEn: "Gold" },
  { hex: "#00C853", labelZh: "翡翠绿", labelEn: "Emerald" },
  { hex: "#00B0FF", labelZh: "天空蓝", labelEn: "Sky" },
  { hex: "#7C4DFF", labelZh: "电光紫", labelEn: "Violet" },
];

const PRESET_HEX_SET: ReadonlySet<string> = new Set(BRIGHT_COLOR_PRESETS.map((p) => p.hex));

/** Maximum diameter drawn in the preview box so a 96 dp ball stays compact. */
const PREVIEW_MAX_DP = 64;

function isLightHex(hex: string): boolean {
  const clean = hex.replace(/^#/, "");
  if (clean.length !== 6) return false;
  const r = Number.parseInt(clean.slice(0, 2), 16);
  const g = Number.parseInt(clean.slice(2, 4), 16);
  const b = Number.parseInt(clean.slice(4, 6), 16);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b > 165;
}

function parseHexInput(raw: string): string | null {
  const trimmed = raw.trim();
  if (/^#[0-9a-fA-F]{6}$/.test(trimmed)) return trimmed.toUpperCase();
  if (/^[0-9a-fA-F]{6}$/.test(trimmed)) return ("#" + trimmed).toUpperCase();
  return null;
}

function colorModeLabel(mode: ColorMode): string {
  const s = strings(langSignal());
  switch (mode) {
    case "light":
      return s.colorModeLight;
    case "dark":
      return s.colorModeDark;
    case "system":
    default:
      return s.colorModeSystem;
  }
}

function schemeLabel(scheme: SchemeVariant): string {
  const s = strings(langSignal());
  switch (scheme) {
    case "vibrant":
      return s.schemeVibrant;
    case "expressive":
      return s.schemeExpressive;
    case "fidelity":
      return s.schemeFidelity;
    case "tonalSpot":
      return s.schemeTonalSpot;
    case "neutral":
    default:
      return s.schemeNeutral;
  }
}

function FloatingSettingsSection() {
  const pendingPermission = signal(false);
  const busy = signal(false);
  const statusMessage = signal("");
  const localSize = signal(floatingSizeSignal());
  const localRadius = signal(floatingRadiusSignal());
  const isAndroid = (): boolean => platform.os === "android";

  effect(() => {
    localSize.set(floatingSizeSignal());
    localRadius.set(floatingRadiusSignal());
  });

  void refreshFloatingRunning();

  const confirmAfterPermission = async (): Promise<void> => {
    if (!pendingPermission() || busy()) return;
    busy.set(true);
    try {
      if (!(await canDrawFloatingOverlay())) return;
      pendingPermission.set(false);
      const started = await startFloatingOverlay();
      const s = strings(langSignal());
      statusMessage.set(started ? s.floatingStarted : s.floatingStartFailed);
    } catch (e) {
      statusMessage.set(String(e));
    } finally {
      busy.set(false);
    }
  };

  effect(() => {
    if (lifecycle() === "active" && pendingPermission()) {
      void confirmAfterPermission();
    }
  });

  const handleToggle = async (nextOn: boolean): Promise<void> => {
    if (!isAndroid() || busy()) return;
    busy.set(true);
    statusMessage.set("");
    const s = strings(langSignal());
    try {
      if (!nextOn) {
        await stopFloatingOverlay();
        statusMessage.set(s.floatingStopped);
        return;
      }
      if (!(await canDrawFloatingOverlay())) {
        const opened = await requestFloatingPermission();
        pendingPermission.set(true);
        statusMessage.set(opened ? s.floatingPermPending : s.floatingPermOpenFailed);
        return;
      }
      const started = await startFloatingOverlay();
      statusMessage.set(started ? s.floatingStarted : s.floatingStartFailed);
    } catch (e) {
      statusMessage.set(String(e));
    } finally {
      busy.set(false);
    }
  };

  const previewDiameter = (): number => Math.min(PREVIEW_MAX_DP, localSize());
  const previewCornerRadius = (): number =>
    (previewDiameter() / 2) * (localRadius() / 100);
  const radiusDp = (): number => floatingRadiusInDp(localSize(), localRadius());

  const handleSizeChange = (value: SliderValue): void => {
    if (typeof value !== "number") return;
    const next = clampFloatingSize(value);
    localSize.set(next);
    if (isAndroid() && floatingRunningSignal()) {
      void previewFloating(next, localRadius());
    }
  };

  const handleSizeCommit = (value: SliderValue): void => {
    const next = typeof value === "number" ? clampFloatingSize(value) : localSize();
    localSize.set(next);
    void saveFloatingSize(next);
  };

  const handleRadiusChange = (value: SliderValue): void => {
    if (typeof value !== "number") return;
    const next = clampFloatingRadius(value);
    localRadius.set(next);
    if (isAndroid() && floatingRunningSignal()) {
      void previewFloating(localSize(), next);
    }
  };

  const handleRadiusCommit = (value: SliderValue): void => {
    const next = typeof value === "number" ? clampFloatingRadius(value) : localRadius();
    localRadius.set(next);
    void saveFloatingRadius(next);
  };

  return (
    <View style={{ gap: 10 }}>
      <Text
        style={{
          ...M3.typography("titleSmall"),
          color: token("m3-on-surface-variant"),
        }}
      >
        {strings(langSignal()).floatingSection}
      </Text>

      <List variant="segmented">
        <ListItem
          testID="settings-floating-item"
          headline={strings(langSignal()).floatingToggle}
          supportingText={strings(langSignal()).floatingToggleDesc}
          leading={<Icon source={PICTURE_IN_PICTURE_MOBILE} size={22} color="primary" />}
          trailing={
            <Switch
              testID="settings-floating-switch"
              checked={floatingRunningSignal()}
              disabled={!isAndroid() || busy()}
              icons
              accessibilityLabel={strings(langSignal()).floatingToggle}
              onChange={(e) => void handleToggle(e.checked)}
            />
          }
        />
        <ListItem
          testID="settings-floating-close-outside-item"
          headline={strings(langSignal()).floatingCloseOnOutside}
          supportingText={strings(langSignal()).floatingCloseOnOutsideDesc}
          leading={<Icon source={CLOSE} size={22} color="secondary" />}
          trailing={
            <Switch
              testID="settings-floating-close-outside-switch"
              checked={floatingCloseOnOutsideSignal()}
              icons
              accessibilityLabel={strings(langSignal()).floatingCloseOnOutside}
              onChange={(e) => void saveFloatingCloseOnOutside(e.checked)}
            />
          }
        />
      </List>

      <Card
        variant="filled"
        shape="large"
        containerColor="surfaceContainerLow"
        style={{ padding: 14, gap: 14 }}
      >
        <Text
          testID="settings-floating-note"
          style={{
            ...M3.typography("bodySmall"),
            color: statusMessage()
              ? token("m3-primary")
              : token("m3-on-surface-variant"),
          }}
        >
          {statusMessage() ||
            (isAndroid()
              ? strings(langSignal()).floatingAndroidNote
              : strings(langSignal()).floatingDesktopNote)}
        </Text>

        {/* Live Floating Ball Preview */}
        <View
          testID="settings-floating-preview"
          style={{
            height: 104,
            borderRadius: 14,
            backgroundColor: token("m3-surface-container"),
            alignItems: "center",
            justifyContent: "center",
            gap: 8,
          }}
        >
          <View
            testID="settings-floating-preview-ball"
            style={{
              width: previewDiameter(),
              height: previewDiameter(),
              borderRadius: previewCornerRadius(),
              overflow: "hidden",
              backgroundColor: "#7C3AED",
              alignItems: "center",
              justifyContent: "center",
            }}
          >
            <If when={floatingIconSignal() !== ""}>
              <Image
                src={floatingIconSignal()}
                style={{ width: "100%", height: "100%", objectFit: "cover" }}
              />
            </If>
            <If when={floatingIconSignal() === ""}>
              <Text
                style={{
                  color: "#FFFFFF",
                  fontSize: Math.round(previewDiameter() * 0.45),
                  fontWeight: "700",
                }}
              >
                ☺
              </Text>
            </If>
          </View>
          <Text
            style={{
              ...M3.typography("labelSmall"),
              color: token("m3-on-surface-variant"),
              fontVariant: ["tabular-nums"],
            }}
          >
            {strings(langSignal()).floatingPreviewCaption(
              Math.round(localSize()),
              Math.round(localRadius()),
              radiusDp(),
            )}
          </Text>
        </View>

        {/* Floating Ball Size Slider (44–96 dp) */}
        <View style={{ gap: 6 }}>
          <View
            style={{
              flexDirection: "row",
              alignItems: "center",
              justifyContent: "space-between",
              gap: 8,
            }}
          >
            <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
              <Icon source={RESIZE} size={18} color="primary" />
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface"),
                }}
              >
                {strings(langSignal()).floatingSize}
              </Text>
            </View>
            <Text
              testID="settings-floating-size-value"
              style={{
                ...M3.typography("labelMediumEmphasized"),
                color: token("m3-primary"),
                fontVariant: ["tabular-nums"],
              }}
            >
              {Math.round(localSize())} dp
            </Text>
          </View>
          <Slider
            testID="settings-floating-size"
            accessibilityLabel={strings(langSignal()).floatingSize}
            min={FLOATING_SIZE_MIN}
            max={FLOATING_SIZE_MAX}
            step={1}
            value={localSize()}
            onChange={(e) => handleSizeChange(e.value)}
            onChangeEnd={(e) => handleSizeCommit(e.value)}
          />
          <Text
            style={{
              ...M3.typography("bodySmall"),
              color: token("m3-on-surface-variant"),
            }}
          >
            {strings(langSignal()).floatingSizeDesc}
          </Text>
        </View>

        <Divider />

        {/* Floating Ball Corner Radius Slider (0–100%) */}
        <View style={{ gap: 6 }}>
          <View
            style={{
              flexDirection: "row",
              alignItems: "center",
              justifyContent: "space-between",
              gap: 8,
            }}
          >
            <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
              <Icon source={ROUNDED_CORNER} size={18} color="primary" />
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface"),
                }}
              >
                {strings(langSignal()).floatingRadius}
              </Text>
            </View>
            <Text
              testID="settings-floating-radius-value"
              style={{
                ...M3.typography("labelMediumEmphasized"),
                color: token("m3-primary"),
                fontVariant: ["tabular-nums"],
              }}
            >
              {Math.round(localRadius())}% · {radiusDp()} dp
            </Text>
          </View>
          <Slider
            testID="settings-floating-radius"
            accessibilityLabel={strings(langSignal()).floatingRadius}
            min={FLOATING_RADIUS_MIN}
            max={FLOATING_RADIUS_MAX}
            step={1}
            value={localRadius()}
            onChange={(e) => handleRadiusChange(e.value)}
            onChangeEnd={(e) => handleRadiusCommit(e.value)}
          />
          <Text
            style={{
              ...M3.typography("bodySmall"),
              color: token("m3-on-surface-variant"),
            }}
          >
            {strings(langSignal()).floatingRadiusDesc}
          </Text>
        </View>

        <Text
          style={{
            ...M3.typography("bodySmall"),
            color: token("m3-on-surface-variant"),
          }}
        >
          {strings(langSignal()).floatingPanelNote}
        </Text>
      </Card>
    </View>
  );
}

export function SettingsPage() {
  const customDialogOpen = signal(false);
  const draftCustomColor = signal(customSeedColorSignal());
  const draftHexText = signal(customSeedColorSignal());

  const openCustomColorDialog = (): void => {
    const initial =
      (seedColorSignal() && !PRESET_HEX_SET.has(seedColorSignal()!))
        ? seedColorSignal()!
        : customSeedColorSignal();
    draftCustomColor.set(initial);
    draftHexText.set(initial);
    customDialogOpen.set(true);
  };

  const applyCustomColor = (): void => {
    const parsed = parseHexInput(draftHexText()) ?? parseHexInput(draftCustomColor());
    if (parsed) {
      void saveCustomSeedColor(parsed);
    }
    customDialogOpen.set(false);
  };

  const isCustomSelected = (): boolean => {
    const current = seedColorSignal();
    return current !== null && !PRESET_HEX_SET.has(current);
  };

  const wallpaperPreviewHex = (): string => accentColor() ?? "#7C4DFF";

  return (
    <View style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      <AppBar
        testID="settings-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={strings(langSignal()).settingsTitle}
      >
        <ThemeToggleButton variant="text" size="small" />
      </AppBar>
      <Divider />

      <Scroll
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ padding: 16, gap: 16, paddingBottom: 24 }}
      >
        {/* Appearance */}
        <View style={{ gap: 10 }}>
          <Text
            style={{
              ...M3.typography("titleSmall"),
              color: token("m3-on-surface-variant"),
            }}
          >
            {strings(langSignal()).appearanceSection}
          </Text>

          <List variant="segmented">
            <ListItem
              headline={strings(langSignal()).language}
              supportingText={strings(langSignal()).languageDesc}
              leading={<Icon source={TRANSLATE} size={22} color="primary" />}
              trailing={
                <Button
                  testID="settings-lang-toggle"
                  variant="tonal"
                  size="extraSmall"
                  shape="round"
                  onPress={() => void saveLang(langSignal() === "zh" ? "en" : "zh")}
                >
                  <Text style={M3.typography("labelMediumEmphasized")}>
                    {langSignal() === "zh" ? "中文 / EN" : "EN / 中文"}
                  </Text>
                </Button>
              }
            />
          </List>

          <Card
            variant="filled"
            shape="large"
            containerColor="surfaceContainerLow"
            style={{ padding: 14, gap: 12 }}
          >
            {/* Row 1: Dark / Light / System mode on a single row */}
            <View
              style={{
                flexDirection: "row",
                alignItems: "center",
                justifyContent: "space-between",
                gap: 10,
              }}
            >
              <View style={{ flexDirection: "row", alignItems: "center", gap: 8, flexShrink: 0 }}>
                <Icon source={CONTRAST} size={20} color="primary" />
                <Text
                  style={{
                    ...M3.typography("titleSmall"),
                    color: token("m3-on-surface"),
                  }}
                >
                  {strings(langSignal()).colorMode}
                </Text>
              </View>
              <Scroll
                horizontal
                style={{ flexShrink: 1 }}
                contentStyle={{ alignItems: "center" }}
              >
                <ButtonGroup
                  testID="settings-color-mode"
                  variant="connected"
                  size="extraSmall"
                >
                  {COLOR_MODES.map((mode) => (
                    <ButtonGroupItem
                      testID={`settings-color-mode-${mode}`}
                      label={colorModeLabel(mode)}
                      selected={colorModeSignal() === mode}
                      onPress={() => void saveColorMode(mode)}
                    />
                  ))}
                </ButtonGroup>
              </Scroll>
            </View>

            <Divider />

            {/* Row 2: Brighter Color Scheme selector on a single row */}
            <View
              style={{
                flexDirection: "row",
                alignItems: "center",
                justifyContent: "space-between",
                gap: 10,
              }}
            >
              <View style={{ flexDirection: "row", alignItems: "center", gap: 8, flexShrink: 0 }}>
                <Icon source={PALETTE} size={20} color="primary" />
                <Text
                  style={{
                    ...M3.typography("titleSmall"),
                    color: token("m3-on-surface"),
                  }}
                >
                  {strings(langSignal()).colorScheme}
                </Text>
              </View>
              <Scroll
                horizontal
                style={{ flexShrink: 1 }}
                contentStyle={{ alignItems: "center" }}
              >
                <ButtonGroup
                  testID="settings-color-scheme"
                  variant="connected"
                  size="extraSmall"
                >
                  {SCHEMES.map((scheme) => (
                    <ButtonGroupItem
                      testID={`settings-color-scheme-${scheme}`}
                      label={schemeLabel(scheme)}
                      selected={schemeSignal() === scheme}
                      onPress={() => void saveScheme(scheme)}
                    />
                  ))}
                </ButtonGroup>
              </Scroll>
            </View>

            <Divider />

            {/* Row 3: Theme Color Picker (1st = Wallpaper Accent, middle = Bright Presets, last = Custom) */}
            <View style={{ gap: 10 }}>
              <View
                style={{
                  flexDirection: "row",
                  alignItems: "center",
                  justifyContent: "space-between",
                  gap: 8,
                }}
              >
                <Text
                  style={{
                    ...M3.typography("titleSmall"),
                    color: token("m3-on-surface"),
                  }}
                >
                  {strings(langSignal()).themeColor}
                </Text>
                <Text
                  testID="settings-theme-color-value"
                  style={{
                    ...M3.typography("labelMediumEmphasized"),
                    color: token("m3-primary"),
                    fontVariant: ["tabular-nums"],
                  }}
                >
                  {seedColorSignal() ?? strings(langSignal()).themeColorWallpaper}
                </Text>
              </View>

              <Scroll
                testID="settings-color-picker-row"
                horizontal
                contentStyle={{
                  flexDirection: "row",
                  alignItems: "center",
                  gap: 10,
                  paddingTop: 2,
                  paddingBottom: 2,
                }}
              >
                {/* First: Wallpaper Accent Color */}
                <View
                  testID="settings-color-wallpaper"
                  role="button"
                  accessibilityLabel={strings(langSignal()).themeColorWallpaper}
                  accessibilityState={{ selected: seedColorSignal() === null }}
                  onPress={() => void saveSeedColor(null)}
                  style={{ alignItems: "center", gap: 4, width: 46 }}
                >
                  <View
                    style={{
                      width: 40,
                      height: 40,
                      borderRadius: 20,
                      padding: 2,
                      borderWidth: 2,
                      borderColor:
                        seedColorSignal() === null
                          ? token("m3-primary")
                          : token("m3-outline-variant"),
                      alignItems: "center",
                      justifyContent: "center",
                    }}
                  >
                    <View
                      style={{
                        width: "100%",
                        height: "100%",
                        borderRadius: 18,
                        backgroundColor: wallpaperPreviewHex(),
                        alignItems: "center",
                        justifyContent: "center",
                      }}
                    >
                      <Icon
                        source={seedColorSignal() === null ? CHECK : WALLPAPER}
                        size={18}
                        color={isLightHex(wallpaperPreviewHex()) ? "#1D1B20" : "#FFFFFF"}
                      />
                    </View>
                  </View>
                  <Text
                    style={{
                      ...M3.typography("labelSmall"),
                      color:
                        seedColorSignal() === null
                          ? token("m3-primary")
                          : token("m3-on-surface-variant"),
                    }}
                  >
                    {strings(langSignal()).themeColorWallpaper}
                  </Text>
                </View>

                {/* Middle: Bright Material 3 Preset Colors */}
                {BRIGHT_COLOR_PRESETS.map((preset) => {
                  const selected = () => seedColorSignal() === preset.hex;
                  return (
                    <View style={{ alignItems: "center", gap: 4, width: 46 }}>
                      <View
                        style={{
                          width: 40,
                          height: 40,
                          borderRadius: 20,
                          padding: 2,
                          borderWidth: 2,
                          borderColor: selected()
                            ? token("m3-primary")
                            : "transparent",
                          alignItems: "center",
                          justifyContent: "center",
                        }}
                      >
                        <ColorSwatch
                          testID={`settings-color-${preset.hex.slice(1)}`}
                          color={preset.hex}
                          accessibilityLabel={
                            langSignal() === "zh" ? preset.labelZh : preset.labelEn
                          }
                          onPress={() => void saveSeedColor(preset.hex)}
                          style={{
                            width: "100%",
                            height: "100%",
                            borderRadius: 18,
                            alignItems: "center",
                            justifyContent: "center",
                          }}
                        >
                          <If when={selected()}>
                            <Icon
                              source={CHECK}
                              size={18}
                              color={isLightHex(preset.hex) ? "#1D1B20" : "#FFFFFF"}
                            />
                          </If>
                        </ColorSwatch>
                      </View>
                      <Text
                        style={{
                          ...M3.typography("labelSmall"),
                          color: selected()
                            ? token("m3-primary")
                            : token("m3-on-surface-variant"),
                        }}
                      >
                        {langSignal() === "zh" ? preset.labelZh : preset.labelEn}
                      </Text>
                    </View>
                  );
                })}

                {/* Last: Custom Color Picker Trigger */}
                <View
                  testID="settings-color-custom"
                  role="button"
                  accessibilityLabel={strings(langSignal()).themeColorCustom}
                  accessibilityState={{ selected: isCustomSelected() }}
                  onPress={() => openCustomColorDialog()}
                  style={{ alignItems: "center", gap: 4, width: 46 }}
                >
                  <View
                    style={{
                      width: 40,
                      height: 40,
                      borderRadius: 20,
                      padding: 2,
                      borderWidth: 2,
                      borderColor: isCustomSelected()
                        ? token("m3-primary")
                        : token("m3-outline-variant"),
                      alignItems: "center",
                      justifyContent: "center",
                    }}
                  >
                    <View
                      style={{
                        width: "100%",
                        height: "100%",
                        borderRadius: 18,
                        backgroundColor: isCustomSelected()
                          ? customSeedColorSignal()
                          : token("m3-surface-container-highest"),
                        alignItems: "center",
                        justifyContent: "center",
                      }}
                    >
                      <Icon
                        source={COLORIZE}
                        size={18}
                        color={
                          isCustomSelected()
                            ? isLightHex(customSeedColorSignal())
                              ? "#1D1B20"
                              : "#FFFFFF"
                            : "onSurfaceVariant"
                        }
                      />
                    </View>
                  </View>
                  <Text
                    style={{
                      ...M3.typography("labelSmall"),
                      color: isCustomSelected()
                        ? token("m3-primary")
                        : token("m3-on-surface-variant"),
                    }}
                  >
                    {strings(langSignal()).themeColorCustom}
                  </Text>
                </View>
              </Scroll>
            </View>
          </Card>
        </View>

        {/* Floating Window (Switch, Size, Corner Radius) */}
        <FloatingSettingsSection />

        {/* Grid & Diagnostics */}
        <View style={{ gap: 10 }}>
          <Text
            style={{
              ...M3.typography("titleSmall"),
              color: token("m3-on-surface-variant"),
            }}
          >
            {strings(langSignal()).gridSection}
          </Text>

          <List variant="segmented">
            <ListItem
              testID="settings-sync-columns-item"
              headline={strings(langSignal()).syncColumns}
              supportingText={strings(langSignal()).syncColumnsDesc}
              leading={<Icon source={GRID_VIEW} size={22} color="primary" />}
              trailing={
                <Switch
                  testID="settings-sync-columns-switch"
                  checked={syncColumnsSignal()}
                  icons
                  accessibilityLabel={strings(langSignal()).syncColumns}
                  onChange={(e) => void saveSyncColumns(e.checked)}
                />
              }
            />
            <ListItem
              headline={strings(langSignal()).perfOverlay}
              supportingText={strings(langSignal()).perfOverlayDesc}
              leading={<Icon source={SPEED} size={22} color="tertiary" />}
              trailing={
                <Switch
                  checked={debugSignal()}
                  icons
                  accessibilityLabel={strings(langSignal()).perfOverlay}
                  onChange={(e) => void savePerfOverlay(e.checked)}
                />
              }
            />
          </List>
        </View>

        {/* About */}
        <View style={{ gap: 10 }}>
          <Text
            style={{
              ...M3.typography("titleSmall"),
              color: token("m3-on-surface-variant"),
            }}
          >
            {strings(langSignal()).aboutSection}
          </Text>
          <List variant="segmented">
            <ListItem
              headline="moemo v1.3.1"
              supportingText={strings(langSignal()).aboutDesc}
              leading={<Icon source={INFO} size={22} color="onSurfaceVariant" />}
            />
          </List>
        </View>
      </Scroll>

      {/* Custom Seed Color Picker Dialog (nsh-m3 Dialog + nsh/base ColorPicker) */}
      <Dialog
        testID="settings-custom-color-dialog"
        open={customDialogOpen()}
        title={strings(langSignal()).themeColorDialogTitle}
        icon={<Icon source={COLORIZE} size={24} color="primary" />}
        onDismiss={() => customDialogOpen.set(false)}
        actions={
          <View style={{ flexDirection: "row", gap: 8 }}>
            <Button
              variant="text"
              size="small"
              onPress={() => customDialogOpen.set(false)}
            >
              <Text style={M3.typography("labelLarge")}>
                {strings(langSignal()).themeColorCancel}
              </Text>
            </Button>
            <Button
              testID="settings-custom-color-apply"
              variant="filled"
              size="small"
              disabled={parseHexInput(draftHexText()) === null && parseHexInput(draftCustomColor()) === null}
              onPress={() => applyCustomColor()}
            >
              <Text style={M3.typography("labelLarge")}>
                {strings(langSignal()).themeColorApply}
              </Text>
            </Button>
          </View>
        }
      >
        <View style={{ gap: 14, width: "100%" }}>
          <ColorPicker
            value={draftCustomColor()}
            format="hex"
            onChange={(e) => {
              const hex = e.formatted.toUpperCase();
              draftCustomColor.set(hex);
              draftHexText.set(hex);
            }}
            style={{ gap: 12, width: "100%" }}
          >
            <ColorArea
              fillThumb
              style={{ width: "100%", height: 156 }}
              panelStyle={{ borderRadius: 14 }}
              thumbStyle={{
                width: 20,
                height: 20,
                borderRadius: 10,
                borderWidth: 2,
                borderColor: "#FFFFFF",
              }}
            />
            <ColorSlider
              colorSpace="hsb"
              channel="hue"
              fillThumb
              style={{ width: "100%", height: 28, justifyContent: "center" }}
              trackStyle={{ height: 14, borderRadius: 7 }}
              thumbStyle={{
                width: 22,
                height: 22,
                borderRadius: 11,
                borderWidth: 2,
                borderColor: "#FFFFFF",
              }}
            />
          </ColorPicker>

          <View style={{ flexDirection: "row", alignItems: "center", gap: 10 }}>
            <View
              style={{
                width: 36,
                height: 36,
                borderRadius: 18,
                backgroundColor: parseHexInput(draftHexText()) ?? draftCustomColor(),
                borderWidth: 1,
                borderColor: token("m3-outline-variant"),
                flexShrink: 0,
              }}
            />
            <View style={{ flex: 1 }}>
              <TextField
                testID="settings-custom-color-hex"
                variant="outlined"
                size="compact"
                label={strings(langSignal()).themeColorHexLabel}
                value={draftHexText()}
                placeholder="#FF4D8D"
                onChange={(e) => {
                  draftHexText.set(e.value);
                  const parsed = parseHexInput(e.value);
                  if (parsed) draftCustomColor.set(parsed);
                }}
              />
            </View>
          </View>
        </View>
      </Dialog>
    </View>
  );
}

// Material 3 Expressive Settings page for appearance, language, floating window, grid diagnostics, and app info.

import { accentColor, cleanup, effect, Image, lifecycle, platform, signal, Text, token, View } from "nsh";
import { ColorArea, ColorPicker, ColorSlider, ColorSwatch } from "nsh/base";
import { BackHandler } from "nsh/mobile";
import {
  AppBar,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  Card,
  Dialog,
  Divider,
  Icon,
  IconButton,
  List,
  ListItem,
  M3,
  Menu,
  MenuItem,
  Slider,
  Switch,
  TextField,
  ThemeToggleButton,
  type SchemeVariant,
  type SliderValue,
} from "nsh-m3";
import {
  ADD,
  ADD_PHOTO_ALTERNATE,
  ANIMATION,
  ARROW_BACK,
  ARROW_DROP_DOWN,
  CHECK,
  CHEVRON_RIGHT,
  CLOSE,
  COLORIZE,
  CONTRAST,
  DELETE,
  DRIVE_FOLDER_UPLOAD,
  EXTENSION,
  FORMAT_SIZE,
  GRID_VIEW,
  INFO,
  PALETTE,
  PHOTO_LIBRARY,
  PICTURE_IN_PICTURE_MOBILE,
  RESIZE,
  ROUNDED_CORNER,
  SPEED,
  TRANSLATE,
  TUNE,
  WALLPAPER,
} from "nsh-m3/icons/outlined";
import { debugSignal } from "../../debug/metrics";
import { langSignal } from "../../grid/engine";
import { strings } from "../../i18n";
import {
  addPluginSource,
  pluginSourcesLoadingSignal,
  pluginSourcesSignal,
  refreshPluginSources,
  removePluginSource,
} from "../../plugins/store";
import {
  libraryRevisionSignal,
  pickSlotFolder,
  refreshStorageStats,
  storageStatsLoadingSignal,
  storageStatsSignal,
} from "../../library/store";
import {
  colorModeSignal,
  customFontScaleSignal,
  floatingAutoHalfHideSignal,
  floatingAutoSnapEdgeSignal,
  floatingCloseOnOutsideSignal,
  FONT_SCALE_MAX,
  FONT_SCALE_MIN,
  fontScaleModeSignal,
  previewCustomFontScale,
  saveColorMode,
  saveCustomFontScale,
  saveCustomSeedColor,
  saveFloatingAutoHalfHide,
  saveFloatingAutoSnapEdge,
  saveFloatingCloseOnOutside,
  saveFontScaleMode,
  saveLang,
  savePerfOverlay,
  saveScheme,
  saveSeedColor,
  saveSlotFolder,
  saveSlotSaveFormat,
  saveSyncColumns,
  saveTabAnimation,
  slotFolderSignal,
  slotSaveFormatSignal,
  syncColumnsSignal,
  tabAnimationSignal,
  type ColorMode,
  type FontScaleMode,
  type SlotSaveFormat,
  type TabAnimation,
} from "../../settings/store";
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
  pickFloatingIcon,
  previewFloating,
  refreshFloatingRunning,
  requestFloatingPermission,
  resetFloatingIcon,
  saveFloatingRadius,
  saveFloatingSize,
  startFloatingOverlay,
  stopFloatingOverlay,
} from "../../overlay/floating";
import { DragScroll } from "../components/DragScroll";
import { SubPagePushStack } from "../components/SubPagePushStack";
import {
  closeSettingsSubPage,
  customSeedColorSignal,
  openSettingsSubPage,
  schemeSignal,
  seedColorSignal,
  settingsSubPageSignal,
} from "../state";

const COLOR_MODES: readonly ColorMode[] = ["system", "light", "dark"];
const TAB_ANIMATIONS: readonly TabAnimation[] = ["slide", "fade"];
const FONT_SCALE_MODES: readonly FontScaleMode[] = ["system", "custom"];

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

function FloatingSettingsSubPage() {
  const pendingPermission = signal(false);
  const busy = signal(false);
  const iconBusy = signal(false);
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

  const handleChooseIcon = async (): Promise<void> => {
    if (iconBusy()) return;
    iconBusy.set(true);
    try {
      const picked = await pickFloatingIcon();
      if (picked) {
        statusMessage.set(strings(langSignal()).floatingIconUpdated);
      }
    } catch (e) {
      statusMessage.set(strings(langSignal()).floatingIconPickFailed(String(e)));
    } finally {
      iconBusy.set(false);
    }
  };

  const handleResetIcon = async (): Promise<void> => {
    if (iconBusy()) return;
    iconBusy.set(true);
    try {
      await resetFloatingIcon();
      statusMessage.set(strings(langSignal()).floatingIconResetDone);
    } catch (e) {
      statusMessage.set(strings(langSignal()).floatingIconPickFailed(String(e)));
    } finally {
      iconBusy.set(false);
    }
  };

  return (
    <View style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      <AppBar
        testID="settings-floating-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={strings(langSignal()).floatingSection}
        navigation={
          <IconButton
            testID="settings-floating-back"
            variant="text"
            size="small"
            accessibilityLabel={strings(langSignal()).backToSettings}
            onPress={() => closeSettingsSubPage()}
          >
            <Icon source={ARROW_BACK} size={22} />
          </IconButton>
        }
      >
        <ThemeToggleButton variant="text" size="small" />
      </AppBar>
      <Divider />

      <DragScroll
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ padding: 16, gap: 16, paddingBottom: 24 }}
      >
        <List variant="segmented">
          <ListItem
            testID="settings-floating-item"
            headline={strings(langSignal()).floatingToggle}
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
            testID="settings-floating-auto-snap-item"
            headline={strings(langSignal()).floatingAutoSnapEdge}
            leading={<Icon source={TUNE} size={22} color="primary" />}
            trailing={
              <Switch
                testID="settings-floating-auto-snap-switch"
                checked={floatingAutoSnapEdgeSignal()}
                icons
                accessibilityLabel={strings(langSignal()).floatingAutoSnapEdge}
                onChange={(e) => void saveFloatingAutoSnapEdge(e.checked)}
              />
            }
          />
          <ListItem
            testID="settings-floating-auto-half-hide-item"
            headline={strings(langSignal()).floatingAutoHalfHide}
            leading={<Icon source={ANIMATION} size={22} color="secondary" />}
            trailing={
              <Switch
                testID="settings-floating-auto-half-hide-switch"
                checked={floatingAutoHalfHideSignal()}
                disabled={!floatingAutoSnapEdgeSignal()}
                icons
                accessibilityLabel={strings(langSignal()).floatingAutoHalfHide}
                onChange={(e) => void saveFloatingAutoHalfHide(e.checked)}
              />
            }
          />
          <ListItem
            testID="settings-floating-close-outside-item"
            headline={strings(langSignal()).floatingCloseOnOutside}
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
          <ListItem
            testID="settings-sync-columns-item"
            headline={strings(langSignal()).syncColumns}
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
              role="button"
              accessibilityLabel={strings(langSignal()).floatingIconChoose}
              onPress={() => void handleChooseIcon()}
              style={{
                width: previewDiameter(),
                height: previewDiameter(),
                borderRadius: previewCornerRadius(),
                overflow: "hidden",
                backgroundColor: floatingIconSignal() !== "" ? "#F4EFFA" : "#A78BFA",
                borderWidth: 1.5,
                borderColor: "rgba(255,255,255,0.55)",
                alignItems: "center",
                justifyContent: "center",
              }}
            >
              <If when={floatingIconSignal() !== ""}>
                <Image
                  testID="settings-floating-preview-image"
                  src={floatingIconSignal()}
                  style={{ width: "100%", height: "100%", objectFit: "cover" }}
                />
              </If>
              <If when={floatingIconSignal() === ""}>
                <View
                  style={{
                    width: "100%",
                    height: "100%",
                    alignItems: "center",
                    justifyContent: "center",
                    backgroundColor: "#A78BFA",
                  }}
                >
                  {/* Soft warm-pink top-left glow */}
                  <View
                    style={{
                      position: "absolute",
                      top: -Math.round(previewDiameter() * 0.28),
                      left: -Math.round(previewDiameter() * 0.28),
                      width: Math.round(previewDiameter() * 0.92),
                      height: Math.round(previewDiameter() * 0.92),
                      borderRadius: Math.round(previewDiameter() * 0.46),
                      backgroundColor: "rgba(255,133,184,0.82)",
                    }}
                  />
                  {/* Cute white peeled sticker card matching Android BallView */}
                  <View
                    style={{
                      width: Math.round(previewDiameter() * 0.56),
                      height: Math.round(previewDiameter() * 0.56),
                      borderRadius: Math.max(6, Math.round(previewDiameter() * 0.14)),
                      backgroundColor: "#FFFFFF",
                      alignItems: "center",
                      justifyContent: "center",
                      transform: [{ rotate: "-7deg" }],
                    }}
                  >
                    {/* Folded lilac bottom-right sticker corner */}
                    <View
                      style={{
                        position: "absolute",
                        right: 0,
                        bottom: 0,
                        width: Math.max(6, Math.round(previewDiameter() * 0.16)),
                        height: Math.max(6, Math.round(previewDiameter() * 0.16)),
                        borderTopLeftRadius: Math.max(3, Math.round(previewDiameter() * 0.06)),
                        backgroundColor: "#D8CCFF",
                      }}
                    />
                    {/* Minimalist kawaii eyes */}
                    <View
                      style={{
                        flexDirection: "row",
                        alignItems: "center",
                        gap: Math.max(4, Math.round(previewDiameter() * 0.11)),
                        marginBottom: Math.max(1, Math.round(previewDiameter() * 0.04)),
                      }}
                    >
                      <View
                        style={{
                          width: Math.max(3, Math.round(previewDiameter() * 0.08)),
                          height: Math.max(4, Math.round(previewDiameter() * 0.095)),
                          borderRadius: 99,
                          backgroundColor: "#4C1D95",
                        }}
                      />
                      <View
                        style={{
                          width: Math.max(3, Math.round(previewDiameter() * 0.08)),
                          height: Math.max(4, Math.round(previewDiameter() * 0.095)),
                          borderRadius: 99,
                          backgroundColor: "#4C1D95",
                        }}
                      />
                    </View>
                    {/* Soft blush + tiny smile */}
                    <View
                      style={{
                        width: Math.max(5, Math.round(previewDiameter() * 0.12)),
                        height: Math.max(2, Math.round(previewDiameter() * 0.045)),
                        borderRadius: 99,
                        backgroundColor: "#FF7EB6",
                      }}
                    />
                  </View>
                  {/* Top-right sparkle dot */}
                  <View
                    style={{
                      position: "absolute",
                      top: Math.round(previewDiameter() * 0.14),
                      right: Math.round(previewDiameter() * 0.14),
                      width: Math.max(5, Math.round(previewDiameter() * 0.11)),
                      height: Math.max(5, Math.round(previewDiameter() * 0.11)),
                      borderRadius: 99,
                      backgroundColor: "#FFFBEB",
                    }}
                  />
                </View>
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

          {/* Custom Floating Ball Icon Picker */}
          <View style={{ gap: 8 }}>
            <View
              style={{
                flexDirection: "row",
                alignItems: "center",
                justifyContent: "space-between",
                gap: 10,
              }}
            >
              <View style={{ flexDirection: "row", alignItems: "center", gap: 8, flexShrink: 1 }}>
                <Icon source={ADD_PHOTO_ALTERNATE} size={18} color="primary" />
                <Text
                  style={{
                    ...M3.typography("titleSmall"),
                    color: token("m3-on-surface"),
                  }}
                >
                  {strings(langSignal()).floatingIcon}
                </Text>
              </View>
              <View style={{ flexDirection: "row", alignItems: "center", gap: 6, flexShrink: 0 }}>
                <If when={floatingIconSignal() !== ""}>
                  <Button
                    testID="settings-floating-icon-reset"
                    variant="text"
                    size="extraSmall"
                    shape="round"
                    disabled={iconBusy()}
                    onPress={() => void handleResetIcon()}
                  >
                    <Text style={M3.typography("labelMedium")}>
                      {strings(langSignal()).floatingIconReset}
                    </Text>
                  </Button>
                </If>
                <Button
                  testID="settings-floating-icon-choose"
                  variant="tonal"
                  size="extraSmall"
                  shape="round"
                  disabled={iconBusy()}
                  onPress={() => void handleChooseIcon()}
                >
                  <Text style={M3.typography("labelMediumEmphasized")}>
                    {floatingIconSignal() !== ""
                      ? strings(langSignal()).floatingIconChange
                      : strings(langSignal()).floatingIconChoose}
                  </Text>
                </Button>
              </View>
            </View>
          </View>

          <Divider />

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
      </DragScroll>
    </View>
  );
}

function themeColorSummaryLabel(): string {
  const s = strings(langSignal());
  const current = seedColorSignal();
  if (current === null) return s.themeColorWallpaper;
  const preset = BRIGHT_COLOR_PRESETS.find((p) => p.hex === current);
  if (preset) return langSignal() === "zh" ? preset.labelZh : preset.labelEn;
  return current;
}

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "0 B";
  const units = ["B", "KB", "MB", "GB", "TB"];
  let value = bytes;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit += 1;
  }
  if (unit === 0) return `${Math.round(value)} B`;
  const fixed = value >= 100 ? value.toFixed(0) : value >= 10 ? value.toFixed(1) : value.toFixed(2);
  return `${fixed} ${units[unit]}`;
}

function StorageSettingsSubPage() {
  effect(() => {
    void libraryRevisionSignal();
    void refreshStorageStats();
  });

  const buckets = () => {
    const stats = storageStatsSignal();
    const s = strings(langSignal());
    if (!stats) return [];
    return [
      {
        key: "originals",
        label: s.storageOriginals,
        bytes: stats.originalsBytes,
        files: stats.originalsFiles,
        color: token("m3-primary"),
      },
      {
        key: "webpStatic",
        label: s.storageWebpStatic,
        bytes: stats.webpStaticBytes,
        files: stats.webpStaticFiles,
        color: token("m3-secondary"),
      },
      {
        key: "webpAnim",
        label: s.storageWebpAnim,
        bytes: stats.webpAnimBytes,
        files: stats.webpAnimFiles,
        color: token("m3-tertiary"),
      },
      {
        key: "gifs",
        label: s.storageGifs,
        bytes: stats.gifsBytes,
        files: stats.gifsFiles,
        color: "#F5B700",
      },
      {
        key: "database",
        label: s.storageDatabase,
        bytes: stats.databaseBytes,
        files: stats.databaseFiles,
        color: token("m3-outline"),
      },
      {
        key: "temp",
        label: s.storageTemp,
        bytes: stats.tempBytes,
        files: stats.tempFiles,
        color: token("m3-error"),
      },
    ];
  };

  return (
    <View style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      <AppBar
        testID="settings-storage-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={strings(langSignal()).storageSection}
        navigation={
          <IconButton
            testID="settings-storage-back"
            variant="text"
            size="small"
            accessibilityLabel={strings(langSignal()).backToSettings}
            onPress={() => closeSettingsSubPage()}
          >
            <Icon source={ARROW_BACK} size={22} />
          </IconButton>
        }
      >
        <ThemeToggleButton variant="text" size="small" />
      </AppBar>
      <Divider />

      <DragScroll
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ padding: 16, gap: 16, paddingBottom: 24 }}
      >
        <Card
          testID="settings-storage-card"
          variant="filled"
          shape="large"
          containerColor="surfaceContainerLow"
          style={{ padding: 14, gap: 12 }}
        >
          <View
            style={{
              flexDirection: "row",
              alignItems: "center",
              justifyContent: "space-between",
              gap: 10,
            }}
          >
            <View style={{ gap: 2, flexShrink: 1 }}>
              <Text
                style={{
                  ...M3.typography("labelMedium"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).storageTotal}
              </Text>
              <Text
                testID="settings-storage-total"
                style={{
                  ...M3.typography("headlineSmall"),
                  color: token("m3-primary"),
                  fontVariant: ["tabular-nums"],
                }}
              >
                {storageStatsSignal()
                  ? formatBytes(storageStatsSignal()!.totalBytes)
                  : "—"}
              </Text>
              <If when={storageStatsSignal() !== null}>
                <Text
                  style={{
                    ...M3.typography("bodySmall"),
                    color: token("m3-on-surface-variant"),
                    fontVariant: ["tabular-nums"],
                  }}
                >
                  {strings(langSignal()).storageSummary(
                    storageStatsSignal()?.stickerCount ?? 0,
                    storageStatsSignal()?.categoryCount ?? 0,
                  )}
                </Text>
              </If>
            </View>

            <Button
              testID="settings-storage-refresh"
              variant="tonal"
              size="extraSmall"
              shape="round"
              disabled={storageStatsLoadingSignal()}
              onPress={() => void refreshStorageStats()}
            >
              <Text style={M3.typography("labelMediumEmphasized")}>
                {strings(langSignal()).storageRefresh}
              </Text>
            </Button>
          </View>

          <If when={storageStatsSignal() === null}>
            <Text
              style={{
                ...M3.typography("bodySmall"),
                color: token("m3-on-surface-variant"),
              }}
            >
              {storageStatsLoadingSignal()
                ? strings(langSignal()).storageLoading
                : strings(langSignal()).storageEmpty}
            </Text>
          </If>

          <If when={storageStatsSignal() !== null}>
            {/* Stacked proportional usage bar */}
            <View
              testID="settings-storage-bar"
              style={{
                height: 10,
                borderRadius: 5,
                overflow: "hidden",
                flexDirection: "row",
                gap: 2,
                backgroundColor: token("m3-surface-container-highest"),
              }}
            >
              {buckets()
                .filter((b) => b.bytes > 0)
                .map((b) => {
                  const total = Math.max(1, storageStatsSignal()?.totalBytes ?? 1);
                  const weight = Math.max(1, Math.round((b.bytes / total) * 1000));
                  return (
                    <View
                      style={{
                        flex: weight,
                        height: "100%",
                        backgroundColor: b.color,
                      }}
                    />
                  );
                })}
            </View>

            {/* Per-category usage breakdown */}
            <View style={{ gap: 8 }}>
              {buckets().map((b) => {
                const total = storageStatsSignal()?.totalBytes ?? 0;
                const pct = total > 0 ? Math.round((b.bytes / total) * 100) : 0;
                return (
                  <View
                    testID={`settings-storage-row-${b.key}`}
                    style={{
                      flexDirection: "row",
                      alignItems: "center",
                      justifyContent: "space-between",
                      gap: 8,
                    }}
                  >
                    <View style={{ flexDirection: "row", alignItems: "center", gap: 8, flexShrink: 1 }}>
                      <View
                        style={{
                          width: 10,
                          height: 10,
                          borderRadius: 5,
                          backgroundColor: b.color,
                          flexShrink: 0,
                        }}
                      />
                      <Text
                        style={{
                          ...M3.typography("bodyMedium"),
                          color: token("m3-on-surface"),
                        }}
                      >
                        {b.label}
                      </Text>
                      <Text
                        style={{
                          ...M3.typography("labelSmall"),
                          color: token("m3-on-surface-variant"),
                          fontVariant: ["tabular-nums"],
                        }}
                      >
                        {strings(langSignal()).storageFilesCount(b.files)}
                      </Text>
                    </View>
                    <Text
                      style={{
                        ...M3.typography("labelMediumEmphasized"),
                        color: token("m3-on-surface"),
                        fontVariant: ["tabular-nums"],
                        flexShrink: 0,
                      }}
                    >
                      {formatBytes(b.bytes)}
                      {total > 0 && b.bytes > 0 ? ` · ${pct}%` : ""}
                    </Text>
                  </View>
                );
              })}
            </View>

            <If when={(storageStatsSignal()?.dataDir ?? "") !== ""}>
              <Divider />
              <Text
                style={{
                  ...M3.typography("bodySmall"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).storageDataDir}：{storageStatsSignal()?.dataDir ?? ""}
              </Text>
            </If>
          </If>
        </Card>
      </DragScroll>
    </View>
  );
}

function tabAnimationLabel(mode: TabAnimation): string {
  const s = strings(langSignal());
  return mode === "fade" ? s.tabAnimationFade : s.tabAnimationSlide;
}

function fontScaleModeLabel(mode: FontScaleMode): string {
  const s = strings(langSignal());
  return mode === "custom" ? s.textScaleCustom : s.textScaleSystem;
}

function ThemeSettingsSubPage() {
  const customDialogOpen = signal(false);
  const draftCustomColor = signal(customSeedColorSignal());
  const draftHexText = signal(customSeedColorSignal());
  const localFontScalePct = signal(Math.round(customFontScaleSignal() * 100));

  const offBack = BackHandler.on("press", () => {
    if (customDialogOpen()) {
      customDialogOpen.set(false);
      return true;
    }
    return false;
  });
  cleanup(offBack);

  effect(() => {
    const pct = Math.round(customFontScaleSignal() * 100);
    if (localFontScalePct() !== pct) {
      localFontScalePct.set(pct);
    }
  });

  const handleFontScaleChange = (value: SliderValue): void => {
    const pct = Math.round(typeof value === "number" ? value : value[0]);
    localFontScalePct.set(pct);
    previewCustomFontScale(pct / 100);
  };

  const handleFontScaleCommit = (value: SliderValue): void => {
    const pct = Math.round(typeof value === "number" ? value : value[0]);
    localFontScalePct.set(pct);
    void saveCustomFontScale(pct / 100);
  };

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
        testID="settings-theme-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={strings(langSignal()).themeSettings}
        navigation={
          <IconButton
            testID="settings-theme-back"
            variant="text"
            size="small"
            accessibilityLabel={strings(langSignal()).backToSettings}
            onPress={() => closeSettingsSubPage()}
          >
            <Icon source={ARROW_BACK} size={22} />
          </IconButton>
        }
      >
        <ThemeToggleButton variant="text" size="small" />
      </AppBar>
      <Divider />

      <DragScroll
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ padding: 16, gap: 16, paddingBottom: 24 }}
      >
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
            <DragScroll
              horizontal
              scrollbar={false}
              style={{ flexShrink: 1 }}
              contentStyle={{ flexDirection: "row", alignItems: "center" }}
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
            </DragScroll>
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
            <DragScroll
              horizontal
              scrollbar={false}
              style={{ flexShrink: 1 }}
              contentStyle={{ flexDirection: "row", alignItems: "center" }}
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
            </DragScroll>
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

            <DragScroll
              testID="settings-color-picker-row"
              horizontal
              scrollbar={false}
              fadeColorToken="m3-surface-container-low"
              fadeSize={28}
              estimatedContentSize={446}
              style={{ width: "100%" }}
              contentStyle={{
                flexDirection: "row",
                alignItems: "center",
                gap: 10,
                paddingLeft: 2,
                paddingRight: 6,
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
            </DragScroll>
          </View>

          <Divider />

          {/* Row 4: Tab Animation selector ("Slide" / "Fade") */}
          <View
            style={{
              flexDirection: "row",
              alignItems: "center",
              justifyContent: "space-between",
              gap: 10,
            }}
          >
            <View style={{ flexDirection: "row", alignItems: "center", gap: 8, flexShrink: 0 }}>
              <Icon source={ANIMATION} size={20} color="primary" />
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface"),
                }}
              >
                {strings(langSignal()).tabAnimation}
              </Text>
            </View>
            <DragScroll
              horizontal
              scrollbar={false}
              style={{ flexShrink: 1 }}
              contentStyle={{ flexDirection: "row", alignItems: "center" }}
            >
              <ButtonGroup
                testID="settings-tab-animation"
                variant="connected"
                size="extraSmall"
              >
                {TAB_ANIMATIONS.map((mode) => (
                  <ButtonGroupItem
                    testID={`settings-tab-animation-${mode}`}
                    label={tabAnimationLabel(mode)}
                    selected={tabAnimationSignal() === mode}
                    onPress={() => void saveTabAnimation(mode)}
                  />
                ))}
              </ButtonGroup>
            </DragScroll>
          </View>

          <Divider />

          {/* Row 5: Text Scale selector ("System" / "Custom" with slider) */}
          <View style={{ gap: 10 }}>
            <View
              style={{
                flexDirection: "row",
                alignItems: "center",
                justifyContent: "space-between",
                gap: 10,
              }}
            >
              <View style={{ flexDirection: "row", alignItems: "center", gap: 8, flexShrink: 0 }}>
                <Icon source={FORMAT_SIZE} size={20} color="primary" />
                <Text
                  style={{
                    ...M3.typography("titleSmall"),
                    color: token("m3-on-surface"),
                  }}
                >
                  {strings(langSignal()).textScale}
                </Text>
              </View>
              <DragScroll
                horizontal
                scrollbar={false}
                style={{ flexShrink: 1 }}
                contentStyle={{ flexDirection: "row", alignItems: "center" }}
              >
                <ButtonGroup
                  testID="settings-text-scale-mode"
                  variant="connected"
                  size="extraSmall"
                >
                  {FONT_SCALE_MODES.map((mode) => (
                    <ButtonGroupItem
                      testID={`settings-text-scale-mode-${mode}`}
                      label={fontScaleModeLabel(mode)}
                      selected={fontScaleModeSignal() === mode}
                      onPress={() => void saveFontScaleMode(mode)}
                    />
                  ))}
                </ButtonGroup>
              </DragScroll>
            </View>

            <If when={fontScaleModeSignal() === "custom"}>
              <View style={{ gap: 6 }}>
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
                      ...M3.typography("bodySmall"),
                      color: token("m3-on-surface-variant"),
                    }}
                  >
                    {strings(langSignal()).textScaleDesc}
                  </Text>
                  <Text
                    testID="settings-text-scale-value"
                    style={{
                      ...M3.typography("labelMediumEmphasized"),
                      color: token("m3-primary"),
                      fontVariant: ["tabular-nums"],
                    }}
                  >
                    {localFontScalePct()}%
                  </Text>
                </View>
                <Slider
                  testID="settings-text-scale-slider"
                  accessibilityLabel={strings(langSignal()).textScale}
                  min={Math.round(FONT_SCALE_MIN * 100)}
                  max={Math.round(FONT_SCALE_MAX * 100)}
                  step={5}
                  value={localFontScalePct()}
                  onChange={(e) => handleFontScaleChange(e.value)}
                  onChangeEnd={(e) => handleFontScaleCommit(e.value)}
                />
              </View>
            </If>
          </View>
        </Card>
      </DragScroll>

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

function formatSlotFolderDisplay(raw: string): string {
  const trimmed = raw.trim();
  if (!trimmed) return "";
  if (trimmed.startsWith("content://")) {
    const treeMarker = "/tree/";
    const idx = trimmed.indexOf(treeMarker);
    if (idx >= 0) {
      let docId = trimmed.slice(idx + treeMarker.length);
      const docIdx = docId.indexOf("/document/");
      if (docIdx >= 0) docId = docId.slice(0, docIdx);
      try {
        docId = decodeURIComponent(docId);
      } catch {
        // Keep raw docId if malformed percent-encoding.
      }
      if (docId.startsWith("primary:")) {
        const rel = docId.slice("primary:".length).replace(/^\/+/, "");
        return rel ? `/storage/emulated/0/${rel}` : "/storage/emulated/0";
      }
      const colon = docId.indexOf(":");
      if (colon > 0) {
        const vol = docId.slice(0, colon);
        const rel = docId.slice(colon + 1).replace(/^\/+/, "");
        return rel ? `${vol}/${rel}` : vol;
      }
      return docId;
    }
  }
  return trimmed;
}

const SLOT_FORMAT_OPTIONS: readonly { value: SlotSaveFormat; label: string }[] = [
  { value: "gif", label: "GIF" },
  { value: "png", label: "PNG" },
  { value: "jpeg", label: "JPEG" },
  { value: "webp", label: "WebP" },
];

function slotFormatLabel(fmt: SlotSaveFormat): string {
  switch (fmt) {
    case "gif":
      return "GIF";
    case "png":
      return "PNG";
    case "jpeg":
      return "JPEG";
    case "webp":
      return "WebP";
  }
}

function slotFormatDescription(fmt: SlotSaveFormat): string {
  const s = strings(langSignal());
  switch (fmt) {
    case "gif":
      return s.slotFormatDescGif;
    case "png":
      return s.slotFormatDescPng;
    case "jpeg":
      return s.slotFormatDescJpeg;
    case "webp":
      return s.slotFormatDescWebp;
  }
}

const OPEN_SOURCE_DEPENDENCIES: readonly {
  name: string;
  roleZh: string;
  roleEn: string;
  license: string;
}[] = [
  {
    name: "nsh (0.12.0)",
    roleZh: "跨平台原生 UI 运行时与可打断动画引擎",
    roleEn: "Cross-platform native UI runtime & interruptible motion",
    license: "Apache-2.0",
  },
  {
    name: "nsh-m3 (0.3.0)",
    roleZh: "Material 3 Expressive UI 组件库",
    roleEn: "Material 3 Expressive UI component library",
    license: "MIT",
  },
  {
    name: "Material Symbols (nsh-m3/icons)",
    roleZh: "Google Material Symbols 矢量图标库",
    roleEn: "Google Material Symbols vector icon set",
    license: "Apache-2.0",
  },
  {
    name: "rusqlite",
    roleZh: "Rust SQLite 本地存储绑定",
    roleEn: "Rust SQLite local storage bindings",
    license: "MIT",
  },
  {
    name: "serde / serde_json",
    roleZh: "Rust 序列化与 JSON 解析框架",
    roleEn: "Rust serialization & JSON framework",
    license: "MIT / Apache-2.0",
  },
  {
    name: "image / gif",
    roleZh: "多格式静态图与 GIF 编解码",
    roleEn: "Multi-format static image & GIF codecs",
    license: "MIT / Apache-2.0",
  },
  {
    name: "webp-animation / libwebp-sys2",
    roleZh: "WebP 动图与缩略图编解码",
    roleEn: "Animated WebP & thumbnail codecs",
    license: "MIT / BSD-3-Clause",
  },
  {
    name: "zip / sevenz-rust2 / unrar-rs",
    roleZh: "ZIP / 7z / RAR 压缩包导入支持",
    roleEn: "ZIP / 7z / RAR archive extraction",
    license: "MIT / Apache-2.0",
  },
  {
    name: "zenavif",
    roleZh: "AVIF 图像解码支持",
    roleEn: "AVIF image decoding",
    license: "Apache-2.0 / MIT",
  },
];

function PluginsSettingsSubPage() {
  const addDialogOpen = signal(false);
  const draftUrl = signal("");
  const dialogError = signal("");
  const submitting = signal(false);
  const statusBanner = signal("");

  const openAddDialog = (): void => {
    draftUrl.set("");
    dialogError.set("");
    addDialogOpen.set(true);
  };

  const handleImportSource = async (): Promise<void> => {
    if (submitting()) return;
    const s = strings(langSignal());
    const url = draftUrl().trim();
    if (!/^https?:\/\/\S+/i.test(url)) {
      dialogError.set(s.pluginSourceInvalid);
      return;
    }
    submitting.set(true);
    dialogError.set("");
    try {
      const res = await addPluginSource(url);
      if (res.ok) {
        addDialogOpen.set(false);
        statusBanner.set(s.pluginSourceAdded);
      } else {
        dialogError.set(
          res.error === "invalid_url"
            ? s.pluginSourceInvalid
            : s.pluginSourceFetchFailed(res.error ?? "unknown"),
        );
      }
    } finally {
      submitting.set(false);
    }
  };

  const s = () => strings(langSignal());
  const sources = () => pluginSourcesSignal();

  return (
    <View testID="settings-plugins-subpage" style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      <AppBar
        testID="settings-plugins-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={s().pluginsSettingsTitle}
        navigation={
          <IconButton
            testID="settings-plugins-back"
            variant="text"
            size="small"
            accessibilityLabel={s().backToSettings}
            onPress={() => closeSettingsSubPage()}
          >
            <Icon source={ARROW_BACK} size={22} />
          </IconButton>
        }
      >
        <IconButton
          testID="settings-plugins-add-source"
          variant="text"
          size="small"
          accessibilityLabel={s().pluginSourceAddTitle}
          onPress={openAddDialog}
        >
          <Icon source={ADD} size={22} />
        </IconButton>
      </AppBar>
      <Divider />

      <DragScroll
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ padding: 16, gap: 14, paddingBottom: 28 }}
      >
        <If when={statusBanner() !== ""}>
          <Text
            style={{
              ...M3.typography("bodySmall"),
              color: token("m3-primary"),
            }}
          >
            {statusBanner()}
          </Text>
        </If>

        <If when={sources().length === 0}>
          <Card
            variant="outlined"
            shape="large"
            containerColor="surfaceContainerLowest"
            style={{ padding: 24, alignItems: "center", gap: 10 }}
          >
            <Icon source={EXTENSION} size={32} color="onSurfaceVariant" />
            <Text
              style={{
                ...M3.typography("bodyMedium"),
                color: token("m3-on-surface-variant"),
                textAlign: "center",
              }}
            >
              {s().pluginSourcesEmpty}
            </Text>
          </Card>
        </If>

        <If when={sources().length > 0}>
          <View style={{ flexDirection: "row", justifyContent: "flex-end" }}>
            <Button
              testID="settings-plugins-refresh-all"
              variant="tonal"
              size="extraSmall"
              shape="round"
              disabled={pluginSourcesLoadingSignal()}
              onPress={() => void refreshPluginSources()}
            >
              <Text style={M3.typography("labelMediumEmphasized")}>
                {s().pluginSourceRefresh}
              </Text>
            </Button>
          </View>
          <List variant="segmented">
            {sources().map((src) => (
              <ListItem
                headline={src.name || src.url}
                supportingText={
                  src.error
                    ? s().pluginSourceFetchFailed(src.error)
                    : src.name
                      ? `${src.url}`
                      : `${src.pluginCount ?? 0}`
                }
                leading={<Icon source={EXTENSION} size={20} color="primary" />}
                trailing={
                  <IconButton
                    variant="text"
                    size="small"
                    accessibilityLabel={s().pluginSourceRemove}
                    onPress={() => removePluginSource(src.url)}
                  >
                    <Icon source={DELETE} size={20} color="error" />
                  </IconButton>
                }
              />
            ))}
          </List>
        </If>
      </DragScroll>

      {/* Modal dialog for importing a plugin source URL */}
      <Dialog
        testID="settings-plugins-add-dialog"
        open={addDialogOpen()}
        title={s().pluginSourceAddTitle}
        icon={<Icon source={EXTENSION} size={24} color="primary" />}
        onDismiss={() => {
          if (!submitting()) addDialogOpen.set(false);
        }}
        actions={
          <View style={{ flexDirection: "row", gap: 8 }}>
            <Button
              testID="settings-plugins-dialog-cancel"
              variant="text"
              size="small"
              disabled={submitting()}
              onPress={() => addDialogOpen.set(false)}
            >
              <Text style={M3.typography("labelLarge")}>{s().pluginSourceCancel}</Text>
            </Button>
            <Button
              testID="settings-plugins-dialog-import"
              variant="filled"
              size="small"
              disabled={submitting() || draftUrl().trim().length === 0}
              onPress={() => void handleImportSource()}
            >
              <Text style={M3.typography("labelLarge")}>{s().pluginSourceImport}</Text>
            </Button>
          </View>
        }
      >
        <View style={{ gap: 10, width: "100%" }}>
          <TextField
            testID="settings-plugins-url-input"
            variant="outlined"
            size="compact"
            label={s().pluginSourceUrlLabel}
            placeholder={s().pluginSourceUrlPlaceholder}
            value={draftUrl()}
            onChange={(e) => {
              draftUrl.set(e.value);
              if (dialogError()) dialogError.set("");
            }}
          />
          <If when={dialogError() !== ""}>
            <Text
              style={{
                ...M3.typography("bodySmall"),
                color: token("m3-error"),
              }}
            >
              {dialogError()}
            </Text>
          </If>
        </View>
      </Dialog>
    </View>
  );
}

function AboutSettingsSubPage() {
  const lang = () => langSignal();
  const s = () => strings(lang());

  return (
    <View testID="settings-about-subpage" style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      <AppBar
        testID="settings-about-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={s().aboutTitle}
        navigation={
          <IconButton
            testID="settings-about-back"
            variant="text"
            size="small"
            accessibilityLabel={s().backToSettings}
            onPress={() => closeSettingsSubPage()}
          >
            <Icon source={ARROW_BACK} size={22} />
          </IconButton>
        }
      >
        <ThemeToggleButton variant="text" size="small" />
      </AppBar>
      <Divider />

      <DragScroll
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ padding: 16, gap: 16, paddingBottom: 28 }}
      >
        <List variant="segmented">
          <ListItem
            testID="settings-about-author"
            headline={s().aboutAuthor}
            trailing={
              <Text style={{ ...M3.typography("bodyMedium"), color: token("m3-on-surface-variant") }}>
                youyou-sudo
              </Text>
            }
          />
          <ListItem
            testID="settings-about-version"
            headline={s().aboutVersion}
            trailing={
              <Text
                style={{
                  ...M3.typography("bodyMedium"),
                  color: token("m3-on-surface-variant"),
                  fontVariant: ["tabular-nums"],
                }}
              >
                1.3.1
              </Text>
            }
          />
        </List>

        <View style={{ gap: 10 }}>
          <Text
            style={{
              ...M3.typography("titleSmall"),
              color: token("m3-on-surface-variant"),
            }}
          >
            {s().aboutLicensesSection}
          </Text>
          <List variant="segmented">
            {OPEN_SOURCE_DEPENDENCIES.map((dep) => (
              <ListItem
                headline={dep.name}
                supportingText={lang() === "zh" ? dep.roleZh : dep.roleEn}
                trailing={
                  <Text
                    style={{
                      ...M3.typography("labelMedium"),
                      color: token("m3-primary"),
                    }}
                  >
                    {dep.license}
                  </Text>
                }
              />
            ))}
          </List>
        </View>
      </DragScroll>
    </View>
  );
}

export function SettingsPage() {
  const showFloatingSettings = platform.os === "android";
  const slotPickerBusy = signal(false);
  const activeSubPage = () => {
    const sub = settingsSubPageSignal();
    if (sub === "floating" && !showFloatingSettings) return null;
    return sub;
  };

  const handleChooseSlotFolder = async (): Promise<void> => {
    if (slotPickerBusy()) return;
    slotPickerBusy.set(true);
    try {
      const picked = await pickSlotFolder();
      if (picked) {
        await saveSlotFolder(picked);
      }
    } finally {
      slotPickerBusy.set(false);
    }
  };

  effect(() => {
    void libraryRevisionSignal();
    void refreshStorageStats();
  });

  const storageEntrySubtitle = () => {
    const stats = storageStatsSignal();
    const s = strings(langSignal());
    if (!stats) {
      return storageStatsLoadingSignal() ? s.storageLoading : s.storageTotal;
    }
    return `${formatBytes(stats.totalBytes)} · ${s.storageSummary(stats.stickerCount, stats.categoryCount)}`;
  };

  return (
    <SubPagePushStack
      sub={activeSubPage}
      renderSub={(sub) => {
        switch (sub) {
          case "theme":
            return <ThemeSettingsSubPage />;
          case "storage":
            return <StorageSettingsSubPage />;
          case "floating":
            return <FloatingSettingsSubPage />;
          case "plugins":
            return <PluginsSettingsSubPage />;
          case "about":
            return <AboutSettingsSubPage />;
        }
      }}
      renderRoot={() => (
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

          <DragScroll
            active={() => settingsSubPageSignal() === null}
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
                <ListItem
                  testID="settings-theme-entry"
                  headline={strings(langSignal()).themeSettings}
                  supportingText={`${colorModeLabel(colorModeSignal())} · ${schemeLabel(schemeSignal())} · ${themeColorSummaryLabel()}`}
                  leading={<Icon source={PALETTE} size={22} color="primary" />}
                  trailing={<Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />}
                  interactive
                  onPress={() => openSettingsSubPage("theme")}
                />
              </List>
            </View>

            {/* Storage Overview entry -> opens StorageSettingsSubPage */}
            <View style={{ gap: 10 }}>
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).storageSection}
              </Text>
              <List variant="segmented">
                <ListItem
                  testID="settings-storage-entry"
                  headline={strings(langSignal()).storageSection}
                  supportingText={storageEntrySubtitle()}
                  leading={<Icon source={PHOTO_LIBRARY} size={22} color="primary" />}
                  trailing={<Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />}
                  interactive
                  onPress={() => openSettingsSubPage("storage")}
                />
                <ListItem
                  testID="settings-slot-folder-item"
                  headline={strings(langSignal()).slotFolderTitle}
                  supportingText={
                    formatSlotFolderDisplay(slotFolderSignal())
                    || strings(langSignal()).slotFolderUnset
                  }
                  leading={<Icon source={DRIVE_FOLDER_UPLOAD} size={22} color="primary" />}
                  trailing={
                    <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                      <If when={slotFolderSignal() !== ""}>
                        <Button
                          testID="settings-slot-folder-clear"
                          variant="text"
                          size="extraSmall"
                          shape="round"
                          disabled={slotPickerBusy()}
                          onPress={() => void saveSlotFolder("")}
                        >
                          <Text style={M3.typography("labelMedium")}>
                            {strings(langSignal()).slotFolderClear}
                          </Text>
                        </Button>
                      </If>
                      <Button
                        testID="settings-slot-folder-choose"
                        variant="tonal"
                        size="extraSmall"
                        shape="round"
                        disabled={slotPickerBusy()}
                        onPress={() => void handleChooseSlotFolder()}
                      >
                        <Text style={M3.typography("labelMediumEmphasized")}>
                          {strings(langSignal()).slotFolderChoose}
                        </Text>
                      </Button>
                    </View>
                  }
                />
                <ListItem
                  testID="settings-slot-format-item"
                  headline={strings(langSignal()).slotFormatTitle}
                  supportingText={slotFormatDescription(slotSaveFormatSignal())}
                  leading={<Icon source={TUNE} size={22} color="primary" />}
                  trailing={
                    <Menu
                      testID="settings-slot-format-menu"
                      presentation="popover"
                      placement="bottom"
                      align="end"
                      trigger={
                        <Button
                          testID="settings-slot-format-trigger"
                          variant="tonal"
                          size="extraSmall"
                          shape="round"
                          trailingIcon={<Icon source={ARROW_DROP_DOWN} size={16} />}
                        >
                          <Text style={M3.typography("labelMediumEmphasized")}>
                            {slotFormatLabel(slotSaveFormatSignal())}
                          </Text>
                        </Button>
                      }
                    >
                      {SLOT_FORMAT_OPTIONS.map((opt) => (
                        <MenuItem
                          testID={"settings-slot-format-opt-" + opt.value}
                          label={opt.label}
                          checked={slotSaveFormatSignal() === opt.value}
                          leadingIcon={
                            slotSaveFormatSignal() === opt.value
                              ? <Icon source={CHECK} size={18} color="primary" />
                              : undefined
                          }
                          onSelect={() => void saveSlotSaveFormat(opt.value)}
                        />
                      ))}
                    </Menu>
                  }
                />
              </List>
            </View>

            {/* Floating Window entry (Android mobile only) -> opens FloatingSettingsSubPage */}
            <If when={showFloatingSettings}>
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
                    testID="settings-floating-entry"
                    headline={strings(langSignal()).floatingSection}
                    supportingText={strings(langSignal()).floatingEntryDesc}
                    leading={<Icon source={PICTURE_IN_PICTURE_MOBILE} size={22} color="primary" />}
                    trailing={<Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />}
                    interactive
                    onPress={() => openSettingsSubPage("floating")}
                  />
                </List>
              </View>
            </If>

            {/* Plugins sources entry -> opens PluginsSettingsSubPage */}
            <View style={{ gap: 10 }}>
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).pluginsSettingsTitle}
              </Text>
              <List variant="segmented">
                <ListItem
                  testID="settings-plugins-entry"
                  headline={strings(langSignal()).pluginsSettingsTitle}
                  supportingText={strings(langSignal()).pluginsSettingsDesc}
                  leading={<Icon source={EXTENSION} size={22} color="primary" />}
                  trailing={<Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />}
                  interactive
                  onPress={() => openSettingsSubPage("plugins")}
                />
              </List>
            </View>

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
                  testID="settings-about-entry"
                  headline="moemo v1.3.1"
                  supportingText={strings(langSignal()).aboutDesc}
                  leading={<Icon source={INFO} size={22} color="onSurfaceVariant" />}
                  trailing={<Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />}
                  interactive
                  onPress={() => openSettingsSubPage("about")}
                />
              </List>
            </View>
          </DragScroll>
        </View>
      )}
    />
  );
}

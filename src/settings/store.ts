// SQLite-backed settings persistence & cross-surface (main app <-> floating overlay) sync.

import { colorScheme, platform, setColorScheme, setFontScale, signal } from "nsh";
import type { SchemeVariant } from "nsh-m3";
import { Overlay } from "moemo-overlay";
import { metricsEnabled, setMetricsEnabled } from "../debug/performance";
import { MAX_ZOOM_LEVEL, MIN_ZOOM_LEVEL } from "../grid/constants";
import { engine, langSignal, setPrimaryZoomSettledListener } from "../grid/engine";
import type { Lang } from "../i18n";
import { refreshMediaLibrary } from "../library/store";
import {
  clampFloatingRadius,
  clampFloatingSize,
  floatingIconSignal,
  floatingRadiusSignal,
  floatingSizeSignal,
  refreshFloatingRunning,
} from "../overlay/floating";
import {
  activeTabSignal,
  customSeedColorSignal,
  schemeSignal,
  seedColorSignal,
} from "../ui/state";

export const KEY_LANG = "lang";
export const KEY_SCHEME = "scheme";
export const KEY_SEED_COLOR = "seed_color";
export const KEY_CUSTOM_SEED_COLOR = "custom_seed_color";
export const KEY_COLOR_MODE = "color_mode";
export const KEY_FLOATING_SIZE = "floating_size";
export const KEY_FLOATING_RADIUS = "floating_radius";
export const KEY_FLOATING_ICON = "floating_icon";
export const KEY_FLOATING_CLOSE_ON_OUTSIDE = "floating_close_on_outside";
export const KEY_FLOATING_AUTO_SNAP_EDGE = "floating_auto_snap_edge";
export const KEY_FLOATING_AUTO_HALF_HIDE = "floating_auto_half_hide";
export const KEY_PERF_OVERLAY = "perf_overlay";
export const KEY_SYNC_COLUMNS = "sync_columns";
export const KEY_MAIN_ZOOM_LEVEL = "main_zoom_level";
export const KEY_OVERLAY_ZOOM_LEVEL = "overlay_zoom_level";
export const KEY_LIBRARY_REV = "library_rev";
export const KEY_SLOT_FOLDER = "slot_folder";
export const KEY_SLOT_SAVE_FORMAT = "slot_save_format";
export const KEY_TAB_ANIMATION = "tab_animation";
export const KEY_FONT_SCALE_MODE = "font_scale_mode";
export const KEY_FONT_SCALE_VALUE = "font_scale_value";

export type ColorMode = "system" | "light" | "dark";
export type SlotSaveFormat = "gif" | "png" | "jpeg" | "webp";
export type TabAnimation = "slide" | "fade";
export type FontScaleMode = "system" | "custom";

export const FONT_SCALE_MIN = 0.8;
export const FONT_SCALE_MAX = 1.4;
export const FONT_SCALE_STEP = 0.05;
export const FONT_SCALE_DEFAULT = 1.0;

export function clampFontScale(raw: number): number {
  if (!Number.isFinite(raw)) return FONT_SCALE_DEFAULT;
  const clamped = Math.min(FONT_SCALE_MAX, Math.max(FONT_SCALE_MIN, raw));
  return Math.round(clamped * 100) / 100;
}

const VALID_SLOT_SAVE_FORMATS: ReadonlySet<string> = new Set([
  "gif",
  "png",
  "jpeg",
  "webp",
]);

const VALID_SCHEMES: ReadonlySet<string> = new Set([
  "vibrant",
  "expressive",
  "fidelity",
  "tonalSpot",
  "neutral",
]);

function normalizeHexColor(raw: string | undefined): string | null {
  if (!raw) return null;
  const trimmed = raw.trim();
  if (/^#[0-9a-fA-F]{6}$/.test(trimmed)) {
    return trimmed.toUpperCase();
  }
  if (/^[0-9a-fA-F]{6}$/.test(trimmed)) {
    return ("#" + trimmed).toUpperCase();
  }
  return null;
}

/** Preferred theme mode synced between the main app and the floating window. */
export const colorModeSignal = signal<ColorMode>("system");
/** Whether tapping outside the floating panel closes it. */
export const floatingCloseOnOutsideSignal = signal<boolean>(true);
/** Whether releasing the floating ball automatically snaps it to the nearest screen edge. */
export const floatingAutoSnapEdgeSignal = signal<boolean>(true);
/** Whether the floating ball automatically slides halfway off the screen edge after idle. */
export const floatingAutoHalfHideSignal = signal<boolean>(true);
/** Whether grid column count is synchronized between the main app and the floating window. */
export const syncColumnsSignal = signal<boolean>(true);
/** Selected base folder whose `slot/` subfolder receives single-slot images tapped in the floating window. */
export const slotFolderSignal = signal<string>("");
/** Output image format used when tapping a sticker in the floating window to save into `slot/`. */
export const slotSaveFormatSignal = signal<SlotSaveFormat>("gif");
/** Tab transition animation style ("slide" or "fade"). */
export const tabAnimationSignal = signal<TabAnimation>("slide");
/** Text scaling mode ("system" follows OS font scale, "custom" applies `customFontScaleSignal`). */
export const fontScaleModeSignal = signal<FontScaleMode>("system");
/** Custom text scale multiplier (0.80–1.40) used when `fontScaleModeSignal() === "custom"`. */
export const customFontScaleSignal = signal<number>(FONT_SCALE_DEFAULT);
/** Becomes true after the initial SQLite settings hydration finishes. */
export const settingsReadySignal = signal<boolean>(false);

let applyingFromDb = false;
let initializedSurface: boolean | null = null;
let lastAppliedColorMode: ColorMode | null = null;
let appliedOsColorMode: ColorMode | null = null;
let appliedOsFontScale: number | "system" | null = null;
let lastSeenDbVersion = -1;
let lastSeenLibraryRev = "";
let versionCheckInFlight = false;
let localWritesInFlight = 0;
const lastLocalWrites = new Map<string, { value: string; at: number }>();

export function isApplyingSettingsFromDb(): boolean {
  return applyingFromDb;
}

function applyNativeFontScale(mode: FontScaleMode, customScale: number): void {
  const target: number | "system" = mode === "system" ? "system" : clampFontScale(customScale);
  if (appliedOsFontScale === target) return;
  appliedOsFontScale = target;
  try {
    setFontScale(target);
  } catch {
    // Ignore in headless/test runtimes if unavailable.
  }
}

function clampZoomLevel(raw: string | undefined): number | null {
  if (raw === undefined || raw === "") return null;
  const n = Math.round(Number(raw));
  if (!Number.isFinite(n)) return null;
  return Math.min(MAX_ZOOM_LEVEL, Math.max(MIN_ZOOM_LEVEL, n));
}

async function readDbVersion(): Promise<number> {
  try {
    return await Overlay.settingsVersion();
  } catch {
    return -1;
  }
}

async function readAllFromDb(): Promise<Record<string, string>> {
  try {
    const raw = await Overlay.settingsGetAll();
    if (!raw) return {};
    const parsed: unknown = JSON.parse(raw);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      const out: Record<string, string> = {};
      for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
        if (typeof v === "string") out[k] = v;
      }
      return out;
    }
  } catch {
    // Ignore errors in headless/test runtimes where native SQLite is unavailable.
  }
  return {};
}

export async function persistSetting(key: string, value: string): Promise<void> {
  lastLocalWrites.set(key, { value, at: Date.now() });
  localWritesInFlight++;
  try {
    await Overlay.settingsSet(key, value);
    const ver = await readDbVersion();
    if (ver >= 0) {
      lastSeenDbVersion = ver;
    }
  } catch {
    // Ignore errors in headless/test runtimes.
  } finally {
    localWritesInFlight = Math.max(0, localWritesInFlight - 1);
  }
}

function applyRecord(
  record: Record<string, string>,
  isOverlay: boolean,
  animateZoom = false,
): boolean {
  let hasFloatingStored = false;
  applyingFromDb = true;
  try {
    const nextLang = record[KEY_LANG];
    if ((nextLang === "zh" || nextLang === "en") && langSignal() !== nextLang) {
      langSignal.set(nextLang);
      engine.refreshChrome();
    }
    const nextScheme = record[KEY_SCHEME];
    if (nextScheme && VALID_SCHEMES.has(nextScheme) && schemeSignal() !== nextScheme) {
      schemeSignal.set(nextScheme as SchemeVariant);
    }
    if (record[KEY_SEED_COLOR] !== undefined) {
      const nextSeed = normalizeHexColor(record[KEY_SEED_COLOR]);
      if (seedColorSignal() !== nextSeed) {
        seedColorSignal.set(nextSeed);
      }
    }
    const nextCustomSeed = normalizeHexColor(record[KEY_CUSTOM_SEED_COLOR]);
    if (nextCustomSeed && customSeedColorSignal() !== nextCustomSeed) {
      customSeedColorSignal.set(nextCustomSeed);
    }
    const nextMode = record[KEY_COLOR_MODE];
    if (nextMode === "system" || nextMode === "light" || nextMode === "dark") {
      lastAppliedColorMode = nextMode;
      if (colorModeSignal() !== nextMode) {
        colorModeSignal.set(nextMode);
      }
      if (nextMode === "system") {
        if (appliedOsColorMode !== "system") {
          appliedOsColorMode = "system";
          setColorScheme("system");
        }
      } else if (appliedOsColorMode !== nextMode || colorScheme() !== nextMode) {
        appliedOsColorMode = nextMode;
        setColorScheme(nextMode);
      }
    }
    if (record[KEY_FLOATING_SIZE] !== undefined) {
      hasFloatingStored = true;
      const sz = clampFloatingSize(Number(record[KEY_FLOATING_SIZE]));
      if (floatingSizeSignal() !== sz) floatingSizeSignal.set(sz);
    }
    if (record[KEY_FLOATING_RADIUS] !== undefined) {
      hasFloatingStored = true;
      const rad = clampFloatingRadius(Number(record[KEY_FLOATING_RADIUS]));
      if (floatingRadiusSignal() !== rad) floatingRadiusSignal.set(rad);
    }
    if (record[KEY_FLOATING_ICON] !== undefined) {
      hasFloatingStored = true;
      const icon = record[KEY_FLOATING_ICON];
      if (floatingIconSignal() !== icon) floatingIconSignal.set(icon);
    }
    if (
      record[KEY_FLOATING_CLOSE_ON_OUTSIDE] === "1"
      || record[KEY_FLOATING_CLOSE_ON_OUTSIDE] === "0"
    ) {
      const wantClose = record[KEY_FLOATING_CLOSE_ON_OUTSIDE] === "1";
      if (floatingCloseOnOutsideSignal() !== wantClose) {
        floatingCloseOnOutsideSignal.set(wantClose);
      }
    }
    if (
      record[KEY_FLOATING_AUTO_SNAP_EDGE] === "1"
      || record[KEY_FLOATING_AUTO_SNAP_EDGE] === "0"
    ) {
      const wantSnap = record[KEY_FLOATING_AUTO_SNAP_EDGE] === "1";
      if (floatingAutoSnapEdgeSignal() !== wantSnap) {
        floatingAutoSnapEdgeSignal.set(wantSnap);
      }
    }
    if (
      record[KEY_FLOATING_AUTO_HALF_HIDE] === "1"
      || record[KEY_FLOATING_AUTO_HALF_HIDE] === "0"
    ) {
      const wantHalfHide = record[KEY_FLOATING_AUTO_HALF_HIDE] === "1";
      if (floatingAutoHalfHideSignal() !== wantHalfHide) {
        floatingAutoHalfHideSignal.set(wantHalfHide);
      }
    }
    if (record[KEY_PERF_OVERLAY] === "1" || record[KEY_PERF_OVERLAY] === "0") {
      const wantPerf = record[KEY_PERF_OVERLAY] === "1";
      if (metricsEnabled() !== wantPerf) {
        setMetricsEnabled(wantPerf);
      }
    }
    if (record[KEY_SYNC_COLUMNS] === "1" || record[KEY_SYNC_COLUMNS] === "0") {
      const wantSync = record[KEY_SYNC_COLUMNS] === "1";
      if (syncColumnsSignal() !== wantSync) {
        syncColumnsSignal.set(wantSync);
      }
    }
    if (record[KEY_SLOT_FOLDER] !== undefined) {
      const rawSlotFolder = record[KEY_SLOT_FOLDER].trim();
      const nextSlotFolder =
        platform.os === "android" && rawSlotFolder.includes("/cache/nsh-picked-")
          ? ""
          : rawSlotFolder;
      if (slotFolderSignal() !== nextSlotFolder) {
        slotFolderSignal.set(nextSlotFolder);
      }
    }
    const rawSlotFormat = record[KEY_SLOT_SAVE_FORMAT]?.trim().toLowerCase();
    if (rawSlotFormat && VALID_SLOT_SAVE_FORMATS.has(rawSlotFormat)) {
      if (slotSaveFormatSignal() !== rawSlotFormat) {
        slotSaveFormatSignal.set(rawSlotFormat as SlotSaveFormat);
      }
    }
    const rawTabAnim = record[KEY_TAB_ANIMATION]?.trim().toLowerCase();
    if ((rawTabAnim === "slide" || rawTabAnim === "fade") && tabAnimationSignal() !== rawTabAnim) {
      tabAnimationSignal.set(rawTabAnim);
    }
    let fontScaleTouched = false;
    if (record[KEY_FONT_SCALE_VALUE] !== undefined && record[KEY_FONT_SCALE_VALUE] !== "") {
      const nextScale = clampFontScale(Number(record[KEY_FONT_SCALE_VALUE]));
      if (customFontScaleSignal() !== nextScale) {
        customFontScaleSignal.set(nextScale);
      }
      fontScaleTouched = true;
    }
    const rawFontMode = record[KEY_FONT_SCALE_MODE]?.trim().toLowerCase();
    if (rawFontMode === "system" || rawFontMode === "custom") {
      if (fontScaleModeSignal() !== rawFontMode) {
        fontScaleModeSignal.set(rawFontMode);
      }
      fontScaleTouched = true;
    }
    if (fontScaleTouched) {
      applyNativeFontScale(fontScaleModeSignal(), customFontScaleSignal());
    }
    const syncCols = syncColumnsSignal();
    const levelKey = syncCols
      ? KEY_MAIN_ZOOM_LEVEL
      : isOverlay
        ? KEY_OVERLAY_ZOOM_LEVEL
        : KEY_MAIN_ZOOM_LEVEL;
    const restoredLevel = clampZoomLevel(record[levelKey]);
    if (restoredLevel !== null) {
      const shouldAnimate = animateZoom && (isOverlay || activeTabSignal() === "home");
      engine.setZoomLevel(restoredLevel, { animate: shouldAnimate });
    }
    const nextLibRev = record[KEY_LIBRARY_REV];
    if (nextLibRev !== undefined && nextLibRev !== lastSeenLibraryRev) {
      const shouldReloadLibrary = lastSeenLibraryRev !== "" || settingsReadySignal();
      lastSeenLibraryRev = nextLibRev;
      if (shouldReloadLibrary) {
        void refreshMediaLibrary();
      }
    }
  } finally {
    applyingFromDb = false;
  }
  return hasFloatingStored;
}

/** Hydrates all persisted settings from the app-directory SQLite database. */
export async function initAppSettings(isOverlay: boolean): Promise<void> {
  if (initializedSurface === isOverlay) return;
  initializedSurface = isOverlay;

  setPrimaryZoomSettledListener((level) => {
    if (applyingFromDb || !settingsReadySignal()) return;
    void saveGridZoomLevel(level, isOverlay);
  });

  const [record, ver] = await Promise.all([readAllFromDb(), readDbVersion()]);
  lastSeenDbVersion = ver;
  const hasFloatingStored = applyRecord(record, isOverlay, false);
  settingsReadySignal.set(true);

  if (!isOverlay) {
    await refreshFloatingRunning();
    if (platform.os === "android" && hasFloatingStored) {
      try {
        await Overlay.configure(
          floatingSizeSignal(),
          floatingRadiusSignal(),
          floatingIconSignal(),
        );
      } catch {
        // Ignore if native overlay service is unavailable.
      }
    }
  }
}

/** Reloads persisted settings from SQLite (called when main app resumes). */
export async function reloadAppSettings(
  isOverlay: boolean,
  animateZoom = false,
): Promise<void> {
  if (localWritesInFlight > 0) return;
  const [record, ver] = await Promise.all([readAllFromDb(), readDbVersion()]);
  if (localWritesInFlight > 0) return;
  lastSeenDbVersion = ver;
  applyRecord(record, isOverlay, animateZoom);
}

/** Lightweight zero-I/O check: reloads SQLite only when another surface incremented the revision. */
export async function pollSettingsVersionIfChanged(
  isOverlay: boolean,
  animateZoom = true,
): Promise<void> {
  if (
    versionCheckInFlight
    || localWritesInFlight > 0
    || !settingsReadySignal()
    || engine.isInteracting()
  ) {
    return;
  }
  versionCheckInFlight = true;
  try {
    const ver = await readDbVersion();
    if (localWritesInFlight > 0 || engine.isInteracting()) return;
    if (ver >= 0 && ver !== lastSeenDbVersion) {
      lastSeenDbVersion = ver;
      const record = await readAllFromDb();
      if (localWritesInFlight > 0) return;
      applyRecord(record, isOverlay, animateZoom);
    }
  } finally {
    versionCheckInFlight = false;
  }
}

/** Handles a live `settings_changed` push from Android's `FloatingService`. */
export function applyPushedSetting(key: string, value: string, isOverlay: boolean): void {
  const recent = lastLocalWrites.get(key);
  if (recent && recent.value === value && Date.now() - recent.at < 1200) {
    return;
  }
  if (key === KEY_SYNC_COLUMNS && value === "1") {
    void reloadAppSettings(isOverlay, true);
    return;
  }
  applyRecord({ [key]: value }, isOverlay, true);
}

export async function saveLang(lang: Lang): Promise<void> {
  langSignal.set(lang);
  engine.refreshChrome();
  await persistSetting(KEY_LANG, lang);
}

export async function saveScheme(scheme: SchemeVariant): Promise<void> {
  schemeSignal.set(scheme);
  await persistSetting(KEY_SCHEME, scheme);
}

export async function saveSeedColor(hex: string | null): Promise<void> {
  const normalized = hex === null ? null : normalizeHexColor(hex);
  seedColorSignal.set(normalized);
  await persistSetting(KEY_SEED_COLOR, normalized ?? "");
}

export async function saveCustomSeedColor(hex: string): Promise<void> {
  const normalized = normalizeHexColor(hex);
  if (!normalized) return;
  customSeedColorSignal.set(normalized);
  seedColorSignal.set(normalized);
  await persistSetting(KEY_CUSTOM_SEED_COLOR, normalized);
  await persistSetting(KEY_SEED_COLOR, normalized);
}

export async function saveColorMode(
  mode: ColorMode,
  applyToSurface = true,
): Promise<void> {
  const changed = lastAppliedColorMode !== mode || colorModeSignal() !== mode;
  lastAppliedColorMode = mode;
  if (colorModeSignal() !== mode) {
    colorModeSignal.set(mode);
  }
  if (applyToSurface) {
    if (mode === "system") {
      if (appliedOsColorMode !== "system") {
        appliedOsColorMode = "system";
        setColorScheme("system");
      }
    } else if (appliedOsColorMode !== mode || colorScheme() !== mode) {
      appliedOsColorMode = mode;
      setColorScheme(mode);
    }
  } else {
    appliedOsColorMode = mode;
  }
  if (!changed) return;
  await persistSetting(KEY_COLOR_MODE, mode);
}

export async function saveFloatingCloseOnOutside(enabled: boolean): Promise<void> {
  floatingCloseOnOutsideSignal.set(enabled);
  await persistSetting(KEY_FLOATING_CLOSE_ON_OUTSIDE, enabled ? "1" : "0");
}

export async function saveFloatingAutoSnapEdge(enabled: boolean): Promise<void> {
  floatingAutoSnapEdgeSignal.set(enabled);
  await persistSetting(KEY_FLOATING_AUTO_SNAP_EDGE, enabled ? "1" : "0");
}

export async function saveFloatingAutoHalfHide(enabled: boolean): Promise<void> {
  floatingAutoHalfHideSignal.set(enabled);
  await persistSetting(KEY_FLOATING_AUTO_HALF_HIDE, enabled ? "1" : "0");
}

export async function savePerfOverlay(enabled: boolean): Promise<void> {
  setMetricsEnabled(enabled);
  await persistSetting(KEY_PERF_OVERLAY, enabled ? "1" : "0");
}

export async function saveSyncColumns(enabled: boolean): Promise<void> {
  syncColumnsSignal.set(enabled);
  await persistSetting(KEY_SYNC_COLUMNS, enabled ? "1" : "0");
  if (enabled) {
    const level = Math.min(
      MAX_ZOOM_LEVEL,
      Math.max(MIN_ZOOM_LEVEL, Math.round(engine.state.z)),
    );
    await persistSetting(KEY_MAIN_ZOOM_LEVEL, String(level));
  }
}

export async function saveGridZoomLevel(level: number, isOverlay: boolean): Promise<void> {
  const clamped = Math.min(MAX_ZOOM_LEVEL, Math.max(MIN_ZOOM_LEVEL, Math.round(level)));
  const key = syncColumnsSignal()
    ? KEY_MAIN_ZOOM_LEVEL
    : isOverlay
      ? KEY_OVERLAY_ZOOM_LEVEL
      : KEY_MAIN_ZOOM_LEVEL;
  await persistSetting(key, String(clamped));
}

export async function saveSlotFolder(folderPath: string): Promise<void> {
  const normalized = folderPath.trim();
  slotFolderSignal.set(normalized);
  await persistSetting(KEY_SLOT_FOLDER, normalized);
}

export async function saveSlotSaveFormat(format: SlotSaveFormat): Promise<void> {
  if (!VALID_SLOT_SAVE_FORMATS.has(format)) return;
  slotSaveFormatSignal.set(format);
  await persistSetting(KEY_SLOT_SAVE_FORMAT, format);
}

export async function saveTabAnimation(mode: TabAnimation): Promise<void> {
  if (mode !== "slide" && mode !== "fade") return;
  tabAnimationSignal.set(mode);
  await persistSetting(KEY_TAB_ANIMATION, mode);
}

export function previewCustomFontScale(scale: number): void {
  const clamped = clampFontScale(scale);
  if (customFontScaleSignal() !== clamped) {
    customFontScaleSignal.set(clamped);
  }
  if (fontScaleModeSignal() === "custom") {
    applyNativeFontScale("custom", clamped);
  }
}

export async function saveFontScaleMode(mode: FontScaleMode): Promise<void> {
  if (mode !== "system" && mode !== "custom") return;
  fontScaleModeSignal.set(mode);
  applyNativeFontScale(mode, customFontScaleSignal());
  await persistSetting(KEY_FONT_SCALE_MODE, mode);
}

export async function saveCustomFontScale(scale: number): Promise<void> {
  const clamped = clampFontScale(scale);
  customFontScaleSignal.set(clamped);
  if (fontScaleModeSignal() !== "custom") {
    fontScaleModeSignal.set("custom");
    await persistSetting(KEY_FONT_SCALE_MODE, "custom");
  }
  applyNativeFontScale("custom", clamped);
  await persistSetting(KEY_FONT_SCALE_VALUE, clamped.toFixed(2));
}

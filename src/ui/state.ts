// Shared UI navigation, category strip, search, and Material 3 theme scheme state.

import { accentColor, host, signal } from "nsh";
import type { SchemeVariant } from "nsh-m3";
import { DAY_SIZE } from "../grid/constants";
import type { ImageSrc } from "../grid/photos";
import { strings, type Lang } from "../i18n";

/** Whether this NSH runtime instance is mounted inside the Android floating overlay panel. */
export function isOverlaySurface(): boolean {
  return host.params.surface === "overlay";
}

/** Whether this NSH runtime instance is mounted inside the Android floating share-plugin window. */
export function isSharePluginSurface(): boolean {
  return host.params.surface === "share_plugin";
}

/** Whether this NSH runtime instance is mounted inside the Android borderless share-images category picker. */
export function isShareImagesSurface(): boolean {
  return host.params.surface === "share_images";
}

export type TabId = "home" | "categories" | "rules" | "plugins" | "settings";
export type SettingsSubPage = "theme" | "storage" | "floating" | "plugins" | "about";
export interface PluginSubPageTarget {
  pluginId: string;
  payload: import("../plugins/types").PluginLaunchPayload | null;
}
export type CategoryId = number | string;
export type CategoryFilter = "favorites" | "recent" | "all" | CategoryId;

export interface QuickViewPin {
  mode: "favorites" | "recent";
  /** Set once the jumpToIndex/jumpToDate frame settles; any later dateIndex change releases the pin. */
  landedDateIndex: number | null;
  originDateIndex: number;
}

export interface CategoryItem {
  id: CategoryId;
  thumbIndex: number;
  /** Optional dynamic WebP thumbnail path (for imported categories & Uncategorized). */
  thumbSrc?: ImageSrc;
  dayIndex: number;
  /** Exact first record index in `photos[]` for this category slice. */
  startIndex: number;
  count: number;
  labelZh: string;
  labelEn: string;
  isImported?: boolean;
}

export interface CategoryDetailTarget {
  id: string;
  titleZh: string;
  titleEn: string;
  startIndex: number;
  count: number;
  /** Optional non-contiguous global photo indices (used for independent Favorites / Recent views). */
  customIndices?: readonly number[];
}

/** Default bundled category strip & album definitions backed by bundled thumbnail assets. */
export const BUNDLED_CATEGORIES: readonly CategoryItem[] = [
  { id: 0, thumbIndex: 0, dayIndex: 0, startIndex: 0 * DAY_SIZE, count: 144, labelZh: "日常精选", labelEn: "Daily Picks" },
  { id: 1, thumbIndex: 2, dayIndex: 6, startIndex: 6 * DAY_SIZE, count: 126, labelZh: "情绪反应", labelEn: "Reactions" },
  { id: 2, thumbIndex: 5, dayIndex: 12, startIndex: 12 * DAY_SIZE, count: 108, labelZh: "摸鱼划水", labelEn: "Slacking" },
  { id: 3, thumbIndex: 8, dayIndex: 18, startIndex: 18 * DAY_SIZE, count: 90, labelZh: "贴贴互动", labelEn: "Cute & Cozy" },
  { id: 4, thumbIndex: 12, dayIndex: 24, startIndex: 24 * DAY_SIZE, count: 108, labelZh: "熬夜状态", labelEn: "Late Night" },
  { id: 5, thumbIndex: 16, dayIndex: 30, startIndex: 30 * DAY_SIZE, count: 90, labelZh: "震惊吐槽", labelEn: "Surprised" },
  { id: 6, thumbIndex: 20, dayIndex: 36, startIndex: 36 * DAY_SIZE, count: 108, labelZh: "次元收藏", labelEn: "Collection" },
  { id: 7, thumbIndex: 24, dayIndex: 42, startIndex: 42 * DAY_SIZE, count: 90, labelZh: "归档相册", labelEn: "Archive" },
];

/** Backwards-compatible alias for bundled categories. */
export const CATEGORIES: readonly CategoryItem[] = BUNDLED_CATEGORIES;

/** Reactive category list (Uncategorized + user-imported folders/archives). */
export const categoriesSignal = signal<readonly CategoryItem[]>([]);
/** Total number of imported stickers prepended to the Home wall. */
export const importedTotalCountSignal = signal<number>(0);

export const activeTabSignal = signal<TabId>("home");
export const activeCategorySignal = signal<CategoryFilter>("all");
/** Standalone category detail sub-page opened from the Categories tab (independent of Home). */
export const categoryDetailSignal = signal<CategoryDetailTarget | null>(null);
/** Standalone plugin sub-page opened from the Plugins tab or routed from a shared link. */
export const pluginSubPageSignal = signal<PluginSubPageTarget | null>(null);
/** Standalone settings sub-page opened from the Settings tab (e.g. floating window settings). */
export const settingsSubPageSignal = signal<SettingsSubPage | null>(null);
/** Transient pin set when the user taps Favorites or Recent; automatically clears as soon as the wall scrolls away. */
export const quickViewPinSignal = signal<QuickViewPin | null>(null);
export const searchQuerySignal = signal<string>("");
export const searchOpenSignal = signal<boolean>(false);
export const addSheetOpenSignal = signal<boolean>(false);
export const schemeSignal = signal<SchemeVariant>("vibrant");
/** User-selected seed color (`null` = follow system wallpaper accent color). */
export const seedColorSignal = signal<string | null>(null);
/** Last custom hex color chosen in the custom color picker dialog. */
export const customSeedColorSignal = signal<string>("#FF4D8D");

/** Resolves the active Material 3 theme seed color (user choice or system wallpaper accent). */
export function effectiveSeedColor(): string | null {
  return seedColorSignal() ?? accentColor();
}

/** Resolves the thumbnail image source for a category item, if any. */
export function categoryThumbSrc(cat: CategoryItem): ImageSrc | undefined {
  return cat.thumbSrc;
}

/** Map a global wall record index (`0 .. photos.length - 1`) to its owning category album. */
export function categoryForRecord(recordIndex: number): CategoryItem | null {
  const list = categoriesSignal();
  if (list.length === 0) return null;
  let fallback = list[0];
  for (let i = 0; i < list.length; i++) {
    const cat = list[i];
    if (cat.count <= 0) continue;
    if (fallback.count <= 0) fallback = cat;
    if (recordIndex >= cat.startIndex && recordIndex < cat.startIndex + cat.count) {
      return cat;
    }
    if (recordIndex >= cat.startIndex) {
      fallback = cat;
    }
  }
  return fallback;
}

/** Map a grid day group index to its corresponding category album. */
export function categoryForDay(dayIndex: number): CategoryItem | null {
  return categoryForRecord(dayIndex * DAY_SIZE);
}

/** Localized display name of a category album. */
export function categoryLabel(cat: CategoryItem, lang: Lang): string {
  if (cat.id === "uncategorized") {
    return strings(lang).uncategorizedAlbum;
  }
  return lang === "zh" ? cat.labelZh : cat.labelEn;
}

/** Activate a quick view (Favorites / Recent / All) and configure its transient scroll pin. */
export function selectQuickView(
  mode: "favorites" | "recent" | "all",
  targetRecordIndex: number,
  currentDateIndex: number,
): void {
  activeCategorySignal.set(mode);
  if (mode === "favorites" || mode === "recent") {
    const alreadyThere =
      Math.floor(currentDateIndex / DAY_SIZE) === Math.floor(targetRecordIndex / DAY_SIZE);
    quickViewPinSignal.set({
      mode,
      landedDateIndex: alreadyThere ? currentDateIndex : null,
      originDateIndex: currentDateIndex,
    });
  } else {
    quickViewPinSignal.set(null);
  }
}

/** Select a category album explicitly, clearing any Favorites/Recent pin. */
export function selectCategory(catId: CategoryId): void {
  quickViewPinSignal.set(null);
  activeCategorySignal.set(catId);
}

/** Sync the transient quick-view pin against the latest scrolled dateIndex. */
export function syncQuickViewOnScroll(dateIndex: number): void {
  const pin = quickViewPinSignal();
  if (pin === null) return;
  if (pin.landedDateIndex === null) {
    if (dateIndex !== pin.originDateIndex) {
      quickViewPinSignal.set({ ...pin, landedDateIndex: dateIndex });
    }
    return;
  }
  if (dateIndex !== pin.landedDateIndex) {
    quickViewPinSignal.set(null);
  }
}

/** Resolve the live active selection from the current anchor record index. */
export function resolvedSelectionForRecord(recordIndex: number): "favorites" | "recent" | "all" | CategoryId {
  const pin = quickViewPinSignal();
  if (pin !== null) {
    return pin.mode;
  }
  return categoryForRecord(recordIndex)?.id ?? "all";
}

/** Backwards-compatible day-group wrapper around `resolvedSelectionForRecord`. */
export function resolvedSelection(dayIndex: number): "favorites" | "recent" | CategoryId {
  return resolvedSelectionForRecord(dayIndex * DAY_SIZE);
}

/** Open a standalone category detail sub-page inside the Categories tab. */
export function openCategoryDetail(target: CategoryDetailTarget): void {
  categoryDetailSignal.set(target);
}

/** Close the category detail sub-page and return to the Categories list. */
export function closeCategoryDetail(): void {
  categoryDetailSignal.set(null);
}

/** Open a standalone settings sub-page inside the Settings tab. */
export function openSettingsSubPage(page: SettingsSubPage): void {
  settingsSubPageSignal.set(page);
}

/** Close the active settings sub-page and return to the main Settings page. */
export function closeSettingsSubPage(): void {
  settingsSubPageSignal.set(null);
}

/** Open a standalone plugin sub-page inside the Plugins tab (optionally carrying a share payload). */
export function openPluginSubPage(
  pluginId: string,
  payload: import("../plugins/types").PluginLaunchPayload | null = null,
): void {
  pluginSubPageSignal.set({ pluginId, payload });
}

/** Close the active plugin sub-page and return to the installed plugins list. */
export function closePluginSubPage(): void {
  pluginSubPageSignal.set(null);
}

/** Display name for the floating HUD pill on the Home grid from exact record index. */
export function currentCategoryLabelForRecord(recordIndex: number, lang: Lang): string {
  const active = resolvedSelectionForRecord(recordIndex);
  if (active === "favorites") return strings(lang).quickFavorites;
  if (active === "recent") return strings(lang).quickRecent;
  const cat = categoryForRecord(recordIndex);
  return cat ? categoryLabel(cat, lang) : strings(lang).quickAll;
}

/** Backwards-compatible day-group wrapper around `currentCategoryLabelForRecord`. */
export function currentCategoryLabel(dayIndex: number, lang: Lang): string {
  return currentCategoryLabelForRecord(dayIndex * DAY_SIZE, lang);
}

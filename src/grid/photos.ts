// The 28 bundled photographs (4 quality tiers), ready bitmask, fallback chain,
// epoch-guarded center-first decode queue, and ref-counted hysteresis LRU cache.

import { Image, signal, type ImageAsset, type PixelSize } from "nsh";
import { COUNT, DAY_SIZE, clamp, mod } from "./constants";
import { resetFrameCaches } from "./frame";
import { resetGridStyleCaches } from "./Grid";

export type ImageSrc = ImageAsset | string;

export interface ImportedStickerInput {
  id: string;
  title: string;
  originalFilename: string;
  originalPath: string;
  gifPath: string | null;
  webpL: string;
  webpM: string;
  webpS: string;
  webpXs: string;
  animM?: string | null;
  animXs?: string | null;
  mimeType: string;
  fileExt: string;
  fileSize: number;
  width: number;
  height: number;
  isAnimated: boolean;
  frameCount: number;
  durationMs: number;
  sha256?: string;
  categoryId: string | null;
  categoryName: string;
  isFavorite: boolean;
  createdAt: number;
}

import photo00 from "../../assets/photos/photo-00.jpg";
import photo02 from "../../assets/photos/photo-02.jpg";
import photo03 from "../../assets/photos/photo-03.jpg";
import photo04 from "../../assets/photos/photo-04.jpg";
import photo05 from "../../assets/photos/photo-05.jpg";
import photo06 from "../../assets/photos/photo-06.jpg";
import photo07 from "../../assets/photos/photo-07.jpg";
import photo08 from "../../assets/photos/photo-08.jpg";
import photo09 from "../../assets/photos/photo-09.jpg";
import photo11 from "../../assets/photos/photo-11.jpg";
import photo12 from "../../assets/photos/photo-12.jpg";
import photo13 from "../../assets/photos/photo-13.jpg";
import photo15 from "../../assets/photos/photo-15.jpg";
import photo16 from "../../assets/photos/photo-16.jpg";
import photo17 from "../../assets/photos/photo-17.jpg";
import photo18 from "../../assets/photos/photo-18.jpg";
import photo19 from "../../assets/photos/photo-19.jpg";
import photo20 from "../../assets/photos/photo-20.jpg";
import photo21 from "../../assets/photos/photo-21.jpg";
import photo22 from "../../assets/photos/photo-22.jpg";
import photo23 from "../../assets/photos/photo-23.jpg";
import photo24 from "../../assets/photos/photo-24.jpg";
import photo25 from "../../assets/photos/photo-25.jpg";
import photo26 from "../../assets/photos/photo-26.jpg";
import photo27 from "../../assets/photos/photo-27.jpg";
import photo29 from "../../assets/photos/photo-29.jpg";
import photo30 from "../../assets/photos/photo-30.jpg";
import photo31 from "../../assets/photos/photo-31.jpg";

import m00 from "../../assets/photos/thumbs/m/photo-00.webp";
import m02 from "../../assets/photos/thumbs/m/photo-02.webp";
import m03 from "../../assets/photos/thumbs/m/photo-03.webp";
import m04 from "../../assets/photos/thumbs/m/photo-04.webp";
import m05 from "../../assets/photos/thumbs/m/photo-05.webp";
import m06 from "../../assets/photos/thumbs/m/photo-06.webp";
import m07 from "../../assets/photos/thumbs/m/photo-07.webp";
import m08 from "../../assets/photos/thumbs/m/photo-08.webp";
import m09 from "../../assets/photos/thumbs/m/photo-09.webp";
import m11 from "../../assets/photos/thumbs/m/photo-11.webp";
import m12 from "../../assets/photos/thumbs/m/photo-12.webp";
import m13 from "../../assets/photos/thumbs/m/photo-13.webp";
import m15 from "../../assets/photos/thumbs/m/photo-15.webp";
import m16 from "../../assets/photos/thumbs/m/photo-16.webp";
import m17 from "../../assets/photos/thumbs/m/photo-17.webp";
import m18 from "../../assets/photos/thumbs/m/photo-18.webp";
import m19 from "../../assets/photos/thumbs/m/photo-19.webp";
import m20 from "../../assets/photos/thumbs/m/photo-20.webp";
import m21 from "../../assets/photos/thumbs/m/photo-21.webp";
import m22 from "../../assets/photos/thumbs/m/photo-22.webp";
import m23 from "../../assets/photos/thumbs/m/photo-23.webp";
import m24 from "../../assets/photos/thumbs/m/photo-24.webp";
import m25 from "../../assets/photos/thumbs/m/photo-25.webp";
import m26 from "../../assets/photos/thumbs/m/photo-26.webp";
import m27 from "../../assets/photos/thumbs/m/photo-27.webp";
import m29 from "../../assets/photos/thumbs/m/photo-29.webp";
import m30 from "../../assets/photos/thumbs/m/photo-30.webp";
import m31 from "../../assets/photos/thumbs/m/photo-31.webp";

import s00 from "../../assets/photos/thumbs/s/photo-00.webp";
import s02 from "../../assets/photos/thumbs/s/photo-02.webp";
import s03 from "../../assets/photos/thumbs/s/photo-03.webp";
import s04 from "../../assets/photos/thumbs/s/photo-04.webp";
import s05 from "../../assets/photos/thumbs/s/photo-05.webp";
import s06 from "../../assets/photos/thumbs/s/photo-06.webp";
import s07 from "../../assets/photos/thumbs/s/photo-07.webp";
import s08 from "../../assets/photos/thumbs/s/photo-08.webp";
import s09 from "../../assets/photos/thumbs/s/photo-09.webp";
import s11 from "../../assets/photos/thumbs/s/photo-11.webp";
import s12 from "../../assets/photos/thumbs/s/photo-12.webp";
import s13 from "../../assets/photos/thumbs/s/photo-13.webp";
import s15 from "../../assets/photos/thumbs/s/photo-15.webp";
import s16 from "../../assets/photos/thumbs/s/photo-16.webp";
import s17 from "../../assets/photos/thumbs/s/photo-17.webp";
import s18 from "../../assets/photos/thumbs/s/photo-18.webp";
import s19 from "../../assets/photos/thumbs/s/photo-19.webp";
import s20 from "../../assets/photos/thumbs/s/photo-20.webp";
import s21 from "../../assets/photos/thumbs/s/photo-21.webp";
import s22 from "../../assets/photos/thumbs/s/photo-22.webp";
import s23 from "../../assets/photos/thumbs/s/photo-23.webp";
import s24 from "../../assets/photos/thumbs/s/photo-24.webp";
import s25 from "../../assets/photos/thumbs/s/photo-25.webp";
import s26 from "../../assets/photos/thumbs/s/photo-26.webp";
import s27 from "../../assets/photos/thumbs/s/photo-27.webp";
import s29 from "../../assets/photos/thumbs/s/photo-29.webp";
import s30 from "../../assets/photos/thumbs/s/photo-30.webp";
import s31 from "../../assets/photos/thumbs/s/photo-31.webp";

import xs00 from "../../assets/photos/thumbs/xs/photo-00.webp";
import xs02 from "../../assets/photos/thumbs/xs/photo-02.webp";
import xs03 from "../../assets/photos/thumbs/xs/photo-03.webp";
import xs04 from "../../assets/photos/thumbs/xs/photo-04.webp";
import xs05 from "../../assets/photos/thumbs/xs/photo-05.webp";
import xs06 from "../../assets/photos/thumbs/xs/photo-06.webp";
import xs07 from "../../assets/photos/thumbs/xs/photo-07.webp";
import xs08 from "../../assets/photos/thumbs/xs/photo-08.webp";
import xs09 from "../../assets/photos/thumbs/xs/photo-09.webp";
import xs11 from "../../assets/photos/thumbs/xs/photo-11.webp";
import xs12 from "../../assets/photos/thumbs/xs/photo-12.webp";
import xs13 from "../../assets/photos/thumbs/xs/photo-13.webp";
import xs15 from "../../assets/photos/thumbs/xs/photo-15.webp";
import xs16 from "../../assets/photos/thumbs/xs/photo-16.webp";
import xs17 from "../../assets/photos/thumbs/xs/photo-17.webp";
import xs18 from "../../assets/photos/thumbs/xs/photo-18.webp";
import xs19 from "../../assets/photos/thumbs/xs/photo-19.webp";
import xs20 from "../../assets/photos/thumbs/xs/photo-20.webp";
import xs21 from "../../assets/photos/thumbs/xs/photo-21.webp";
import xs22 from "../../assets/photos/thumbs/xs/photo-22.webp";
import xs23 from "../../assets/photos/thumbs/xs/photo-23.webp";
import xs24 from "../../assets/photos/thumbs/xs/photo-24.webp";
import xs25 from "../../assets/photos/thumbs/xs/photo-25.webp";
import xs26 from "../../assets/photos/thumbs/xs/photo-26.webp";
import xs27 from "../../assets/photos/thumbs/xs/photo-27.webp";
import xs29 from "../../assets/photos/thumbs/xs/photo-29.webp";
import xs30 from "../../assets/photos/thumbs/xs/photo-30.webp";
import xs31 from "../../assets/photos/thumbs/xs/photo-31.webp";

/** Tier 0 (1 col): full-res bundled photographs (640-960px). */
export const assets: ImageAsset[] = [
  photo00, photo02, photo03, photo04, photo05, photo06, photo07, photo08, photo09,
  photo11, photo12, photo13, photo15, photo16, photo17, photo18, photo19, photo20,
  photo21, photo22, photo23, photo24, photo25, photo26, photo27, photo29, photo30,
  photo31,
];

/** Tier 1 (3 cols): 256px WebP q=78 (~7.6 KB/file). */
export const thumbM: ImageAsset[] = [
  m00, m02, m03, m04, m05, m06, m07, m08, m09,
  m11, m12, m13, m15, m16, m17, m18, m19, m20,
  m21, m22, m23, m24, m25, m26, m27, m29, m30,
  m31,
];

/** Tier 2 (5 cols): 144px WebP q=72 (~2.5 KB/file). */
export const thumbS: ImageAsset[] = [
  s00, s02, s03, s04, s05, s06, s07, s08, s09,
  s11, s12, s13, s15, s16, s17, s18, s19, s20,
  s21, s22, s23, s24, s25, s26, s27, s29, s30,
  s31,
];

/** Tier 3 (9 & 13 cols): 72px WebP q=64 (~0.78 KB/file, ~14 KB RGBA each). */
export const thumbXS: ImageAsset[] = [
  xs00, xs02, xs03, xs04, xs05, xs06, xs07, xs08, xs09,
  xs11, xs12, xs13, xs15, xs16, xs17, xs18, xs19, xs20,
  xs21, xs22, xs23, xs24, xs25, xs26, xs27, xs29, xs30,
  xs31,
];

/** Default dense thumbnail export (kept for test compatibility). */
export const thumbAssets: ImageAsset[] = thumbXS;

const BUNDLED_SOURCE_COUNT = assets.length;
const tier0Sources: ImageSrc[] = [...assets];
const tier1Sources: ImageSrc[] = [...thumbM];
const tier2Sources: ImageSrc[] = [...thumbS];
const tier3Sources: ImageSrc[] = [...thumbXS];
const TIERS: readonly ImageSrc[][] = [tier0Sources, tier1Sources, tier2Sources, tier3Sources];
let totalSourceCount = BUNDLED_SOURCE_COUNT;
const importedMetaBySource = new Map<number, ImportedStickerInput>();
const sourceByHash = new Map<string, number>();

/** Reactive total record count in `photos[]` (user imported stickers only). */
export const wallCountSignal = signal<number>(0);

export const TIER_ORIG = 0;
export const TIER_M = 1;
export const TIER_S = 2;
export const TIER_XS = 3;

export const MASK_XS = 1;
export const MASK_S = 2;
export const MASK_M = 4;
export const MASK_ORIG = 8;

/** The device's memory class, decided once at startup. */
export type MemoryTier = "low" | "normal" | "high";

/** The heavy-tier cache budget for one memory class. */
export interface MemoryBudget {
  highWatermark: number;
  lowWatermark: number;
}

/** Hysteresis byte watermarks for heavy tiers (Tier 0 full-res + Tier 1 256px WebP),
 * per memory class. These are decode-cache budgets, not limits on the whole app. */
const MEMORY_BUDGETS: Record<MemoryTier, MemoryBudget> = {
  low: { highWatermark: 24 * 1024 * 1024, lowWatermark: 16 * 1024 * 1024 },
  normal: { highWatermark: 48 * 1024 * 1024, lowWatermark: 32 * 1024 * 1024 },
  high: { highWatermark: 96 * 1024 * 1024, lowWatermark: 64 * 1024 * 1024 },
};

/** The normal-class watermarks (kept as the documented defaults). */
export const HIGH_WATERMARK_BYTES = MEMORY_BUDGETS.normal.highWatermark;
export const LOW_WATERMARK_BYTES = MEMORY_BUDGETS.normal.lowWatermark;

let memoryTier: MemoryTier = "normal";

export function getMemoryTier(): MemoryTier {
  return memoryTier;
}

export function setMemoryTier(tier: MemoryTier): void {
  memoryTier = tier;
}

/** The budget in force (or one class's), read by the sweep. */
export function memoryBudget(tier: MemoryTier = memoryTier): MemoryBudget {
  return MEMORY_BUDGETS[tier];
}

/** Picks a class from the device's total memory in bytes (0 or unknown: normal). */
export function detectMemoryTier(deviceMemoryBytes: number): MemoryTier {
  if (deviceMemoryBytes <= 0) return "normal";
  if (deviceMemoryBytes < 2 * 1024 * 1024 * 1024) return "low";
  if (deviceMemoryBytes >= 8 * 1024 * 1024 * 1024) return "high";
  return "normal";
}

/** Decides the memory class once at startup from `navigator.deviceMemory` (GB, web)
 * when the host reports it, and from nothing on the native targets, which keep the
 * normal class. */
export function initMemoryBudget(): MemoryTier {
  const nav = (globalThis as unknown as { navigator?: { deviceMemory?: number } }).navigator;
  const gb = nav && typeof nav.deviceMemory === "number" ? nav.deviceMemory : 0;
  memoryTier = detectMemoryTier(gb * 1024 * 1024 * 1024);
  return memoryTier;
}
/** Idle delay before running an LRU eviction sweep (frozen during active gestures). */
export const IDLE_SWEEP_DELAY_MS = 400;
/** Maximum concurrent heavy-tier prefetches to prevent decode/upload bursts. */
export const MAX_CONCURRENT_LOADS = 2;
/** Max heavy-tier entries evicted per idle sweep slice so UI thread never stalls. */
export const MAX_EVICTIONS_PER_SWEEP = 4;

function tierBit(tier: number): number {
  if (tier === TIER_XS) return MASK_XS;
  if (tier === TIER_S) return MASK_S;
  if (tier === TIER_M) return MASK_M;
  return MASK_ORIG;
}

/** Maps grid zoom level (0..4) to quality tier (0=full, 1=256px, 2=144px, 3=72px). */
export function tierForLevel(level: number): number {
  if (level <= 1) return TIER_ORIG;
  if (level === 2) return TIER_M;
  if (level === 3) return TIER_S;
  return TIER_XS;
}

/** Returns the ImageSrc (bundled ImageAsset or converted WebP file path) for a photo source at quality tier (0..3). */
export function assetForTier(source: number, tier: number): ImageSrc | undefined {
  return TIERS[clamp(tier, 0, 3)][source];
}

export function importedMetaOf(sourceId: number): ImportedStickerInput | undefined {
  return importedMetaBySource.get(sourceId);
}

/** Returns the assigned wall `sourceId` for a sticker SHA-256 hash, if currently loaded. */
export function sourceIdForHash(sha256: string): number | undefined {
  return sourceByHash.get(sha256);
}

/** True when `sourceId` is an imported animated sticker (GIF, animated WebP, WebM, or AVIF). */
export function isAnimatedSource(sourceId: number): boolean {
  return importedMetaBySource.get(sourceId)?.isAnimated === true;
}

/**
 * Returns the best infinite-looping animated WebP asset path for an animated sticker source:
 * - Full-res viewer / 1-col / 3-col (`TIER_ORIG`): `webpL`
 * - 5-col / 9-col (`TIER_M`, `TIER_S`): `animM` (160px, <=24f) fallback to `webpL`
 * - 13-col (`TIER_XS`): `animXs` (72px, <=16f) fallback to `animM` -> `webpL`
 *
 * When `alternate` is true (used ONLY by the fading top `planeA` during crossfade), picks a
 * distinct animated tier from the opaque base `planeB` so two live `ImageView`s never share
 * the same Android `AnimatedImageDrawable` instance (`getConstantState() == null`).
 */
export function animatedAssetForSource(
  sourceId: number,
  tier: number = TIER_ORIG,
  alternate = false,
): ImageSrc | undefined {
  const meta = importedMetaBySource.get(sourceId);
  if (!meta || !meta.isAnimated) return undefined;
  if (alternate) {
    if (tier <= TIER_ORIG) return meta.webpL;
    if (tier === TIER_M) return meta.animXs || meta.webpL;
    return meta.animM || meta.webpL;
  }
  if (tier >= TIER_XS) {
    return meta.animXs || meta.animM || meta.webpL;
  }
  if (tier >= TIER_M) {
    return meta.animM || meta.webpL;
  }
  return meta.webpL;
}

/**
 * Returns the maximum pixel side length (`72`, `160`, or `512`) of the animated WebP
 * selected by `animatedAssetForSource(sourceId, tier, alternate)`.
 * Used by `Grid.tsx` to size animated `<Image>` views to their decoded pixel dimensions
 * (scaled up via GPU `transform`), so Android `ImageBox.invalidateDrawable` (which uses
 * `drawable.getBounds() = (0, 0, intrinsicW, intrinsicH)`) always invalidates 100% of
 * the tile instead of clipping the rightmost column / bottommost row when idle.
 */
export function animatedMaxSideForSource(
  sourceId: number,
  tier: number = TIER_ORIG,
  alternate = false,
): number {
  const meta = importedMetaBySource.get(sourceId);
  if (!meta || !meta.isAnimated) return 512;
  if (alternate) {
    if (tier <= TIER_ORIG) return 512;
    if (tier === TIER_M) return meta.animXs ? 72 : 512;
    return meta.animM ? 160 : 512;
  }
  if (tier >= TIER_XS) {
    if (meta.animXs) return 72;
    if (meta.animM) return 160;
    return 512;
  }
  if (tier >= TIER_M) {
    return meta.animM ? 160 : 512;
  }
  return 512;
}

export function importedMetaForRecord(photoIndex: number): ImportedStickerInput | undefined {
  const photo = photos[photoIndex];
  if (!photo) return undefined;
  return importedMetaBySource.get(photo.sourceId);
}

/**
 * The model view of one image source: its four tiers and decoded size. Built on
 * demand (not cached): the hot path keeps using the flat TIERS arrays above.
 */
export function sourceOf(sourceId: number): PhotoSource | undefined {
  if (sourceId < 0 || sourceId >= totalSourceCount) return undefined;
  const size = sizes[sourceId];
  const t0 = tier0Sources[sourceId];
  const fallbackW = sourceId < BUNDLED_SOURCE_COUNT ? assets[sourceId].size.width : 256;
  const fallbackH = sourceId < BUNDLED_SOURCE_COUNT ? assets[sourceId].size.height : 256;
  return {
    id: sourceId,
    tiers: [t0, tier1Sources[sourceId], tier2Sources[sourceId], tier3Sources[sourceId]],
    width: size && size.width > 0 ? size.width : fallbackW,
    height: size && size.height > 0 ? size.height : fallbackH,
  };
}

/** One record of the wall: a cell, not an image. Many records share a source. */
export interface PhotoRecord {
  /** Its index in the wall (a stable id). */
  id: number;
  /** Index into the bundled sources (see PhotoSource). */
  sourceId: number;
  /** Height over width, clamped to .66 .. 1.3. */
  ratio: number;
  cropX: number;
  cropY: number;
  /** The date group the HUD shows for it: 18 records a day. */
  dateIndex: number;
}

/** One real image, with its four quality tiers. */
export interface PhotoSource {
  id: number;
  /** [original/webp_l, 256px webp_m, 144px webp_s, 72px webp_xs] */
  tiers: readonly ImageSrc[];
  width: number;
  height: number;
}

/** One record per grid cell (COUNT of them once loaded). */
export const photos: PhotoRecord[] = [];

/** A named set of records shown as one wall. */
export interface PhotoCollection {
  id: string;
  name: string;
  photos: PhotoRecord[];
}

/** The bundled wall: COUNT records over the bundled photographs. */
export function bundledCollection(): PhotoCollection {
  return { id: "bundled", name: "Bundled photos", photos };
}

/** prefix[0] = 0, prefix[i + 1] = prefix[i] + photos[i].ratio. */
export const prefix: number[] = [0];

/** Decoded pixel size per source photograph. */
export const sizes: PixelSize[] = [];
const bundledSizes: PixelSize[] = [];

const INITIAL_SOURCE_CAP = Math.max(256, BUNDLED_SOURCE_COUNT);

/** Synchronous readiness bitmask per source (MASK_XS | MASK_S | MASK_M | MASK_ORIG). */
export let readyMask = new Uint8Array(INITIAL_SOURCE_CAP);
/** Bumped whenever a heavy tier becomes ready: views read it to swap in sharper images. */
export const tierReadySignal = signal(0);
/** In-flight decode bitmask per source. */
let loadingMask = new Uint8Array(INITIAL_SOURCE_CAP);
/** Active view binding refCount per (source * 4 + tier). Entries with refCount > 0 cannot be evicted. */
let refCounts = new Int32Array(INITIAL_SOURCE_CAP * 4);
/** Heavy-tier decode attempts per (source * 4 + tier), capped by MAX_LOAD_ATTEMPTS. */
let loadAttempts = new Uint8Array(INITIAL_SOURCE_CAP * 4);
/** Heavy tiers whose last attempt failed; the fallback chain steps down past them. */
let failedMask = new Uint8Array(INITIAL_SOURCE_CAP);
/** The most times one (source, tier) heavy decode is attempted before it is given up. */
export const MAX_LOAD_ATTEMPTS = 2;

function ensureSourceCapacity(needed: number): void {
  if (needed <= readyMask.length) return;
  let cap = readyMask.length;
  while (cap < needed) cap *= 2;

  const nextReady = new Uint8Array(cap);
  nextReady.set(readyMask);
  readyMask = nextReady;

  const nextLoading = new Uint8Array(cap);
  nextLoading.set(loadingMask);
  loadingMask = nextLoading;

  const nextFailed = new Uint8Array(cap);
  nextFailed.set(failedMask);
  failedMask = nextFailed;

  const nextRefs = new Int32Array(cap * 4);
  nextRefs.set(refCounts);
  refCounts = nextRefs;

  const nextAttempts = new Uint8Array(cap * 4);
  nextAttempts.set(loadAttempts);
  loadAttempts = nextAttempts;
}

interface LruEntry {
  src: number;
  tier: number;
  bytes: number;
}

/** Heavy-tier (Tier 0 + Tier 1) LRU pool ordered from oldest (head) to newest (tail). */
const heavyLru = new Map<number, LruEntry>();
let heavyLruBytes = 0;

/** Decoded RGBA byte estimate for a (source, tier) entry. */
export function estimateTierBytes(src: number, tier: number): number {
  const s = sizes[src];
  const baseW = s && s.width > 0 ? s.width : (assets[src]?.size.width || 640);
  const baseH = s && s.height > 0 ? s.height : (assets[src]?.size.height || 480);
  if (tier === TIER_ORIG) return baseW * baseH * 4;
  if (tier === TIER_M) {
    const scale = 256 / Math.max(baseW, baseH);
    const w = Math.max(1, Math.round(baseW * scale));
    const h = Math.max(1, Math.round(baseH * scale));
    return w * h * 4;
  }
  if (tier === TIER_S) {
    const scale = 144 / Math.max(baseW, baseH);
    return Math.max(1, Math.round(baseW * scale)) * Math.max(1, Math.round(baseH * scale)) * 4;
  }
  const scale = 72 / Math.max(baseW, baseH);
  return Math.max(1, Math.round(baseW * scale)) * Math.max(1, Math.round(baseH * scale)) * 4;
}

function lruKey(src: number, tier: number): number {
  return (src << 2) | tier;
}

function touchHeavyLru(src: number, tier: number): void {
  if (tier > TIER_M) return;
  const key = lruKey(src, tier);
  const existing = heavyLru.get(key);
  if (existing) {
    heavyLru.delete(key);
    heavyLru.set(key, existing);
  }
}

function markHeavyReady(src: number, tier: number): void {
  const bit = tierBit(tier);
  readyMask[src] |= bit;
  failedMask[src] &= ~bit;
  // A success ends the retry streak: the attempt cap is for failing decodes only,
  // so a tier that decodes, is evicted and is asked for again can decode again.
  loadAttempts[lruKey(src, tier)] = 0;
  tierReadySignal.set(tierReadySignal() + 1);
  if (tier <= TIER_M) {
    const key = lruKey(src, tier);
    const existing = heavyLru.get(key);
    if (existing) {
      heavyLru.delete(key);
      heavyLru.set(key, existing);
    } else {
      const bytes = estimateTierBytes(src, tier);
      heavyLru.set(key, { src, tier, bytes });
      heavyLruBytes += bytes;
    }
  }
}

/**
 * Resolves the best READY tier for `photoIndex` when `desiredTier` is requested.
 * Never returns an unready heavy tier (Tier 0 / Tier 1):
 * 1. If `desiredTier` is ready -> returns `desiredTier`.
 * 2. If `allowHigherFallback` and a sharper heavy tier (e.g. Tier 0 when zooming 1 -> 3)
 *    is already cached -> borrows that ready higher tier to avoid unnecessary downgrade/swap.
 * 3. Otherwise falls back downward (`desiredTier + 1 .. TIER_XS`) to the nearest ready tier
 *    (guaranteed non-empty because Tier 2/3 are permanently resident).
 */
export function resolveReadyTier(
  photoIndex: number,
  desiredTier: number,
  allowHigherFallback = true,
): number {
  const photo = photos[photoIndex];
  if (!photo) return TIER_XS;
  const src = photo.sourceId;
  const mask = readyMask[src];

  if (mask & tierBit(desiredTier)) {
    touchHeavyLru(src, desiredTier);
    return desiredTier;
  }

  if (allowHigherFallback) {
    for (let t = desiredTier - 1; t >= TIER_ORIG; t--) {
      if (mask & tierBit(t)) {
        touchHeavyLru(src, t);
        return t;
      }
    }
  }

  for (let t = desiredTier + 1; t <= TIER_XS; t++) {
    if (mask & tierBit(t)) {
      touchHeavyLru(src, t);
      return t;
    }
  }

  return TIER_XS;
}

/** Increments active view binding reference count for `sourceId` at `tier`. */
export function retainSourceTier(sourceId: number, tier: number): void {
  if (sourceId < 0 || sourceId >= totalSourceCount) return;
  refCounts[lruKey(sourceId, tier)]++;
  touchHeavyLru(sourceId, tier);
}

/** Decrements active view binding reference count for `sourceId` at `tier`. Does NOT evict immediately. */
export function releaseSourceTier(sourceId: number, tier: number): void {
  if (sourceId < 0 || sourceId >= refCounts.length >> 2) return;
  const key = lruKey(sourceId, tier);
  if (refCounts[key] > 0) refCounts[key]--;
}

/** Increments active view binding reference count for `(photoIndex, tier)`. */
export function retainTier(photoIndex: number, tier: number): void {
  const photo = photos[photoIndex];
  if (!photo) return;
  retainSourceTier(photo.sourceId, tier);
}

/** Decrements active view binding reference count for `(photoIndex, tier)`. Does NOT evict immediately. */
export function releaseTier(photoIndex: number, tier: number): void {
  const photo = photos[photoIndex];
  if (!photo) return;
  releaseSourceTier(photo.sourceId, tier);
}

export function getTierRefCount(photoIndex: number, tier: number): number {
  const photo = photos[photoIndex];
  if (!photo) return 0;
  return refCounts[lruKey(photo.sourceId, tier)];
}

export function getHeavyLruBytes(): number {
  return heavyLruBytes;
}

/** Heavy-tier decodes waiting in the queue or running (the debug overlay reads it). */
export function getPendingLoadCount(): number {
  return pendingQueue.length + activeLoads;
}

/** Whether the last attempt at a (source, tier) heavy decode failed. The ready-tier
 * fallback chain already steps down past it; a UI could show a placeholder instead. */
export function hasFailedTier(source: number, tier: number): boolean {
  return (failedMask[source] & tierBit(tier)) !== 0;
}

/**
 * Hysteresis LRU sweep for heavy tiers (Tier 0 + Tier 1).
 * Must only be invoked when gestures/animations are idle:
 * - No-op when `heavyLruBytes <= highWatermark`.
 * - Evicts oldest entries with `refCount === 0` until `heavyLruBytes <= lowWatermark`.
 * - Never evicts any entry with `refCount > 0` or permanent base tiers (Tier 2 / Tier 3).
 */
export function sweepHeavyLru(
  highWatermark: number = HIGH_WATERMARK_BYTES,
  lowWatermark: number = LOW_WATERMARK_BYTES,
  maxEvictions: number = Number.POSITIVE_INFINITY,
): number {
  if (heavyLruBytes <= highWatermark) return 0;
  let evicted = 0;
  for (const [key, entry] of heavyLru) {
    if (heavyLruBytes <= lowWatermark || evicted >= maxEvictions) break;
    if (refCounts[key] > 0 || isAnimatedSource(entry.src)) continue;
    heavyLru.delete(key);
    heavyLruBytes = Math.max(0, heavyLruBytes - entry.bytes);
    readyMask[entry.src] &= ~tierBit(entry.tier);
    // The entry is gone, so its retry streak is too: a later request may decode it again.
    loadAttempts[key] = 0;
    evicted++;
  }
  return evicted;
}

// ---------------------------------------------------------------------------
// Epoch-guarded, center-first async decode scheduler for heavy tiers (0 & 1)
// ---------------------------------------------------------------------------

/**
 * The decode queue's priority bands: what is on screen decodes before what is
 * about to be. The lower-urgency work lives in its own budgets instead of this
 * queue: sharp-tier upgrades in Grid.tsx (the per-frame upgrade budget) and
 * next-level prewarm in frame.ts (WARM_TILES_PER_FRAME).
 */
export const PRIORITY_VISIBLE = 0;
export const PRIORITY_NEAR = 1;

export interface TierLoadRequest {
  photoIndex: number;
  tier: number;
  /** Distance from viewport center (smaller = higher priority). */
  dist: number;
  /** PRIORITY_VISIBLE for tiles on screen, PRIORITY_NEAR for the preload pages. */
  priority: number;
}

interface QueuedTask {
  epoch: number;
  src: number;
  tier: number;
  dist: number;
  priority: number;
  /** Explicit high-priority ask (e.g. detail viewer) that survives grid reschedules/epoch bumps. */
  pinned?: boolean;
}

type PrefetchFn = (asset: ImageSrc) => Promise<void>;

let prefetchImpl: PrefetchFn = (asset) => Image.prefetch(asset);
let currentEpoch = 0;
let pendingQueue: QueuedTask[] = [];
let activeLoads = 0;
let onReadyListener: (() => void) | null = null;
const tierReadyListeners = new Set<() => void>();
let droppedStaleTasks = 0;

export function setOnTierReadyListener(fn: (() => void) | null): void {
  onReadyListener = fn;
}

export function addTierReadyListener(fn: () => void): () => void {
  tierReadyListeners.add(fn);
  return () => {
    tierReadyListeners.delete(fn);
  };
}

function notifyTierReady(): void {
  onReadyListener?.();
  for (const fn of tierReadyListeners) fn();
}

/** Increments the decode epoch so older queued tasks are discarded before decoding. */
export function advanceLoadEpoch(): number {
  currentEpoch++;
  return currentEpoch;
}

export function getLoadEpoch(): number {
  return currentEpoch;
}

function pumpDecodeQueue(): void {
  while (activeLoads < MAX_CONCURRENT_LOADS && pendingQueue.length > 0) {
    const task = pendingQueue.shift()!;
    if (!task.pinned && task.epoch !== currentEpoch) {
      droppedStaleTasks++;
      continue;
    }
    const bit = tierBit(task.tier);
    if ((readyMask[task.src] & bit) || (loadingMask[task.src] & bit)) {
      continue;
    }
    const asset = assetForTier(task.src, task.tier);
    if (!asset) continue;
    const attemptKey = lruKey(task.src, task.tier);
    if (loadAttempts[attemptKey] >= MAX_LOAD_ATTEMPTS) continue;

    loadingMask[task.src] |= bit;
    activeLoads++;
    void prefetchImpl(asset)
      .then(() => {
        loadingMask[task.src] &= ~bit;
        markHeavyReady(task.src, task.tier);
        notifyTierReady();
      })
      .catch(() => {
        loadingMask[task.src] &= ~bit;
        failedMask[task.src] |= bit;
        // Only failures spend the retry budget.
        loadAttempts[attemptKey]++;
        // Let the views fall back to a lower ready tier now, not at the next frame.
        notifyTierReady();
      })
      .finally(() => {
        activeLoads--;
        pumpDecodeQueue();
      });
  }
}

/**
 * Replaces the pending heavy-tier decode queue with `requests` for `epoch`, sorted
 * center-first (`dist` ascending) and deduplicated by `(source, tier)`.
 * Stale-epoch items are dropped before decoding begins.
 */
export function scheduleTierLoads(
  epoch: number,
  requests: readonly TierLoadRequest[],
): void {
  if (epoch !== currentEpoch || !photos.length) return;
  const bestByKey = new Map<number, QueuedTask>();
  for (let i = 0; i < requests.length; i++) {
    const req = requests[i];
    if (req.tier > TIER_M || req.tier < TIER_ORIG) continue;
    const photo = photos[req.photoIndex];
    if (!photo) continue;
    const src = photo.sourceId;
    if (isAnimatedSource(src)) continue;
    const bit = tierBit(req.tier);
    if ((readyMask[src] & bit) || (loadingMask[src] & bit)) continue;
    const key = lruKey(src, req.tier);
    if (loadAttempts[key] >= MAX_LOAD_ATTEMPTS) continue;
    const prev = bestByKey.get(key);
    if (!prev || req.priority < prev.priority || (req.priority === prev.priority && req.dist < prev.dist)) {
      bestByKey.set(key, { epoch, src, tier: req.tier, dist: req.dist, priority: req.priority });
    }
  }
  const pinned = pendingQueue.filter((t) => {
    if (!t.pinned) return false;
    const bit = tierBit(t.tier);
    if ((readyMask[t.src] & bit) || (loadingMask[t.src] & bit)) return false;
    bestByKey.delete(lruKey(t.src, t.tier));
    return true;
  });
  const sorted = Array.from(bestByKey.values());
  sorted.sort((a, b) => a.priority - b.priority || a.dist - b.dist);
  pendingQueue = pinned.length > 0 ? [...pinned, ...sorted] : sorted;
  pumpDecodeQueue();
}

/** Test helpers for deterministic cache/queue/LRU verification. */
export const photoCacheTestApi = {
  setPrefetchImpl(fn: PrefetchFn | null): void {
    prefetchImpl = fn ?? ((asset) => Image.prefetch(asset));
  },
  resetHeavyCache(): void {
    heavyLru.clear();
    heavyLruBytes = 0;
    refCounts.fill(0);
    loadAttempts.fill(0);
    failedMask.fill(0);
    pendingQueue = [];
    activeLoads = 0;
    droppedStaleTasks = 0;
    for (let i = 0; i < totalSourceCount; i++) {
      readyMask[i] = isAnimatedSource(i)
        ? (MASK_XS | MASK_S | MASK_M | MASK_ORIG)
        : (readyMask[i] & (MASK_XS | MASK_S));
      loadingMask[i] = 0;
    }
  },
  markReadyForTest(photoIndex: number, tier: number): void {
    const photo = photos[photoIndex];
    if (!photo) return;
    markHeavyReady(photo.sourceId, tier);
  },
  getPendingQueue(): readonly QueuedTask[] {
    return pendingQueue;
  },
  getDroppedStaleTasks(): number {
    return droppedStaleTasks;
  },
};

/** Puts one decode at the front of the queue, keeping what is already queued.
 * The detail viewer uses it to get the sharpest tier of one photo now, without
 * replacing the grid's own center-first schedule. */
export function requestTierNow(photoIndex: number, tier: number): void {
  const photo = photos[photoIndex];
  if (!photo || isAnimatedSource(photo.sourceId)) return;
  const bit = tierBit(tier);
  if ((readyMask[photo.sourceId] & bit) || (loadingMask[photo.sourceId] & bit)) return;
  const key = lruKey(photo.sourceId, tier);
  // An explicit ask may spend one more attempt on a tier that failed before.
  if (loadAttempts[key] >= MAX_LOAD_ATTEMPTS) loadAttempts[key] = 0;
  const task: QueuedTask = { epoch: currentEpoch, src: photo.sourceId, tier, dist: -1, priority: -1, pinned: true };
  pendingQueue = pendingQueue.filter((queued) => queued.src !== task.src || queued.tier !== task.tier);
  pendingQueue.unshift(task);
  pumpDecodeQueue();
}

let loadPromise: Promise<void> | null = null;
let bundledLoaded = false;
let pendingImportedEntries: readonly ImportedStickerInput[] | null = null;

function rebuildWallRecords(orderedImported: readonly ImportedStickerInput[]): void {
  const seenUnique = new Set<string>();
  const uniqueImported: ImportedStickerInput[] = [];
  for (let i = 0; i < orderedImported.length; i++) {
    const item = orderedImported[i];
    const key = item.sha256 || item.id;
    if (seenUnique.has(key)) continue;
    seenUnique.add(key);
    uniqueImported.push(item);
  }

  ensureSourceCapacity(BUNDLED_SOURCE_COUNT + uniqueImported.length);

  for (const [key, entry] of heavyLru) {
    if (entry.src >= BUNDLED_SOURCE_COUNT) {
      heavyLru.delete(key);
      heavyLruBytes = Math.max(0, heavyLruBytes - entry.bytes);
    }
  }
  pendingQueue = pendingQueue.filter((t) => t.src < BUNDLED_SOURCE_COUNT);

  const prevTotal = totalSourceCount;
  totalSourceCount = BUNDLED_SOURCE_COUNT + uniqueImported.length;
  const clearEnd = Math.max(prevTotal, totalSourceCount);
  for (let s = BUNDLED_SOURCE_COUNT; s < clearEnd; s++) {
    readyMask[s] = 0;
    loadingMask[s] = 0;
    failedMask[s] = 0;
    const base = s * 4;
    refCounts[base] = 0;
    refCounts[base + 1] = 0;
    refCounts[base + 2] = 0;
    refCounts[base + 3] = 0;
    loadAttempts[base] = 0;
    loadAttempts[base + 1] = 0;
    loadAttempts[base + 2] = 0;
    loadAttempts[base + 3] = 0;
  }

  tier0Sources.length = BUNDLED_SOURCE_COUNT;
  tier1Sources.length = BUNDLED_SOURCE_COUNT;
  tier2Sources.length = BUNDLED_SOURCE_COUNT;
  tier3Sources.length = BUNDLED_SOURCE_COUNT;
  sizes.length = 0;
  for (let i = 0; i < BUNDLED_SOURCE_COUNT; i++) {
    sizes.push(bundledSizes[i] ?? { width: assets[i].size.width, height: assets[i].size.height });
  }
  importedMetaBySource.clear();
  sourceByHash.clear();

  for (let k = 0; k < uniqueImported.length; k++) {
    const item = uniqueImported[k];
    const srcId = BUNDLED_SOURCE_COUNT + k;
    tier0Sources.push(item.webpL);
    tier1Sources.push(item.webpM);
    tier2Sources.push(item.webpS);
    tier3Sources.push(item.webpXs);
    const w = item.width > 0 ? item.width : 256;
    const h = item.height > 0 ? item.height : 256;
    sizes.push({ width: w, height: h });
    importedMetaBySource.set(srcId, item);
    if (item.sha256) {
      sourceByHash.set(item.sha256, srcId);
    }
    // Animated stickers bind their animated WebP directly on visible tiles across all zoom levels,
    // keeping all tiers permanently ready so they never stall behind heavy bitmap prefetch queues.
    readyMask[srcId] = item.isAnimated
      ? (MASK_XS | MASK_S | MASK_M | MASK_ORIG)
      : (MASK_XS | MASK_S);
    // Only pre-warm the first screenful of tiny 72px placeholders so large imports never saturate
    // the native image loader's 6 read / 4 decode threads ahead of visible animated tiles.
    if (k < 36) {
      void Image.prefetch(item.webpXs).catch(() => {});
    }
  }

  photos.length = 0;
  for (let k = 0; k < uniqueImported.length; k++) {
    const srcId = BUNDLED_SOURCE_COUNT + k;
    const s = sizes[srcId];
    photos.push({
      id: k,
      sourceId: srcId,
      ratio: clamp(s.height / Math.max(1, s.width), 0.66, 1.3),
      cropX: 0.5,
      cropY: 0.5,
      dateIndex: Math.floor(k / DAY_SIZE),
    });
  }

  prefix.length = 0;
  prefix.push(0);
  for (let i = 0; i < photos.length; i++) {
    prefix.push(prefix[i] + photos[i].ratio);
  }

  resetFrameCaches();
  resetGridStyleCaches();
  advanceLoadEpoch();
  wallCountSignal.set(photos.length);
  tierReadySignal.set(tierReadySignal() + 1);
  notifyTierReady();
}

/**
 * Replaces the wall (`photos[0 .. orderedImported.length - 1]`) with the user's
 * imported 4-tier WebP entries (no repeated bundled placeholder records).
 */
export function applyImportedWallEntries(orderedImported: readonly ImportedStickerInput[]): number {
  pendingImportedEntries = orderedImported;
  if (!bundledLoaded) {
    return orderedImported.length;
  }
  rebuildWallRecords(orderedImported);
  return photos.length;
}

/** Asks each photograph its pixel size, builds records/prefix sums, and preloads base Tier 2/3 WebPs. */
export function loadPhotos(): Promise<void> {
  if (loadPromise) return loadPromise;
  loadPromise = (async () => {
    const measured: PixelSize[] = [];
    for (const asset of assets) {
      let size: PixelSize = { width: asset.size.width, height: asset.size.height };
      try {
        const got = await Image.getSize(asset);
        if (got.width > 0 && got.height > 0) size = got;
      } catch {
        // Keep the asset's own size: the ratio is the same either way.
      }
      measured.push(size);
    }
    bundledSizes.length = 0;
    sizes.length = 0;
    for (const s of measured) {
      bundledSizes.push(s);
      sizes.push(s);
    }
    bundledLoaded = true;

    if (pendingImportedEntries && pendingImportedEntries.length > 0) {
      rebuildWallRecords(pendingImportedEntries);
    } else {
      photos.length = 0;
      prefix.length = 0;
      prefix.push(0);
      wallCountSignal.set(0);
    }

    // Preload permanent base tiers: Tier 3 (72px WebP, ~0.38 MB) + Tier 2 (144px WebP, ~1.5 MB).
    // Heavy tiers (Tier 1 256px & Tier 0 full-res) are loaded on demand via scheduleTierLoads().
    await Promise.all([
      ...thumbXS.map((a, idx) =>
        Image.prefetch(a)
          .then(() => { readyMask[idx] |= MASK_XS; })
          // Ready either way (never retried), but a failure is remembered so the
          // views can draw a placeholder instead of an empty image.
          .catch(() => { failedMask[idx] |= MASK_XS; readyMask[idx] |= MASK_XS; }),
      ),
      ...thumbS.map((a, idx) =>
        Image.prefetch(a)
          .then(() => { readyMask[idx] |= MASK_S; })
          .catch(() => { failedMask[idx] |= MASK_S; readyMask[idx] |= MASK_S; }),
      ),
    ]);
  })();
  return loadPromise;
}

const MONTHS_EN = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** The date of record `index`, formatted by hand (no Intl). */
export function formatDate(index: number, lang: "zh" | "en"): string {
  const day = new Date(Date.UTC(2026, 9, 8) - Math.floor(index / DAY_SIZE) * 86400000);
  const y = day.getUTCFullYear();
  const m = day.getUTCMonth();
  const d = day.getUTCDate();
  if (lang === "zh") return y + "年" + (m + 1) + "月" + d + "日";
  return MONTHS_EN[m] + " " + d + ", " + y;
}

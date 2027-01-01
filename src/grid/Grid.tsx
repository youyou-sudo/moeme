// The plane / tile / focal / ring views backed by native <Image> views.
//
// Zero-flash 4-tier loading guarantees:
// 1. Every <Image> binds strictly `resolveReadyTier(index, desiredTier)` — never an
//    unready Tier 0/1 asset — plus a permanently resident TIER_XS placeholder.
// 2. When background decoding finishes, visible slots upgrade smoothly within a
//    per-frame budget (`UPGRADES_PER_FRAME = 3`) and only when upgrades are allowed
//    (suppressed during high-speed cross-level pinching).
// 3. Every mounted slot tracks retainTier/releaseTier refCounts so active textures
//    can never be evicted by the idle hysteresis LRU sweep.

import {
  Image,
  View,
  cleanup,
  createAnimatedValue,
  pixelRatio,
  token,
  type AnimatedNode,
  type ImageStyle,
  type ViewStyle,
} from "nsh";
import { Icon } from "nsh-m3";
import { CHECK } from "nsh-m3/icons/outlined";
import { isPhotoSelected, selectedStickerIdsSignal, selectionModeSignal } from "../library/selection";
import { frameSignal } from "./engine";
import type { Focal, Frame, Plane, Ring, Tile } from "./frame";
import type { Rect } from "./state";
import {
  MASK_M,
  MASK_ORIG,
  MASK_S,
  TIER_M,
  TIER_ORIG,
  TIER_XS,
  animatedAssetForSource,
  animatedMaxSideForSource,
  assetForTier,
  hasFailedTier,
  isAnimatedSource,
  photos,
  readyMask,
  releaseSourceTier,
  resolveReadyTier,
  retainSourceTier,
  sizes,
  tierForLevel,
  tierReadySignal,
} from "./photos";

/** Strict per-VSync upgrade budgets by tier to eliminate Slow bitmap uploads & 24ms spikes:
 * - Tier 0 (full-res): max 1 slot per VSync (and exclusively — no other heavy upgrade in same frame)
 * - Tier 1 (256px WebP): max 2 slots per VSync */
export const TIER0_UPGRADES_PER_FRAME = 1;
export const TIER1_UPGRADES_PER_FRAME = 2;

let upgradeFrameRef: Frame | null = null;
let frameTier0Upgrades = 0;
let frameTier1Upgrades = 0;
let pendingTierUpgrades = false;
let upgradesAllowed = true;
let tier0UpgradesAllowed = true;

export function setAllowTierUpgrades(allowed: boolean, allowTier0: boolean = allowed): void {
  upgradesAllowed = allowed;
  tier0UpgradesAllowed = allowed && allowTier0;
}

/** True when sharper tiers are already ready in memory and waiting on the per-frame upgrade budget. */
export function hasPendingTierUpgrades(): boolean {
  return pendingTierUpgrades;
}

function beginUpgradeFrame(frame: Frame): void {
  if (frame !== upgradeFrameRef) {
    upgradeFrameRef = frame;
    frameTier0Upgrades = 0;
    frameTier1Upgrades = 0;
    pendingTierUpgrades = false;
  }
}

/** Pure helper: checks whether upgrading a slot to `targetTier` fits this frame's budget. */
export function canConsumeTierUpgrade(
  targetTier: number,
  t0Used: number,
  t1Used: number,
  allowAll: boolean,
  allowT0: boolean,
): boolean {
  if (!allowAll) return false;
  if (targetTier === TIER_ORIG) {
    return allowT0 && t0Used < TIER0_UPGRADES_PER_FRAME && t1Used === 0;
  }
  if (targetTier === TIER_M) {
    return t0Used === 0 && t1Used < TIER1_UPGRADES_PER_FRAME;
  }
  return true;
}

function tryConsumeUpgrade(targetTier: number): boolean {
  if (!canConsumeTierUpgrade(targetTier, frameTier0Upgrades, frameTier1Upgrades, upgradesAllowed, tier0UpgradesAllowed)) {
    return false;
  }
  if (targetTier === TIER_ORIG) frameTier0Upgrades++;
  else if (targetTier === TIER_M) frameTier1Upgrades++;
  return true;
}

/** The crop point per record, as CSS object-position. Built once per record. */
const positions: string[] = [];

/** Clears cached object-position strings after dynamic imports shift `photos[]` indices. */
export function resetGridStyleCaches(): void {
  positions.length = 0;
}

function positionOf(index: number, photo: { cropX: number; cropY: number }): string {
  const cached = positions[index];
  if (cached !== undefined) return cached;
  const value = (photo.cropX * 100).toFixed(2) + "% " + (photo.cropY * 100).toFixed(2) + "%";
  positions[index] = value;
  return value;
}

/** Fixed layout box for FocalView so pinching scales it on the compositor via transform
 * instead of mutating width/height (which triggers Android requestLayout() every frame). */
const FOCAL_BASE = 200;

/** Parked pool slots move offscreen at opacity 0 instead of display: "none" (View.GONE),
 * because Android native <Image> views parked with display: "none" can stay stuck invisible
 * when later recycled for newly appearing tiles (e.g. restored leading photos at row 0).
 *
 * Parked slots also preserve their laid-out tile `width`/`height` instead of shrinking to
 * `1x1`: Android's native image loader downsamples newly bound `src` bitmaps to the view's
 * current laid-out size, so recycling a `1x1` parked view before relayout causes newly
 * appearing perimeter tiles during pinch to decode at ~3x3 px and stay blurry. */
const parkedStyleCache = new Map<string, ViewStyle>();

export function parkedStyle(width: number, height: number): ViewStyle {
  const w = width > 0 ? width : FOCAL_BASE;
  const h = height > 0 ? height : FOCAL_BASE;
  const key = w + "x" + h;
  let cached = parkedStyleCache.get(key);
  if (cached === undefined) {
    if (parkedStyleCache.size >= 64) parkedStyleCache.clear();
    cached = {
      position: "absolute",
      left: 0,
      top: 0,
      width: w,
      height: h,
      opacity: 0,
      overflow: "hidden",
      transform: [{ translateX: -9999 }, { translateY: -9999 }],
    };
    parkedStyleCache.set(key, cached);
  }
  return cached;
}

const FOCAL_PARKED_STYLE: ImageStyle = {
  position: "absolute",
  left: 0,
  top: 0,
  width: FOCAL_BASE,
  height: FOCAL_BASE,
  opacity: 0,
  transform: [{ translateX: -9999 }, { translateY: -9999 }],
};

function resolveMappedIndex(
  localIndex: number,
  offset: number,
  indexMap?: readonly number[],
): number {
  if (indexMap !== undefined) {
    return localIndex >= 0 && localIndex < indexMap.length ? indexMap[localIndex] : -1;
  }
  return localIndex + offset;
}

/** The focal photograph's style, positioned and scaled purely on the compositor. */
function focalStyle(focal: Focal, offset: number, indexMap?: readonly number[]): ImageStyle {
  const photoIndex = resolveMappedIndex(focal.index, offset, indexMap);
  const photo = photos[photoIndex];
  const size = photo ? sizes[photo.sourceId] : undefined;
  if (!photo || !size || !size.width || !size.height || focal.w <= 0 || focal.h <= 0) {
    return FOCAL_PARKED_STYLE;
  }
  return {
    position: "absolute",
    left: 0,
    top: 0,
    width: FOCAL_BASE,
    height: FOCAL_BASE,
    opacity: 1,
    transformOrigin: "0 0",
    transform: [
      { translateX: focal.x },
      { translateY: focal.y },
      { scaleX: focal.w / FOCAL_BASE },
      { scaleY: focal.h / FOCAL_BASE },
    ],
    objectFit: "cover",
    objectPosition: positionOf(photoIndex, photo),
  };
}

/**
 * Resolves the `<Image src>` for `index` at `tier`.
 * - When `playAnimated` is true (active visible grid tiles across ALL column counts 3/5/9/13
 *   and the full-screen PhotoViewer), animated stickers always bind an infinite-looping
 *   animated WebP matched to the current grid tier (`webpL` for 1-col/viewer, `animM` 160px
 *   for 3/5-col, `animXs` 72px for 9/13-col and active pinch morphing).
 * - When `playAnimated` is false (parked slots, invisible pre-warm planes, inactive background
 *   tabs, or FocalView mid-pinch), animated stickers bind a static thumbnail (`TIER_M..TIER_XS`)
 *   so offscreen views never share or pause `AnimatedImageDrawable` instances.
 */
export function srcFor(index: number, tier: number, playAnimated = true, alternate = false) {
  const photo = photos[index];
  if (!photo) return undefined;
  if (isAnimatedSource(photo.sourceId)) {
    if (playAnimated) {
      return animatedAssetForSource(photo.sourceId, tier, alternate) ?? assetForTier(photo.sourceId, tier);
    }
    return assetForTier(photo.sourceId, Math.max(tier, TIER_M));
  }
  return assetForTier(photo.sourceId, tier);
}

/** Permanently resident 72px WebP placeholder so native <Image> never flashes white on src swap. */
export function placeholderFor(index: number) {
  const photo = photos[index];
  if (!photo) return undefined;
  return assetForTier(photo.sourceId, TIER_XS);
}

/** Cached AnimatedValue channel that skips redundant native writes when unchanged. */
function makeChannel(initial: number) {
  const anim = createAnimatedValue(initial);
  let last = initial;
  return {
    anim,
    set(v: number) {
      if (v !== last) {
        last = v;
        anim.set(v);
      }
    },
  };
}

/** Immutable native view kind for a pooled slot (`"a"` animated wrapper+Image, `"i"` flat static Image, `"f"` failed box). */
export type SlotKind = "a" | "i" | "f";

function kindForPhoto(photoIndex: number): SlotKind {
  const photo = photos[photoIndex];
  if (
    photo !== undefined
    && hasFailedTier(photo.sourceId, TIER_XS)
    && (readyMask[photo.sourceId] & (MASK_ORIG | MASK_M | MASK_S)) === 0
  ) {
    return "f";
  }
  if (photo !== undefined && isAnimatedSource(photo.sourceId)) {
    return "a";
  }
  return "i";
}

function sourceIdOf(photoIndex: number): number {
  const photo = photos[photoIndex];
  return photo !== undefined ? photo.sourceId : -1;
}

export interface PooledSlot {
  slotKey: string;
  kind: SlotKind;
  tile: Tile | null;
  /** Last bound photo index, kept when parked so ImageView never clears to white. */
  lastIndex: number;
  /** Retained sourceId (-1 when parked/unretained), immune to dynamic `photos[]` index shifts. */
  heldSource: number;
  /** Last laid-out tile dimensions, kept when parked so Android never downsamples recycled slots to 1x1. */
  lastWidth: number;
  lastHeight: number;
  /** Bound READY quality tier (0=full, 1=256px WebP, 2=144px WebP, 3=72px WebP). */
  tier: number;
}

/**
 * Per-plane tile slot pool partitioned by `SlotKind` (`"a"` / `"i"` / `"f"`) with
 * zero-flash ready-tier binding, per-frame upgrade budgeting, and sourceId-accurate LRU refCounts.
 */
export function createSlotPool(offset = 0, getIndexMap?: () => readonly number[] | undefined) {
  let slots: PooledSlot[] = [];
  let nextId = 0;

  function photoIndexFor(localIndex: number): number {
    return resolveMappedIndex(localIndex, offset, getIndexMap?.());
  }

  function releaseSlot(slot: PooledSlot): void {
    if (slot.heldSource >= 0) {
      releaseSourceTier(slot.heldSource, slot.tier);
      slot.heldSource = -1;
    }
  }

  function releaseAll(): void {
    for (let i = 0; i < slots.length; i++) releaseSlot(slots[i]);
  }

  function sync(plane: Plane, frame: Frame): PooledSlot[] {
    beginUpgradeFrame(frame);
    const incoming = plane.tiles;
    const desiredTier = tierForLevel(plane.level);

    // Fast path: when every tile object, kind, and sourceId are unchanged and no slot needs an
    // upgrade right now, return the exact same array reference so <Each> skips reconciliation.
    if (incoming.length === slots.length) {
      let same = true;
      for (let i = 0; i < slots.length; i++) {
        const slot = slots[i];
        const inc = incoming[i];
        const photoIndex = photoIndexFor(inc.index);
        if (
          slot.tile !== inc
          || slot.kind !== kindForPhoto(photoIndex)
          || slot.heldSource !== sourceIdOf(photoIndex)
        ) {
          same = false;
          break;
        }
        const readyTier = resolveReadyTier(photoIndex, desiredTier, true);
        if (readyTier < slot.tier) {
          if (canConsumeTierUpgrade(readyTier, frameTier0Upgrades, frameTier1Upgrades, upgradesAllowed, tier0UpgradesAllowed)) {
            same = false;
            break;
          }
          pendingTierUpgrades = true;
        }
      }
      if (same) return slots;
    }

    const incomingMap = new Map<string, Tile>();
    for (let i = 0; i < incoming.length; i++) {
      incomingMap.set(incoming[i].key, incoming[i]);
    }

    const next: PooledSlot[] = [];
    const freeByKind: Record<SlotKind, number[]> = { a: [], i: [], f: [] };
    const freeCursors: Record<SlotKind, number> = { a: 0, i: 0, f: 0 };
    const seen = new Set<string>();

    for (let i = 0; i < slots.length; i++) {
      const slot = slots[i];
      const candidate = slot.tile !== null ? incomingMap.get(slot.tile.key) : undefined;
      const match =
        candidate !== undefined && kindForPhoto(photoIndexFor(candidate.index)) === slot.kind
          ? candidate
          : undefined;
      if (match !== undefined) {
        seen.add(match.key);
        const photoIndex = photoIndexFor(match.index);
        const srcId = sourceIdOf(photoIndex);
        const readyTier = resolveReadyTier(photoIndex, desiredTier, true);
        let nextTier = slot.tier;
        if (slot.tile === match && slot.heldSource === srcId) {
          // Surviving tile: only upgrade smoothly within tier-specific per-frame budget.
          if (readyTier < slot.tier) {
            if (tryConsumeUpgrade(readyTier)) {
              nextTier = readyTier;
            } else {
              pendingTierUpgrades = true;
            }
          }
        } else {
          nextTier = readyTier;
        }

        if (slot.tile === match && nextTier === slot.tier && slot.heldSource === srcId && srcId >= 0) {
          next.push(slot);
        } else {
          releaseSlot(slot);
          retainSourceTier(srcId, nextTier);
          next.push({
            slotKey: slot.slotKey,
            kind: slot.kind,
            tile: match,
            lastIndex: photoIndex,
            heldSource: srcId,
            lastWidth: match.width,
            lastHeight: match.height,
            tier: nextTier,
          });
        }
      } else {
        freeByKind[slot.kind].push(next.length);
        next.push(slot);
      }
    }

    for (let i = 0; i < incoming.length; i++) {
      const tile = incoming[i];
      if (seen.has(tile.key)) continue;
      const photoIndex = photoIndexFor(tile.index);
      const kind = kindForPhoto(photoIndex);
      const srcId = sourceIdOf(photoIndex);
      const readyTier = resolveReadyTier(photoIndex, desiredTier, true);
      const pool = freeByKind[kind];
      const cursor = freeCursors[kind];
      if (cursor < pool.length) {
        freeCursors[kind] = cursor + 1;
        const idx = pool[cursor];
        const old = next[idx];
        releaseSlot(old);
        retainSourceTier(srcId, readyTier);
        next[idx] = {
          slotKey: old.slotKey,
          kind,
          tile,
          lastIndex: photoIndex,
          heldSource: srcId,
          lastWidth: tile.width,
          lastHeight: tile.height,
          tier: readyTier,
        };
      } else {
        retainSourceTier(srcId, readyTier);
        next.push({
          slotKey: "s" + kind + (nextId++),
          kind,
          tile,
          lastIndex: photoIndex,
          heldSource: srcId,
          lastWidth: tile.width,
          lastHeight: tile.height,
          tier: readyTier,
        });
      }
    }

    const hasUnused =
      freeCursors.a < freeByKind.a.length
      || freeCursors.i < freeByKind.i.length
      || freeCursors.f < freeByKind.f.length;
    if (hasUnused) {
      const kinds: readonly SlotKind[] = ["a", "i", "f"];
      if (plane.promoted) {
        // Park unused slots offscreen at opacity 0 (preserving tile size) and release their LRU refCounts.
        for (let k = 0; k < kinds.length; k++) {
          const kind = kinds[k];
          const pool = freeByKind[kind];
          for (let i = freeCursors[kind]; i < pool.length; i++) {
            const idx = pool[i];
            const old = next[idx];
            releaseSlot(old);
            if (old.tile !== null) {
              next[idx] = {
                slotKey: old.slotKey,
                kind: old.kind,
                tile: null,
                lastIndex: old.lastIndex,
                heldSource: -1,
                lastWidth: old.tile.width,
                lastHeight: old.tile.height,
                tier: old.tier,
              };
            }
          }
        }
        slots = next;
        return next;
      }
      const unused = new Set<number>();
      for (let k = 0; k < kinds.length; k++) {
        const kind = kinds[k];
        const pool = freeByKind[kind];
        for (let i = freeCursors[kind]; i < pool.length; i++) {
          releaseSlot(next[pool[i]]);
          unused.add(pool[i]);
        }
      }
      const compacted: PooledSlot[] = [];
      for (let i = 0; i < next.length; i++) {
        if (!unused.has(i)) compacted.push(next[i]);
      }
      slots = compacted;
      return compacted;
    }

    slots = next;
    return next;
  }

  return { sync, releaseAll };
}

/** Cached tile wrapper box style per Tile object (plane-level AnimatedValue drives crossfade opacity).
 * Wrapping animated `<Image>` tiles inside their own positioned `<View>` with `overflow: "hidden"`
 * ensures Android NSH's `Mounter.inSight(imageBox)` (`parent.getGlobalVisibleRect()`) checks the
 * tile's actual on-screen coordinates `[tile.left, tile.top - scroll]` rather than `PlaneView`'s
 * `W x H` inner container (which translates to `-scroll` and falls outside `[0, H]` whenever
 * `scroll >= H`, causing `ImageBox.invalidateDrawable` to stop animations below the first screen). */
const tileBoxStyleCache = new WeakMap<Tile, ViewStyle>();

function tileBoxStyle(tile: Tile, offset: number, indexMap?: readonly number[]): ViewStyle {
  let base = indexMap === undefined ? tileBoxStyleCache.get(tile) : undefined;
  if (base === undefined) {
    const photoIndex = resolveMappedIndex(tile.index, offset, indexMap);
    const photo = photos[photoIndex];
    const size = photo ? sizes[photo.sourceId] : undefined;
    if (!photo || !size || !size.width || !size.height || tile.width <= 0 || tile.height <= 0) {
      // Never cache parked style for a Tile: on cold start before loadPhotos() finishes,
      // tiles 0..17 are built in tileCache before sizes[] is ready; caching it
      // would permanently hide them once scrolled back to the top.
      return parkedStyle(tile.width, tile.height);
    }
    base = {
      position: "absolute",
      left: 0,
      top: 0,
      width: tile.width,
      height: tile.height,
      opacity: 1,
      overflow: "hidden",
      transform: [{ translateX: tile.left }, { translateY: tile.top }],
    };
    if (indexMap === undefined) tileBoxStyleCache.set(tile, base);
  }
  return base;
}

const parkedImageStyleCache = new Map<string, ImageStyle>();

function parkedImageStyle(width: number, height: number): ImageStyle {
  const w = width > 0 ? width : FOCAL_BASE;
  const h = height > 0 ? height : FOCAL_BASE;
  const key = w + "x" + h;
  let cached = parkedImageStyleCache.get(key);
  if (cached === undefined) {
    if (parkedImageStyleCache.size >= 64) parkedImageStyleCache.clear();
    cached = {
      position: "absolute",
      left: 0,
      top: 0,
      width: w,
      height: h,
      opacity: 0,
      transform: [{ translateX: -9999 }, { translateY: -9999 }],
    };
    parkedImageStyleCache.set(key, cached);
  }
  return cached;
}

/** Cached direct `<Image>` style for static (non-animated) tiles — eliminates the extra
 * wrapper `<View>` and halves native View/RenderNode count for static stickers.
 * Crossfade opacity is applied per leaf `<Image>` (zero full-screen saveLayer FBO and no
 * `PlaneView` `[0,0,W,H]` clipping when scrolled/scaled). */
const staticTileStyleCache = new WeakMap<Tile, ImageStyle>();

function staticTileImageStyle(
  tile: Tile,
  offset: number,
  opacity: number,
  indexMap?: readonly number[],
): ImageStyle {
  let base = indexMap === undefined ? staticTileStyleCache.get(tile) : undefined;
  if (base === undefined) {
    const photoIndex = resolveMappedIndex(tile.index, offset, indexMap);
    const photo = photos[photoIndex];
    const size = photo ? sizes[photo.sourceId] : undefined;
    if (!photo || !size || !size.width || !size.height || tile.width <= 0 || tile.height <= 0) {
      return parkedImageStyle(tile.width, tile.height);
    }
    base = {
      position: "absolute",
      left: 0,
      top: 0,
      width: tile.width,
      height: tile.height,
      opacity: 1,
      transform: [{ translateX: tile.left }, { translateY: tile.top }],
      objectFit: "cover",
      objectPosition: positionOf(photoIndex, photo),
    };
    if (indexMap === undefined) staticTileStyleCache.set(tile, base);
  }
  if (opacity >= 0.995) return base;
  const alpha = opacity <= 0.005 ? 0 : Math.round(opacity * 64) / 64;
  return { ...base, opacity: alpha };
}

/** Per-plane animated-tile `<Image>` style cache keyed by `(opacityAnim, tile, tier, alternate)`.
 * - Binds `PlaneView`'s `AnimatedValue` directly on each leaf `<Image>` (whose parent is the
 *   tile's own on-screen `<View>`, so `Mounter.inSight` stays true at any scroll depth) for
 *   zero per-frame JS allocations and zero `saveLayer` FBO.
 * - Sizes the `<Image>` view to the bound animated WebP's exact decoded pixel size
 *   (`iw / dpr x ih / dpr`) and scales it up via GPU `transform` inside the `overflow: "hidden"`
 *   tile wrapper. Because `ImageBox` physical bounds match `AnimatedImageDrawable.getBounds()`
 *   `(0, 0, iw, ih)`, Android `View.invalidateDrawable()` invalidates 100% of the tile instead
 *   of leaving the rightmost column / bottommost row half-frozen when scrolling stops. */
const tileImgStyleByAnim = new WeakMap<AnimatedNode, WeakMap<Tile, (ImageStyle | undefined)[]>>();
const parkedAnimImgStyleByAnim = new WeakMap<AnimatedNode, ImageStyle>();

function parkedAnimImageStyle(opacityAnim: AnimatedNode): ImageStyle {
  let cached = parkedAnimImgStyleByAnim.get(opacityAnim);
  if (cached === undefined) {
    cached = {
      width: "100%",
      height: "100%",
      opacity: opacityAnim,
      objectFit: "cover",
    };
    parkedAnimImgStyleByAnim.set(opacityAnim, cached);
  }
  return cached;
}

function tileImageStyle(
  tile: Tile | null,
  photoIndex: number,
  tier: number,
  alternate: boolean,
  opacityAnim: AnimatedNode,
): ImageStyle {
  if (tile === null || tile.width <= 0 || tile.height <= 0) {
    return parkedAnimImageStyle(opacityAnim);
  }
  const variant = ((tier & 3) << 1) | (alternate ? 1 : 0);
  let byTile = tileImgStyleByAnim.get(opacityAnim);
  if (byTile === undefined) {
    byTile = new WeakMap<Tile, (ImageStyle | undefined)[]>();
    tileImgStyleByAnim.set(opacityAnim, byTile);
  }
  let variants = byTile.get(tile);
  if (variants !== undefined) {
    const cached = variants[variant];
    if (cached !== undefined) return cached;
  }

  const photo = photos[photoIndex];
  const size = photo ? sizes[photo.sourceId] : undefined;
  if (!photo || !size || !size.width || !size.height) {
    return parkedAnimImageStyle(opacityAnim);
  }

  const maxSide = animatedMaxSideForSource(photo.sourceId, tier, alternate);
  const longer = Math.max(size.width, size.height);
  const s = longer <= maxSide ? 1 : maxSide / longer;
  const iw = Math.max(1, Math.round(size.width * s));
  const ih = Math.max(1, Math.round(size.height * s));
  const dpr = Math.max(1, pixelRatio());
  const imgW = Math.max(1, iw / dpr);
  const imgH = Math.max(1, ih / dpr);
  const scale = Math.max(tile.width / imgW, tile.height / imgH);
  const dx = (tile.width - imgW * scale) * photo.cropX;
  const dy = (tile.height - imgH * scale) * photo.cropY;

  const style: ImageStyle = {
    position: "absolute",
    left: 0,
    top: 0,
    width: imgW,
    height: imgH,
    opacity: opacityAnim,
    transformOrigin: "0 0",
    transform: [
      { translateX: dx },
      { translateY: dy },
      { scaleX: scale },
      { scaleY: scale },
    ],
    objectFit: "cover",
    objectPosition: positionOf(photoIndex, photo),
  };

  if (variants === undefined) {
    variants = new Array<ImageStyle | undefined>(8);
    byTile.set(tile, variants);
  }
  variants[variant] = style;
  return style;
}

function slotPhotoIndex(
  slot: PooledSlot,
  offset: number,
  indexMap?: readonly number[],
): number {
  return slot.tile ? resolveMappedIndex(slot.tile.index, offset, indexMap) : slot.lastIndex;
}

function failedTileStyle(slot: PooledSlot, opacity: number): ViewStyle {
  const tile = slot.tile;
  const w = tile ? tile.width : slot.lastWidth;
  const h = tile ? tile.height : slot.lastHeight;
  return {
    position: "absolute",
    left: 0,
    top: 0,
    width: w > 0 ? w : FOCAL_BASE,
    height: h > 0 ? h : FOCAL_BASE,
    backgroundColor: token("m3-surface-container-highest"),
    opacity: tile ? opacity : 0,
    transform: [
      { translateX: tile ? tile.left : -9999 },
      { translateY: tile ? tile.top : -9999 },
    ],
  };
}

/** One photograph/sticker:
 * - `props.slot.kind` (`"a"` | `"i"` | `"f"`) is immutable for each `slotKey`, so `<Each>`
 *   never cross-recycles incompatible native view structures.
 * - Every `props.slot` / `slotPhotoIndex` read runs strictly inside reactive JSX prop expressions
 *   (NSH evaluates a component body only once per `slotKey`), guaranteeing recycled slots update
 *   `src`, `placeholder`, and `style` synchronously on every scroll direction.
 * - Animated stickers wrap `<Image>` in a positioned `<View>` so Android `Mounter.inSight`
 *   checks tile bounds instead of the scrolled `PlaneView` container, and bind `opacityAnim`
 *   on the leaf `<Image>` for zero-diff, zero-saveLayer crossfades.
 * - Static stickers render a single flat positioned `<Image>` (halving View/RenderNode count)
 *   with quantized leaf opacity during active pinch crossfades. */
function TileView(props: {
  slot: PooledSlot;
  opacity: number;
  opacityAnim: AnimatedNode;
  visible: boolean;
  alternate: boolean;
  offset: number;
  indexMap?: readonly number[];
  active: () => boolean;
}) {
  const kind = props.slot.kind;
  const index = () => {
    tierReadySignal();
    return slotPhotoIndex(props.slot, props.offset, props.indexMap);
  };
  if (kind === "f") {
    return <View style={failedTileStyle(props.slot, props.opacity)} />;
  }
  if (kind === "i") {
    return (
      <Image
        src={srcFor(index(), props.slot.tier, false, false)}
        placeholder={placeholderFor(index())}
        fadeDuration={0}
        style={
          props.slot.tile
            ? staticTileImageStyle(props.slot.tile, props.offset, props.opacity, props.indexMap)
            : parkedImageStyle(props.slot.lastWidth, props.slot.lastHeight)
        }
      />
    );
  }
  return (
    <View
      style={
        props.slot.tile
          ? tileBoxStyle(props.slot.tile, props.offset, props.indexMap)
          : parkedStyle(props.slot.lastWidth, props.slot.lastHeight)
      }
    >
      <Image
        src={srcFor(
          index(),
          props.slot.tier,
          props.active() && props.slot.tile !== null && props.visible,
          props.alternate,
        )}
        placeholder={placeholderFor(index())}
        fadeDuration={0}
        style={tileImageStyle(
          props.slot.tile,
          index(),
          props.slot.tier,
          props.alternate,
          props.opacityAnim,
        )}
      />
    </View>
  );
}

/** One zoom level:
 * - Outer and inner containers BOTH stay strictly at opacity 1 (never triggers Android's
 *   offscreen `saveLayer` bounded to `[0, 0, W, H]`, which would clip tiles outside the first
 *   screen when scrolled or scaled during pinch crossfades) and NEVER use `display: "none"`
 *   (`View.GONE`), because Android `<Image>` views under a GONE parent skip layout/decode.
 * - Pre-warm planes (`opacity <= 0`) park offscreen via compositor `translateX (-99999)`.
 * - Inner container drives translate/scale through native `AnimatedValue`s; crossfade opacity
 *   is applied directly on disjoint leaf `<Image>` tiles (via `op.anim` for animated tiles and
 *   quantized leaf alpha for static tiles). */
function PlaneView(props: {
  plane: Plane;
  frame: () => Frame;
  offset: number;
  indexMap?: readonly number[];
  active: () => boolean;
}) {
  const pool = createSlotPool(props.offset, () => props.indexMap);
  cleanup(() => pool.releaseAll());

  const tx = makeChannel(0);
  const ty = makeChannel(0);
  const sx = makeChannel(1);
  const sy = makeChannel(1);
  const op = makeChannel(1);

  function syncPlane(plane: Plane): PooledSlot[] {
    const offscreen = plane.opacity <= 0 ? -99999 : 0;
    const alpha = plane.opacity <= 0.005 ? 0 : plane.opacity >= 0.995 ? 1 : plane.opacity;
    tx.set(plane.left + plane.offsetX + offscreen);
    ty.set(plane.top + plane.offsetY);
    sx.set(plane.sx);
    sy.set(plane.sy);
    op.set(alpha);
    return pool.sync(plane, props.frame());
  }

  return (
    <View
      style={{
        position: "absolute",
        left: 0,
        top: 0,
        right: 0,
        bottom: 0,
        pointerEvents: props.plane.opacity <= 0 ? "none" : "auto",
      }}
    >
      <View
        style={{
          position: "absolute",
          left: 0,
          top: 0,
          right: 0,
          bottom: 0,
          transformOrigin: "0 0",
          transform: [
            { translateX: tx.anim },
            { translateY: ty.anim },
            { scaleX: sx.anim },
            { scaleY: sy.anim },
          ],
        }}
      >
        <Each of={syncPlane(props.plane)} key={(slot: PooledSlot) => slot.slotKey}>
          {(slot: () => PooledSlot) => (
            <TileView
              slot={slot()}
              opacity={props.plane.opacity}
              opacityAnim={op.anim}
              visible={props.plane.opacity > 0.005}
              alternate={props.frame().morphing && props.plane.opacity < 0.995}
              offset={props.offset}
              indexMap={props.indexMap}
              active={props.active}
            />
          )}
        </Each>
      </View>
    </View>
  );
}

/** The anchored photograph during active pinch morphing, bound to a static ready tier so
 * unmounting FocalView on pinch settle never shares or stops a tile's AnimatedImageDrawable. */
function FocalView(props: { focal: Focal; offset: number; indexMap?: readonly number[] }) {
  let heldSource = -1;
  let heldTier = -1;
  cleanup(() => {
    if (heldSource >= 0) releaseSourceTier(heldSource, heldTier);
  });

  function resolveFocalTier(focal: Focal): number {
    tierReadySignal();
    const photoIndex = resolveMappedIndex(focal.index, props.offset, props.indexMap);
    const srcId = sourceIdOf(photoIndex);
    const desired = focal.w >= 240 ? 0 : focal.w >= 100 ? 1 : focal.w >= 60 ? 2 : 3;
    const ready = resolveReadyTier(photoIndex, desired, true);
    if (srcId !== heldSource || ready !== heldTier) {
      if (heldSource >= 0) releaseSourceTier(heldSource, heldTier);
      retainSourceTier(srcId, ready);
      heldSource = srcId;
      heldTier = ready;
    }
    return ready;
  }

  return (
    <Image
      src={srcFor(resolveMappedIndex(props.focal.index, props.offset, props.indexMap), resolveFocalTier(props.focal), false)}
      placeholder={placeholderFor(resolveMappedIndex(props.focal.index, props.offset, props.indexMap))}
      fadeDuration={0}
      style={focalStyle(props.focal, props.offset, props.indexMap)}
    />
  );
}

/** The white ring a tap leaves on a photograph. */
function RingView(props: { ring: Ring }) {
  return (
    <View
      style={{
        position: "absolute",
        left: props.ring.x,
        top: props.ring.y,
        width: props.ring.w,
        height: props.ring.h,
        borderWidth: 2,
        borderColor: props.ring.color,
        pointerEvents: "none",
      }}
    />
  );
}

/** The mosaic: every plane, then the anchored photograph, then the ring. */
export function Grid(props: { frame?: () => Frame; offset?: number; indexMap?: readonly number[]; active?: () => boolean } = {}) {
  const getFrame = props.frame ?? frameSignal;
  const offset = props.offset ?? 0;
  const isActive = props.active ?? (() => true);
  return (
    <View style={{ position: "absolute", left: 0, top: 0, right: 0, bottom: 0, overflow: "hidden" }}>
      <Each of={getFrame().planes} key={(plane: Plane) => plane.key}>
        {(plane: () => Plane) => (
          <PlaneView plane={plane()} frame={getFrame} offset={offset} indexMap={props.indexMap} active={isActive} />
        )}
      </Each>
      <If when={getFrame().focal}>
        {(focal) => <FocalView focal={focal()} offset={offset} indexMap={props.indexMap} />}
      </If>
      <If when={getFrame().ring}>
        {(ring) => <RingView ring={ring()} />}
      </If>
      <If when={selectionModeSignal()}>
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
          <Each of={getFrame().rects} key={(r: Rect) => String(r.index)}>
            {(rect: () => Rect) => {
              const selected = () => {
                selectedStickerIdsSignal();
                const globalIdx = resolveMappedIndex(rect().index, offset, props.indexMap);
                return globalIdx >= 0 && isPhotoSelected(globalIdx);
              };
              const badgeSize = () => Math.max(18, Math.min(24, Math.round(rect().w * 0.24)));
              return (
                <View
                  style={{
                    position: "absolute",
                    left: rect().x,
                    top: rect().y,
                    width: rect().w,
                    height: rect().h,
                    borderWidth: selected() ? 3 : 0,
                    borderColor: token("m3-primary"),
                    backgroundColor: selected() ? "rgba(0,0,0,0.18)" : "transparent",
                  }}
                >
                  <View
                    style={{
                      position: "absolute",
                      top: 6,
                      right: 6,
                      width: badgeSize(),
                      height: badgeSize(),
                      borderRadius: 999,
                      alignItems: "center",
                      justifyContent: "center",
                      backgroundColor: selected()
                        ? token("m3-primary")
                        : "rgba(0,0,0,0.34)",
                      borderWidth: selected() ? 0 : 1.5,
                      borderColor: "rgba(255,255,255,0.92)",
                    }}
                  >
                    <If when={selected()}>
                      <Icon source={CHECK} size={Math.max(12, badgeSize() - 8)} color="onPrimary" />
                    </If>
                  </View>
                </View>
              );
            }}
          </Each>
        </View>
      </If>
    </View>
  );
}

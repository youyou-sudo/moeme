// The layout math, verbatim from the source prototype.

import { COUNT, LEVELS, clamp, gapFor, mix, mod } from "./constants";
import { photos, prefix } from "./photos";

export interface Box {
  x: number;
  y: number;
  w: number;
  h: number;
}

/** The column/row stride (tile + gap) of a square grid level (`c > 1`). */
export function pitchFor(level: number, W: number): number {
  const c = LEVELS[level];
  return (W + gapFor(c)) / c;
}

/**
 * Scale factors for `level` during a crossfade between `a` and `b` at fraction `t`.
 *
 * Between two square grid levels (`a >= 1`), scaling by pitch ratio keeps every row
 * and column stride identical across both planes (`pitchA * sxA === pitchB * sxB`),
 * preventing cumulative multi-pixel grid-line drift (most visible at 9 <-> 13 columns).
 * For level 0 (variable-ratio single column), scale matches the anchored tile box.
 */
export function planeScale(
  level: number,
  a: number,
  b: number,
  t: number,
  W: number,
  p: Box,
  box: Box,
): { sx: number; sy: number } {
  if (a >= 1) {
    const targetPitch = mix(pitchFor(a, W), pitchFor(b, W), t);
    const s = targetPitch / pitchFor(level, W);
    return { sx: s, sy: s };
  }
  return { sx: p.w / box.w, sy: p.h / box.h };
}

/**
 * Where record `i` sits at `level`, in the level's own coordinates.
 *
 * `drops[level]` leading records are hidden at this level (they play no part in the
 * zoom), so record `i` sits in cell `i - drops[level]`: subtracting the drop moves
 * the whole mosaic up by exactly one row's worth of cells.
 */
export function layout(
  i: number,
  level: number,
  W: number,
  drops: readonly number[],
  startIndex = 0,
): Box {
  const c = LEVELS[level];
  const gap = gapFor(c);
  if (c === 1) {
    const pIdx = startIndex + i;
    return {
      x: 0,
      y: W * (prefix[pIdx] - prefix[startIndex]) + gap * i,
      w: W,
      h: W * photos[pIdx].ratio,
    };
  }
  const pitch = (W + gap) / c;
  const size = pitch - gap;
  const j = i - drops[level];
  return { x: mod(j, c) * pitch, y: Math.floor(j / c) * pitch, w: size, h: size };
}

/** Fraction below which a zoom value is treated as its nearest integer level. */
export const Z_EPS = 1e-6;

/** The interpolated box of `i` at the (fractional) zoom `value`. */
export function geometry(
  i: number,
  value: number,
  W: number,
  drops: readonly number[],
  startIndex = 0,
): Box {
  const a = Math.floor(value);
  const b = Math.min(a + 1, 4);
  const t = value - a;
  if (t <= Z_EPS || a === b) return layout(i, a, W, drops, startIndex);
  if (t >= 1 - Z_EPS) return layout(i, b, W, drops, startIndex);
  const p = layout(i, a, W, drops, startIndex);
  const q = layout(i, b, W, drops, startIndex);
  return { x: mix(p.x, q.x, t), y: mix(p.y, q.y, t), w: mix(p.w, q.w, t), h: mix(p.h, q.h, t) };
}

/** The height of the whole plane at one level. */
export function one(
  W: number,
  level: number,
  drops: readonly number[],
  startIndex = 0,
  count = COUNT,
): number {
  if (count <= 0) return 0;
  const c = LEVELS[level];
  if (c === 1) {
    return W * (prefix[startIndex + count] - prefix[startIndex]) + gapFor(1) * Math.max(0, count - 1);
  }
  return Math.max(0, Math.ceil((count - drops[level]) / c) * ((W + gapFor(c)) / c) - gapFor(c));
}

export function totalHeight(
  W: number,
  z: number,
  drops: readonly number[],
  startIndex = 0,
  count = COUNT,
): number {
  const a = Math.floor(z);
  const b = Math.min(a + 1, 4);
  const t = z - a;
  if (t <= Z_EPS || a === b) return one(W, a, drops, startIndex, count);
  if (t >= 1 - Z_EPS) return one(W, b, drops, startIndex, count);
  return mix(one(W, a, drops, startIndex, count), one(W, b, drops, startIndex, count), t);
}

export function maxScroll(
  W: number,
  H: number,
  z: number,
  drops: readonly number[],
  startIndex = 0,
  count = COUNT,
): number {
  return Math.max(0, totalHeight(W, z, drops, startIndex, count) - H);
}

/**
 * How many leading records the level must hide so that record index's point u
 * (0..1 across the tile) lands as close as possible to the screen x pivotX.
 * Always in [0, min(c - 1, index)]: the anchor itself is never hidden and at
 * most one row's worth of photos is dropped.
 */
export function dropFor(index: number, u: number, pivotX: number, level: number, W: number): number {
  const c = LEVELS[level];
  if (c === 1) return 0;
  const pitch = (W + gapFor(c)) / c;
  const size = pitch - gapFor(c);
  const col = clamp(Math.round((pivotX - u * size) / pitch), 0, Math.min(c - 1, index));
  return mod(index - col, c);
}

/** The drops of every level for one zoom: the anchor's point pinned to pivotX. */
export function dropsFor(index: number, u: number, pivotX: number, W: number): number[] {
  return LEVELS.map((_c, level) => dropFor(index, u, pivotX, level, W));
}

/** The smallest `lo` with W*(prefix[startIndex+mid]-prefix[startIndex]) + gapFor(1)*mid >= y, less one. */
export function lowerBound(y: number, W: number, startIndex = 0, count = COUNT): number {
  let lo = 0;
  let hi = count;
  const basePrefix = prefix[startIndex];
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (W * (prefix[startIndex + mid] - basePrefix) + gapFor(1) * mid < y) lo = mid + 1;
    else hi = mid;
  }
  return Math.max(0, lo - 1);
}

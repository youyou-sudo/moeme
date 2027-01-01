// The one mutable engine: state machine, rAF loop, gestures, controls and the demo.

import { batch, createAnimatedValue, signal } from "nsh";
import type { GestureResponderEvent, KeyEvent, PinchEvent, ViewRef, WheelEvent } from "nsh";
import { COUNT, DAY_SIZE, LEVELS, MAX_ZOOM_LEVEL, MIN_ZOOM_LEVEL, clamp, mix } from "./constants";
import { computeFrame, hitTest, hitTestTile, tilesHeldBack, type Frame } from "./frame";
import { hasPendingTierUpgrades, setAllowTierUpgrades } from "./Grid";
import { Z_EPS, geometry, layout, lowerBound, maxScroll, pitchFor, planeScale } from "./layout";
import {
  IDLE_SWEEP_DELAY_MS,
  MAX_EVICTIONS_PER_SWEEP,
  PRIORITY_NEAR,
  PRIORITY_VISIBLE,
  TIER_M,
  TIER_ORIG,
  addTierReadyListener,
  advanceLoadEpoch,
  formatDate,
  getHeavyLruBytes,
  getPendingLoadCount,
  initMemoryBudget,
  loadPhotos,
  memoryBudget,
  photos,
  requestTierNow,
  scheduleTierLoads,
  sweepHeavyLru,
  tierForLevel,
  type TierLoadRequest,
} from "./photos";
import { createState, type GridState, type Point, type Rect } from "./state";
import { strings, type Lang } from "../i18n";
import { metricsEnabled, recordFrame, toggleMetrics } from "../debug/performance";
import { currentMotionPolicy } from "../motion/policy";
import { scaleFromDistance, stepScale, zoomForScale } from "./input/pinch";
import { scrollPoints, zoomDelta } from "./input/wheel";
import { MIN_FLING_VELOCITY, STOP_VELOCITY, coastDistance, decayedVelocity, flingVelocity } from "./motion/fling";
import { monotonicNow } from "./motion/clock";
import { velocityTracker } from "./motion/velocity";
import { dropsForZoom, hasHiddenLeading, normalizedDrops, trackTop } from "./control/restore";
import { DEMO_REST_MS, DEMO_TARGETS, DEMO_ZOOM_MS } from "./control/zoom";

// The engine keeps the state; the modules under input/, motion/ and control/ hold
// the pure pieces. Everything they define that used to live here is re-exported so
// imports elsewhere (and the tests) keep working.
export { DECELERATION_RATE, MAX_FLING_VELOCITY, MIN_FLING_VELOCITY, STOP_VELOCITY, coastDistance } from "./motion/fling";
export { STALE_RELEASE_MS, VELOCITY_WINDOW_MS, MIN_SAMPLE_GAP_MS, velocityTracker } from "./motion/velocity";
export { hasHiddenLeading } from "./control/restore";

const EMPTY_FRAME: Frame = {
  planes: [],
  focal: null,
  ring: null,
  rects: [],
  dateIndex: 0,
  z: 1,
  level: 1,
  columns: 3,
  morphing: false,
  ringAlive: false,
};

export interface Hud {
  dateText: string;
  /** The record the date text was built from (exact within its day group). */
  dateIndex: number;
  columns: number;
  canZoomOut: boolean;
  canZoomIn: boolean;
  morphing: boolean;
}

/** Screen-space source tile rectangle (in surface coordinates) for PhotoViewer container transform. */
export interface ViewerOriginRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

/** The photo the detail overlay shows, or null when it is closed. */
export const viewerSignal = signal<number | null>(null);
/** Active slice bounds `[start, start + count)` for the detail viewer (full wall or open album). */
export const viewerRangeSignal = signal<{ start: number; count: number }>({ start: 0, count: 0 });
/** Source tile rect in root surface coordinates for container-transform open/close animations. */
export const viewerOriginSignal = signal<ViewerOriginRect | null>(null);

let activeViewerRectResolver: ((globalIndex: number) => ViewerOriginRect | null) | null = null;

/** Resolves the current visible screen rect of `globalIndex` in whichever grid opened the viewer. */
export function resolveViewerOriginRect(globalIndex: number): ViewerOriginRect | null {
  return activeViewerRectResolver ? activeViewerRectResolver(globalIndex) : null;
}
/** The slider's settled value, updated only when not actively pinching/animating so
 * native Slider never triggers relayouts mid-pinch. */
export const zoomValueSignal = signal<number>(3);
/** Native compositor-driven slider fill scale (0..1), updated at 120 Hz with zero relayout. */
export const zoomFillScale = createAnimatedValue(3 / 4);
let lastZoomFill = 3 / 4;
export const langSignal = signal<Lang>("zh");
export const playingSignal = signal(false);
export const hintSignal = signal(true);
export const announceSignal = signal("");

let primaryZoomSettledListener: ((level: number) => void) | null = null;
let primaryTileTapListener: ((photoIndex: number) => boolean | void) | null = null;

export interface TileDragSelectHandlers {
  /** Whether gallery multi-select mode is currently active. */
  isActive?: () => boolean;
  /** Called when a tile is long-pressed (or circle-dragged in selection mode); return true to start an active drag-select session. */
  onBegin: (globalIndex: number) => boolean;
  /** Called as the finger drags across tiles during an active drag-select session. */
  onMove: (globalIndex: number) => void;
  /** Called when the finger lifts or cancels after an active drag-select session. */
  onEnd: () => void;
  /** Called on single tap; return true if selection mode handled the tap (suppress PhotoViewer). */
  onTap: (globalIndex: number) => boolean;
}

let tileDragSelectHandlers: TileDragSelectHandlers | null = null;

/** Registers gallery multi-select long-press & drag-range selection handlers (main app). */
export function setTileDragSelectHandlers(handlers: TileDragSelectHandlers | null): void {
  tileDragSelectHandlers = handlers;
}

/** Registers a callback invoked whenever the primary Home grid settles on an integer zoom level. */
export function setPrimaryZoomSettledListener(fn: ((level: number) => void) | null): void {
  primaryZoomSettledListener = fn;
}

/** Registers an optional callback for single taps on tiles in the primary Home grid. Return true to suppress opening PhotoViewer. */
export function setPrimaryTileTapListener(
  fn: ((photoIndex: number) => boolean | void) | null,
): void {
  primaryTileTapListener = fn;
}

function t() {
  return strings(langSignal());
}

function sleep(ms: number): Promise<void> {
  return new Promise<void>((resolve) => { setTimeout(resolve, ms); });
}

/** Minimum duration (seconds) for a full 0 <-> 1 crossfade so rapid pinches never flicker. */
const FADE_DURATION_S = 0.18;
/** Minimum gap (ms) between direct touchMove commits (~1 commit per 120 Hz VSync). */
const TOUCH_COMMIT_COALESCE_MS = 6;

/** The ease-out shape's constant: a bigger k leaves faster and settles harder. */
const EASE_K = 8.2;
/** The normalization that makes ease(1) exactly 1. */
const EASE_BASE = 1 - (1 + EASE_K) * Math.exp(-EASE_K);

/** The eased progress the animations use. */
function ease(x: number): number {
  return (1 - (1 + EASE_K * x) * Math.exp(-EASE_K * x)) / EASE_BASE;
}

/** Pinch speed threshold (zoom levels/sec) above which Tier 0/1 decoding is gated off. */
export const HIGH_PINCH_VELOCITY = 1.6;

export type InteractionPhase = "idle" | "scrolling" | "pinching" | "settling";

/** Pure helper: determines current interaction phase from engine state flags. */
export function computeInteractionPhase(
  pinching: boolean,
  animating: boolean,
  scrolling: boolean,
): InteractionPhase {
  if (pinching) return "pinching";
  if (animating) return "settling";
  if (scrolling) return "scrolling";
  return "idle";
}

/** Pure helper: true when active pinching exceeds HIGH_PINCH_VELOCITY (caps decoding to Tier 2). */
export function isHighSpeedPinch(phase: InteractionPhase, zoomVelocity: number): boolean {
  return phase === "pinching" && Math.abs(zoomVelocity) > HIGH_PINCH_VELOCITY;
}

/**
 * Builds center-first heavy-tier decode requests for `level` around `(scroll, W, H)`:
 * visible center tiles first, then visible edge tiles, then +/-1 page preload tiles.
 */
export function buildCenterFirstRequests(
  level: number,
  scroll: number,
  W: number,
  H: number,
  drops: readonly number[],
  startIndex = 0,
  count = COUNT,
): TierLoadRequest[] {
  const tier = tierForLevel(level);
  if (tier > TIER_M || count <= 0) return [];
  const y0 = Math.max(0, scroll - H);
  const y1 = scroll + 2 * H;
  const cx = W * 0.5;
  const cy = scroll + H * 0.44;
  const c = LEVELS[level];
  const out: TierLoadRequest[] = [];

  if (c === 1) {
    const start = Math.max(0, lowerBound(y0, W, startIndex, count));
    const end = Math.min(count, lowerBound(y1, W, startIndex, count) + 2);
    for (let i = start; i < end; i++) {
      const box = layout(i, 0, W, drops, startIndex);
      const dy = (box.y + box.h * 0.5) - cy;
      const onScreen = box.y + box.h >= scroll && box.y <= scroll + H;
      out.push({ photoIndex: startIndex + i, tier, dist: Math.abs(dy), priority: onScreen ? PRIORITY_VISIBLE : PRIORITY_NEAR });
    }
  } else {
    const pitch = pitchFor(level, W);
    const drop = drops[level];
    const maxRow = Math.ceil((count - drop) / c) - 1;
    const r0 = Math.max(0, Math.floor(y0 / pitch));
    const r1 = Math.min(maxRow, Math.floor(y1 / pitch));
    for (let row = r0; row <= r1; row++) {
      const rowTop = row * pitch;
      const onScreen = rowTop + pitch >= scroll && rowTop <= scroll + H;
      const rowY = (row + 0.5) * pitch;
      const dy = rowY - cy;
      const rowBase = row * c + drop;
      for (let col = 0; col < c; col++) {
        const i = rowBase + col;
        if (i >= count) continue;
        const dx = (col + 0.5) * pitch - cx;
        out.push({ photoIndex: startIndex + i, tier, dist: Math.hypot(dx, dy), priority: onScreen ? PRIORITY_VISIBLE : PRIORITY_NEAR });
      }
    }
  }
  out.sort((a, b) => a.priority - b.priority || a.dist - b.dist);
  return out;
}

export interface GridEngineOptions {
  /** First index in `photos[]` included in this grid slice (default 0). */
  startIndex?: number;
  /** Number of photos in this grid slice (default `COUNT`). */
  count?: number;
  /** Optional mapping from local tile index (0..count-1) to global `photos[]` index (for Favorites / Recent). */
  indexMap?: () => readonly number[] | undefined;
  /** Local index (0..count-1) scrolled to on initial load (default 0). */
  initialIndex?: number;
  /** Primary Home engine updates shared chrome signals (zoom slider, hints, demo). */
  primary?: boolean;
}

/**
 * Creates an independent instance of the photo grid engine scoped to
 * `photos[startIndex .. startIndex + count - 1]` (or `options.indexMap`). Both Home and
 * CategoryDetailPage run the exact same state machine, rAF loop, pinch-to-zoom morphing, and fling physics.
 */
export function createGridEngine(options: GridEngineOptions = {}) {
  let startIndex = options.startIndex ?? 0;
  let count = options.count ?? (photos.length > 0 ? photos.length : COUNT);
  let initialIndex = options.initialIndex ?? 0;
  const primary = options.primary ?? false;
  const getIndexMap = options.indexMap;

  function resolvePhotoIndex(localIndex: number): number {
    const map = getIndexMap?.();
    if (map !== undefined) {
      return localIndex >= 0 && localIndex < map.length ? map[localIndex] : -1;
    }
    return startIndex + localIndex;
  }

  const state: GridState = createState(startIndex, count);
  const frameSignal = signal<Frame>(EMPTY_FRAME);
  const hudSignal = signal<Hud>({
    dateText: formatDate(startIndex, "zh"),
    dateIndex: startIndex,
    columns: 3,
    canZoomOut: true,
    canZoomIn: true,
    morphing: false,
  });
  const emptySignal = signal(false);
  const readySignal = signal(false);

  let dateIndex = -1;
  let dateLang: Lang = "zh";
  let dateText = "";
  /** Explicit target index set by jumpToIndex so mid-row/bottom-clamped category jumps stay locked until manual scroll. */
  let pinnedDateIndex: number | null = null;
  let viewportRef: ViewRef | null = null;
  let disposed = false;
  let unsubTierReady: (() => void) | null = null;

  function maxScrollNow(z = state.z): number {
    return maxScroll(state.W, state.H, z, state.drops, startIndex, count);
  }

  let frameDirty = true;
  let dragMaxScroll = 0;
  let touchStoppedFling = false;
  let pendingPinchZ = 0;
  let pendingPinchX = 0;
  let pendingPinchY = 0;
  let hasPendingPinch = false;
  let pendingRangeZ = 0;
  let hasPendingRange = false;
  let lastInputAt = 0;
  let lastTouchCommitAt = 0;
  let externalSyncing = false;
  let pendingExternalZoom: { level: number; animate: boolean } | null = null;

  function isInteracting(): boolean {
    return (
      state.pinch !== null
      || state.zoomSession !== null
      || (state.animation !== null && !externalSyncing)
      || state.drag !== null
      || state.fling !== null
      || state.demoPlaying
    );
  }

  function requestFrame(): void {
    if (disposed) return;
    frameDirty = true;
    if (!state.raf) state.raf = requestAnimationFrame(tick);
  }

  function keepFrameAlive(): void {
    if (disposed) return;
    if (!state.raf) state.raf = requestAnimationFrame(tick);
  }

  let schedLevel = -1;
  let schedBucket = -1;
  let schedW = -1;
  let schedH = -1;
  let schedGated = false;
  let zoomVelocity = 0;
  let prevTickZ = 1;
  let lastComputeMs = 0;
  let idleSweepTimer = 0;

  function cancelIdleSweep(): void {
    if (idleSweepTimer) {
      clearTimeout(idleSweepTimer);
      idleSweepTimer = 0;
    }
  }

  function scheduleIdleSweep(delayMs: number = IDLE_SWEEP_DELAY_MS, continuing = false): void {
    cancelIdleSweep();
    if (disposed) return;
    idleSweepTimer = setTimeout(() => {
      idleSweepTimer = 0;
      if (
        !disposed
        && state.animation === null
        && state.fling === null
        && state.pinch === null
        && state.drag === null
        && state.zoomSession === null
      ) {
        const budget = memoryBudget();
        const triggerWatermark = continuing ? budget.lowWatermark : budget.highWatermark;
        const evicted = sweepHeavyLru(triggerWatermark, budget.lowWatermark, MAX_EVICTIONS_PER_SWEEP);
        if (evicted >= MAX_EVICTIONS_PER_SWEEP && getHeavyLruBytes() > budget.lowWatermark) {
          scheduleIdleSweep(50, true);
        }
      }
    }, delayMs);
  }

  function updateDecodeScheduler(phase: InteractionPhase): void {
    const gated = isHighSpeedPinch(phase, zoomVelocity);
    const allowTier0 = !gated && (phase === "idle" || phase === "settling" || Math.abs(zoomVelocity) < 0.6);
    setAllowTierUpgrades(!gated, allowTier0);
    if (gated) {
      if (!schedGated) {
        schedGated = true;
        advanceLoadEpoch();
      }
      return;
    }

    const targetLevel = state.animation ? Math.round(state.animation.to) : Math.round(state.z);
    const bucket = Math.floor(state.scroll / Math.max(1, state.H * 0.25));
    if (
      !schedGated
      && targetLevel === schedLevel
      && bucket === schedBucket
      && state.W === schedW
      && state.H === schedH
    ) {
      return;
    }
    schedGated = false;
    schedLevel = targetLevel;
    schedBucket = bucket;
    schedW = state.W;
    schedH = state.H;

    const epoch = advanceLoadEpoch();
    const rawRequests = buildCenterFirstRequests(
      targetLevel,
      state.scroll,
      state.W,
      state.H,
      state.drops,
      startIndex,
      count,
    );
    const map = getIndexMap?.();
    const requests = map !== undefined
      ? rawRequests
          .map((r) => ({ ...r, photoIndex: resolvePhotoIndex(r.photoIndex - startIndex) }))
          .filter((r) => r.photoIndex >= 0 && r.photoIndex < photos.length)
      : rawRequests;
    if (requests.length > 0) {
      scheduleTierLoads(epoch, requests);
    }
  }

  function publish(now: number, phase: InteractionPhase): void {
    updateDecodeScheduler(phase);
    const measuring = metricsEnabled();
    const computeStart = measuring ? performance.now() : 0;
    const frame = computeFrame(state, now);
    if (measuring) lastComputeMs = performance.now() - computeStart;
    state.rects = frame.rects;
    const busy = state.zoomSession !== null || state.animation !== null;
    const activeZoom = state.pinch !== null || (state.zoomSession !== null && state.zoomSession.kind === "range");
    const lang = langSignal();
    const globalDateIndex = pinnedDateIndex !== null ? pinnedDateIndex : startIndex + frame.dateIndex;
    if ((!frame.morphing && !activeZoom && globalDateIndex !== dateIndex) || lang !== dateLang) {
      dateIndex = globalDateIndex;
      dateLang = lang;
      dateText = formatDate(dateIndex, dateLang);
    }
    const previous = hudSignal();
    const nextColumns = activeZoom ? previous.columns : frame.columns;
    const canZoomOut = activeZoom ? previous.canZoomOut : state.z < MAX_ZOOM_LEVEL - 0.005;
    const canZoomIn = activeZoom ? previous.canZoomIn : state.z > MIN_ZOOM_LEVEL + 0.005;
    const structural = previous.dateIndex !== dateIndex
      || previous.dateText !== dateText
      || previous.columns !== nextColumns
      || previous.canZoomOut !== canZoomOut
      || previous.canZoomIn !== canZoomIn
      || previous.morphing !== frame.morphing;

    const zoomValue = 4 - state.z;
    let writeZoom = false;
    if (primary) {
      const fill = zoomValue / 4;
      if (Math.abs(fill - lastZoomFill) > 0.0002) {
        lastZoomFill = fill;
        zoomFillScale.set(fill);
      }
      const zoomMoved = Math.abs(zoomValueSignal() - zoomValue) > 0.0005;
      writeZoom = zoomMoved && !busy;
    }

    if (structural || writeZoom) {
      batch(() => {
        frameSignal.set(frame);
        if (structural) {
          hudSignal.set({
            dateText,
            dateIndex,
            columns: nextColumns,
            canZoomOut,
            canZoomIn,
            morphing: frame.morphing,
          });
        }
        if (writeZoom) zoomValueSignal.set(zoomValue);
      });
    } else {
      frameSignal.set(frame);
    }
  }

  let lastFadeAt = 0;

  function stepFadeAlpha(now: number): boolean {
    const dt = lastFadeAt ? clamp((now - lastFadeAt) / 1000, 0.001, 0.033) : 0.001;
    lastFadeAt = now;
    let fadeAlive = false;
    const fa = Math.floor(state.z);
    const ft = state.z - fa;
    if (state.anchor && ft > Z_EPS && ft < 1 - Z_EPS) {
      const fu = clamp((ft - 0.06) / 0.88, 0, 1);
      const targetAlpha = 1 - fu * fu * (3 - 2 * fu);
      if (state.fadeAlpha === null || state.fadeLevel !== fa) {
        if (state.fadeLevel >= 0 && fa > state.fadeLevel) {
          state.fadeAlpha = 1;
        } else if (state.fadeLevel >= 0 && fa < state.fadeLevel) {
          state.fadeAlpha = 0;
        } else {
          state.fadeAlpha = targetAlpha;
        }
        state.fadeLevel = fa;
        frameDirty = true;
      }
      const diff = targetAlpha - state.fadeAlpha;
      const maxStep = dt / FADE_DURATION_S;
      if (Math.abs(diff) <= maxStep) {
        if (diff !== 0) {
          state.fadeAlpha = targetAlpha;
          frameDirty = true;
        }
      } else {
        state.fadeAlpha += (diff > 0 ? maxStep : -maxStep);
        frameDirty = true;
        fadeAlive = true;
      }
    } else if (state.fadeAlpha !== null) {
      state.fadeAlpha = null;
      state.fadeLevel = -1;
      frameDirty = true;
    }
    return fadeAlive;
  }

  function commitTouchSameVsync(now: number, phase: InteractionPhase): void {
    if (now - lastTouchCommitAt < TOUCH_COMMIT_COALESCE_MS) {
      requestFrame();
      return;
    }
    const dt = clamp((now - (lastTouchCommitAt || now)) / 1000, 0.001, 0.033);
    lastTouchCommitAt = now;
    const instVel = Math.abs(state.z - prevTickZ) / dt;
    zoomVelocity += (instVel - zoomVelocity) * 0.35;
    prevTickZ = state.z;
    cancelIdleSweep();
    stepFadeAlpha(now);
    frameDirty = false;
    publish(now, phase);
    keepFrameAlive();
  }

  function tick(now: number): void {
    state.raf = 0;
    if (disposed) return;
    const rawDt = state.lastFrame ? now - state.lastFrame : 0;
    const dt = clamp(rawDt / 1000, 0.001, 0.033);
    state.lastFrame = now;
    lastComputeMs = 0;

    if (hasPendingPinch && state.pinch) {
      hasPendingPinch = false;
      applyZoom(pendingPinchZ, { x: pendingPinchX, y: pendingPinchY });
    }
    if (hasPendingRange && state.zoomSession && state.zoomSession.kind === "range") {
      hasPendingRange = false;
      applyZoom(pendingRangeZ);
    }

    if (state.animation) {
      const a = state.animation;
      const done = now - a.start >= a.duration;
      const p = done ? 1 : ease(clamp((now - a.start) / a.duration, 0, 1));
      applyZoomValue(done ? a.to : mix(a.from, a.to, p));
      frameDirty = true;
      if (done) {
        state.animation = null;
        finishZoom();
        a.resolve?.();
      }
    }

    if (state.fling) {
      frameDirty = true;
      const fling = state.fling;
      const bounds = maxScrollNow();
      const target = clamp(state.scroll, 0, bounds);
      if (state.scroll < 0 || state.scroll > bounds) {
        fling.v += ((target - state.scroll) * 155 - fling.v * 23) * dt;
        state.scroll += fling.v * dt;
        if (Math.abs(fling.v) < 4 && Math.abs(state.scroll - target) < 0.5) {
          state.scroll = target;
          fling.v = 0;
          state.fling = null;
        }
      } else {
        state.scroll += coastDistance(fling.v, dt * 1000);
        fling.v = decayedVelocity(fling.v, dt * 1000);
        if (Math.abs(fling.v) < STOP_VELOCITY && state.scroll >= 0 && state.scroll <= bounds) {
          fling.v = 0;
          state.fling = null;
        }
      }
      noteScroll(state.scroll, fling.release);
      maybeRestoreAtTop();
    }

    const fadeAlive = stepFadeAlpha(now);

    const instVel = Math.abs(state.z - prevTickZ) / dt;
    zoomVelocity += (instVel - zoomVelocity) * 0.35;
    prevTickZ = state.z;

    const phase = computeInteractionPhase(
      state.pinch !== null || (state.zoomSession !== null && state.animation === null),
      state.animation !== null,
      state.fling !== null || (state.drag !== null && state.drag.moved),
    );
    if (phase !== "idle") cancelIdleSweep();

    if (frameDirty || frameSignal().ringAlive || tilesHeldBack() || hasPendingTierUpgrades()) {
      frameDirty = false;
      publish(now, phase);
    }

    const activeRange = state.zoomSession !== null && state.zoomSession.kind === "range";
    const activeTouch = (state.pinch !== null || activeRange || (state.drag !== null && state.drag.moved))
      && (now - lastInputAt < 50);
    if (
      state.animation
      || state.fling
      || activeTouch
      || fadeAlive
      || hasPendingTierUpgrades()
      || frameSignal().ringAlive
      || tilesHeldBack()
    ) {
      keepFrameAlive();
    } else {
      state.lastFrame = 0;
      zoomVelocity = 0;
      scheduleIdleSweep();
    }

    if (rawDt > 0 && metricsEnabled()) {
      const frame = frameSignal();
      let tiles = 0;
      for (const plane of frame.planes) tiles += plane.tiles.length;
      recordFrame(rawDt, lastComputeMs, {
        tiles,
        planes: frame.planes.length,
        images: tiles + (frame.focal ? 1 : 0),
        pendingLoads: getPendingLoadCount(),
        cacheBytes: getHeavyLruBytes(),
        z: state.z,
        phase,
      });
    }
  }

  function stopAnimation(normalize = false): void {
    const wasExternal = externalSyncing;
    externalSyncing = false;
    if (state.animation) {
      const a = state.animation;
      state.animation = null;
      a.resolve?.();
    }
    state.fling = null;
    if (normalize) {
      clearTimeout(state.wheelTimer);
      state.wheelTimer = 0;
      if (Math.abs(state.z - Math.round(state.z)) > 0.00001) {
        const p = state.anchor ? geometry(state.anchor.index, state.z, state.W, state.drops, startIndex) : null;
        const focalY = p && state.anchor ? p.y - state.scroll + state.anchor.v * p.h : 0;
        state.z = Math.round(state.z);
        if (state.anchor) {
          const q = geometry(state.anchor.index, state.z, state.W, state.drops, startIndex);
          state.scroll = clamp(q.y + state.anchor.v * q.h - focalY, 0, maxScrollNow());
        }
        state.panX = 0;
        state.zoomSession = null;
        normalizeSettledDrops(state.z);
        if (primary && !wasExternal) primaryZoomSettledListener?.(Math.round(state.z));
        requestFrame();
      } else if (state.zoomSession !== null) {
        state.panX = 0;
        state.zoomSession = null;
        normalizeSettledDrops(Math.round(state.z));
        if (primary && !wasExternal) primaryZoomSettledListener?.(Math.round(state.z));
        requestFrame();
      }
    }
  }

  function makeAnchor(point: Point) {
    const hit = hitTest(state.rects, point.x, point.y);
    if (!hit) return { index: 0, u: 0.5, v: 0.5, point };
    return {
      index: hit.index,
      u: clamp((point.x - hit.x) / hit.w, 0, 1),
      v: clamp((point.y - hit.y) / hit.h, 0, 1),
      point,
    };
  }

  function markInteracted(): void {
    if (primary && hintSignal()) hintSignal.set(false);
  }

  function syncDrops(): void {
    const a = state.anchor;
    if (!a) return;
    state.drops = dropsForZoom(a.index, a.u, clamp(a.point.x, 0, state.W), state.z, state.drops, state.W);
  }

  function normalizeSettledDrops(level: number): void {
    state.drops = normalizedDrops(state.drops, level);
  }

  function noteScroll(scroll: number, delta: number): void {
    const next = trackTop(state.atTop, state.topIntent, scroll, delta);
    state.atTop = next.atTop;
    state.topIntent = next.intent;
  }

  function maybeRestoreAtTop(): boolean {
    if (!state.topIntent || !state.atTop) return false;
    const restored = restoreLeadingPhotos();
    if (restored) state.topIntent = false;
    return restored;
  }

  function restoreLeadingPhotos(): boolean {
    if (state.pinch !== null || state.zoomSession !== null || state.animation !== null) return false;
    const level = Math.round(state.z);
    if (Math.abs(state.z - level) > Z_EPS) return false;
    if (!hasHiddenLeading(state.drops, level)) return false;

    state.drops = [0, 0, 0, 0, 0];
    schedBucket = -1;
    frameDirty = true;
    requestFrame();
    return true;
  }

  function rectForGlobalIndex(globalIndex: number): ViewerOriginRect | null {
    if (!state.originKnown || state.W <= 0 || state.H <= 0) return null;
    const map = getIndexMap?.();
    const localIndex = map !== undefined ? map.indexOf(globalIndex) : globalIndex - startIndex;
    if (localIndex < 0) return null;
    const hit = state.rects.find((r) => r.index === localIndex);
    if (!hit || hit.w <= 0 || hit.h <= 0) return null;
    if (hit.x + hit.w <= 0 || hit.x >= state.W || hit.y + hit.h <= 0 || hit.y >= state.H) {
      return null;
    }
    return {
      x: state.originX + hit.x,
      y: state.originY + hit.y,
      width: hit.w,
      height: hit.h,
    };
  }

  function openViewer(index: number, origin?: ViewerOriginRect | null): void {
    const sliceCount = count > 0 ? count : photos.length;
    const globalIndex = resolvePhotoIndex(index);
    if (globalIndex < 0 || globalIndex >= photos.length) return;
    stopDemo();
    requestTierNow(globalIndex, TIER_ORIG);
    activeViewerRectResolver = rectForGlobalIndex;
    const resolvedOrigin = origin !== undefined ? origin : rectForGlobalIndex(globalIndex);
    viewerRangeSignal.set({ start: getIndexMap?.() ? 0 : startIndex, count: getIndexMap?.() ? photos.length : sliceCount });
    viewerOriginSignal.set(resolvedOrigin);
    viewerSignal.set(globalIndex);
    requestFrame();
  }

  function closeViewer(): void {
    const current = viewerSignal();
    if (current === null) return;
    viewerOriginSignal.set(resolveViewerOriginRect(current));
    viewerSignal.set(null);
    requestFrame();
  }

  function jumpToIndex(recordIndex: number, silent = false): void {
    if (!state.ready || count <= 0) return;
    const level = Math.round(state.z);
    const target = clamp(recordIndex, 0, count - 1);
    stopDemo();
    clearTimeout(state.wheelTimer);
    state.wheelTimer = 0;
    hasPendingPinch = false;
    hasPendingRange = false;
    state.pinch = null;
    state.drag = null;
    state.pointers.clear();
    touchStoppedFling = false;
    stopAnimation(true);
    state.zoomSession = null;
    state.anchor = null;
    state.panX = 0;
    state.drops = [0, 0, 0, 0, 0];
    state.scroll = clamp(layout(target, level, state.W, state.drops, startIndex).y, 0, maxScrollNow());
    state.selection = { index: target, time: monotonicNow() };
    pinnedDateIndex = startIndex + target;
    noteScroll(state.scroll, 0);
    state.topIntent = false;
    schedBucket = -1;
    if (!silent) {
      announceSignal.set(t().jumpTo(formatDate(startIndex + target, langSignal())));
    }
    publish(monotonicNow(), "idle");
    requestFrame();
  }

  function jumpToDate(day: number): void {
    jumpToIndex(day * DAY_SIZE, false);
  }

  function syncWallCount(
    nextCount: number,
    jumpToRecord?: number | null,
    nextStartIndex?: number,
  ): void {
    const safeCount = Math.max(0, nextCount);
    if (nextStartIndex !== undefined) {
      startIndex = Math.max(0, nextStartIndex);
      state.startIndex = startIndex;
    }
    count = safeCount;
    state.count = safeCount;
    if (jumpToRecord !== undefined && jumpToRecord !== null) {
      initialIndex = clamp(jumpToRecord, 0, Math.max(0, safeCount - 1));
    }
    schedLevel = -1;
    schedBucket = -1;
    dateIndex = -1;
    if (!state.ready) return;
    emptySignal.set(photos.length === 0 || safeCount === 0);
    const level = Math.round(state.z);
    state.drops = [0, 0, 0, 0, 0];
    if (jumpToRecord !== undefined && jumpToRecord !== null && safeCount > 0) {
      stopDemo();
      hasPendingPinch = false;
      hasPendingRange = false;
      state.pinch = null;
      state.drag = null;
      state.pointers.clear();
      touchStoppedFling = false;
      stopAnimation(true);
      state.zoomSession = null;
      state.anchor = null;
      state.panX = 0;
      const target = clamp(jumpToRecord, 0, safeCount - 1);
      state.scroll = clamp(layout(target, level, state.W, state.drops, startIndex).y, 0, maxScrollNow());
      state.selection = { index: target, time: monotonicNow() };
      pinnedDateIndex = startIndex + target;
      noteScroll(state.scroll, 0);
      state.topIntent = false;
    } else {
      pinnedDateIndex = null;
      state.scroll = clamp(state.scroll, 0, maxScrollNow());
    }
    publish(monotonicNow(), "idle");
    requestFrame();
  }

  function beginZoom(point: Point, kind: string): void {
    pinnedDateIndex = null;
    stopAnimation();
    clearTimeout(state.wheelTimer);
    state.wheelTimer = 0;
    state.anchor = makeAnchor(point);
    syncDrops();
    state.zoomSession = { start: state.z, kind };
    state.fling = null;
    markInteracted();
    requestFrame();
  }

  function applyZoom(value: number, point?: Point): void {
    applyZoomValue(value, point);
    requestFrame();
  }

  function applyZoomValue(value: number, point?: Point): void {
    state.z = clamp(value, MIN_ZOOM_LEVEL, MAX_ZOOM_LEVEL);
    const at = point ?? state.anchor?.point;
    if (state.anchor && at) {
      state.anchor.point = at;
      const p = geometry(state.anchor.index, state.z, state.W, state.drops, startIndex);
      state.panX = 0;
      state.scroll = clamp(p.y + state.anchor.v * p.h - at.y, 0, maxScrollNow());
    }
  }

  function animateTo(target: number, duration = 440): Promise<void> {
    const to = clamp(target, MIN_ZOOM_LEVEL, MAX_ZOOM_LEVEL);
    if (!state.anchor) beginZoom({ x: state.W * 0.5, y: state.H * 0.44 }, "control");
    stopAnimation();
    return new Promise<void>((resolve) => {
      state.animation = {
        from: state.z,
        to,
        start: monotonicNow(),
        duration: currentMotionPolicy().settle ? duration : 1,
        resolve,
      };
      state.zoomSession = null;
      requestFrame();
    });
  }

  function settle(): void {
    if (!state.zoomSession) return;
    clearTimeout(state.wheelTimer);
    state.wheelTimer = 0;
    void animateTo(clamp(Math.round(state.z), MIN_ZOOM_LEVEL, MAX_ZOOM_LEVEL), 380);
  }

  function finishZoom(): void {
    const wasExternal = externalSyncing;
    externalSyncing = false;
    state.zoomSession = null;
    state.panX = 0;
    const level = Math.round(state.z);
    normalizeSettledDrops(level);
    state.scroll = clamp(state.scroll, 0, maxScrollNow());
    if (level !== state.announcedLevel) {
      announceSignal.set(t().announce(LEVELS[level]));
      state.announcedLevel = level;
    }
    if (primary && !wasExternal) primaryZoomSettledListener?.(level);
    if (pendingExternalZoom !== null && !isInteracting()) {
      const queued = pendingExternalZoom;
      pendingExternalZoom = null;
      setZoomLevel(queued.level, { animate: queued.animate });
      return;
    }
    requestFrame();
  }

  function stopDemo(): void {
    if (!state.demoPlaying) return;
    state.demoToken++;
    state.demoPlaying = false;
    if (primary) playingSignal.set(false);
  }

  function centerPoints(): Point {
    const iter = state.pointers.values();
    const a = iter.next().value!;
    const b = iter.next().value!;
    return { x: (a.x + b.x) * 0.5, y: (a.y + b.y) * 0.5 };
  }

  function distancePoints(): number {
    const iter = state.pointers.values();
    const a = iter.next().value!;
    const b = iter.next().value!;
    return Math.hypot(a.x - b.x, a.y - b.y);
  }

  function toLocal(point: { pageX: number; pageY: number }): Point {
    return { x: point.pageX - state.originX, y: point.pageY - state.originY };
  }

  function localOf(e: GestureResponderEvent): Point {
    const touch = e.changedTouches.length ? e.changedTouches[e.changedTouches.length - 1] : e;
    return toLocal(touch);
  }

  function pushPointers(e: GestureResponderEvent): void {
    for (const touch of e.changedTouches) state.pointers.set(touch.identifier, toLocal(touch));
  }

  const LONG_PRESS_MS = 380;
  const LONG_PRESS_MOVE_SLOP = 10;
  const SELECTION_CIRCLE_DRAG_SLOP = 4;
  const SELECTION_CIRCLE_HIT_RADIUS = 22;
  const EDGE_AUTOSCROLL_ZONE = 68;
  const EDGE_AUTOSCROLL_MAX_PX_PER_MS = 0.72;

  let longPressTimer = 0;
  let longPressStartPoint: Point | null = null;
  let circleDragCandidate: { x: number; y: number; tileIndex: number } | null = null;
  let dragSelectActive = false;
  let dragSelectPoint: Point = { x: 0, y: 0 };
  let dragSelectScrollRaf = 0;
  let dragSelectLastTick = 0;

  /** True when `(x, y)` is within ~20px around the tile's top-right selection circle. */
  function isNearSelectionCircle(rect: Rect, x: number, y: number): boolean {
    const badgeSize = Math.max(18, Math.min(24, Math.round(rect.w * 0.24)));
    const cx = rect.x + rect.w - 6 - badgeSize * 0.5;
    const cy = rect.y + 6 + badgeSize * 0.5;
    const radius = Math.max(SELECTION_CIRCLE_HIT_RADIUS, badgeSize * 0.5 + 10);
    return Math.hypot(x - cx, y - cy) <= radius;
  }

  function cancelLongPressTimer(): void {
    if (longPressTimer) {
      clearTimeout(longPressTimer);
      longPressTimer = 0;
    }
    longPressStartPoint = null;
    circleDragCandidate = null;
  }

  function stopDragSelectAutoScroll(): void {
    if (dragSelectScrollRaf) {
      cancelAnimationFrame(dragSelectScrollRaf);
      dragSelectScrollRaf = 0;
    }
    dragSelectLastTick = 0;
  }

  /** Finds the tile under `(x, y)` or nearest visible tile when finger passes over a grid gap. */
  function hitOrNearestTile(x: number, y: number): Rect | null {
    const direct = hitTestTile(state.rects, x, y, 6);
    if (direct) return direct;
    if (state.rects.length === 0) return null;
    let best: Rect | null = null;
    let bestDist = Infinity;
    for (let i = 0; i < state.rects.length; i++) {
      const r = state.rects[i];
      const cx = clamp(x, r.x, r.x + r.w);
      const cy = clamp(y, r.y, r.y + r.h);
      const d = (x - cx) * (x - cx) + (y - cy) * (y - cy);
      if (d < bestDist) {
        bestDist = d;
        best = r;
      }
    }
    return best;
  }

  function updateDragSelectAt(pt: Point): void {
    dragSelectPoint = pt;
    const hit = hitOrNearestTile(pt.x, pt.y);
    if (hit) {
      const globalIdx = resolvePhotoIndex(hit.index);
      if (globalIdx >= 0) {
        tileDragSelectHandlers?.onMove(globalIdx);
      }
    }
  }

  function ensureDragSelectAutoScroll(): void {
    if (!dragSelectActive) {
      stopDragSelectAutoScroll();
      return;
    }
    const y = dragSelectPoint.y;
    const inTopZone = y < EDGE_AUTOSCROLL_ZONE;
    const inBottomZone = state.H > 0 && y > state.H - EDGE_AUTOSCROLL_ZONE;
    if (!inTopZone && !inBottomZone) {
      stopDragSelectAutoScroll();
      return;
    }
    if (dragSelectScrollRaf) return;
    dragSelectLastTick = monotonicNow();
    const tick = (): void => {
      if (!dragSelectActive) {
        dragSelectScrollRaf = 0;
        return;
      }
      const now = monotonicNow();
      const dt = Math.min(48, Math.max(1, now - dragSelectLastTick));
      dragSelectLastTick = now;
      const curY = dragSelectPoint.y;
      let speed = 0;
      if (curY < EDGE_AUTOSCROLL_ZONE) {
        const t = clamp(1 - curY / EDGE_AUTOSCROLL_ZONE, 0, 1);
        speed = -EDGE_AUTOSCROLL_MAX_PX_PER_MS * (0.25 + 0.75 * t * t);
      } else if (state.H > 0 && curY > state.H - EDGE_AUTOSCROLL_ZONE) {
        const t = clamp((curY - (state.H - EDGE_AUTOSCROLL_ZONE)) / EDGE_AUTOSCROLL_ZONE, 0, 1);
        speed = EDGE_AUTOSCROLL_MAX_PX_PER_MS * (0.25 + 0.75 * t * t);
      }
      if (speed === 0) {
        dragSelectScrollRaf = 0;
        return;
      }
      const maxS = maxScrollNow();
      const nextScroll = clamp(state.scroll + speed * dt, 0, maxS);
      if (Math.abs(nextScroll - state.scroll) > 0.25) {
        const dy = nextScroll - state.scroll;
        state.scroll = nextScroll;
        noteScroll(nextScroll, dy);
        publish(now, "scrolling");
        updateDragSelectAt(dragSelectPoint);
      }
      dragSelectScrollRaf = requestAnimationFrame(tick);
    };
    dragSelectScrollRaf = requestAnimationFrame(tick);
  }

  function finishDragSelect(): void {
    stopDragSelectAutoScroll();
    if (!dragSelectActive) return;
    dragSelectActive = false;
    tileDragSelectHandlers?.onEnd();
  }

  function touchStart(e: GestureResponderEvent): void {
    if (!state.ready) return;
    pendingExternalZoom = null;
    cancelIdleSweep();
    if (!state.originKnown || state.pointers.size === 0) measureViewport();
    stopDemo();
    markInteracted();
    const wasFlinging = state.fling !== null && Math.abs(state.fling.v) > STOP_VELOCITY * 2;
    stopAnimation();
    pushPointers(e);
    if (state.pointers.size === 2) {
      cancelLongPressTimer();
      finishDragSelect();
      touchStoppedFling = false;
      beginZoom(centerPoints(), "gesture");
      state.pinch = { distance: distancePoints(), z: state.z };
      state.drag = null;
    } else if (state.pointers.size === 1) {
      touchStoppedFling = wasFlinging;
      const point = localOf(e);
      const now = monotonicNow();
      velocityTracker.reset();
      velocityTracker.record(now, point.y);
      dragMaxScroll = maxScrollNow();
      state.drag = {
        x: point.x,
        y: point.y,
        scroll: state.scroll,
        time: now,
        moved: false,
      };
      cancelLongPressTimer();
      if (!wasFlinging && tileDragSelectHandlers !== null && !(primary && primaryTileTapListener !== null)) {
        if (tileDragSelectHandlers.isActive?.()) {
          const hit = hitTestTile(state.rects, point.x, point.y, 4);
          if (hit && isNearSelectionCircle(hit, point.x, point.y)) {
            circleDragCandidate = { x: point.x, y: point.y, tileIndex: hit.index };
          }
        }
        longPressStartPoint = { x: point.x, y: point.y };
        longPressTimer = setTimeout(() => {
          longPressTimer = 0;
          const d = state.drag;
          const sp = longPressStartPoint;
          longPressStartPoint = null;
          circleDragCandidate = null;
          if (!d || d.moved || !sp || state.pinch || state.pointers.size !== 1) return;
          const hit = hitTestTile(state.rects, sp.x, sp.y, 4);
          if (!hit) return;
          const globalIdx = resolvePhotoIndex(hit.index);
          if (globalIdx >= 0 && tileDragSelectHandlers?.onBegin(globalIdx)) {
            dragSelectActive = true;
            dragSelectPoint = { x: sp.x, y: sp.y };
            state.drag = null;
          }
        }, LONG_PRESS_MS) as unknown as number;
      }
    }
  }

  function touchMove(e: GestureResponderEvent): void {
    if (!state.ready) return;
    pushPointers(e);
    const now = monotonicNow();
    lastInputAt = now;
    if (dragSelectActive) {
      if (state.pointers.size >= 2) {
        finishDragSelect();
        return;
      }
      const pt = localOf(e);
      updateDragSelectAt(pt);
      ensureDragSelectAutoScroll();
      return;
    }
    if (state.pinch && state.pointers.size >= 2) {
      cancelLongPressTimer();
      const c = centerPoints();
      pendingPinchZ = zoomForScale(state.pinch.z, scaleFromDistance(state.pinch.distance, distancePoints()));
      pendingPinchX = c.x;
      pendingPinchY = c.y;
      if (now - lastTouchCommitAt >= TOUCH_COMMIT_COALESCE_MS) {
        hasPendingPinch = false;
        applyZoom(pendingPinchZ, { x: pendingPinchX, y: pendingPinchY });
        commitTouchSameVsync(now, "pinching");
      } else {
        hasPendingPinch = true;
        requestFrame();
      }
      return;
    }
    const drag = state.drag;
    if (!drag) return;
    const point = localOf(e);
    if (circleDragCandidate && tileDragSelectHandlers?.isActive?.()) {
      const cmx = point.x - circleDragCandidate.x;
      const cmy = point.y - circleDragCandidate.y;
      if (cmx * cmx + cmy * cmy > SELECTION_CIRCLE_DRAG_SLOP * SELECTION_CIRCLE_DRAG_SLOP) {
        const startTileIdx = circleDragCandidate.tileIndex;
        cancelLongPressTimer();
        const globalIdx = resolvePhotoIndex(startTileIdx);
        if (globalIdx >= 0 && tileDragSelectHandlers.onBegin(globalIdx)) {
          dragSelectActive = true;
          dragSelectPoint = { x: point.x, y: point.y };
          state.drag = null;
          updateDragSelectAt(point);
          ensureDragSelectAutoScroll();
          return;
        }
      }
    }
    if (longPressStartPoint) {
      const mx = point.x - longPressStartPoint.x;
      const my = point.y - longPressStartPoint.y;
      if (mx * mx + my * my > LONG_PRESS_MOVE_SLOP * LONG_PRESS_MOVE_SLOP) {
        cancelLongPressTimer();
      }
    }
    const dy = drag.y - point.y;
    if (Math.abs(point.y - drag.y) > 2 || drag.moved) {
      if (!drag.moved) {
        pinnedDateIndex = null;
        stopAnimation(true);
        dragMaxScroll = maxScrollNow();
      }
      drag.moved = true;
    }
    const next = state.scroll + dy;
    state.scroll = next < 0 || next > dragMaxScroll ? state.scroll + dy * 0.38 : next;
    noteScroll(next, dy);
    if (maybeRestoreAtTop()) dragMaxScroll = maxScrollNow();
    velocityTracker.record(now, point.y);
    drag.y = point.y;
    drag.time = now;
    commitTouchSameVsync(now, "scrolling");
  }

  function onTap(point: Point): void {
    const now = monotonicNow();
    const hit: Rect | null = hitTestTile(state.rects, point.x, point.y, 4);
    if (hit) {
      state.selection = { index: hit.index, time: now };
      requestFrame();
      const globalIdx = resolvePhotoIndex(hit.index);
      if (globalIdx >= 0 && tileDragSelectHandlers && tileDragSelectHandlers.onTap(globalIdx)) {
        return;
      }
      if (primary && primaryTileTapListener && primaryTileTapListener(globalIdx >= 0 ? globalIdx : hit.index) === true) {
        return;
      }
      const origin: ViewerOriginRect | null = state.originKnown && hit.w > 0 && hit.h > 0
        ? { x: state.originX + hit.x, y: state.originY + hit.y, width: hit.w, height: hit.h }
        : null;
      openViewer(hit.index, origin);
    }
  }

  function touchEnd(e: GestureResponderEvent): void {
    const point = localOf(e);
    for (const touch of e.changedTouches) state.pointers.delete(touch.identifier);
    cancelLongPressTimer();
    if (dragSelectActive) {
      if (state.pointers.size === 0) {
        finishDragSelect();
      }
      return;
    }
    if (state.pinch) {
      if (state.pointers.size < 2) {
        if (hasPendingPinch) {
          hasPendingPinch = false;
          applyZoom(pendingPinchZ, { x: pendingPinchX, y: pendingPinchY });
        }
        state.pinch = null;
        state.drag = null;
        touchStoppedFling = false;
        settle();
      }
      return;
    }
    const drag = state.drag;
    const stoppedFling = touchStoppedFling;
    touchStoppedFling = false;
    if (!drag) return;
    if (drag.moved) {
      const raw = currentMotionPolicy().fling ? velocityTracker.release(monotonicNow()) : 0;
      const fast = Math.abs(raw) >= MIN_FLING_VELOCITY;
      state.fling = {
        v: flingVelocity(raw),
        release: fast ? raw : 0,
      };
      requestFrame();
    } else {
      stopAnimation(true);
      if (!stoppedFling) {
        onTap(point);
      }
      if (state.animation === null) {
        const bounds = maxScrollNow();
        if (state.scroll < 0 || state.scroll > bounds) {
          state.fling = { v: 0, release: 0 };
          requestFrame();
        }
      }
    }
    state.drag = null;
    velocityTracker.reset();
  }

  function touchCancel(e: GestureResponderEvent): void {
    cancelLongPressTimer();
    finishDragSelect();
    for (const touch of e.changedTouches) state.pointers.delete(touch.identifier);
    const wasPinching = state.pinch !== null || state.zoomSession?.kind === "gesture";
    hasPendingPinch = false;
    state.pinch = null;
    state.drag = null;
    velocityTracker.reset();
    if (wasPinching && state.zoomSession) {
      settle();
    } else if (state.animation === null && Math.abs(state.z - Math.round(state.z)) > 0.00001) {
      stopAnimation(true);
    }
    const bounds = maxScrollNow();
    if (state.animation === null && (state.scroll < 0 || state.scroll > bounds)) {
      state.fling = { v: 0, release: 0 };
      requestFrame();
    }
  }

  function onWheel(e: WheelEvent): void {
    if (!state.ready) return;
    stopDemo();
    markInteracted();
    if (e.modifiers.control || e.modifiers.platform) {
      if (!state.zoomSession || state.zoomSession.kind !== "wheel") beginZoom(e.position, "wheel");
      applyZoom(state.z + zoomDelta(e.delta.y, e.deltaMode));
      clearTimeout(state.wheelTimer);
      state.wheelTimer = setTimeout(settle, 160);
      return;
    }
    if (state.zoomSession) {
      clearTimeout(state.wheelTimer);
      settle();
      return;
    }
    pinnedDateIndex = null;
    stopAnimation(true);
    state.panX = 0;
    const delta = scrollPoints(e.delta.y, e.deltaMode);
    const rawNext = state.scroll + delta;
    state.scroll = clamp(rawNext, 0, maxScrollNow());
    noteScroll(rawNext, delta);
    maybeRestoreAtTop();
    requestFrame();
  }

  let pinchZ = 0;
  let pinchScale = 1;

  function onPinch(e: PinchEvent): void {
    if (!state.ready) return;
    if (e.phase === "end") {
      settle();
      return;
    }
    if (e.phase === "start" || state.zoomSession === null || state.zoomSession.kind !== "trackpad") {
      stopDemo();
      beginZoom(e.position, "trackpad");
      pinchZ = state.z;
      pinchScale = 1;
    }
    if (!Number.isFinite(e.delta)) return;
    pinchScale = stepScale(pinchScale, e.delta);
    applyZoom(zoomForScale(pinchZ, pinchScale), e.position);
  }

  function step(direction: number): void {
    if (!state.ready) return;
    stopDemo();
    beginZoom({ x: state.W * 0.5, y: state.H * 0.44 }, "button");
    void animateTo(Math.round(state.z) + direction);
  }

  function onKeyDown(e: KeyEvent): void {
    if (!state.ready) return;
    const key = e.key;
    if (key === "+" || key === "=") { step(-1); return; }
    if (key === "-" || key === "_") { step(1); return; }
    if (key === "ArrowDown" || key === "ArrowUp" || key === "PageDown" || key === "PageUp" || key === "Home" || key === "End") {
      pinnedDateIndex = null;
      stopDemo();
      stopAnimation(true);
      if (key === "Home") {
        state.scroll = 0;
        noteScroll(0, -1);
        maybeRestoreAtTop();
      } else if (key === "End") {
        state.scroll = maxScrollNow();
        noteScroll(state.scroll, 1);
      } else {
        const delta = key === "ArrowDown" ? 88 : key === "ArrowUp" ? -88
          : key === "PageDown" ? state.H * 0.85 : -state.H * 0.85;
        const rawNext = state.scroll + delta;
        state.scroll = clamp(rawNext, 0, maxScrollNow());
        noteScroll(rawNext, delta);
        maybeRestoreAtTop();
      }
      requestFrame();
      return;
    }
    if (key === "d") {
      toggleMetrics();
      return;
    }
    if (key === "Escape") {
      if (viewerSignal() !== null) {
        closeViewer();
        return;
      }
      stopDemo();
      clearTimeout(state.wheelTimer);
      if (state.zoomSession) settle();
    }
  }

  let demoRun = 0;

  async function runDemo(): Promise<void> {
    if (!state.ready) return;
    if (!currentMotionPolicy().autoDemo) return;
    if (state.demoPlaying) {
      stopDemo();
      stopAnimation();
      if (state.zoomSession) settle();
      else {
        beginZoom({ x: state.W * 0.5, y: state.H * 0.44 }, "button");
        await animateTo(Math.round(state.z));
      }
      return;
    }
    stopAnimation();
    clearTimeout(state.wheelTimer);
    state.demoPlaying = true;
    const token = ++state.demoToken;
    demoRun++;
    if (primary) playingSignal.set(true);
    markInteracted();
    const focus = makeAnchor({ x: state.W * 0.5, y: state.H * 0.44 });
    for (const target of DEMO_TARGETS) {
      if (!state.demoPlaying || token !== state.demoToken) break;
      const point = { x: state.W * 0.5, y: state.H * 0.44 };
      beginZoom(point, "demo");
      if (state.anchor) {
        state.anchor.index = focus.index;
        state.anchor.u = focus.u;
        state.anchor.v = focus.v;
        state.anchor.point = point;
        syncDrops();
      }
      await animateTo(target, DEMO_ZOOM_MS);
      if (!state.demoPlaying || token !== state.demoToken) break;
      await sleep(DEMO_REST_MS);
    }
    if (token === state.demoToken) stopDemo();
  }

  function onRangeChange(value: number): void {
    if (!state.ready) return;
    const now = monotonicNow();
    lastInputAt = now;
    const targetZ = clamp(4 - value, MIN_ZOOM_LEVEL, MAX_ZOOM_LEVEL);
    if (!state.zoomSession || state.zoomSession.kind !== "range") {
      stopDemo();
      beginZoom({ x: state.W * 0.5, y: state.H * 0.44 }, "range");
    }
    if (now - lastTouchCommitAt >= TOUCH_COMMIT_COALESCE_MS) {
      hasPendingRange = false;
      applyZoom(targetZ);
      commitTouchSameVsync(now, "pinching");
    } else {
      pendingRangeZ = targetZ;
      hasPendingRange = true;
      requestFrame();
    }
  }

  function onRangeEnd(): void {
    if (hasPendingRange && state.zoomSession && state.zoomSession.kind === "range") {
      hasPendingRange = false;
      applyZoom(pendingRangeZ);
    }
    settle();
  }

  function setViewport(width: number, height: number): void {
    if (!width || !height) return;
    if (state.ready && state.W === width && state.H === height) return;
    const point = { x: state.W * 0.5, y: state.H * 0.44 };
    const keep = state.ready && state.rects.length ? makeAnchor(point) : null;
    state.W = width;
    state.H = height;
    if (keep) {
      const anchor = { ...keep, point: { x: width * 0.5, y: height * 0.44 } };
      state.anchor = anchor;
      const p = geometry(anchor.index, state.z, width, state.drops, startIndex);
      state.scroll = clamp(p.y + anchor.v * p.h - anchor.point.y, 0, maxScrollNow());
      state.panX = 0;
    }
    requestFrame();
  }

  function attachMeasure(node: ViewRef | null): void {
    viewportRef = node;
    if (node) measureViewport();
  }

  function measureViewport(): void {
    const node = viewportRef;
    if (!node) return;
    node.measure().then((result) => {
      if (!result || disposed) return;
      // Ignore offscreen keep-alive translation (e.g. Home parked at translateX: -99999).
      if (Math.abs(result.pagePosition.x) > 10000 || Math.abs(result.pagePosition.y) > 10000) {
        state.originKnown = false;
        return;
      }
      state.originX = result.pagePosition.x;
      state.originY = result.pagePosition.y;
      state.originKnown = true;
    }).catch(() => { /* the view went away; the next layout measures again */ });
  }

  let started = false;

  function markReady(): void {
    if (disposed) return;
    state.ready = true;
    const initLevel = clamp(Math.round(state.z), MIN_ZOOM_LEVEL, MAX_ZOOM_LEVEL);
    state.z = initLevel;
    state.announcedLevel = initLevel;
    state.scroll = initialIndex > 0 && count > 0
      ? layout(Math.min(initialIndex, count - 1), initLevel, state.W, state.drops, startIndex).y
      : 0;
    emptySignal.set(photos.length === 0 || count === 0);
    batch(() => { readySignal.set(true); });
    publish(monotonicNow(), "idle");
    requestFrame();
  }

  function start(): void {
    if (started || disposed) return;
    started = true;
    initMemoryBudget();
    unsubTierReady = addTierReadyListener(() => requestFrame());
    if (!primary && photos.length > 0) {
      markReady();
      return;
    }
    loadPhotos().then(() => {
      markReady();
    }).catch((error: unknown) => {
      if (disposed) return;
      console.error("photo grid: could not size the photos", error);
      state.ready = true;
      emptySignal.set(true);
      readySignal.set(true);
      requestFrame();
    });
  }

  function dispose(): void {
    if (disposed) return;
    disposed = true;
    if (state.raf) {
      cancelAnimationFrame(state.raf);
      state.raf = 0;
    }
    clearTimeout(state.wheelTimer);
    state.wheelTimer = 0;
    cancelIdleSweep();
    stopDemo();
    cancelLongPressTimer();
    stopDragSelectAutoScroll();
    dragSelectActive = false;
    unsubTierReady?.();
    unsubTierReady = null;
    viewportRef = null;
    if (activeViewerRectResolver === rectForGlobalIndex) {
      activeViewerRectResolver = null;
    }
  }

  function setZoomLevel(level: number, options?: { animate?: boolean }): void {
    const target = clamp(Math.round(level), MIN_ZOOM_LEVEL, MAX_ZOOM_LEVEL);
    const wantAnimate = options?.animate === true;
    if (isInteracting()) {
      pendingExternalZoom = { level: target, animate: wantAnimate };
      return;
    }
    pendingExternalZoom = null;
    if (externalSyncing && state.animation !== null && Math.round(state.animation.to) === target) {
      return;
    }
    if (Math.abs(state.z - target) < 0.0005 && state.animation === null && state.zoomSession === null) {
      return;
    }
    if (
      wantAnimate
      && state.ready
      && state.W > 0
      && state.H > 0
      && currentMotionPolicy().settle
    ) {
      stopAnimation();
      clearTimeout(state.wheelTimer);
      state.wheelTimer = 0;
      state.anchor = makeAnchor({ x: state.W * 0.5, y: state.H * 0.44 });
      syncDrops();
      state.fling = null;
      externalSyncing = true;
      state.animation = {
        from: state.z,
        to: target,
        start: monotonicNow(),
        duration: 320,
        resolve: null,
      };
      state.zoomSession = null;
      requestFrame();
      return;
    }
    stopAnimation();
    clearTimeout(state.wheelTimer);
    state.wheelTimer = 0;
    state.zoomSession = null;
    state.panX = 0;
    state.z = target;
    state.announcedLevel = target;
    if (state.ready) {
      normalizeSettledDrops(target);
      state.scroll = clamp(state.scroll, 0, maxScrollNow(target));
      publish(monotonicNow(), "idle");
      requestFrame();
    }
  }

  function flushSettledZoom(): void {
    pendingExternalZoom = null;
    if (state.animation !== null && !externalSyncing) {
      const target = clamp(Math.round(state.animation.to), MIN_ZOOM_LEVEL, MAX_ZOOM_LEVEL);
      stopAnimation();
      state.zoomSession = null;
      state.panX = 0;
      state.z = target;
      state.announcedLevel = target;
      if (state.ready) {
        normalizeSettledDrops(target);
        state.scroll = clamp(state.scroll, 0, maxScrollNow(target));
        publish(monotonicNow(), "idle");
      }
      if (primary) primaryZoomSettledListener?.(target);
      requestFrame();
    } else if (state.pinch !== null || state.zoomSession !== null) {
      state.pinch = null;
      stopAnimation(true);
    }
  }

  function refreshChrome(): void {
    requestFrame();
  }

  function toggleLang(): void {
    langSignal.set(langSignal() === "zh" ? "en" : "zh");
    requestFrame();
  }

  return {
    state,
    frameSignal,
    hudSignal,
    emptySignal,
    readySignal,
    start,
    dispose,
    setViewport,
    setZoomLevel,
    flushSettledZoom,
    isInteracting,
    refreshChrome,
    attachMeasure,
    measureNow(): void { measureViewport(); },
    originKnown(): boolean { return state.originKnown; },
    touchStart,
    touchMove,
    touchEnd,
    touchCancel,
    onWheel,
    onPinch,
    onKeyDown,
    step,
    onRangeChange,
    onRangeEnd,
    demo(): void { void runDemo(); },
    toggleLang,
    openViewer,
    closeViewer,
    jumpToDate,
    jumpToIndex,
    syncWallCount,
    isReady(): boolean { return state.ready; },
    photoCount(): number { return count; },
    demoRun(): number { return demoRun; },
  };
}

export type GridEngine = ReturnType<typeof createGridEngine>;

/** Optional non-contiguous index map for the primary Home / Overlay grid (Favorites / Recent). */
export const primaryIndexMapSignal = signal<readonly number[] | undefined>(undefined);

/** Primary Home photo grid engine (user library wall, starting at index 0). */
export const engine = createGridEngine({
  startIndex: 0,
  count: 0,
  indexMap: () => primaryIndexMapSignal(),
  initialIndex: 0,
  primary: true,
});

/** The immutable frame the primary Home grid renders. */
export const frameSignal = engine.frameSignal;
/** The structural values the chrome around the primary Home grid reads. */
export const hudSignal = engine.hudSignal;
/** Whether the primary wall has no records at all. */
export const emptySignal = engine.emptySignal;
export const readySignal = engine.readySignal;
export const openViewer = engine.openViewer;
export const closeViewer = engine.closeViewer;
export const jumpToDate = engine.jumpToDate;

export type { Frame };

// The Material 3 Expressive photo detail layer: AppBar header, elevated photo card,
// and floating bottom navigation Toolbar. Sits over the wall without touching its state.
// In the main app, opening and closing use a Material 3 container-transform zoom animation
// from/to the tapped grid tile with zero-relayout GPU transforms and aspect-preserving
// thumbnail cross-fade.

import {
  batch,
  cleanup,
  effect,
  Image,
  safeAreaInsets,
  signal,
  Text,
  token,
  View,
  type GestureResponderEvent,
} from "nsh";
import { AppBar, Card, Icon, IconButton, M3 } from "nsh-m3";
import { ARROW_BACK, BROKEN_IMAGE } from "nsh-m3/icons/outlined";
import {
  engine,
  langSignal,
  viewerOriginSignal,
  viewerRangeSignal,
  viewerSignal,
  type ViewerOriginRect,
} from "../../grid/engine";
import { placeholderFor, srcFor } from "../../grid/Grid";
import {
  formatDate,
  hasFailedTier,
  importedMetaForRecord,
  isAnimatedSource,
  photos,
  releaseSourceTier,
  requestTierNow,
  resolveReadyTier,
  retainSourceTier,
  TIER_ORIG,
  TIER_XS,
  tierReadySignal,
  wallCountSignal,
} from "../../grid/photos";
import { strings } from "../../i18n";
import { chromeMs } from "../../motion/transitions";

const OPEN_DURATION_MS = 300;
const CLOSE_DURATION_MS = 230;
const SCRIM_MAX_OPACITY = 0.32;
const CONTAINER_START_RADIUS = 24;

function clamp01(v: number): number {
  return v <= 0 ? 0 : v >= 1 ? 1 : v;
}

function lerp(a: number, b: number, t: number): number {
  return a + (b - a) * t;
}

/** Evaluates a 1D cubic Bezier curve `B(t)` with endpoints (0, 0) and (1, 1). */
function cubicBezierAt(p1x: number, p1y: number, p2x: number, p2y: number, x: number): number {
  const cx = clamp01(x);
  if (cx <= 0) return 0;
  if (cx >= 1) return 1;
  let lo = 0;
  let hi = 1;
  let t = cx;
  for (let i = 0; i < 8; i++) {
    const u = 1 - t;
    const bx = 3 * u * u * t * p1x + 3 * u * t * t * p2x + t * t * t;
    if (bx < cx) lo = t;
    else hi = t;
    t = 0.5 * (lo + hi);
  }
  const u = 1 - t;
  return clamp01(3 * u * u * t * p1y + 3 * u * t * t * p2y + t * t * t);
}

/** Material 3 Emphasized Decelerate curve for container expansion. */
function easeEmphasizedDecelerate(t: number): number {
  return cubicBezierAt(0.05, 0.7, 0.1, 1.0, t);
}

/** Responsive snap-back curve for container collapse into the source tile. */
function easeContainerCollapse(t: number): number {
  return cubicBezierAt(0.2, 0.0, 0.0, 1.0, t);
}

export interface ContainerTransformFrame {
  tx: number;
  ty: number;
  sx: number;
  sy: number;
  borderRadius: number;
  scrimOpacity: number;
  contentOpacity: number;
  thumbOpacity: number;
  thumbScaleX: number;
  thumbScaleY: number;
}

/**
 * Pure geometry helper for the M3 container-transform animation between a source tile rect
 * and the full-screen viewer surface `(surfaceW x surfaceH)`.
 *
 * - Outer container stays laid out at `(surfaceW x surfaceH)` and transforms via
 *   `transformOrigin: "0 0"` + `[translateX, translateY, scaleX, scaleY]` (zero relayout).
 * - Inner square thumbnail (`surfaceW x surfaceW`, centered) applies inverse non-uniform
 *   counter-scaling (`u / sx`, `u / sy`) so its rendered screen aspect ratio stays strictly 1:1
 *   while clipped cleanly to the morphing container bounds.
 */
export function computeContainerTransformFrame(
  progress: number,
  phase: "opening" | "closing",
  surfaceW: number,
  surfaceH: number,
  origin: ViewerOriginRect | null,
): ContainerTransformFrame {
  const p = clamp01(progress);
  const W = Math.max(1, surfaceW);
  const H = Math.max(1, surfaceH);

  let ox: number;
  let oy: number;
  let ow: number;
  let oh: number;
  if (origin && origin.width > 0 && origin.height > 0) {
    ow = Math.min(W, Math.max(16, origin.width));
    oh = Math.min(H, Math.max(16, origin.height));
    ox = Math.max(-ow * 0.5, Math.min(W - ow * 0.5, origin.x));
    oy = Math.max(-oh * 0.5, Math.min(H - oh * 0.5, origin.y));
  } else {
    // Graceful centered container zoom fallback when the source tile is off-screen.
    const fallbackScale = 0.86;
    ow = W * fallbackScale;
    oh = H * fallbackScale;
    ox = (W - ow) * 0.5;
    oy = (H - oh) * 0.5;
  }

  const tx = lerp(ox, 0, p);
  const ty = lerp(oy, 0, p);
  const cw = lerp(ow, W, p);
  const ch = lerp(oh, H, p);
  const sx = Math.max(0.01, cw / W);
  const sy = Math.max(0.01, ch / H);

  // Counter-scale the W x W centered thumbnail so it renders at max(cw, ch) x max(cw, ch)
  // on screen with zero aspect distortion, clipped by the outer container's overflow: "hidden".
  const u = Math.max(cw, ch) / W;
  const thumbScaleX = u / sx;
  const thumbScaleY = u / sy;

  const hasTileOrigin = origin !== null && origin.width > 0 && origin.height > 0;
  const contentOpacity = !hasTileOrigin
    ? clamp01(p * 1.4)
    : phase === "opening"
      ? clamp01((p - 0.14) / 0.48)
      : clamp01((p - 0.24) / 0.52);
  const thumbOpacity = !hasTileOrigin
    ? 0
    : phase === "opening"
      ? clamp01(1 - p / 0.44)
      : clamp01(1 - p / 0.56);

  return {
    tx,
    ty,
    sx,
    sy,
    borderRadius: Math.round(CONTAINER_START_RADIUS * (1 - p)),
    scrimOpacity: SCRIM_MAX_OPACITY * p,
    contentOpacity,
    thumbOpacity,
    thumbScaleX,
    thumbScaleY,
  };
}

const PAGE_GAP = 16;
const SWIPE_SNAP_DURATION_MS = 220;
const SWIPE_FLING_VELOCITY = 0.35;
const SWIPE_EDGE_RESISTANCE = 0.28;

/** The largest box the photo may use: the wall minus its M3 chrome and safe-area insets. */
function viewerBox(
  surfaceW: number,
  surfaceH: number,
  insetTop = 0,
  insetBottom = 0,
): { w: number; h: number } {
  const baseW = surfaceW > 0 ? surfaceW : engine.state.W;
  const baseH = surfaceH > 0 ? surfaceH : engine.state.H;
  return {
    w: Math.max(120, baseW - 32),
    h: Math.max(160, baseH - 196 - insetTop - insetBottom),
  };
}

/** One photo at its sharpest ready tier, keeping that tier retained while shown.
 * Every read of `props.index` is strictly reactive so stepping `<` / `>` updates dimensions and src. */
function ViewerPhoto(props: {
  index: number;
  surfaceW: number;
  surfaceH: number;
  insetTop: number;
  insetBottom: number;
}) {
  let heldSource = -1;
  let heldTier = -1;
  cleanup(() => {
    if (heldSource >= 0) releaseSourceTier(heldSource, heldTier);
  });

  const isFailed = () => {
    tierReadySignal();
    const photo = photos[props.index];
    return photo !== undefined && hasFailedTier(photo.sourceId, TIER_XS);
  };

  /** Binds the sharpest ready tier and keeps its sourceId retained across index changes.
   * Animated stickers bind `TIER_ORIG` (`webpL`) directly so they never flash through
   * `animXs -> animM -> webpL` tier swaps or restart playback mid-swipe. */
  function bindTier(): number {
    tierReadySignal();
    const idx = props.index;
    const photo = photos[idx];
    const srcId = photo !== undefined ? photo.sourceId : -1;
    const ready = srcId >= 0 && isAnimatedSource(srcId)
      ? TIER_ORIG
      : resolveReadyTier(idx, TIER_ORIG, true);
    if (srcId !== heldSource || ready !== heldTier) {
      if (heldSource >= 0) releaseSourceTier(heldSource, heldTier);
      retainSourceTier(srcId, ready);
      heldSource = srcId;
      heldTier = ready;
    }
    return ready;
  }

  function computeImageStyle() {
    tierReadySignal();
    const idx = props.index;
    const photo = photos[idx];
    const meta = importedMetaForRecord(idx);
    const box = viewerBox(props.surfaceW, props.surfaceH, props.insetTop, props.insetBottom);
    if (!photo) {
      return { width: 0, height: 0 };
    }
    const realRatio =
      meta && meta.width > 0 && meta.height > 0
        ? meta.height / meta.width
        : photo.ratio;
    const height = Math.min(box.h, Math.max(96, box.w * realRatio));
    return {
      width: box.w,
      height,
      objectFit: (meta ? "contain" : "cover") as "contain" | "cover",
      objectPosition: "50% 50%",
    };
  }

  return (
    <View>
      <If when={isFailed()}>
        <Card
          variant="outlined"
          shape="extraLarge"
          containerColor="errorContainer"
          style={{ padding: 24, alignItems: "center", justifyContent: "center", gap: 10 }}
        >
          <Icon source={BROKEN_IMAGE} size={28} color="onErrorContainer" />
          <Text
            style={{
              ...M3.typography("bodyMedium"),
              color: token("m3-on-error-container"),
            }}
          >
            {strings(langSignal()).imageFailed}
          </Text>
        </Card>
      </If>
      <If when={!isFailed()}>
        <Card
          variant="elevated"
          shape="large"
          elevation="level2"
          containerColor="surfaceContainerLowest"
          style={{ overflow: "hidden" }}
        >
          <Image
            src={srcFor(props.index, bindTier())}
            placeholder={placeholderFor(props.index)}
            fadeDuration={0}
            style={computeImageStyle()}
          />
        </Card>
      </If>
    </View>
  );
}

function touchPagePoint(e: GestureResponderEvent): { x: number; y: number } {
  const touch = e.changedTouches.length ? e.changedTouches[e.changedTouches.length - 1] : e;
  return { x: touch.pageX, y: touch.pageY };
}

function ViewerBody(props: {
  index: number;
  surfaceW: number;
  surfaceH: number;
  contentOpacity: number;
}) {
  const insets = safeAreaInsets();
  const dragOffsetX = signal(0);

  let snapRafId = 0;
  let pendingCommitIndex: number | null = null;
  let gesture: {
    startX: number;
    startY: number;
    lastX: number;
    lastTime: number;
    velocityX: number;
    baseOffset: number;
    lockedHorizontal: boolean;
  } | null = null;

  const meta = () => {
    tierReadySignal();
    return importedMetaForRecord(props.index);
  };
  const titleText = () => {
    const m = meta();
    return m ? m.title : formatDate(props.index, langSignal());
  };
  const subtitleText = () => {
    const m = meta();
    if (!m) return undefined;
    const cat = m.categoryName || strings(langSignal()).uncategorizedAlbum;
    return `${cat} · ${m.width}×${m.height}`;
  };
  const activeBounds = () => {
    const totalWall = Math.max(photos.length, wallCountSignal());
    const r = viewerRangeSignal();
    if (r.count > 0 && props.index >= r.start && props.index < r.start + r.count) {
      const safeEnd = Math.min(totalWall, r.start + r.count);
      return { start: r.start, end: Math.max(r.start, safeEnd) };
    }
    return { start: 0, end: totalWall };
  };
  const canPrev = () => props.index > activeBounds().start;
  const canNext = () => props.index + 1 < activeBounds().end;
  const pageStride = () => Math.max(120, props.surfaceW) + PAGE_GAP;

  // Pre-warm neighboring photos so swiping left/right reveals already-sharp images.
  effect(() => {
    const idx = props.index;
    const b = activeBounds();
    if (idx - 1 >= b.start) requestTierNow(idx - 1, TIER_ORIG);
    if (idx + 1 < b.end) requestTierNow(idx + 1, TIER_ORIG);
  });

  const cancelSnap = (flushCommit: boolean): void => {
    if (snapRafId) {
      cancelAnimationFrame(snapRafId);
      snapRafId = 0;
    }
    const target = pendingCommitIndex;
    pendingCommitIndex = null;
    if (flushCommit && target !== null) {
      batch(() => {
        viewerSignal.set(target);
        dragOffsetX.set(0);
      });
    }
  };

  const animateSnap = (targetOffset: number, commitIndex: number | null): void => {
    cancelSnap(false);
    const fromOffset = dragOffsetX();
    const duration = chromeMs(SWIPE_SNAP_DURATION_MS);
    if (duration <= 0 || Math.abs(targetOffset - fromOffset) < 0.5) {
      batch(() => {
        if (commitIndex !== null) {
          requestTierNow(commitIndex, TIER_ORIG);
          viewerSignal.set(commitIndex);
        }
        dragOffsetX.set(0);
      });
      return;
    }
    pendingCommitIndex = commitIndex;
    const startTime = Date.now();
    const tick = (): void => {
      const raw = clamp01((Date.now() - startTime) / duration);
      const eased = easeEmphasizedDecelerate(raw);
      dragOffsetX.set(lerp(fromOffset, targetOffset, eased));
      if (raw < 1) {
        snapRafId = requestAnimationFrame(tick);
      } else {
        snapRafId = 0;
        const nextIdx = pendingCommitIndex;
        pendingCommitIndex = null;
        batch(() => {
          if (nextIdx !== null) {
            requestTierNow(nextIdx, TIER_ORIG);
            viewerSignal.set(nextIdx);
          }
          dragOffsetX.set(0);
        });
      }
    };
    snapRafId = requestAnimationFrame(tick);
  };

  cleanup(() => {
    cancelSnap(false);
  });

  const onStageTouchStart = (e: GestureResponderEvent): void => {
    if (e.touches.length > 1) {
      gesture = null;
      animateSnap(0, null);
      return;
    }
    // If user grabs mid-snap, finish any pending page commit immediately for rapid swipes.
    cancelSnap(true);
    const pt = touchPagePoint(e);
    gesture = {
      startX: pt.x,
      startY: pt.y,
      lastX: pt.x,
      lastTime: Date.now(),
      velocityX: 0,
      baseOffset: dragOffsetX(),
      lockedHorizontal: false,
    };
  };

  const onStageTouchMove = (e: GestureResponderEvent): void => {
    const g = gesture;
    if (!g) return;
    if (e.touches.length > 1) {
      gesture = null;
      animateSnap(0, null);
      return;
    }
    const pt = touchPagePoint(e);
    const dx = pt.x - g.startX;
    const dy = pt.y - g.startY;
    if (!g.lockedHorizontal) {
      if (Math.abs(dx) < 5 && Math.abs(dy) < 5) return;
      if (Math.abs(dx) < Math.abs(dy)) {
        return;
      }
      g.lockedHorizontal = true;
    }
    const now = Date.now();
    const dt = Math.max(1, now - g.lastTime);
    const instV = (pt.x - g.lastX) / dt;
    g.velocityX = g.velocityX * 0.45 + instV * 0.55;
    g.lastX = pt.x;
    g.lastTime = now;

    let offset = g.baseOffset + dx;
    if ((offset > 0 && !canPrev()) || (offset < 0 && !canNext())) {
      offset *= SWIPE_EDGE_RESISTANCE;
    }
    dragOffsetX.set(offset);
  };

  const finishSwipe = (): void => {
    const g = gesture;
    gesture = null;
    if (!g) return;
    const offset = dragOffsetX();
    if (!g.lockedHorizontal && Math.abs(offset) < 1) return;

    const stride = pageStride();
    const commitDist = Math.min(Math.max(120, props.surfaceW) * 0.25, 108);
    const idx = props.index;

    if (canPrev() && (offset > commitDist || (g.velocityX > SWIPE_FLING_VELOCITY && offset > 16))) {
      animateSnap(stride, idx - 1);
    } else if (canNext() && (offset < -commitDist || (g.velocityX < -SWIPE_FLING_VELOCITY && offset < -16))) {
      animateSnap(-stride, idx + 1);
    } else {
      animateSnap(0, null);
    }
  };

  return (
    <View
      // Claim the touches: the wall underneath must not zoom or scroll while open.
      onStartShouldSetResponder={() => true}
      onResponderTerminationRequest={() => false}
      accessibilityLabel={strings(langSignal()).viewer}
      style={{
        flex: 1,
        flexDirection: "column",
        backgroundColor: token("m3-surface"),
        opacity: props.contentOpacity,
      }}
    >
      <View
        style={{
          backgroundColor: token("m3-surface-container-low"),
          paddingTop: insets().top,
          paddingLeft: insets().left,
          paddingRight: insets().right,
        }}
      >
        <AppBar
          variant="small"
          containerColor="surfaceContainerLow"
          title={titleText()}
          subtitle={subtitleText()}
          navigation={
            <IconButton
              variant="tonal"
              size="small"
              accessibilityLabel={strings(langSignal()).back}
              onPress={() => engine.closeViewer()}
            >
              <Icon source={ARROW_BACK} size={20} />
            </IconButton>
          }
        />
      </View>

      {/* Horizontal swipeable gallery stage using a 3-slot cyclic ring (index % 3).
          Photo `i` stays bound to the exact same native ImageView across swipes so
          animated stickers never re-decode, flash placeholder, or reset to frame 0. */}
      <View
        testID="viewer-swipe-stage"
        onStartShouldSetResponder={() => true}
        onMoveShouldSetResponder={() => true}
        onResponderTerminationRequest={() => false}
        onTouchStart={onStageTouchStart}
        onTouchMove={onStageTouchMove}
        onTouchEnd={finishSwipe}
        onTouchCancel={finishSwipe}
        style={{
          flex: 1,
          position: "relative",
          overflow: "hidden",
        }}
      >
        {([0, 1, 2] as const).map((slotId) => {
          const slotState = () => {
            const center = props.index;
            const b = activeBounds();
            const centerMod = ((center % 3) + 3) % 3;
            const diff = (slotId - centerMod + 3) % 3;
            const offsetPages = diff === 0 ? 0 : diff === 1 ? 1 : -1;
            const photoIndex = center + offsetPages;
            const visible = photoIndex >= b.start && photoIndex < b.end;
            return { photoIndex, offsetPages, visible };
          };
          return (
            <If when={slotState().visible}>
              <View
                style={{
                  position: "absolute",
                  left: 0,
                  top: 0,
                  right: 0,
                  bottom: 0,
                  alignItems: "center",
                  justifyContent: "center",
                  padding: 16,
                  transform: [
                    { translateX: dragOffsetX() + slotState().offsetPages * pageStride() },
                  ],
                }}
              >
                <ViewerPhoto
                  index={slotState().photoIndex}
                  surfaceW={props.surfaceW}
                  surfaceH={props.surfaceH}
                  insetTop={insets().top}
                  insetBottom={insets().bottom}
                />
              </View>
            </If>
          );
        })}
      </View>

      <If when={meta() !== undefined}>
        <View
          testID="viewer-media-badges"
          style={{
            flexDirection: "row",
            alignItems: "center",
            justifyContent: "center",
            gap: 8,
            paddingBottom: 10,
            paddingLeft: 16,
            paddingRight: 16,
          }}
        >
          <View
            style={{
              borderRadius: 999,
              backgroundColor: token("m3-secondary-container"),
              paddingTop: 4,
              paddingBottom: 4,
              paddingLeft: 10,
              paddingRight: 10,
            }}
          >
            <Text
              style={{
                ...M3.typography("labelSmall"),
                color: token("m3-on-secondary-container"),
              }}
            >
              {strings(langSignal()).viewerWebpMultiTier}
            </Text>
          </View>
          <If when={Boolean(meta()?.gifPath)}>
            <View
              testID="viewer-gif-companion-badge"
              style={{
                borderRadius: 999,
                backgroundColor: token("m3-tertiary-container"),
                paddingTop: 4,
                paddingBottom: 4,
                paddingLeft: 10,
                paddingRight: 10,
              }}
            >
              <Text
                style={{
                  ...M3.typography("labelSmall"),
                  color: token("m3-on-tertiary-container"),
                }}
              >
                {strings(langSignal()).viewerOriginalAndGif(meta()?.fileExt ?? "")}
              </Text>
            </View>
          </If>
        </View>
      </If>

      {/* Minimal gallery page counter pill (replaces prev/next buttons) */}
      <View style={{ alignItems: "center", paddingBottom: 18 + insets().bottom }}>
        <View
          testID="viewer-page-indicator"
          style={{
            borderRadius: 999,
            backgroundColor: token("m3-surface-container-high"),
            paddingTop: 6,
            paddingBottom: 6,
            paddingLeft: 14,
            paddingRight: 14,
          }}
        >
          <Text
            style={{
              ...M3.typography("labelLargeEmphasized"),
              color: token("m3-on-surface"),
              fontVariant: ["tabular-nums"],
            }}
          >
            {(() => {
              const b = activeBounds();
              return strings(langSignal()).photoOf(
                props.index - b.start + 1,
                Math.max(1, b.end - b.start),
              );
            })()}
          </Text>
        </View>
      </View>
    </View>
  );
}

export interface PhotoViewerProps {
  /** Enable Material 3 container-transform zoom animation from/to the tapped tile (default true). */
  containerTransform?: boolean;
}

export function PhotoViewer(props: PhotoViewerProps = {}) {
  const useTransform = props.containerTransform !== false;
  const initialViewer = viewerSignal();
  const surfaceSize = signal<{ w: number; h: number }>({
    w: engine.state.W > 0 ? engine.state.W : 390,
    h: engine.state.H > 0 ? engine.state.H : 700,
  });
  const displayedIndex = signal<number | null>(initialViewer);
  const animPhase = signal<"idle" | "opening" | "closing">("idle");
  const animProgress = signal(initialViewer !== null ? 1 : 0);
  const activeOrigin = signal<ViewerOriginRect | null>(viewerOriginSignal());

  let prevViewer: number | null = initialViewer;
  let rafId = 0;

  const stopAnim = (): void => {
    if (rafId) {
      cancelAnimationFrame(rafId);
      rafId = 0;
    }
  };

  const runAnim = (
    phase: "opening" | "closing",
    durationMs: number,
    fromP: number,
    toP: number,
    onDone: () => void,
  ): void => {
    const duration = chromeMs(durationMs);
    if (!useTransform || duration <= 0) {
      onDone();
      return;
    }
    animPhase.set(phase);
    animProgress.set(fromP);
    const startTime = Date.now();
    const ease = phase === "opening" ? easeEmphasizedDecelerate : easeContainerCollapse;
    const tick = (): void => {
      const elapsed = Date.now() - startTime;
      const raw = clamp01(elapsed / duration);
      const eased = ease(raw);
      animProgress.set(lerp(fromP, toP, eased));
      if (raw < 1) {
        rafId = requestAnimationFrame(tick);
      } else {
        rafId = 0;
        onDone();
      }
    };
    rafId = requestAnimationFrame(tick);
  };

  effect(() => {
    const next = viewerSignal();
    if (next === prevViewer) return;
    const from = prevViewer;
    prevViewer = next;
    stopAnim();

    if (from === null && next !== null) {
      // Open: expand container from the tapped grid tile into full-screen viewer.
      displayedIndex.set(next);
      activeOrigin.set(viewerOriginSignal());
      runAnim("opening", OPEN_DURATION_MS, 0, 1, () => {
        animProgress.set(1);
        animPhase.set("idle");
      });
    } else if (from !== null && next === null) {
      // Close: collapse container back into the active photo's tile, then unmount.
      activeOrigin.set(viewerOriginSignal());
      const startP = animProgress();
      runAnim("closing", CLOSE_DURATION_MS, startP, 0, () => {
        animProgress.set(0);
        animPhase.set("idle");
        displayedIndex.set(null);
      });
    } else if (next !== null) {
      // Stepping < / > while already open.
      displayedIndex.set(next);
    }
  });

  cleanup(() => {
    stopAnim();
  });

  const activeFrame = (): ContainerTransformFrame | null => {
    const phase = animPhase();
    if (!useTransform || phase === "idle") return null;
    const sz = surfaceSize();
    return computeContainerTransformFrame(animProgress(), phase, sz.w, sz.h, activeOrigin());
  };

  const thumbSrc = (idx: number) => {
    tierReadySignal();
    const ready = resolveReadyTier(idx, TIER_ORIG, true);
    return srcFor(idx, ready, false);
  };

  const currentIdx = () => displayedIndex() ?? 0;

  return (
    <View
      style={{
        position: "absolute",
        left: 0,
        top: 0,
        right: 0,
        bottom: 0,
        pointerEvents: "box-none",
      }}
      onLayout={(e) => {
        const w = e.bounds.size.width;
        const h = e.bounds.size.height;
        const cur = surfaceSize();
        if (w > 0 && h > 0 && (w !== cur.w || h !== cur.h)) {
          surfaceSize.set({ w, h });
        }
      }}
    >
      <If when={displayedIndex() !== null}>
        <View
          testID="photo-viewer-host"
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
            pointerEvents: animPhase() === "closing" ? "none" : "auto",
          }}
        >
          {/* Soft backdrop scrim during container transform */}
          <If when={(activeFrame()?.scrimOpacity ?? 0) > 0.005}>
            <View
              style={{
                position: "absolute",
                left: 0,
                top: 0,
                right: 0,
                bottom: 0,
                backgroundColor: "#000000",
                opacity: activeFrame()?.scrimOpacity ?? 0,
                pointerEvents: "none",
              }}
            />
          </If>

          {/* Transforming container shell — fine-grained style bindings only, zero remounts */}
          <View
            testID="photo-viewer-container"
            style={{
              position: "absolute",
              left: 0,
              top: 0,
              width: surfaceSize().w,
              height: surfaceSize().h,
              overflow: "hidden",
              backgroundColor: token("m3-surface"),
              borderRadius: activeFrame()?.borderRadius ?? 0,
              transformOrigin: "0 0",
              transform: (() => {
                const f = activeFrame();
                return f
                  ? [
                      { translateX: f.tx },
                      { translateY: f.ty },
                      { scaleX: f.sx },
                      { scaleY: f.sy },
                    ]
                  : undefined;
              })(),
            }}
          >
            <ViewerBody
              index={currentIdx()}
              surfaceW={surfaceSize().w}
              surfaceH={surfaceSize().h}
              contentOpacity={activeFrame()?.contentOpacity ?? 1}
            />

            {/* Aspect-preserving cross-fade thumbnail matching the source grid tile */}
            <If when={(activeFrame()?.thumbOpacity ?? 0) > 0.005}>
              <View
                style={{
                  position: "absolute",
                  left: 0,
                  top: (surfaceSize().h - surfaceSize().w) * 0.5,
                  width: surfaceSize().w,
                  height: surfaceSize().w,
                  opacity: activeFrame()?.thumbOpacity ?? 0,
                  pointerEvents: "none",
                  transformOrigin: "50% 50%",
                  transform: (() => {
                    const f = activeFrame();
                    return f
                      ? [
                          { scaleX: f.thumbScaleX },
                          { scaleY: f.thumbScaleY },
                        ]
                      : undefined;
                  })(),
                }}
              >
                <Image
                  src={thumbSrc(currentIdx())}
                  placeholder={placeholderFor(currentIdx())}
                  fadeDuration={0}
                  style={{
                    width: surfaceSize().w,
                    height: surfaceSize().w,
                    objectFit: "cover",
                    objectPosition: "50% 50%",
                  }}
                />
              </View>
            </If>
          </View>
        </View>
      </If>
    </View>
  );
}

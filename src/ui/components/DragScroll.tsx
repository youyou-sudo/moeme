// Reusable mouse drag-to-scroll wrapper for desktop <Scroll> views,
// with optional reactive Material 3 edge fade masks for horizontal strips.

import {
  cleanup,
  colorScheme,
  effect,
  platform,
  Scroll,
  signal,
  View,
  type GestureResponderEvent,
  type JSX,
  type ResponderGestureState,
  type ScrollRef,
} from "nsh";
import { M3 } from "nsh-m3";
import { effectiveSeedColor, schemeSignal } from "../state";

type ViewStyle = Parameters<typeof View>[0]["style"];

const HORIZONTAL_DRAG_THRESHOLD = 5;
const VERTICAL_DRAG_THRESHOLD = 6;
const FADE_RAMP = 20;

function surfaceRgbTriple(tokenName: string): string {
  const dark = colorScheme() === "dark";
  const palette = M3.theme({
    seed: effectiveSeedColor(),
    scheme: schemeSignal(),
  }).cssVars[dark ? "dark" : "light"];
  const hex = (palette[tokenName] ?? "").trim();
  if (hex.startsWith("#") && (hex.length === 7 || hex.length === 9)) {
    const r = Number.parseInt(hex.slice(1, 3), 16);
    const g = Number.parseInt(hex.slice(3, 5), 16);
    const b = Number.parseInt(hex.slice(5, 7), 16);
    if (Number.isFinite(r) && Number.isFinite(g) && Number.isFinite(b)) {
      return `${r},${g},${b}`;
    }
  }
  return dark ? "29,27,32" : "247,242,250";
}

function edgeFadeGradient(
  tokenName: string,
  direction: "to right" | "to left" | "to bottom" | "to top",
): string {
  const rgb = surfaceRgbTriple(tokenName);
  return `linear-gradient(${direction}, rgba(${rgb},1) 0%, rgba(${rgb},0.72) 38%, rgba(${rgb},0) 100%)`;
}

export interface DragScrollProps {
  testID?: string;
  horizontal?: boolean;
  scrollbar?: boolean;
  /** Optional reactive active/visible flag; when flipping false -> true (e.g. returning from a subpage),
   *  restores the exact scroll anchor saved before going inactive so viewport height changes never shift it. */
  active?: () => boolean;
  /** M3 CSS variable name (e.g. "m3-surface-container-low") for left/right edge fade masks. */
  fadeColorToken?: string;
  /** Width in px of each horizontal edge fade mask (default 28). */
  fadeSize?: number;
  /** Optional minimum content extent (px) before layout/scroll reports exact bounds. */
  estimatedContentSize?: number;
  style?: ViewStyle;
  contentStyle?: ViewStyle;
  children?: JSX.Element;
}

/**
 * Scroll container that preserves native touch/wheel scrolling while adding
 * desktop mouse press-and-drag scrolling with momentum coasting and optional
 * horizontal edge fade masks.
 */
export function DragScroll(props: DragScrollProps) {
  const isHorizontal = props.horizontal === true;
  const fadeToken = props.fadeColorToken;
  const fadeSize = props.fadeSize ?? 28;
  const estimated = props.estimatedContentSize ?? 0;

  let scrollRef: ScrollRef | null = null;
  let viewportSize = 0;
  let contentSize = estimated;
  let maxScrollVal = 0;
  let knownBounds = false;
  let currentPos = 0;
  let savedAnchorPos = 0;
  let wasActive = props.active ? props.active() : true;
  let pendingRestorePos: number | null = null;
  let restoreUntil = 0;
  let restoreRaf = 0;
  let restoreTimer: ReturnType<typeof setTimeout> | null = null;
  let lastSentPx = -1;
  let programmaticUntil = 0;

  const scrollPos = signal(0);
  const maxScrollSig = signal(0);
  const isMouseDragging = signal(false);

  let dragStartPage = 0;
  let dragStartScroll = 0;
  let dragSamples: Array<{ page: number; t: number }> = [];
  let coastRaf = 0;

  const stopCoast = () => {
    if (coastRaf) {
      cancelAnimationFrame(coastRaf);
      coastRaf = 0;
    }
  };

  const cancelRestore = () => {
    pendingRestorePos = null;
    restoreUntil = 0;
    if (restoreRaf) {
      cancelAnimationFrame(restoreRaf);
      restoreRaf = 0;
    }
    if (restoreTimer !== null) {
      clearTimeout(restoreTimer);
      restoreTimer = null;
    }
  };

  cleanup(() => {
    stopCoast();
    cancelRestore();
  });

  const clampPos = (pos: number): number => {
    if (!knownBounds) return Math.max(0, pos);
    return Math.max(0, Math.min(maxScrollVal, pos));
  };

  const applyPendingRestore = () => {
    if (pendingRestorePos === null) return;
    if (Date.now() > restoreUntil) {
      cancelRestore();
      return;
    }
    if (props.active && !props.active()) return;
    const target = clampPos(pendingRestorePos);
    currentPos = target;
    const rounded = Math.round(target);
    lastSentPx = rounded;
    programmaticUntil = Date.now() + 120;
    if (fadeToken) {
      scrollPos.set(target);
    }
    scrollRef?.scrollTo(
      isHorizontal ? { x: rounded, animated: false } : { y: rounded, animated: false },
    );
  };

  if (props.active) {
    effect(() => {
      const isActive = props.active!();
      if (isActive === wasActive) return;
      wasActive = isActive;
      if (!isActive) {
        stopCoast();
        cancelRestore();
        savedAnchorPos = currentPos;
      } else {
        pendingRestorePos = savedAnchorPos;
        restoreUntil = Date.now() + 400;
        applyPendingRestore();
        restoreRaf = requestAnimationFrame(() => {
          restoreRaf = 0;
          applyPendingRestore();
        });
        restoreTimer = setTimeout(() => {
          restoreTimer = null;
          applyPendingRestore();
        }, 80);
      }
    });
  }

  const syncBounds = (vp: number, content: number) => {
    const vpChanged = vp > 0 && Math.abs(vp - viewportSize) > 0.5;
    const contentChanged = content > 0 && Math.abs(Math.max(content, estimated) - contentSize) > 0.5;
    if (vp > 0) viewportSize = vp;
    if (content > 0) contentSize = Math.max(content, estimated);
    if (viewportSize > 0 && contentSize > 0) {
      knownBounds = true;
      maxScrollVal = Math.max(0, contentSize - viewportSize);
      maxScrollSig.set(maxScrollVal);
      if (pendingRestorePos !== null && (vpChanged || contentChanged)) {
        applyPendingRestore();
        return;
      }
      const isActive = props.active ? props.active() : true;
      if (isActive && currentPos > maxScrollVal) {
        currentPos = maxScrollVal;
        savedAnchorPos = currentPos;
        scrollPos.set(currentPos);
      }
    }
  };

  const commitScroll = (pos: number, force = false) => {
    const next = clampPos(pos);
    currentPos = next;
    if (!props.active || props.active()) {
      savedAnchorPos = next;
    }
    const rounded = Math.round(next);
    if (force || rounded !== lastSentPx) {
      lastSentPx = rounded;
      programmaticUntil = Date.now() + 90;
      if (fadeToken) {
        scrollPos.set(next);
      }
      scrollRef?.scrollTo(
        isHorizontal ? { x: rounded, animated: false } : { y: rounded, animated: false },
      );
    }
  };

  const computeReleaseVelocity = (): number => {
    if (dragSamples.length < 2) return 0;
    const last = dragSamples[dragSamples.length - 1]!;
    if (Date.now() - last.t > 70) return 0;
    let first = dragSamples[0]!;
    for (let i = dragSamples.length - 2; i >= 0; i--) {
      const s = dragSamples[i]!;
      first = s;
      if (last.t - s.t >= 60) break;
    }
    const dtMs = last.t - first.t;
    if (dtMs < 8) return 0;
    return ((first.page - last.page) / dtMs) * 1000;
  };

  const startCoast = (initialVelocity: number) => {
    stopCoast();
    let v = Math.max(-2800, Math.min(2800, initialVelocity));
    let pos = currentPos;
    let lastTs = 0;
    const step = (ts: number) => {
      if (!lastTs) {
        lastTs = ts;
        coastRaf = requestAnimationFrame(step);
        return;
      }
      const dt = Math.min(0.05, Math.max(0.001, (ts - lastTs) / 1000));
      lastTs = ts;
      const next = pos + v * dt;
      const clamped = clampPos(next);
      pos = clamped;
      commitScroll(clamped);
      v *= Math.exp(-6.5 * dt);
      if (Math.abs(v) < 18 || clamped !== next) {
        coastRaf = 0;
        if (fadeToken) scrollPos.set(currentPos);
        return;
      }
      coastRaf = requestAnimationFrame(step);
    };
    coastRaf = requestAnimationFrame(step);
  };

  const handleMoveCapture = (e: GestureResponderEvent, g: ResponderGestureState) => {
    if (e.pointerType !== "mouse") return false;
    if (knownBounds && maxScrollVal <= 0.5) return false;
    if (isHorizontal) {
      return Math.abs(g.dx) > HORIZONTAL_DRAG_THRESHOLD && Math.abs(g.dx) >= Math.abs(g.dy);
    }
    return Math.abs(g.dy) > VERTICAL_DRAG_THRESHOLD && Math.abs(g.dy) > Math.abs(g.dx) * 1.15;
  };

  const handleResponderGrant = (e: GestureResponderEvent) => {
    stopCoast();
    cancelRestore();
    isMouseDragging.set(true);
    const page = isHorizontal ? e.pageX : e.pageY;
    dragStartPage = page;
    dragStartScroll = currentPos;
    lastSentPx = Math.round(currentPos);
    dragSamples = [{ page, t: Date.now() }];
    return true;
  };

  const handleResponderMove = (e: GestureResponderEvent) => {
    if (!isMouseDragging()) return;
    const page = isHorizontal ? e.pageX : e.pageY;
    const now = Date.now();
    dragSamples.push({ page, t: now });
    while (dragSamples.length > 8 && now - dragSamples[0]!.t > 120) {
      dragSamples.shift();
    }
    commitScroll(dragStartScroll + (dragStartPage - page));
  };

  const finishDrag = (withMomentum: boolean) => {
    if (!isMouseDragging()) return;
    isMouseDragging.set(false);
    const v = withMomentum ? computeReleaseVelocity() : 0;
    dragSamples = [];
    if (Math.abs(v) > 120) {
      startCoast(v);
    } else if (fadeToken) {
      scrollPos.set(currentPos);
    }
  };

  const leftFadeOpacity = () => Math.min(1, Math.max(0, scrollPos() / FADE_RAMP));
  const rightFadeOpacity = () =>
    Math.min(1, Math.max(0, (maxScrollSig() - scrollPos()) / FADE_RAMP));

  return (
    <View
      onTouchStartCapture={(e) => {
        cancelRestore();
        if (e.pointerType === "mouse") stopCoast();
      }}
      onWheel={() => {
        cancelRestore();
        stopCoast();
      }}
      onMoveShouldSetResponderCapture={handleMoveCapture}
      onResponderGrant={handleResponderGrant}
      onResponderMove={handleResponderMove}
      onResponderRelease={() => finishDrag(true)}
      onResponderTerminate={() => finishDrag(false)}
      onResponderTerminationRequest={() => false}
      style={{
        position: "relative",
        overflow: "hidden",
        ...(props.style ?? {}),
        ...(platform.desktop
          ? {
              cursor: isMouseDragging()
                ? "grabbing"
                : isHorizontal
                  ? "grab"
                  : undefined,
            }
          : {}),
      }}
    >
      <Scroll
        ref={(r) => {
          scrollRef = r;
        }}
        testID={props.testID}
        horizontal={isHorizontal}
        scrollbar={props.scrollbar}
        scrollEventThrottle={16}
        style={
          isHorizontal
            ? { width: "100%", overflow: "hidden" }
            : { flex: 1, minWidth: 0, minHeight: 0 }
        }
        onLayout={(e) => {
          syncBounds(
            isHorizontal ? e.bounds.size.width : e.bounds.size.height,
            contentSize,
          );
        }}
        onScroll={(e) => {
          syncBounds(
            isHorizontal ? e.size.width : e.size.height,
            isHorizontal ? e.contentSize.width : e.contentSize.height,
          );
          const isActive = props.active ? props.active() : true;
          if (!isActive) return;
          if (pendingRestorePos !== null && Date.now() <= restoreUntil) {
            return;
          }
          if (!isMouseDragging() && coastRaf === 0 && Date.now() >= programmaticUntil) {
            const offset = isHorizontal ? e.offset.x : e.offset.y;
            currentPos = offset;
            savedAnchorPos = offset;
            lastSentPx = Math.round(offset);
            if (fadeToken) {
              scrollPos.set(offset);
            }
          }
        }}
      >
        <View
          style={props.contentStyle}
          onLayout={(e) => {
            syncBounds(
              viewportSize,
              isHorizontal ? e.bounds.size.width : e.bounds.size.height,
            );
          }}
        >
          {props.children}
        </View>
      </Scroll>

      {isHorizontal && fadeToken ? (
        <>
          <View
            testID={props.testID ? `${props.testID}-fade-left` : undefined}
            style={{
              position: "absolute",
              left: 0,
              top: 0,
              bottom: 0,
              width: fadeSize,
              pointerEvents: "none",
              opacity: leftFadeOpacity(),
              backgroundImage: edgeFadeGradient(fadeToken, "to right"),
            }}
          />
          <View
            testID={props.testID ? `${props.testID}-fade-right` : undefined}
            style={{
              position: "absolute",
              right: 0,
              top: 0,
              bottom: 0,
              width: fadeSize,
              pointerEvents: "none",
              opacity: rightFadeOpacity(),
              backgroundImage: edgeFadeGradient(fadeToken, "to left"),
            }}
          />
        </>
      ) : null}

      {!isHorizontal && fadeToken ? (
        <>
          <View
            testID={props.testID ? `${props.testID}-fade-top` : undefined}
            style={{
              position: "absolute",
              left: 0,
              right: 0,
              top: 0,
              height: fadeSize,
              pointerEvents: "none",
              opacity: leftFadeOpacity(),
              backgroundImage: edgeFadeGradient(fadeToken, "to bottom"),
            }}
          />
          <View
            testID={props.testID ? `${props.testID}-fade-bottom` : undefined}
            style={{
              position: "absolute",
              left: 0,
              right: 0,
              bottom: 0,
              height: fadeSize,
              pointerEvents: "none",
              opacity: rightFadeOpacity(),
              backgroundImage: edgeFadeGradient(fadeToken, "to top"),
            }}
          />
        </>
      ) : null}
    </View>
  );
}

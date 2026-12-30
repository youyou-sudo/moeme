// Reusable iOS/Android-style side-push ("侧推") transition container for root <-> subpage navigation.
// Pushing slides the subpage in from the right edge (opacity stays 1, no fade) while gently parallax-shifting
// the root page to the left; popping reverses the motion and keeps the subpage mounted until it exits.

import { cleanup, effect, signal, token, View, type JSX } from "nsh";
import { chromeMs } from "../../motion/transitions";

const PUSH_DURATION_MS = 260;
const POP_DURATION_MS = 220;
const ROOT_PARALLAX_RATIO = 0.28;

export interface SubPagePushStackProps<T> {
  /** Active subpage descriptor/id, or `null` when showing the root page. */
  sub: () => T | null;
  /** Root page element (kept mounted while a subpage is open to preserve scroll state). */
  renderRoot: () => JSX.Element;
  /** Subpage element rendered for a non-null `sub` value (retained briefly while popping out). */
  renderSub: (value: T) => JSX.Element;
}

export function SubPagePushStack<T>(props: SubPagePushStackProps<T>) {
  const initialSub = props.sub();
  const containerWidth = signal(360);
  const displayedSub = signal<T | null>(initialSub);
  const animDir = signal<"idle" | "push" | "pop">("idle");
  const animProgress = signal(1);
  let prevSub: T | null = initialSub;
  let rafId = 0;

  const stopAnim = (): void => {
    if (rafId) {
      cancelAnimationFrame(rafId);
      rafId = 0;
    }
  };

  const runAnim = (dir: "push" | "pop", durationMs: number, onDone: () => void): void => {
    const duration = chromeMs(durationMs);
    if (duration <= 0) {
      onDone();
      return;
    }
    animDir.set(dir);
    animProgress.set(0);
    const startTime = Date.now();
    const tick = (): void => {
      const elapsed = Date.now() - startTime;
      const raw = Math.min(1, Math.max(0, elapsed / duration));
      const eased = 1 - Math.pow(1 - raw, 3);
      animProgress.set(eased);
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
    const next = props.sub();
    if (next === prevSub) return;
    const from = prevSub;
    prevSub = next;
    stopAnim();

    if (from === null && next !== null) {
      // Push: root -> subpage
      displayedSub.set(next);
      runAnim("push", PUSH_DURATION_MS, () => {
        animProgress.set(1);
        animDir.set("idle");
      });
    } else if (from !== null && next === null) {
      // Pop: subpage -> root (keep displayedSub mounted until exit completes)
      runAnim("pop", POP_DURATION_MS, () => {
        animProgress.set(1);
        animDir.set("idle");
        displayedSub.set(null);
      });
    } else if (next !== null) {
      // Direct subpage swap
      displayedSub.set(next);
      animDir.set("idle");
      animProgress.set(1);
    }
  });

  cleanup(() => {
    stopAnim();
  });

  const rootLayerStyle = () => {
    const dir = animDir();
    const p = animProgress();
    const subVal = displayedSub();
    const w = Math.max(containerWidth() || 360, 1);

    if (dir === "push" && p < 1) {
      return {
        transform: [{ translateX: -Math.round(w * ROOT_PARALLAX_RATIO * p) }],
        pointerEvents: "none" as const,
        zIndex: 1,
      };
    }
    if (dir === "pop" && p < 1) {
      return {
        transform: [{ translateX: -Math.round(w * ROOT_PARALLAX_RATIO * (1 - p)) }],
        pointerEvents: "auto" as const,
        zIndex: 1,
      };
    }
    if (subVal !== null) {
      return {
        transform: [{ translateX: -99999 }],
        pointerEvents: "none" as const,
        zIndex: 0,
      };
    }
    return {
      transform: [{ translateX: 0 }],
      pointerEvents: "auto" as const,
      zIndex: 1,
    };
  };

  const scrimOpacity = () => {
    const dir = animDir();
    const p = animProgress();
    if (dir === "push" && p < 1) return 0.14 * p;
    if (dir === "pop" && p < 1) return 0.14 * (1 - p);
    return 0;
  };

  const subLayerStyle = () => {
    const dir = animDir();
    const p = animProgress();
    const w = Math.max(containerWidth() || 360, 1);

    if (dir === "push" && p < 1) {
      return {
        transform: [{ translateX: Math.round(w * (1 - p)) }],
        pointerEvents: "auto" as const,
        zIndex: 2,
      };
    }
    if (dir === "pop" && p < 1) {
      return {
        transform: [{ translateX: Math.round(w * p) }],
        pointerEvents: "none" as const,
        zIndex: 2,
      };
    }
    return {
      transform: [{ translateX: 0 }],
      pointerEvents: "auto" as const,
      zIndex: 2,
    };
  };

  return (
    <View
      style={{
        flex: 1,
        position: "relative",
        overflow: "hidden",
        backgroundColor: token("m3-surface"),
      }}
      onLayout={(e) => {
        const w = e.bounds.size.width;
        if (w > 0 && w !== containerWidth()) {
          containerWidth.set(w);
        }
      }}
    >
      {/* Root layer */}
      <View
        style={{
          position: "absolute",
          left: 0,
          top: 0,
          right: 0,
          bottom: 0,
          flexDirection: "column",
          backgroundColor: token("m3-surface"),
          ...rootLayerStyle(),
        }}
      >
        {props.renderRoot()}
      </View>

      {/* Subtle dim scrim over the receding root layer during push/pop */}
      <If when={scrimOpacity() > 0}>
        <View
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
            backgroundColor: "#000000",
            opacity: scrimOpacity(),
            pointerEvents: "none",
            zIndex: 1,
          }}
        />
      </If>

      {/* Subpage layer */}
      <If when={displayedSub() !== null}>
        <View
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
            flexDirection: "column",
            backgroundColor: token("m3-surface"),
            ...subLayerStyle(),
          }}
        >
          {(() => {
            const current = displayedSub();
            return current !== null ? props.renderSub(current) : null;
          })()}
        </View>
      </If>
    </View>
  );
}

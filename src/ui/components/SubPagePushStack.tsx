// Reusable side-push ("侧推") transition container for root <-> subpage navigation,
// powered by NSH 0.12.0 native UI-thread interruptible springs (`AnimatedValue.spring`)
// and Android 14+ predictive back gesture scrubbing (`BackHandler.on("progress", ...)`).

import {
  cleanup,
  createAnimatedValue,
  effect,
  signal,
  token,
  View,
  type JSX,
} from "nsh";
import { BackHandler, type BackProgressEvent } from "nsh/mobile";
import { chromeMs } from "../../motion/transitions";

const ROOT_PARALLAX_RATIO = 0.28;
const PUSH_SPRING = { stiffness: 380, damping: 34, mass: 1 };
const POP_SPRING = { stiffness: 420, damping: 36, mass: 1 };

export interface SubPagePushStackProps<T> {
  /** Active subpage descriptor/id, or `null` when showing the root page. */
  sub: () => T | null;
  /** Optional guard controlling whether predictive back gestures scrub this stack. */
  predictiveBackEnabled?: () => boolean;
  /** Root page element (kept mounted while a subpage is open to preserve scroll state). */
  renderRoot: () => JSX.Element;
  /** Subpage element rendered for a non-null `sub` value (retained briefly while popping out). */
  renderSub: (value: T) => JSX.Element;
}

export function SubPagePushStack<T>(props: SubPagePushStackProps<T>) {
  const initialSub = props.sub();
  const containerWidth = signal(360);
  const displayedSub = signal<T | null>(initialSub);
  const transitioning = signal(false);
  const scrimVisible = signal(false);

  const subX = createAnimatedValue(initialSub !== null ? 0 : 360);
  const rootX = createAnimatedValue(initialSub !== null ? -Math.round(360 * ROOT_PARALLAX_RATIO) : 0);
  const scrimOpacity = createAnimatedValue(0);

  let prevSub: T | null = initialSub;
  let animEpoch = 0;
  let predictiveActive = false;

  const widthNow = (): number => Math.max(containerWidth() || 360, 1);

  const finishSettled = (epoch: number, targetSub: T | null): void => {
    if (epoch !== animEpoch) return;
    transitioning.set(false);
    scrimVisible.set(false);
    scrimOpacity.set(0);
    if (targetSub === null) {
      displayedSub.set(null);
      rootX.set(0);
    } else {
      subX.set(0);
      rootX.set(-Math.round(widthNow() * ROOT_PARALLAX_RATIO));
    }
  };

  effect(() => {
    const next = props.sub();
    if (next === prevSub) return;
    const from = prevSub;
    prevSub = next;
    const epoch = ++animEpoch;
    const w = widthNow();
    const reduced = chromeMs(240) <= 0;

    if (from === null && next !== null) {
      // Push: root -> subpage (interrupts any in-flight pop seamlessly without snapping)
      const wasTransitioning = transitioning();
      displayedSub.set(next);
      if (reduced) {
        subX.set(0);
        rootX.set(-Math.round(w * ROOT_PARALLAX_RATIO));
        finishSettled(epoch, next);
        return;
      }
      if (!wasTransitioning) {
        subX.set(w);
        rootX.set(0);
      }
      transitioning.set(true);
      scrimVisible.set(true);
      scrimOpacity.set(0.14);
      void Promise.all([
        subX.spring(0, PUSH_SPRING),
        rootX.spring(-Math.round(w * ROOT_PARALLAX_RATIO), PUSH_SPRING),
        scrimOpacity.timing(0, { duration: 180 }),
      ]).then(() => finishSettled(epoch, next));
    } else if (from !== null && next === null) {
      // Pop: subpage -> root (continues smoothly from predictive-back progress or in-flight push)
      const fromPredictive = predictiveActive;
      predictiveActive = false;
      if (reduced) {
        subX.set(w);
        rootX.set(0);
        finishSettled(epoch, null);
        return;
      }
      if (!transitioning() && !fromPredictive) {
        subX.set(0);
        rootX.set(-Math.round(w * ROOT_PARALLAX_RATIO));
        scrimOpacity.set(0.14);
      }
      transitioning.set(true);
      scrimVisible.set(true);
      void Promise.all([
        subX.spring(w, POP_SPRING),
        rootX.spring(0, POP_SPRING),
        scrimOpacity.timing(0, { duration: 160 }),
      ]).then(() => finishSettled(epoch, null));
    } else if (next !== null) {
      // Direct subpage swap
      displayedSub.set(next);
      subX.set(0);
      rootX.set(-Math.round(w * ROOT_PARALLAX_RATIO));
      finishSettled(epoch, next);
    }
  });

  // Predictive back (Android 14+): scrub the subpage live with the system back gesture
  // and spring back cleanly if the user cancels the swipe.
  const offProgress = BackHandler.on("progress", (ev: BackProgressEvent) => {
    const canScrub = props.predictiveBackEnabled
      ? props.predictiveBackEnabled()
      : props.sub() !== null;
    if (!canScrub && !predictiveActive) return;
    const w = widthNow();
    const p = Math.max(0, Math.min(1, ev.progress || 0));

    if (ev.phase === "start" || ev.phase === "move") {
      if (!predictiveActive) {
        predictiveActive = true;
        animEpoch++;
        void subX.stop();
        void rootX.stop();
        void scrimOpacity.stop();
        transitioning.set(true);
        scrimVisible.set(true);
      }
      const travel = p * 0.85;
      subX.set(Math.round(w * travel));
      rootX.set(-Math.round(w * ROOT_PARALLAX_RATIO * (1 - travel)));
      scrimOpacity.set(0.14 * (1 - travel));
    } else if (ev.phase === "cancel") {
      if (!predictiveActive) return;
      predictiveActive = false;
      const epoch = ++animEpoch;
      const current = props.sub();
      if (current !== null) {
        void Promise.all([
          subX.spring(0, PUSH_SPRING),
          rootX.spring(-Math.round(w * ROOT_PARALLAX_RATIO), PUSH_SPRING),
          scrimOpacity.timing(0, { duration: 140 }),
        ]).then(() => finishSettled(epoch, current));
      }
    } else if (ev.phase === "end") {
      // Keep `predictiveActive = true` so the immediately following `BackHandler.on("press")`
      // continues the pop spring seamlessly from the scrubbed position.
    }
  });

  cleanup(() => {
    animEpoch++;
    predictiveActive = false;
    offProgress();
    void subX.stop();
    void rootX.stop();
    void scrimOpacity.stop();
  });

  const rootHidden = () => displayedSub() !== null && !transitioning();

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
          if (!transitioning() && displayedSub() === null) {
            subX.set(w);
          } else if (!transitioning() && displayedSub() !== null) {
            rootX.set(-Math.round(w * ROOT_PARALLAX_RATIO));
          }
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
          transform: [{ translateX: rootHidden() ? -99999 : rootX }],
          pointerEvents: displayedSub() !== null && !transitioning() ? "none" : "auto",
          zIndex: rootHidden() ? 0 : 1,
        }}
      >
        {props.renderRoot()}
      </View>

      {/* Subtle dim scrim over the receding root layer during push/pop/predictive-back */}
      <If when={scrimVisible()}>
        <View
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
            backgroundColor: "#000000",
            opacity: scrimOpacity,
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
            transform: [{ translateX: subX }],
            pointerEvents: props.sub() !== null ? "auto" : "none",
            zIndex: 2,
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

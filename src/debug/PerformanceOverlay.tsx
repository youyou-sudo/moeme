// The Material 3 debug overlay: the sampling card in the corner, only while sampling is on.
// Enable it with the "d" key or `globalThis.__photoGridDebug = true`.

import { Text, token, View } from "nsh";
import { Card, M3 } from "nsh-m3";
import { debugSignal, statsSignal, type FrameStats } from "./metrics";

function megabytes(bytes: number): string {
  return (bytes / (1024 * 1024)).toFixed(1) + " MB";
}

/** The overlay's text, one line per concern. */
export function formatStats(s: FrameStats): string {
  return (
    "frame p50 " + s.p50Ms.toFixed(1) + " · p95 " + s.p95Ms.toFixed(1) + " · max " + s.worstMs.toFixed(1) + " ms\n" +
    "compute p95 " + s.computeP95Ms.toFixed(1) + " ms · dropped " + s.dropped + " / " + s.frames + "\n" +
    "tiles " + s.tiles + " · planes " + s.planes + " · images " + s.images + "\n" +
    "loads " + s.pendingLoads + " · cache " + megabytes(s.cacheBytes) + "\n" +
    "z " + s.z.toFixed(2) + " · " + s.phase
  );
}

export function PerformanceOverlay() {
  return (
    <If when={debugSignal()}>
      <View
        style={{
          position: "absolute",
          top: 8,
          right: 8,
          pointerEvents: "none",
        }}
      >
        <Card
          variant="elevated"
          shape="medium"
          elevation="level2"
          containerColor="inverseSurface"
          style={{
            paddingTop: 6,
            paddingBottom: 6,
            paddingLeft: 10,
            paddingRight: 10,
            opacity: 0.92,
          }}
        >
          <Text
            style={{
              ...M3.typography("labelSmall"),
              fontSize: 10,
              lineHeight: 14,
              color: token("m3-inverse-on-surface"),
              fontVariant: ["tabular-nums"],
            }}
          >
            {formatStats(statsSignal())}
          </Text>
        </Card>
      </View>
    </If>
  );
}

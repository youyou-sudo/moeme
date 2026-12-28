// The Material 3 system gesture navigation handle pill.

import { token, View } from "nsh";

export function HomeIndicator(props: { bottom: number }) {
  return (
    <View
      style={{
        position: "absolute",
        bottom: props.bottom,
        left: 0,
        right: 0,
        alignItems: "center",
        pointerEvents: "none",
      }}
    >
      <View
        style={{
          width: 108,
          height: 4,
          borderRadius: 999,
          backgroundColor: token("m3-on-surface"),
          opacity: 0.38,
        }}
      />
    </View>
  );
}

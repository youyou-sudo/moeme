// The one-time Material 3 inverse pill gesture hint near the bottom edge.

import { Text, token, View } from "nsh";
import { Card, Icon, M3 } from "nsh-m3";
import { PINCH } from "nsh-m3/icons/outlined";
import { hintSignal, langSignal } from "../../grid/engine";
import { strings } from "../../i18n";

export function GestureHint(props: { bottom: number }) {
  return (
    <View
      style={{
        position: "absolute",
        bottom: props.bottom,
        left: 0,
        right: 0,
        alignItems: "center",
        pointerEvents: "none",
        opacity: hintSignal() ? 1 : 0,
        transform: [{ translateY: hintSignal() ? 0 : 6 }],
        transitionProperty: "opacity, transform",
        transitionDuration: 450,
      }}
    >
      <Card
        variant="elevated"
        shape="full"
        elevation="level2"
        containerColor="inverseSurface"
        style={{
          flexDirection: "row",
          alignItems: "center",
          gap: 6,
          paddingTop: 7,
          paddingBottom: 7,
          paddingLeft: 14,
          paddingRight: 14,
        }}
      >
        <Icon source={PINCH} size={15} color="inverseOnSurface" />
        <Text
          style={{
            ...M3.typography("labelMedium"),
            color: token("m3-inverse-on-surface"),
          }}
        >
          {strings(langSignal()).hint}
        </Text>
      </Card>
    </View>
  );
}

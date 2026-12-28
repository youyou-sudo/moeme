// The floating Material 3 category pill over the grid; tapping it opens the M3 category navigator.
// Isolated in its own hardware layer so label updates never trigger measure/layout on the grid tree.

import { Text, View } from "nsh";
import { Button, Icon, M3 } from "nsh-m3";
import { SELL } from "nsh-m3/icons/outlined";
import { hudSignal, langSignal } from "../grid/engine";
import { strings } from "../i18n";
import { chromeMs } from "../motion/transitions";
import { DatePicker, datePanelSignal } from "./DatePicker";
import { currentCategoryLabelForRecord } from "./state";

export function DateHud() {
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
    >
      <View
        style={{
          position: "absolute",
          top: 12,
          left: 16,
          opacity: hudSignal().morphing ? 0 : 1,
          pointerEvents: hudSignal().morphing ? "none" : "auto",
          transform: [{ perspective: 1000 }, { translateY: hudSignal().morphing ? -5 : 0 }],
          backfaceVisibility: "hidden",
          transitionProperty: "opacity, transform",
          transitionDuration: chromeMs(200),
        }}
      >
        <Button
          testID="category-hud-pill"
          variant="elevated"
          size="extraSmall"
          shape="round"
          accessibilityLabel={strings(langSignal()).categoryPicker}
          leadingIcon={<Icon source={SELL} size={16} color="primary" />}
          onPress={() => datePanelSignal.set(!datePanelSignal())}
        >
          <Text
            style={{
              ...M3.typography("labelLargeEmphasized"),
              minWidth: 64,
              textAlign: "center",
            }}
          >
            {currentCategoryLabelForRecord(hudSignal().dateIndex, langSignal())}
          </Text>
        </Button>
      </View>
      <If when={datePanelSignal()}>
        <DatePicker />
      </If>
    </View>
  );
}

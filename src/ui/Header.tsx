// The title, the summary row and the language toggle.

import { Text, View, token } from "nsh";
import { Button } from "nsh/base";
import { engine, hudSignal, langSignal } from "../grid/engine";
import { strings } from "../i18n";

function LangToggle() {
  return (
    <Button
      onPress={() => engine.toggleLang()}
      focusable
      accessibilityLabel={langSignal() === "zh" ? "Switch to English" : "切换到中文"}
      style={{ paddingTop: 4, paddingBottom: 4, paddingLeft: 6, paddingRight: 6 }}
    >
      <Text style={{ fontSize: 12, fontWeight: 500, color: token("text-muted") }}>
        {langSignal() === "zh" ? "EN" : "中文"}
      </Text>
    </Button>
  );
}

export function Header() {
  return (
    <View
      style={{
        height: 106,
        paddingTop: 14,
        paddingBottom: 17,
        paddingLeft: 22,
        paddingRight: 22,
        flexDirection: "row",
        alignItems: "flex-start",
        justifyContent: "space-between",
      }}
    >
      <View>
        <Text
          role="header"
          style={{
            fontSize: 34,
            lineHeight: 39,
            letterSpacing: -1.3,
            fontWeight: 600,
            color: token("ink"),
            marginBottom: 6,
          }}
        >
          {strings(langSignal()).heading}
        </Text>
        <View style={{ flexDirection: "row", alignItems: "center", gap: 7 }}>
          <Text style={{ fontSize: 13, color: token("text-muted"), letterSpacing: 0.05 }}>
            {strings(langSignal()).count}
          </Text>
          <View style={{ width: 2, height: 2, borderRadius: 1, backgroundColor: token("dot") }} />
          <Text style={{ fontSize: 13, color: token("text-muted"), letterSpacing: 0.05, width: 100 }}>
            {strings(langSignal()).density(hudSignal().columns)}
          </Text>
        </View>
      </View>
      <View style={{ alignItems: "flex-end", marginTop: 8 }}>
        <LangToggle />
      </View>
    </View>
  );
}

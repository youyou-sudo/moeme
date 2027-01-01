// Material 3 Expressive Plugins page with two tabs:
// 1. Installed ("已安装"): lists user-installed plugins with open / enable / uninstall controls.
// 2. Discover ("发现"): lists plugins fetched from external source URLs imported in Settings -> Plugins.

import { signal, Text, token, View } from "nsh";
import {
  AppBar,
  Button,
  Card,
  Divider,
  Icon,
  IconButton,
  M3,
  Shape,
  Switch,
  Tab,
  Tabs,
  ThemeToggleButton,
} from "nsh-m3";
import {
  ADD,
  CHECK,
  CHEVRON_RIGHT,
  DELETE,
  EXTENSION,
} from "nsh-m3/icons/outlined";
import { langSignal } from "../../grid/engine";
import { strings } from "../../i18n";
import {
  discoveredPluginsSignal,
  findPluginById,
  installedPlugins,
  installPlugin,
  isPluginEnabled,
  isPluginInstalled,
  launchPluginManual,
  pluginSourcesLoadingSignal,
  refreshPluginSources,
  setPluginEnabled,
  uninstallPlugin,
} from "../../plugins/store";
import { DragScroll } from "../components/DragScroll";
import { SubPagePushStack } from "../components/SubPagePushStack";
import { closePluginSubPage, pluginSubPageSignal } from "../state";

type PluginsInnerTab = "installed" | "discover";

export function PluginsPage() {
  const innerTab = signal<PluginsInnerTab>("installed");

  return (
    <SubPagePushStack
      sub={() => pluginSubPageSignal()}
      renderSub={(target) => {
        const plugin = findPluginById(target.pluginId);
        if (!plugin) {
          closePluginSubPage();
          return <View style={{ flex: 1, backgroundColor: token("m3-surface") }} />;
        }
        return plugin.renderSubPage({
          payload: target.payload,
          onBack: closePluginSubPage,
        });
      }}
      renderRoot={() => {
        const lang = langSignal();
        const s = strings(lang);
        const installed = installedPlugins();
        const discovered = discoveredPluginsSignal();

        return (
          <View testID="plugins-root" style={{ flex: 1, backgroundColor: token("m3-surface") }}>
            <AppBar
              testID="plugins-appbar"
              variant="small"
              containerColor="surfaceContainerLow"
              title={s.pluginsTitle}
            >
              <If when={innerTab() === "discover"}>
                <Button
                  testID="plugins-refresh-btn"
                  variant="text"
                  size="extraSmall"
                  disabled={pluginSourcesLoadingSignal()}
                  onPress={() => void refreshPluginSources()}
                >
                  <Text style={M3.typography("labelMediumEmphasized")}>
                    {s.pluginSourceRefresh}
                  </Text>
                </Button>
              </If>
              <ThemeToggleButton variant="text" size="small" />
            </AppBar>

            {/* Two-tab bar: Installed | Discover */}
            <Tabs
              testID="plugins-inner-tabs"
              variant="secondary"
              accessibilityLabel={s.pluginsTitle}
            >
              <Tab
                testID="plugins-tab-installed"
                label={s.pluginsTabInstalled}
                selected={innerTab() === "installed"}
                onPress={() => innerTab.set("installed")}
              />
              <Tab
                testID="plugins-tab-discover"
                label={s.pluginsTabDiscover}
                selected={innerTab() === "discover"}
                onPress={() => {
                  innerTab.set("discover");
                  if (discoveredPluginsSignal().length === 0) {
                    void refreshPluginSources();
                  }
                }}
              />
            </Tabs>
            <Divider />

            <DragScroll
              active={() => pluginSubPageSignal() === null}
              style={{ flex: 1, backgroundColor: token("m3-surface") }}
              contentStyle={{ padding: 16, gap: 14, paddingBottom: 28 }}
            >
              {/* Tab 1: Installed plugins */}
              <If when={innerTab() === "installed"}>
                <If when={installed.length === 0}>
                  <Card
                    variant="outlined"
                    shape="large"
                    containerColor="surfaceContainerLowest"
                    style={{ padding: 24, alignItems: "center", gap: 10 }}
                  >
                    <Icon source={EXTENSION} size={32} color="onSurfaceVariant" />
                    <Text style={{ ...M3.typography("bodyMedium"), color: token("m3-on-surface-variant") }}>
                      {s.pluginsEmpty}
                    </Text>
                  </Card>
                </If>

                <If when={installed.length > 0}>
                  <View style={{ gap: 12 }}>
                    {installed.map((plugin) => {
                      const enabled = isPluginEnabled(plugin.id);
                      const caps = plugin.capabilities(lang);
                      return (
                        <Card
                          testID={"plugin-card-" + plugin.id}
                          variant="elevated"
                          shape="extraLarge"
                          containerColor="surfaceContainerLow"
                          style={{ padding: 16, gap: 12 }}
                        >
                          <View
                            testID={"plugin-open-row-" + plugin.id}
                            role="button"
                            accessibilityLabel={plugin.name(lang)}
                            onPress={() => launchPluginManual(plugin.id)}
                            style={{ flexDirection: "row", alignItems: "center", gap: 12 }}
                          >
                            <Shape
                              shape="softBurst"
                              size={44}
                              containerColor={enabled ? "primaryContainer" : "surfaceContainerHighest"}
                              contentColor={enabled ? "onPrimaryContainer" : "onSurfaceVariant"}
                            >
                              <Icon source={plugin.icon} size={22} />
                            </Shape>

                            <View style={{ flex: 1, minWidth: 0, gap: 2 }}>
                              <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
                                <Text
                                  style={{ ...M3.typography("titleMedium"), color: token("m3-on-surface") }}
                                >
                                  {plugin.name(lang)}
                                </Text>
                                <View
                                  style={{
                                    paddingHorizontal: 8,
                                    paddingVertical: 2,
                                    borderRadius: 999,
                                    backgroundColor: enabled
                                      ? token("m3-primary-container")
                                      : token("m3-surface-container-highest"),
                                  }}
                                >
                                  <Text
                                    style={{
                                      ...M3.typography("labelSmall"),
                                      color: enabled
                                        ? token("m3-on-primary-container")
                                        : token("m3-on-surface-variant"),
                                    }}
                                  >
                                    {s.pluginVersionLabel(plugin.version)}
                                  </Text>
                                </View>
                              </View>
                              <Text
                                style={{ ...M3.typography("bodySmall"), color: token("m3-on-surface-variant") }}
                              >
                                {plugin.summary(lang)}
                              </Text>
                            </View>

                            <Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />
                          </View>

                          {/* Capability badges */}
                          <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
                            {caps.map((cap) => (
                              <View
                                style={{
                                  paddingHorizontal: 10,
                                  paddingVertical: 4,
                                  borderRadius: 999,
                                  backgroundColor: token("m3-surface-container-high"),
                                }}
                              >
                                <Text
                                  style={{
                                    ...M3.typography("labelSmall"),
                                    color: token("m3-on-surface-variant"),
                                  }}
                                >
                                  {cap}
                                </Text>
                              </View>
                            ))}
                          </View>

                          <Divider />

                          {/* Controls row: open sub-page, uninstall, enable switch */}
                          <View
                            style={{
                              flexDirection: "row",
                              alignItems: "center",
                              justifyContent: "space-between",
                              gap: 8,
                            }}
                          >
                            <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
                              <Button
                                testID={"plugin-open-btn-" + plugin.id}
                                variant="filled"
                                size="small"
                                onPress={() => launchPluginManual(plugin.id)}
                              >
                                {s.pluginOpen}
                              </Button>
                              <Button
                                testID={"plugin-uninstall-btn-" + plugin.id}
                                variant="text"
                                size="small"
                                onPress={() => uninstallPlugin(plugin.id)}
                              >
                                <View style={{ flexDirection: "row", alignItems: "center", gap: 4 }}>
                                  <Icon source={DELETE} size={16} />
                                  <Text style={M3.typography("labelLarge")}>{s.pluginUninstall}</Text>
                                </View>
                              </Button>
                            </View>

                            <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
                              <Text
                                style={{
                                  ...M3.typography("labelMedium"),
                                  color: token("m3-on-surface-variant"),
                                }}
                              >
                                {enabled ? s.pluginEnabled : s.pluginDisabled}
                              </Text>
                              <Switch
                                testID={"plugin-toggle-" + plugin.id}
                                checked={enabled}
                                onChange={(e) => setPluginEnabled(plugin.id, e.checked)}
                              />
                            </View>
                          </View>
                        </Card>
                      );
                    })}
                  </View>
                </If>
              </If>

              {/* Tab 2: Discover plugins from imported URL sources */}
              <If when={innerTab() === "discover"}>
                <If when={discovered.length === 0}>
                  <Card
                    variant="outlined"
                    shape="large"
                    containerColor="surfaceContainerLowest"
                    style={{ padding: 24, alignItems: "center", gap: 10 }}
                  >
                    <Icon source={EXTENSION} size={32} color="onSurfaceVariant" />
                    <Text style={{ ...M3.typography("bodyMedium"), color: token("m3-on-surface-variant") }}>
                      {s.pluginsDiscoverEmpty}
                    </Text>
                  </Card>
                </If>

                <If when={discovered.length > 0}>
                  <View style={{ gap: 12 }}>
                    {discovered.map((meta) => {
                      const alreadyInstalled = isPluginInstalled(meta.id);
                      const displayName = lang === "zh" ? meta.nameZh : meta.nameEn;
                      const displaySummary = lang === "zh" ? meta.summaryZh : meta.summaryEn;
                      return (
                        <Card
                          testID={"plugin-discover-" + meta.id}
                          variant="elevated"
                          shape="extraLarge"
                          containerColor="surfaceContainerLow"
                          style={{ padding: 16, gap: 10 }}
                        >
                          <View style={{ flexDirection: "row", alignItems: "center", gap: 12 }}>
                            <Shape
                              shape="softBurst"
                              size={42}
                              containerColor="secondaryContainer"
                              contentColor="onSecondaryContainer"
                            >
                              <Icon source={EXTENSION} size={20} />
                            </Shape>
                            <View style={{ flex: 1, minWidth: 0, gap: 2 }}>
                              <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
                                <Text
                                  style={{ ...M3.typography("titleMedium"), color: token("m3-on-surface") }}
                                >
                                  {displayName}
                                </Text>
                                <View
                                  style={{
                                    paddingHorizontal: 8,
                                    paddingVertical: 2,
                                    borderRadius: 999,
                                    backgroundColor: token("m3-surface-container-highest"),
                                  }}
                                >
                                  <Text
                                    style={{
                                      ...M3.typography("labelSmall"),
                                      color: token("m3-on-surface-variant"),
                                    }}
                                  >
                                    {s.pluginVersionLabel(meta.version)}
                                  </Text>
                                </View>
                              </View>
                              <If when={Boolean(displaySummary)}>
                                <Text
                                  style={{ ...M3.typography("bodySmall"), color: token("m3-on-surface-variant") }}
                                >
                                  {displaySummary}
                                </Text>
                              </If>
                              <If when={Boolean(meta.author)}>
                                <Text
                                  style={{ ...M3.typography("labelSmall"), color: token("m3-on-surface-variant") }}
                                >
                                  @{meta.author}
                                </Text>
                              </If>
                            </View>
                          </View>

                          <View style={{ flexDirection: "row", justifyContent: "flex-end", gap: 8 }}>
                            <If when={alreadyInstalled}>
                              <Button
                                testID={"plugin-discover-installed-" + meta.id}
                                variant="outlined"
                                size="small"
                                disabled
                              >
                                <View style={{ flexDirection: "row", alignItems: "center", gap: 4 }}>
                                  <Icon source={CHECK} size={16} />
                                  <Text style={M3.typography("labelLarge")}>{s.pluginsInstalledBadge}</Text>
                                </View>
                              </Button>
                            </If>
                            <If when={!alreadyInstalled}>
                              <Button
                                testID={"plugin-discover-install-" + meta.id}
                                variant="filled"
                                size="small"
                                onPress={() => installPlugin(meta.id)}
                              >
                                <View style={{ flexDirection: "row", alignItems: "center", gap: 4 }}>
                                  <Icon source={ADD} size={16} />
                                  <Text style={M3.typography("labelLarge")}>{s.pluginReinstall}</Text>
                                </View>
                              </Button>
                            </If>
                          </View>
                        </Card>
                      );
                    })}
                  </View>
                </If>
              </If>
            </DragScroll>
          </View>
        );
      }}
    />
  );
}

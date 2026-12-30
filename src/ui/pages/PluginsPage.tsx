// Material 3 Expressive Plugins page listing user-installed plugins, with enable/disable
// management and SubPagePushStack navigation into each plugin's dedicated sub-page.

import { Text, token, View } from "nsh";
import {
  AppBar,
  Button,
  Card,
  Divider,
  Icon,
  M3,
  Shape,
  Switch,
  ThemeToggleButton,
} from "nsh-m3";
import {
  ADD,
  CHEVRON_RIGHT,
  DELETE,
  EXTENSION,
  SHARE,
} from "nsh-m3/icons/outlined";
import { langSignal } from "../../grid/engine";
import { strings } from "../../i18n";
import {
  findPluginById,
  installedPlugins,
  installPlugin,
  isPluginEnabled,
  launchPluginManual,
  setPluginEnabled,
  uninstalledPlugins,
  uninstallPlugin,
} from "../../plugins/store";
import { DragScroll } from "../components/DragScroll";
import { SubPagePushStack } from "../components/SubPagePushStack";
import { closePluginSubPage, pluginSubPageSignal } from "../state";

export function PluginsPage() {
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
        const available = uninstalledPlugins();
        const enabledCount = installed.filter((p) => isPluginEnabled(p.id)).length;

        return (
          <View testID="plugins-root" style={{ flex: 1, backgroundColor: token("m3-surface") }}>
            <AppBar
              testID="plugins-appbar"
              variant="small"
              containerColor="surfaceContainerLow"
              title={s.pluginsTitle}
            >
              <ThemeToggleButton variant="text" size="small" />
            </AppBar>
            <Divider />

            <DragScroll
              active={() => pluginSubPageSignal() === null}
              style={{ flex: 1, backgroundColor: token("m3-surface") }}
              contentStyle={{ padding: 16, gap: 16, paddingBottom: 28 }}
            >
              {/* Summary & Share-routing hint card */}
              <Card
                variant="filled"
                shape="extraLarge"
                containerColor="surfaceContainerLow"
                style={{ padding: 16, gap: 10 }}
              >
                <View style={{ flexDirection: "row", alignItems: "center", gap: 12 }}>
                  <Shape
                    shape="softBurst"
                    size={44}
                    containerColor="primaryContainer"
                    contentColor="onPrimaryContainer"
                  >
                    <Icon source={EXTENSION} size={22} />
                  </Shape>
                  <View style={{ flex: 1, minWidth: 0 }}>
                    <Text style={{ ...M3.typography("titleMedium"), color: token("m3-on-surface") }}>
                      {s.pluginsInstalledSection}
                    </Text>
                    <Text style={{ ...M3.typography("bodySmall"), color: token("m3-on-surface-variant") }}>
                      {s.pluginsCount(installed.length, enabledCount)}
                    </Text>
                  </View>
                </View>

                <View
                  style={{
                    flexDirection: "row",
                    alignItems: "center",
                    gap: 8,
                    paddingHorizontal: 12,
                    paddingVertical: 8,
                    borderRadius: 12,
                    backgroundColor: token("m3-secondary-container"),
                  }}
                >
                  <Icon source={SHARE} size={16} color={token("m3-on-secondary-container")} />
                  <Text
                    style={{
                      ...M3.typography("bodySmall"),
                      color: token("m3-on-secondary-container"),
                      flex: 1,
                    }}
                  >
                    {s.pluginShareHint}
                  </Text>
                </View>
              </Card>

              {/* Installed plugins list */}
              <If when={installed.length === 0}>
                <Card
                  variant="outlined"
                  shape="large"
                  containerColor="surfaceContainerLowest"
                  style={{ padding: 24, alignItems: "center", gap: 10 }}
                >
                  <Icon source={EXTENSION} size={32} color={token("m3-on-surface-variant")} />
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

                          <Icon source={CHEVRON_RIGHT} size={20} color={token("m3-on-surface-variant")} />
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

                        {/* Controls row: open sub-page, enable switch, uninstall */}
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

              {/* Reinstallable catalog plugins (shown when user uninstalled a plugin) */}
              <If when={available.length > 0}>
                <View style={{ gap: 10 }}>
                  <Text
                    style={{
                      ...M3.typography("titleSmall"),
                      color: token("m3-on-surface-variant"),
                    }}
                  >
                    {s.pluginsAvailableSection}
                  </Text>
                  {available.map((plugin) => (
                    <Card
                      testID={"plugin-available-" + plugin.id}
                      variant="outlined"
                      shape="large"
                      containerColor="surfaceContainerLowest"
                      style={{
                        padding: 14,
                        flexDirection: "row",
                        alignItems: "center",
                        justifyContent: "space-between",
                        gap: 12,
                      }}
                    >
                      <View style={{ flex: 1, minWidth: 0, gap: 2 }}>
                        <Text style={{ ...M3.typography("titleSmall"), color: token("m3-on-surface") }}>
                          {plugin.name(lang)}
                        </Text>
                        <Text
                          style={{ ...M3.typography("bodySmall"), color: token("m3-on-surface-variant") }}
                        >
                          {plugin.summary(lang)}
                        </Text>
                      </View>
                      <Button
                        testID={"plugin-install-btn-" + plugin.id}
                        variant="tonal"
                        size="small"
                        onPress={() => installPlugin(plugin.id)}
                      >
                        <View style={{ flexDirection: "row", alignItems: "center", gap: 4 }}>
                          <Icon source={ADD} size={18} />
                          <Text style={M3.typography("labelLarge")}>{s.pluginReinstall}</Text>
                        </View>
                      </Button>
                    </Card>
                  ))}
                </View>
              </If>
            </DragScroll>
          </View>
        );
      }}
    />
  );
}

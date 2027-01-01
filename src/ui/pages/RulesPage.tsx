// Material 3 Expressive Rules page for configuring per-app fill formats (individually or in batch)
// and managing Android Usage Access permission for automatic foreground app detection.

import { effect, lifecycle, platform, signal, Text, token, View } from "nsh";
import {
  AppBar,
  Button,
  Card,
  Checkbox,
  Divider,
  Icon,
  List,
  ListItem,
  M3,
  Menu,
  MenuItem,
  TextField,
  ThemeToggleButton,
} from "nsh-m3";
import {
  ARROW_DROP_DOWN,
  CHECK,
  INFO,
  SEARCH,
  TUNE,
} from "nsh-m3/icons/outlined";
import { langSignal } from "../../grid/engine";
import { strings } from "../../i18n";
import {
  appFormatRulesSignal,
  installedAppsLoadingSignal,
  installedAppsSignal,
  loadAppFormatRules,
  refreshInstalledApps,
  requestUsagePermission,
  setAppFormatRule,
  setBatchAppFormatRules,
  usagePermissionGrantedSignal,
  type InstalledAppInfo,
} from "../../rules/store";
import type { SlotSaveFormat } from "../../settings/store";
import { DragScroll } from "../components/DragScroll";

const FORMAT_CHOICES: readonly { value: SlotSaveFormat | null; labelKey?: "default"; label?: string }[] = [
  { value: null, labelKey: "default" },
  { value: "gif", label: "GIF" },
  { value: "png", label: "PNG" },
  { value: "jpeg", label: "JPEG" },
  { value: "webp", label: "WebP" },
];

function formatBadgeLabel(fmt: SlotSaveFormat | undefined): string {
  if (!fmt) return strings(langSignal()).rulesFormatDefault;
  switch (fmt) {
    case "gif":
      return "GIF";
    case "png":
      return "PNG";
    case "jpeg":
      return "JPEG";
    case "webp":
      return "WebP";
  }
}

export function RulesPage() {
  const searchQuery = signal("");
  const batchMode = signal(false);
  const selectedPkgs = signal<ReadonlySet<string>>(new Set());
  const toastMessage = signal("");

  void loadAppFormatRules();
  void refreshInstalledApps();

  effect(() => {
    if (lifecycle() === "active") {
      void refreshInstalledApps();
    }
  });

  const filteredApps = (): InstalledAppInfo[] => {
    const q = searchQuery().trim().toLowerCase();
    const rules = appFormatRulesSignal();
    const list = installedAppsSignal().filter((app) => {
      if (!q) return true;
      return (
        app.label.toLowerCase().includes(q)
        || app.packageName.toLowerCase().includes(q)
      );
    });
    return [...list].sort((a, b) => {
      const aHas = rules[a.packageName] !== undefined ? 0 : 1;
      const bHas = rules[b.packageName] !== undefined ? 0 : 1;
      if (aHas !== bHas) return aHas - bHas;
      return a.label.localeCompare(b.label);
    });
  };

  const toggleSelectPkg = (pkg: string): void => {
    const next = new Set(selectedPkgs());
    if (next.has(pkg)) next.delete(pkg);
    else next.add(pkg);
    selectedPkgs.set(next);
  };

  const toggleSelectAll = (): void => {
    const visible = filteredApps();
    const current = selectedPkgs();
    if (visible.length > 0 && visible.every((a) => current.has(a.packageName))) {
      selectedPkgs.set(new Set());
    } else {
      selectedPkgs.set(new Set(visible.map((a) => a.packageName)));
    }
  };

  const exitBatch = (): void => {
    batchMode.set(false);
    selectedPkgs.set(new Set());
  };

  const applySingleFormat = async (app: InstalledAppInfo, fmt: SlotSaveFormat | null): Promise<void> => {
    await setAppFormatRule(app.packageName, fmt);
    const label = fmt ? fmt.toUpperCase() : strings(langSignal()).rulesFormatDefault;
    toastMessage.set(strings(langSignal()).rulesSavedToast(app.label, label));
  };

  const applyBatchFormat = async (fmt: SlotSaveFormat | null): Promise<void> => {
    const pkgs = Array.from(selectedPkgs());
    if (pkgs.length === 0) return;
    await setBatchAppFormatRules(pkgs, fmt);
    const label = fmt ? fmt.toUpperCase() : strings(langSignal()).rulesFormatDefault;
    toastMessage.set(strings(langSignal()).rulesBatchSavedToast(pkgs.length, label));
    exitBatch();
  };

  const s = () => strings(langSignal());
  const isAndroid = platform.os === "android";

  return (
    <View testID="rules-root" style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      <AppBar
        testID="rules-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={batchMode() ? s().rulesBatchSelected(selectedPkgs().size) : s().rulesTitle}
      >
        <Button
          testID="rules-batch-toggle"
          variant={batchMode() ? "filled" : "tonal"}
          size="extraSmall"
          shape="round"
          onPress={() => {
            if (batchMode()) exitBatch();
            else batchMode.set(true);
          }}
        >
          <Text style={M3.typography("labelMediumEmphasized")}>
            {batchMode() ? s().rulesBatchDone : s().rulesBatchSelect}
          </Text>
        </Button>
        <ThemeToggleButton variant="text" size="small" />
      </AppBar>
      <Divider />

      <DragScroll
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ padding: 16, gap: 14, paddingBottom: 28 }}
      >
        {/* Usage Access Permission banner (Android only, when not granted) */}
        <If when={isAndroid && !usagePermissionGrantedSignal()}>
          <Card
            testID="rules-usage-permission-card"
            variant="filled"
            shape="extraLarge"
            containerColor="secondaryContainer"
            style={{ padding: 16, gap: 10 }}
          >
            <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
              <Icon source={INFO} size={20} color="onSecondaryContainer" />
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-secondary-container"),
                }}
              >
                {s().rulesPermissionTitle}
              </Text>
            </View>
            <Text
              style={{
                ...M3.typography("bodySmall"),
                color: token("m3-on-secondary-container"),
              }}
            >
              {s().rulesPermissionDesc}
            </Text>
            <View style={{ flexDirection: "row", justifyContent: "flex-end" }}>
              <Button
                testID="rules-grant-permission-btn"
                variant="filled"
                size="small"
                onPress={() => void requestUsagePermission()}
              >
                <Text style={M3.typography("labelLarge")}>{s().rulesGrantPermission}</Text>
              </Button>
            </View>
          </Card>
        </If>

        {/* Search input */}
        <TextField
          testID="rules-search-input"
          variant="outlined"
          size="compact"
          value={searchQuery()}
          placeholder={s().rulesSearchPlaceholder}
          leadingIcon={<Icon source={SEARCH} size={18} color="onSurfaceVariant" />}
          onChange={(e) => searchQuery.set(e.value)}
        />

        {/* Habit-learning hint */}
        <Text
          style={{
            ...M3.typography("bodySmall"),
            color: toastMessage() ? token("m3-primary") : token("m3-on-surface-variant"),
          }}
        >
          {toastMessage() || s().rulesAutoHabitHint}
        </Text>

        {/* Empty state */}
        <If when={!installedAppsLoadingSignal() && filteredApps().length === 0}>
          <Card
            variant="outlined"
            shape="large"
            containerColor="surfaceContainerLowest"
            style={{ padding: 24, alignItems: "center", gap: 10 }}
          >
            <Icon source={TUNE} size={28} color="onSurfaceVariant" />
            <Text
              style={{
                ...M3.typography("bodyMedium"),
                color: token("m3-on-surface-variant"),
              }}
            >
              {s().rulesNoApps}
            </Text>
          </Card>
        </If>

        {/* Installed apps list */}
        <If when={filteredApps().length > 0}>
          <List variant="segmented">
            {filteredApps().map((app) => {
              const currentRule = () => appFormatRulesSignal()[app.packageName];
              const isSelected = () => selectedPkgs().has(app.packageName);
              return (
                <ListItem
                  testID={"rules-app-" + app.packageName}
                  headline={app.label}
                  supportingText={app.packageName}
                  leading={
                    batchMode() ? (
                      <Checkbox
                        checked={isSelected()}
                        accessibilityLabel={app.label}
                        onChange={() => toggleSelectPkg(app.packageName)}
                      />
                    ) : undefined
                  }
                  interactive={batchMode()}
                  onPress={batchMode() ? () => toggleSelectPkg(app.packageName) : undefined}
                  trailing={
                    batchMode() ? (
                      <Text
                        style={{
                          ...M3.typography("labelMediumEmphasized"),
                          color: currentRule()
                            ? token("m3-primary")
                            : token("m3-on-surface-variant"),
                        }}
                      >
                        {formatBadgeLabel(currentRule())}
                      </Text>
                    ) : (
                      <Menu
                        testID={"rules-app-menu-" + app.packageName}
                        presentation="popover"
                        placement="bottom"
                        align="end"
                        trigger={
                          <Button
                            variant={currentRule() ? "filled" : "tonal"}
                            size="extraSmall"
                            shape="round"
                            trailingIcon={<Icon source={ARROW_DROP_DOWN} size={16} />}
                          >
                            <Text style={M3.typography("labelMediumEmphasized")}>
                              {formatBadgeLabel(currentRule())}
                            </Text>
                          </Button>
                        }
                      >
                        {FORMAT_CHOICES.map((opt) => {
                          const label = opt.labelKey === "default" ? s().rulesFormatDefault : opt.label!;
                          const checked = (currentRule() ?? null) === opt.value;
                          return (
                            <MenuItem
                              label={label}
                              checked={checked}
                              leadingIcon={
                                checked ? <Icon source={CHECK} size={18} color="primary" /> : undefined
                              }
                              onSelect={() => void applySingleFormat(app, opt.value)}
                            />
                          );
                        })}
                      </Menu>
                    )
                  }
                />
              );
            })}
          </List>
        </If>
      </DragScroll>

      {/* Batch format action bar */}
      <If when={batchMode()}>
        <View
          testID="rules-batch-bar"
          style={{
            flexDirection: "row",
            alignItems: "center",
            justifyContent: "space-between",
            paddingHorizontal: 16,
            paddingVertical: 10,
            backgroundColor: token("m3-surface-container"),
            borderTopWidth: 1,
            borderTopColor: token("m3-outline-variant"),
            gap: 10,
          }}
        >
          <Button
            testID="rules-batch-select-all"
            variant="text"
            size="small"
            onPress={toggleSelectAll}
          >
            <Text style={M3.typography("labelLarge")}>{s().selSelectAll}</Text>
          </Button>

          <Menu
            testID="rules-batch-format-menu"
            presentation="popover"
            placement="top"
            align="end"
            trigger={
              <Button
                testID="rules-batch-format-btn"
                variant="filled"
                size="small"
                disabled={selectedPkgs().size === 0}
                trailingIcon={<Icon source={ARROW_DROP_DOWN} size={16} />}
              >
                <Text style={M3.typography("labelLarge")}>{s().rulesBatchSetFormat}</Text>
              </Button>
            }
          >
            {FORMAT_CHOICES.map((opt) => {
              const label = opt.labelKey === "default" ? s().rulesFormatDefault : opt.label!;
              return (
                <MenuItem
                  label={label}
                  onSelect={() => void applyBatchFormat(opt.value)}
                />
              );
            })}
          </Menu>
        </View>
      </If>
    </View>
  );
}

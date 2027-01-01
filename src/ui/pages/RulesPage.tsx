// Material 3 Expressive Rules page for configuring per-app fill formats (individually or in batch)
// and managing Android Usage Access permission for automatic foreground app detection.
// Uses NSH's native virtualized <List> for smooth scrolling across large installed app lists.

import {
  effect,
  lifecycle,
  List as VirtualList,
  platform,
  signal,
  Text,
  token,
  View,
} from "nsh";
import {
  AppBar,
  Button,
  Card,
  Checkbox,
  Dialog,
  Divider,
  Icon,
  List,
  ListItem,
  M3,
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

const FORMAT_CHOICES: readonly { value: SlotSaveFormat | null; labelKey?: "default"; label?: string }[] = [
  { value: null, labelKey: "default" },
  { value: "gif", label: "GIF" },
  { value: "png", label: "PNG" },
  { value: "jpeg", label: "JPEG" },
  { value: "webp", label: "WebP" },
];

type FormatPickerTarget =
  | { mode: "single"; app: InstalledAppInfo }
  | { mode: "batch"; count: number };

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
  const formatPickerTarget = signal<FormatPickerTarget | null>(null);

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
    formatPickerTarget.set(null);
    await setAppFormatRule(app.packageName, fmt);
    const label = fmt ? fmt.toUpperCase() : strings(langSignal()).rulesFormatDefault;
    toastMessage.set(strings(langSignal()).rulesSavedToast(app.label, label));
  };

  const applyBatchFormat = async (fmt: SlotSaveFormat | null): Promise<void> => {
    formatPickerTarget.set(null);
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

      {/* Pinned top controls (permission banner, search field, status hint) */}
      <View style={{ paddingHorizontal: 16, paddingTop: 14, paddingBottom: 10, gap: 10 }}>
        <If when={isAndroid && !usagePermissionGrantedSignal()}>
          <Card
            testID="rules-usage-permission-card"
            variant="filled"
            shape="extraLarge"
            containerColor="secondaryContainer"
            style={{ padding: 14, gap: 8 }}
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

        <TextField
          testID="rules-search-input"
          variant="outlined"
          size="compact"
          value={searchQuery()}
          placeholder={s().rulesSearchPlaceholder}
          leadingIcon={<Icon source={SEARCH} size={18} color="onSurfaceVariant" />}
          onChange={(e) => searchQuery.set(e.value)}
        />

        <Text
          style={{
            ...M3.typography("bodySmall"),
            color: toastMessage() ? token("m3-primary") : token("m3-on-surface-variant"),
          }}
        >
          {toastMessage() || s().rulesAutoHabitHint}
        </Text>
      </View>

      {/* Native virtualized recycling list of installed apps */}
      <VirtualList
        testID="rules-app-list"
        each={filteredApps()}
        keyExtractor={(app) => app.packageName}
        estimatedItemSize={72}
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ paddingHorizontal: 16, paddingBottom: 28, gap: 6 }}
        empty={
          <If when={!installedAppsLoadingSignal()}>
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
        }
      >
        {(app) => {
          const currentRule = () => appFormatRulesSignal()[app().packageName];
          const isSelected = () => selectedPkgs().has(app().packageName);
          return (
            <Card
              variant="filled"
              shape="medium"
              containerColor="surfaceContainerLow"
              style={{ overflow: "hidden" }}
            >
              <ListItem
                testID={"rules-app-" + app().packageName}
                headline={app().label}
                supportingText={app().packageName}
                leading={
                  batchMode() ? (
                    <Checkbox
                      checked={isSelected()}
                      accessibilityLabel={app().label}
                      onChange={() => toggleSelectPkg(app().packageName)}
                    />
                  ) : undefined
                }
                interactive
                onPress={() => {
                  const target = app();
                  if (batchMode()) {
                    toggleSelectPkg(target.packageName);
                  } else {
                    formatPickerTarget.set({ mode: "single", app: target });
                  }
                }}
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
                    <Button
                      testID={"rules-app-fmt-" + app().packageName}
                      variant={currentRule() ? "filled" : "tonal"}
                      size="extraSmall"
                      shape="round"
                      trailingIcon={<Icon source={ARROW_DROP_DOWN} size={16} />}
                      onPress={() => formatPickerTarget.set({ mode: "single", app: app() })}
                    >
                      <Text style={M3.typography("labelMediumEmphasized")}>
                        {formatBadgeLabel(currentRule())}
                      </Text>
                    </Button>
                  )
                }
              />
            </Card>
          );
        }}
      </VirtualList>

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

          <Button
            testID="rules-batch-format-btn"
            variant="filled"
            size="small"
            disabled={selectedPkgs().size === 0}
            trailingIcon={<Icon source={ARROW_DROP_DOWN} size={16} />}
            onPress={() => {
              const count = selectedPkgs().size;
              if (count > 0) {
                formatPickerTarget.set({ mode: "batch", count });
              }
            }}
          >
            <Text style={M3.typography("labelLarge")}>{s().rulesBatchSetFormat}</Text>
          </Button>
        </View>
      </If>

      {/* Shared M3 format picker dialog for single app or batch selection */}
      <Dialog
        testID="rules-format-dialog"
        open={formatPickerTarget() !== null}
        title={(() => {
          const target = formatPickerTarget();
          if (!target) return s().slotFormatTitle;
          return target.mode === "single"
            ? target.app.label
            : s().rulesBatchSelected(target.count);
        })()}
        onDismiss={() => formatPickerTarget.set(null)}
        actions={
          <Button
            variant="text"
            size="small"
            onPress={() => formatPickerTarget.set(null)}
          >
            <Text style={M3.typography("labelLarge")}>{s().pluginSourceCancel}</Text>
          </Button>
        }
      >
        <List variant="segmented">
          {FORMAT_CHOICES.map((opt) => {
            const label = () =>
              opt.labelKey === "default" ? s().rulesFormatDefault : opt.label!;
            const isChecked = () => {
              const target = formatPickerTarget();
              if (!target || target.mode !== "single") return false;
              const cur = appFormatRulesSignal()[target.app.packageName] ?? null;
              return cur === opt.value;
            };
            return (
              <ListItem
                testID={"rules-fmt-choice-" + (opt.value ?? "default")}
                headline={label()}
                selected={isChecked()}
                trailing={
                  isChecked() ? <Icon source={CHECK} size={20} color="primary" /> : undefined
                }
                interactive
                onPress={() => {
                  const target = formatPickerTarget();
                  if (!target) return;
                  if (target.mode === "single") {
                    void applySingleFormat(target.app, opt.value);
                  } else {
                    void applyBatchFormat(opt.value);
                  }
                }}
              />
            );
          })}
        </List>
      </Dialog>
    </View>
  );
}

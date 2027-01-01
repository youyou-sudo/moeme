// Per-app fill format rules store + foreground app habit learning for the floating overlay.

import { signal } from "nsh";
import { Overlay } from "moemo-overlay";
import {
  persistSetting,
  saveSlotSaveFormat,
  slotSaveFormatSignal,
  type SlotSaveFormat,
} from "../settings/store";

export const KEY_APP_FORMAT_RULES = "app_format_rules";

export interface InstalledAppInfo {
  packageName: string;
  label: string;
}

const VALID_FORMATS: ReadonlySet<string> = new Set(["gif", "png", "jpeg", "webp"]);

/** Map of Android packageName -> preferred fill format. */
export const appFormatRulesSignal = signal<Record<string, SlotSaveFormat>>({});
/** Installed launchable apps on the device (Android). */
export const installedAppsSignal = signal<InstalledAppInfo[]>([]);
/** Whether the installed-apps list is currently loading. */
export const installedAppsLoadingSignal = signal<boolean>(false);
/** Whether Android Usage Access permission is granted. */
export const usagePermissionGrantedSignal = signal<boolean>(false);
/** Currently detected foreground app when the floating overlay panel opens. */
export const foregroundAppSignal = signal<InstalledAppInfo | null>(null);
/** Per-session active format override in the floating overlay (null = follow global default). */
export const overlayFormatOverrideSignal = signal<SlotSaveFormat | null>(null);

/** Effective fill format currently active in the floating overlay. */
export function effectiveOverlayFormat(): SlotSaveFormat {
  return overlayFormatOverrideSignal() ?? slotSaveFormatSignal();
}

function normalizeRules(raw: unknown): Record<string, SlotSaveFormat> {
  const out: Record<string, SlotSaveFormat> = {};
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return out;
  for (const [pkg, fmt] of Object.entries(raw as Record<string, unknown>)) {
    const k = pkg.trim();
    const v = typeof fmt === "string" ? fmt.trim().toLowerCase() : "";
    if (k && VALID_FORMATS.has(v)) {
      out[k] = v as SlotSaveFormat;
    }
  }
  return out;
}

/** Hydrates persisted per-app fill format rules from SQLite settings. */
export async function loadAppFormatRules(): Promise<void> {
  try {
    const rawAll = await Overlay.settingsGetAll();
    if (!rawAll) return;
    const map = JSON.parse(rawAll) as Record<string, string>;
    const raw = map[KEY_APP_FORMAT_RULES];
    if (!raw) return;
    appFormatRulesSignal.set(normalizeRules(JSON.parse(raw)));
  } catch {
    // Ignore in headless / test environments.
  }
}

/** Applies a pushed `app_format_rules` setting update from another surface. */
export function applyPushedAppFormatRules(rawJson: string): void {
  try {
    appFormatRulesSignal.set(normalizeRules(JSON.parse(rawJson)));
  } catch {
    // Ignore malformed JSON.
  }
}

/** Sets or clears (when `format === null`) the fill format rule for a single app. */
export async function setAppFormatRule(
  packageName: string,
  format: SlotSaveFormat | null,
): Promise<void> {
  const pkg = packageName.trim();
  if (!pkg) return;
  const next = { ...appFormatRulesSignal() };
  if (format === null) {
    delete next[pkg];
  } else if (VALID_FORMATS.has(format)) {
    next[pkg] = format;
  }
  appFormatRulesSignal.set(next);
  await persistSetting(KEY_APP_FORMAT_RULES, JSON.stringify(next));
}

/** Batch sets or clears the fill format rule for multiple apps at once. */
export async function setBatchAppFormatRules(
  packageNames: readonly string[],
  format: SlotSaveFormat | null,
): Promise<void> {
  if (packageNames.length === 0) return;
  const next = { ...appFormatRulesSignal() };
  for (const rawPkg of packageNames) {
    const pkg = rawPkg.trim();
    if (!pkg) continue;
    if (format === null) {
      delete next[pkg];
    } else if (VALID_FORMATS.has(format)) {
      next[pkg] = format;
    }
  }
  appFormatRulesSignal.set(next);
  await persistSetting(KEY_APP_FORMAT_RULES, JSON.stringify(next));
}

/** Refreshes Usage Access status and installed launchable apps list. */
export async function refreshInstalledApps(): Promise<void> {
  if (installedAppsLoadingSignal()) return;
  installedAppsLoadingSignal.set(true);
  try {
    const [canRead, rawApps] = await Promise.all([
      Overlay.canReadUsageStats().catch(() => false),
      Overlay.listInstalledApps().catch(() => "[]"),
    ]);
    usagePermissionGrantedSignal.set(Boolean(canRead));
    const parsed = JSON.parse(rawApps || "[]") as unknown;
    if (Array.isArray(parsed)) {
      const list: InstalledAppInfo[] = [];
      for (const item of parsed) {
        if (item && typeof item === "object") {
          const pkg = String((item as Record<string, unknown>).packageName ?? "").trim();
          const label = String((item as Record<string, unknown>).label ?? pkg).trim() || pkg;
          if (pkg) list.push({ packageName: pkg, label });
        }
      }
      installedAppsSignal.set(list);
    }
  } catch {
    // Ignore in desktop/test environments.
  } finally {
    installedAppsLoadingSignal.set(false);
  }
}

/** Opens Android's Usage Access settings page. */
export async function requestUsagePermission(): Promise<boolean> {
  try {
    return await Overlay.requestUsageStatsPermission();
  } catch {
    return false;
  }
}

/** Parses a foreground app payload pushed from Android when the overlay opens and applies its saved rule. */
export function applyForegroundAppPayload(raw: unknown): void {
  let pkg = "";
  let label = "";
  try {
    if (typeof raw === "string" && raw.trim().startsWith("{")) {
      const obj = JSON.parse(raw) as { packageName?: string; label?: string };
      pkg = (obj.packageName ?? "").trim();
      label = (obj.label ?? pkg).trim() || pkg;
    } else if (raw && typeof raw === "object") {
      const obj = raw as { packageName?: string; label?: string };
      pkg = (obj.packageName ?? "").trim();
      label = (obj.label ?? pkg).trim() || pkg;
    }
  } catch {
    pkg = "";
  }
  if (!pkg) {
    foregroundAppSignal.set(null);
    overlayFormatOverrideSignal.set(null);
    return;
  }
  foregroundAppSignal.set({ packageName: pkg, label });
  const rule = appFormatRulesSignal()[pkg] ?? null;
  overlayFormatOverrideSignal.set(rule);
}

/**
 * Called when the user manually changes the fill format inside the floating overlay.
 * - If a foreground app is known (e.g., QQ), persists that format as the habit/rule for that app
 *   so next time the overlay opens over that app it automatically uses the new format.
 * - Otherwise falls back to updating the global default fill format.
 */
export async function selectOverlayFormatWithHabit(format: SlotSaveFormat): Promise<void> {
  if (!VALID_FORMATS.has(format)) return;
  const fg = foregroundAppSignal();
  if (fg && fg.packageName) {
    overlayFormatOverrideSignal.set(format);
    await setAppFormatRule(fg.packageName, format);
  } else {
    overlayFormatOverrideSignal.set(null);
    await saveSlotSaveFormat(format);
  }
}

// Reactive plugin registry, persisted installed/enabled state, and non-media Share Intent routing.

import { signal } from "nsh";
import { MediaLibrary, Overlay } from "moemo-overlay";
import { activeTabSignal, closePluginSubPage, openPluginSubPage, pluginSubPageSignal } from "../ui/state";
import type { InstalledPluginState, MoemoPlugin } from "./types";
import { xMediaDownloaderPlugin } from "./xMediaDownloader";

const SETTINGS_KEY_PLUGINS = "plugins_state";

/** All plugins registered in the application catalog. */
const pluginCatalog: MoemoPlugin[] = [xMediaDownloaderPlugin];

function defaultStates(): Record<string, InstalledPluginState> {
  const map: Record<string, InstalledPluginState> = {};
  for (const p of pluginCatalog) {
    map[p.id] = { id: p.id, installed: true, enabled: true };
  }
  return map;
}

export const pluginStatesSignal = signal<Record<string, InstalledPluginState>>(defaultStates());

let shareNonce = 0;
let checkingSharedText = false;

/** Returns every plugin registered in the catalog. */
export function allCatalogPlugins(): readonly MoemoPlugin[] {
  return pluginCatalog;
}

/** Looks up a plugin definition by ID. */
export function findPluginById(id: string): MoemoPlugin | undefined {
  return pluginCatalog.find((p) => p.id === id);
}

/** Returns plugins currently installed by the user. */
export function installedPlugins(): MoemoPlugin[] {
  const states = pluginStatesSignal();
  return pluginCatalog.filter((p) => states[p.id]?.installed !== false);
}

/** Returns catalog plugins that were uninstalled and can be reinstalled. */
export function uninstalledPlugins(): MoemoPlugin[] {
  const states = pluginStatesSignal();
  return pluginCatalog.filter((p) => states[p.id]?.installed === false);
}

/** Whether a plugin is currently installed and enabled. */
export function isPluginEnabled(id: string): boolean {
  const st = pluginStatesSignal()[id];
  if (!st) return true;
  return st.installed && st.enabled;
}

function persistStates(next: Record<string, InstalledPluginState>): void {
  try {
    void Overlay.settingsSet(SETTINGS_KEY_PLUGINS, JSON.stringify(next));
  } catch {
    // Ignore persistence error in unit test / desktop mock environments
  }
}

/** Hydrates persisted installed/enabled plugin states from SQLite settings. */
export async function loadPluginsState(): Promise<void> {
  try {
    const rawAll = await Overlay.settingsGetAll();
    if (!rawAll) return;
    const map = JSON.parse(rawAll) as Record<string, string>;
    const raw = map[SETTINGS_KEY_PLUGINS];
    if (!raw) return;
    const parsed = JSON.parse(raw) as Record<string, Partial<InstalledPluginState>>;
    const merged = defaultStates();
    for (const p of pluginCatalog) {
      const saved = parsed[p.id];
      if (saved && typeof saved === "object") {
        merged[p.id] = {
          id: p.id,
          installed: typeof saved.installed === "boolean" ? saved.installed : true,
          enabled: typeof saved.enabled === "boolean" ? saved.enabled : true,
        };
      }
    }
    pluginStatesSignal.set(merged);
  } catch {
    // Keep defaults on parse/storage error
  }
}

/** Enables or disables an installed plugin. */
export function setPluginEnabled(id: string, enabled: boolean): void {
  const cur = pluginStatesSignal();
  const prev = cur[id] ?? { id, installed: true, enabled: true };
  const next = {
    ...cur,
    [id]: { ...prev, enabled },
  };
  pluginStatesSignal.set(next);
  persistStates(next);
}

/** Uninstalls a plugin from the user's installed list (closing its sub-page if open). */
export function uninstallPlugin(id: string): void {
  const cur = pluginStatesSignal();
  const next = {
    ...cur,
    [id]: { id, installed: false, enabled: false },
  };
  pluginStatesSignal.set(next);
  persistStates(next);
  if (pluginSubPageSignal()?.pluginId === id) {
    closePluginSubPage();
  }
}

/** Installs (or reinstalls) a plugin and enables it. */
export function installPlugin(id: string): void {
  const cur = pluginStatesSignal();
  const next = {
    ...cur,
    [id]: { id, installed: true, enabled: true },
  };
  pluginStatesSignal.set(next);
  persistStates(next);
}

/** Opens a plugin's sub-page manually from the Plugins tab. */
export function launchPluginManual(id: string): void {
  activeTabSignal.set("plugins");
  openPluginSubPage(id, {
    source: "manual",
    nonce: ++shareNonce,
  });
}

export interface MatchedSharedPlugin {
  plugin: MoemoPlugin;
  matchedUrl: string;
  rawText: string;
}

/**
 * Finds the first installed & enabled plugin that recognizes a shared text/link payload.
 */
export function matchSharedTextPlugin(rawText: string): MatchedSharedPlugin | null {
  const trimmed = rawText.trim();
  if (!trimmed) return null;
  const states = pluginStatesSignal();
  for (const plugin of pluginCatalog) {
    const st = states[plugin.id];
    if (st && (!st.installed || !st.enabled)) continue;
    if (!plugin.matchSharedText) continue;
    const match = plugin.matchSharedText(trimmed);
    if (match) {
      return {
        plugin,
        matchedUrl: match.matchedUrl,
        rawText: trimmed,
      };
    }
  }
  return null;
}

/**
 * Checks whether any installed & enabled plugin recognizes a non-media shared text/link payload.
 * If a plugin matches (e.g., an X/Twitter post URL), switches to the Plugins tab, opens that
 * plugin's sub-page, and triggers its media-scanning logic automatically.
 */
export function routeSharedTextToPlugin(rawText: string): boolean {
  const matched = matchSharedTextPlugin(rawText);
  if (!matched) return false;
  activeTabSignal.set("plugins");
  openPluginSubPage(matched.plugin.id, {
    source: "share",
    rawText: matched.rawText,
    matchedUrl: matched.matchedUrl,
    autoScan: true,
    nonce: ++shareNonce,
  });
  return true;
}

/**
 * Polls native Android `ShareReceiveActivity` for queued non-media shared text/links
 * (when the user shares a post link from X / Twitter to moemo instead of an image file)
 * and routes the first recognized link to its matching plugin sub-page.
 */
export async function checkPendingSharedText(): Promise<boolean> {
  if (checkingSharedText) return false;
  checkingSharedText = true;
  try {
    const raw = await MediaLibrary.takeSharedTextPending();
    if (!raw) return false;
    const parsed = JSON.parse(raw) as { status?: string; items?: string[] };
    if (parsed.status !== "received" || !Array.isArray(parsed.items)) {
      return false;
    }
    for (const item of parsed.items) {
      if (typeof item === "string" && routeSharedTextToPlugin(item)) {
        return true;
      }
    }
    return false;
  } catch {
    return false;
  } finally {
    checkingSharedText = false;
  }
}

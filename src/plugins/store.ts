// Reactive plugin registry, external plugin sources, persisted installed/enabled state,
// and non-media Share Intent routing.

import { signal } from "nsh";
import { MediaLibrary, Overlay } from "moemo-overlay";
import type { Lang } from "../i18n";
import { activeTabSignal, closePluginSubPage, openPluginSubPage, pluginSubPageSignal } from "../ui/state";
import type { InstalledPluginState, MoemoPlugin } from "./types";
import { xMediaDownloaderPlugin } from "./xMediaDownloader";

export const SETTINGS_KEY_PLUGINS = "plugins_state";
export const SETTINGS_KEY_PLUGIN_SOURCES = "plugin_sources";

export interface PluginSourceEntry {
  url: string;
  name?: string;
  addedAt: number;
  lastFetchedAt?: number;
  pluginCount?: number;
  error?: string | null;
}

export interface DiscoveredPluginMeta {
  id: string;
  version: string;
  author: string;
  nameZh: string;
  nameEn: string;
  summaryZh: string;
  summaryEn: string;
  descriptionZh: string;
  descriptionEn: string;
  sourceUrl: string;
}

/** Built-in runtime implementations that can be installed/run when present in a source or already installed. */
const pluginCatalog: MoemoPlugin[] = [xMediaDownloaderPlugin];

function defaultStates(): Record<string, InstalledPluginState> {
  const map: Record<string, InstalledPluginState> = {};
  for (const p of pluginCatalog) {
    map[p.id] = { id: p.id, installed: true, enabled: true };
  }
  return map;
}

export const pluginStatesSignal = signal<Record<string, InstalledPluginState>>(defaultStates());
/** User-imported external plugin source URLs (empty by default so the Plugins bottom tab is hidden). */
export const pluginSourcesSignal = signal<PluginSourceEntry[]>([]);
/** Plugins discovered from all imported plugin source URLs. */
export const discoveredPluginsSignal = signal<DiscoveredPluginMeta[]>([]);
/** Whether plugin sources are currently being fetched/refreshed. */
export const pluginSourcesLoadingSignal = signal<boolean>(false);

let shareNonce = 0;
let checkingSharedText = false;

/** True once the user has imported at least one plugin source URL in Settings -> Plugins. */
export function hasPluginSources(): boolean {
  return pluginSourcesSignal().length > 0;
}

/** Returns every built-in runtime plugin definition. */
export function allCatalogPlugins(): readonly MoemoPlugin[] {
  return pluginCatalog;
}

/** Looks up a built-in runtime plugin definition by ID. */
export function findPluginById(id: string): MoemoPlugin | undefined {
  return pluginCatalog.find((p) => p.id === id);
}

/** Returns plugins currently installed by the user. */
export function installedPlugins(): MoemoPlugin[] {
  const states = pluginStatesSignal();
  return pluginCatalog.filter((p) => states[p.id]?.installed !== false);
}

/** Returns whether a plugin ID is currently installed. */
export function isPluginInstalled(id: string): boolean {
  const st = pluginStatesSignal()[id];
  if (!st) return false;
  return st.installed;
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

function persistSources(next: PluginSourceEntry[]): void {
  try {
    void Overlay.settingsSet(SETTINGS_KEY_PLUGIN_SOURCES, JSON.stringify(next));
  } catch {
    // Ignore persistence error in unit test / desktop mock environments
  }
}

function readLocalizedText(val: unknown, lang: Lang, fallback = ""): string {
  if (typeof val === "string") return val;
  if (val && typeof val === "object") {
    const obj = val as Record<string, unknown>;
    const preferred = obj[lang];
    if (typeof preferred === "string" && preferred.trim()) return preferred.trim();
    const alt = obj[lang === "zh" ? "en" : "zh"];
    if (typeof alt === "string" && alt.trim()) return alt.trim();
  }
  return fallback;
}

async function fetchSourceCatalog(url: string): Promise<{ name?: string; plugins: DiscoveredPluginMeta[] }> {
  const resp = await fetch(url, {
    headers: { Accept: "application/json, text/plain;q=0.9, */*;q=0.8" },
  });
  if (!resp.ok) {
    throw new Error(`HTTP ${resp.status}`);
  }
  const text = await resp.text();
  const parsed = JSON.parse(text) as Record<string, unknown>;
  const rawList = Array.isArray(parsed)
    ? parsed
    : Array.isArray(parsed?.plugins)
      ? (parsed.plugins as unknown[])
      : null;
  if (!rawList) {
    throw new Error("Invalid plugin source JSON (missing plugins array)");
  }
  const sourceName = typeof parsed?.name === "string" ? parsed.name.trim() : undefined;
  const plugins: DiscoveredPluginMeta[] = [];
  for (const item of rawList) {
    if (!item || typeof item !== "object") continue;
    const obj = item as Record<string, unknown>;
    const id = typeof obj.id === "string" ? obj.id.trim() : "";
    if (!id) continue;
    plugins.push({
      id,
      version: typeof obj.version === "string" ? obj.version.trim() : "1.0.0",
      author: typeof obj.author === "string" ? obj.author.trim() : "",
      nameZh: readLocalizedText(obj.name, "zh", id),
      nameEn: readLocalizedText(obj.name, "en", id),
      summaryZh: readLocalizedText(obj.summary, "zh", ""),
      summaryEn: readLocalizedText(obj.summary, "en", ""),
      descriptionZh: readLocalizedText(obj.description, "zh", ""),
      descriptionEn: readLocalizedText(obj.description, "en", ""),
      sourceUrl: url,
    });
  }
  return { name: sourceName, plugins };
}

/** Refreshes all imported plugin sources and updates `discoveredPluginsSignal`. */
export async function refreshPluginSources(): Promise<void> {
  const sources = pluginSourcesSignal();
  if (sources.length === 0) {
    discoveredPluginsSignal.set([]);
    return;
  }
  pluginSourcesLoadingSignal.set(true);
  try {
    const updatedSources: PluginSourceEntry[] = [];
    const seenIds = new Set<string>();
    const discovered: DiscoveredPluginMeta[] = [];

    for (const src of sources) {
      try {
        const res = await fetchSourceCatalog(src.url);
        updatedSources.push({
          ...src,
          name: res.name || src.name,
          lastFetchedAt: Date.now(),
          pluginCount: res.plugins.length,
          error: null,
        });
        for (const p of res.plugins) {
          if (!seenIds.has(p.id)) {
            seenIds.add(p.id);
            discovered.push(p);
          }
        }
      } catch (err) {
        updatedSources.push({
          ...src,
          lastFetchedAt: Date.now(),
          error: err instanceof Error ? err.message : String(err),
        });
      }
    }

    pluginSourcesSignal.set(updatedSources);
    discoveredPluginsSignal.set(discovered);
    persistSources(updatedSources);
  } finally {
    pluginSourcesLoadingSignal.set(false);
  }
}

/** Validates, fetches, and imports a new plugin source URL. */
export async function addPluginSource(rawUrl: string): Promise<{ ok: boolean; error?: string }> {
  const url = rawUrl.trim();
  if (!/^https?:\/\/\S+/i.test(url)) {
    return { ok: false, error: "invalid_url" };
  }
  pluginSourcesLoadingSignal.set(true);
  try {
    const res = await fetchSourceCatalog(url);
    const existing = pluginSourcesSignal();
    const filtered = existing.filter((s) => s.url !== url);
    const nextSources: PluginSourceEntry[] = [
      ...filtered,
      {
        url,
        name: res.name,
        addedAt: Date.now(),
        lastFetchedAt: Date.now(),
        pluginCount: res.plugins.length,
        error: null,
      },
    ];
    pluginSourcesSignal.set(nextSources);
    persistSources(nextSources);
    // Merge newly fetched plugins immediately, then refresh all sources if multiple.
    if (nextSources.length === 1) {
      discoveredPluginsSignal.set(res.plugins);
    } else {
      await refreshPluginSources();
    }
    return { ok: true };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  } finally {
    pluginSourcesLoadingSignal.set(false);
  }
}

/** Removes an imported plugin source URL and refreshes the discovered list. */
export function removePluginSource(url: string): void {
  const next = pluginSourcesSignal().filter((s) => s.url !== url);
  pluginSourcesSignal.set(next);
  persistSources(next);
  if (next.length === 0) {
    discoveredPluginsSignal.set([]);
    if (activeTabSignal() === "plugins") {
      activeTabSignal.set("home");
    }
  } else {
    void refreshPluginSources();
  }
}

/** Hydrates persisted installed/enabled plugin states & imported plugin sources from SQLite settings. */
export async function loadPluginsState(): Promise<void> {
  try {
    const rawAll = await Overlay.settingsGetAll();
    if (!rawAll) return;
    const map = JSON.parse(rawAll) as Record<string, string>;

    const rawStates = map[SETTINGS_KEY_PLUGINS];
    if (rawStates) {
      const parsed = JSON.parse(rawStates) as Record<string, Partial<InstalledPluginState>>;
      const merged = defaultStates();
      for (const [id, saved] of Object.entries(parsed)) {
        if (saved && typeof saved === "object") {
          merged[id] = {
            id,
            installed: typeof saved.installed === "boolean" ? saved.installed : true,
            enabled: typeof saved.enabled === "boolean" ? saved.enabled : true,
          };
        }
      }
      pluginStatesSignal.set(merged);
    }

    const rawSources = map[SETTINGS_KEY_PLUGIN_SOURCES];
    if (rawSources) {
      const parsedSources = JSON.parse(rawSources) as unknown;
      if (Array.isArray(parsedSources)) {
        const clean: PluginSourceEntry[] = [];
        for (const item of parsedSources) {
          if (item && typeof item === "object" && typeof (item as PluginSourceEntry).url === "string") {
            const entry = item as PluginSourceEntry;
            if (entry.url.trim()) {
              clean.push({
                url: entry.url.trim(),
                name: typeof entry.name === "string" ? entry.name : undefined,
                addedAt: typeof entry.addedAt === "number" ? entry.addedAt : Date.now(),
                lastFetchedAt: typeof entry.lastFetchedAt === "number" ? entry.lastFetchedAt : undefined,
                pluginCount: typeof entry.pluginCount === "number" ? entry.pluginCount : undefined,
                error: typeof entry.error === "string" ? entry.error : null,
              });
            }
          }
        }
        pluginSourcesSignal.set(clean);
        if (clean.length > 0) {
          void refreshPluginSources();
        }
      }
    }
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

/** Finds the first installed & enabled plugin that recognizes a shared text/link payload. */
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

/** Routes a shared text/link payload to its matching plugin sub-page. */
export function routeSharedTextToPlugin(rawText: string): boolean {
  const matched = matchSharedTextPlugin(rawText);
  if (!matched) return false;
  if (hasPluginSources()) {
    activeTabSignal.set("plugins");
  }
  openPluginSubPage(matched.plugin.id, {
    source: "share",
    rawText: matched.rawText,
    matchedUrl: matched.matchedUrl,
    autoScan: true,
    nonce: ++shareNonce,
  });
  return true;
}

/** Polls native Android `ShareReceiveActivity` for queued non-media shared text/links. */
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

// Plugin architecture types for moemo's extensible plugin system.
// Each plugin can be listed on the Plugins tab, toggled/managed by the user,
// open its own sub-page, and optionally intercept non-media shared links.

import type { JSX } from "nsh";
import type { IconProps } from "nsh-m3";
import type { Lang } from "../i18n";

export interface PluginLaunchPayload {
  /** Whether opened by user tap ("manual") or routed from OS Share Sheet ("share"). */
  source: "manual" | "share";
  /** Full shared text when launched from Share Sheet. */
  rawText?: string;
  /** Extracted URL matched by the plugin's `matchSharedText`. */
  matchedUrl?: string;
  /** When true, the plugin sub-page should immediately run its scan/action logic. */
  autoScan?: boolean;
  /** Monotonic token so repeated shares of the same URL still re-trigger auto-scan. */
  nonce: number;
}

export interface SharedLinkMatch {
  matchedUrl: string;
  label?: string;
}

export interface PluginSubPageProps {
  payload: PluginLaunchPayload | null;
  onBack: () => void;
  /** True when hosted inside the floating share overlay window over another app. */
  floating?: boolean;
  /** Optional handler to jump into the full main app when hosted in floating mode. */
  onOpenMain?: () => void;
}

export interface MoemoPlugin {
  id: string;
  version: string;
  author: string;
  icon: IconProps["source"];
  name: (lang: Lang) => string;
  summary: (lang: Lang) => string;
  description: (lang: Lang) => string;
  capabilities: (lang: Lang) => string[];
  /**
   * Called when the user shares non-media text/links into moemo.
   * Return a `SharedLinkMatch` if this plugin recognizes the link and wants to handle it.
   */
  matchSharedText?: (text: string) => SharedLinkMatch | null;
  /** Renders the plugin's standalone sub-page inside `SubPagePushStack`. */
  renderSubPage: (props: PluginSubPageProps) => JSX.Element;
}

export interface InstalledPluginState {
  id: string;
  installed: boolean;
  enabled: boolean;
}

// GifNom-inspired X / Twitter media downloader plugin sub-page.
// Structure: compact URL bar + scan progress bar -> multi-media thumbnail strip (when >1) ->
// original MP4 / photo preview stage -> post info & related post switcher ->
// live converted GIF preview (with conversion progress bar & caching per variant/quality) ->
// GIF quality selector (Small / Balanced / High) & resolution selector ->
// 2x2 action grid (Import GIF, Save GIF, Save MP4, Copy Link) -> quick paste button.

import { Clipboard, effect, Image, pixelRatio, signal, Text, token, Video, View, type ImageStyle } from "nsh";
import {
  AppBar,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  Card,
  Divider,
  Icon,
  IconButton,
  LinearProgressIndicator,
  M3,
  SnackbarHost,
  TextField,
  ThemeToggleButton,
  type SnackbarHostRef,
} from "nsh-m3";
import {
  ADD_PHOTO_ALTERNATE,
  ARROW_BACK,
  CHECK,
  CLOSE,
  CONTENT_COPY,
  CONTENT_PASTE,
  DOWNLOAD,
  LINK,
  PAUSE,
  PLAY_ARROW,
  REFRESH,
  SEARCH,
  SHARE,
  VOLUME_OFF,
  VOLUME_UP,
} from "nsh-m3/icons/outlined";
import { MediaLibrary } from "moemo-overlay";
import { langSignal } from "../../grid/engine";
import { strings } from "../../i18n";
import {
  IMPORT_CATEGORY_DEFAULT_CHOICE,
  openImportCategoryPicker,
  refreshMediaLibrary,
  type ImportOutcome,
} from "../../library/store";
import { KEY_LIBRARY_REV, persistSetting } from "../../settings/store";
import { DragScroll } from "../../ui/components/DragScroll";
import { categoriesSignal, categoryLabel } from "../../ui/state";
import type { PluginSubPageProps } from "../types";
import {
  extractXStatusUrl,
  fetchMediaAsBase64,
  scanXPost,
  type ScannedXPost,
  type XMediaItem,
} from "./parser";

type GifQuality = "small" | "balanced" | "high" | "max";

interface GifPresetMetrics {
  width: number;
  height: number;
  fps: number;
  frameCount: number;
  bytes: number;
  path: string;
}

interface CachedMp4Info {
  mp4Path: string;
  mp4Bytes: number;
  mp4Sanitized: boolean;
}

interface MediaRuntimeState {
  mp4Bytes?: number;
  mp4Path?: string;
  mp4Sanitized?: boolean;
  videoErrored?: boolean;
  videoWidth?: number;
  videoHeight?: number;
  videoDurationSec?: number;
  presets?: Partial<Record<GifQuality, GifPresetMetrics>>;
}

interface ConversionStatus {
  phase: "downloading" | "converting" | "error";
  error?: string;
}

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "";
  if (bytes < 1024) return `${Math.round(bytes)} B`;
  const kb = bytes / 1024;
  if (kb < 1024) return `${kb >= 100 ? Math.round(kb) : kb.toFixed(kb >= 10 ? 0 : 1)} KB`;
  return `${(kb / 1024).toFixed(2)} MB`;
}

function stemFromFilename(name: string): string {
  const dot = name.lastIndexOf(".");
  return dot > 0 ? name.slice(0, dot) : name;
}

function toLocalFileUri(path: string): string {
  if (!path) return "";
  if (/^(https?:|file:|asset:|content:)/i.test(path)) return path;
  const normalized = path.replace(/\\/g, "/");
  return normalized.startsWith("/") ? `file://${normalized}` : `file:///${normalized}`;
}

/**
 * Computes the `<Image>` style for the converted GIF preview.
 * Sizes the `<Image>` view to the GIF's exact decoded pixel size (`width / dpr x height / dpr`)
 * and scales it to fit the stage via GPU `transform`. Because Android `ImageBox` physical bounds
 * then match `AnimatedImageDrawable.getBounds()` `(0, 0, bw, bh)`, `View.invalidateDrawable()`
 * invalidates 100% of the preview instead of leaving the lower portion frozen once scrolling stops.
 */
export function computeGifPreviewImageStyle(
  preset: { width: number; height: number } | undefined,
  stageWidth: number,
  stageHeight: number,
  dpr: number,
): ImageStyle {
  if (!preset || preset.width <= 0 || preset.height <= 0 || stageWidth <= 0 || stageHeight <= 0) {
    return { width: "100%", height: "100%", objectFit: "contain" };
  }
  const safeDpr = Math.max(1, dpr);
  const imgW = Math.max(1, preset.width / safeDpr);
  const imgH = Math.max(1, preset.height / safeDpr);
  const scale = Math.min(stageWidth / imgW, stageHeight / imgH);
  const dx = (stageWidth - imgW * scale) / 2;
  const dy = (stageHeight - imgH * scale) / 2;
  return {
    position: "absolute",
    left: 0,
    top: 0,
    width: imgW,
    height: imgH,
    transformOrigin: "0 0",
    transform: [
      { translateX: dx },
      { translateY: dy },
      { scaleX: scale },
      { scaleY: scale },
    ],
    objectFit: "contain",
  };
}

export function XMediaDownloaderPage(props: PluginSubPageProps) {
  const urlInput = signal(props.payload?.matchedUrl ?? props.payload?.rawText ?? "");
  const scanning = signal(false);
  const errorText = signal<string | null>(null);
  const scannedPost = signal<ScannedXPost | null>(null);
  const selectedIndex = signal(0);
  const gifQuality = signal<GifQuality>("balanced");
  const selectedVariantMap = signal<Record<string, number>>({});
  const busyAction = signal<string | null>(null);
  const importedIds = signal<Record<string, boolean>>({});
  const batchImporting = signal(false);
  const batchImportProgress = signal<{ current: number; total: number } | null>(null);
  const batchSaving = signal(false);
  const batchSaveProgress = signal<{ current: number; total: number } | null>(null);
  const fromShareBanner = signal(props.payload?.source === "share");
  const previewPaused = signal(false);
  const previewMuted = signal(true);
  const runtimeMap = signal<Record<string, MediaRuntimeState>>({});
  const conversionStatusMap = signal<Record<string, ConversionStatus>>({});
  const gifStageSize = signal({ width: 0, height: 220 });

  let snackbarRef: SnackbarHostRef | null = null;
  let lastAutoScanNonce = -1;
  const inflightConvMap = new Map<string, Promise<GifPresetMetrics | null>>();
  const urlMp4Cache = new Map<string, CachedMp4Info>();
  const inflightMp4Map = new Map<string, Promise<CachedMp4Info>>();

  const showToast = (message: string, tone: "inverse" | "error" = "inverse") => {
    if (!snackbarRef) return;
    void snackbarRef.show({
      id: `xdl-${Date.now()}`,
      message,
      tone,
      durationMs: tone === "error" ? 3800 : 2400,
    });
  };

  // --- Pure reactive helpers (always read signals directly so NSH updates fine-grained bindings) ---

  const hasScannedMedia = (): boolean => {
    const p = scannedPost();
    return p !== null && p.media.length > 0;
  };

  const activeMediaList = (): XMediaItem[] => scannedPost()?.media ?? [];

  const activeIndexSafe = (): number => {
    const list = activeMediaList();
    if (list.length === 0) return 0;
    return Math.min(selectedIndex(), list.length - 1);
  };

  const activeItem = (): XMediaItem | null => {
    const list = activeMediaList();
    if (list.length === 0) return null;
    return list[activeIndexSafe()] ?? list[0] ?? null;
  };

  const resolveMediaUrlFor = (item: XMediaItem, variantIdx?: number): string => {
    if (item.variants.length > 0) {
      const idx = variantIdx ?? selectedVariantMap()[item.id] ?? 0;
      return item.variants[idx]?.url ?? item.downloadUrl;
    }
    return item.downloadUrl;
  };

  const variantKeyFor = (item: XMediaItem, variantIdx?: number): string => {
    const vIdx = variantIdx ?? selectedVariantMap()[item.id] ?? 0;
    return `${item.id}_v${vIdx}`;
  };

  const activeVariantIndex = (): number => {
    const item = activeItem();
    if (!item) return 0;
    return selectedVariantMap()[item.id] ?? 0;
  };

  // Always play the preview <Video> from the single locally cached MP4 file so preview,
  // GIF conversion, and "Save MP4" share one download and stay 100% synced with the active URL.
  const activePreviewVideoSrc = (): string => {
    const rt = activeRuntime();
    if (rt?.mp4Path) {
      return toLocalFileUri(rt.mp4Path);
    }
    return "";
  };

  const activeVariantKey = (): string => {
    const item = activeItem();
    return item ? variantKeyFor(item) : "";
  };

  const activeRuntime = (): MediaRuntimeState | undefined => {
    const key = activeVariantKey();
    return key ? runtimeMap()[key] : undefined;
  };

  const isMotion = (): boolean => {
    const k = activeItem()?.kind;
    return k === "gif" || k === "video";
  };

  const activePresetFor = (quality: GifQuality): GifPresetMetrics | undefined =>
    activeRuntime()?.presets?.[quality];

  const currentPreset = (): GifPresetMetrics | undefined => activePresetFor(gifQuality());

  const currentConvKey = (): string => {
    const vKey = activeVariantKey();
    return vKey ? `${vKey}_${gifQuality()}` : "";
  };

  const currentConvStatus = (): ConversionStatus | undefined => {
    const cKey = currentConvKey();
    return cKey ? conversionStatusMap()[cKey] : undefined;
  };

  const isConvertingCurrent = (): boolean => {
    const st = currentConvStatus();
    return st?.phase === "downloading" || st?.phase === "converting";
  };

  const qualityLabel = (q: GifQuality): string => {
    const s = strings(langSignal());
    if (q === "small") return s.xDlQualitySmall;
    if (q === "high") return s.xDlQualityHigh;
    if (q === "max") return s.xDlQualityMax;
    return s.xDlQualityBalanced;
  };

  const presetButtonLabel = (q: GifQuality): string => {
    const base = qualityLabel(q);
    const preset = activePresetFor(q);
    if (!preset) return base;
    const sz = formatBytes(preset.bytes);
    return sz ? `${base} ${sz}` : base;
  };

  const activeVariantLabel = (): string => {
    const item = activeItem();
    if (!item || item.variants.length <= 1) return "";
    return item.variants[activeVariantIndex()]?.label ?? "";
  };

  const previewFooterLeftText = (): string => {
    const s = strings(langSignal());
    const item = activeItem();
    if (!item) return "";
    if (item.kind === "photo") return s.xDlOriginalPhoto;
    return s.xDlOriginalMp4;
  };

  const previewFooterRightText = (): string => {
    const item = activeItem();
    if (!item) return "";
    const rt = activeRuntime();
    const dispW = rt?.videoWidth || item.width;
    const dispH = rt?.videoHeight || item.height;
    const origSizeStr = rt?.mp4Bytes ? formatBytes(rt.mp4Bytes) : "";
    return [dispW > 0 && dispH > 0 ? `${dispW} × ${dispH}` : "", origSizeStr]
      .filter(Boolean)
      .join(" · ");
  };

  const postTitleText = (): string => {
    const item = activeItem();
    return item ? stemFromFilename(item.suggestedFilename) : "";
  };

  const postSubtitleText = (): string => {
    const post = scannedPost();
    const item = activeItem();
    if (!post || !item) return "";
    const s = strings(langSignal());
    const rt = activeRuntime();
    const durSec = rt?.videoDurationSec || item.durationSec;
    return [
      s.xDlFromPost,
      typeof durSec === "number" && durSec > 0 ? `${durSec.toFixed(2)}s` : "",
      `@${post.authorHandle}`,
    ]
      .filter(Boolean)
      .join(" · ");
  };

  const gifPreviewBadgeText = (): string => {
    const parts = [activeVariantLabel(), qualityLabel(gifQuality())].filter(Boolean);
    return parts.join(" · ");
  };

  const gifStatusText = (): string => {
    const s = strings(langSignal());
    const st = currentConvStatus();
    if (st?.phase === "downloading") return s.xDlDownloadingVideo;
    if (st?.phase === "converting") return s.xDlConvertingGif(qualityLabel(gifQuality()));
    if (st?.phase === "error") return s.xDlConvertFailed(st.error || "");
    const preset = currentPreset();
    if (preset) {
      return `${preset.width} × ${preset.height} · ${preset.fps} FPS · ${s.xDlGifFrames(preset.frameCount)} · ${formatBytes(preset.bytes)}`;
    }
    return s.xDlConvertingGif(qualityLabel(gifQuality()));
  };

  const kindBadgeLabel = (kind: XMediaItem["kind"]): string => {
    const s = strings(langSignal());
    if (kind === "gif") return s.xDlKindGif;
    if (kind === "video") return s.xDlKindVideo;
    return s.xDlKindPhoto;
  };

  // --- Runtime & conversion state helpers ---

  const patchRuntime = (key: string, patch: Partial<MediaRuntimeState>) => {
    const cur = runtimeMap();
    const prev = cur[key] ?? {};
    runtimeMap.set({
      ...cur,
      [key]: {
        ...prev,
        ...patch,
        presets: patch.presets ? { ...(prev.presets ?? {}), ...patch.presets } : prev.presets,
      },
    });
  };

  const setConvStatus = (convKey: string, status: ConversionStatus | null) => {
    const cur = conversionStatusMap();
    if (status === null) {
      if (!(convKey in cur)) return;
      const next = { ...cur };
      delete next[convKey];
      conversionStatusMap.set(next);
      return;
    }
    conversionStatusMap.set({ ...cur, [convKey]: status });
  };

  /**
   * Single-download MP4 cache keyed by resolved URL.
   * Deduplicates concurrent requests across preview `<Video>`, GIF conversion, and "Save MP4",
   * sanitizes `ctts` once in native Rust, and stores the local path without pinning Base64 in JS.
   */
  const ensureCachedMp4 = async (
    item: XMediaItem,
    variantIdx: number,
  ): Promise<CachedMp4Info> => {
    const vKey = variantKeyFor(item, variantIdx);
    const rt = runtimeMap()[vKey];
    if (rt?.mp4Path) {
      return {
        mp4Path: rt.mp4Path,
        mp4Bytes: rt.mp4Bytes ?? 0,
        mp4Sanitized: Boolean(rt.mp4Sanitized),
      };
    }
    const url = resolveMediaUrlFor(item, variantIdx);
    const urlHit = urlMp4Cache.get(url);
    if (urlHit) {
      patchRuntime(vKey, {
        mp4Path: urlHit.mp4Path,
        mp4Bytes: urlHit.mp4Bytes,
        mp4Sanitized: urlHit.mp4Sanitized,
      });
      return urlHit;
    }
    let inflight = inflightMp4Map.get(url);
    if (!inflight) {
      inflight = (async (): Promise<CachedMp4Info> => {
        let raw: string;
        let fallbackLen = 0;
        const nativeLib = MediaLibrary as typeof MediaLibrary & {
          cacheMp4Url?: (cacheKey: string, url: string) => Promise<string>;
        };
        if (typeof nativeLib.cacheMp4Url === "function") {
          try {
            raw = await nativeLib.cacheMp4Url(vKey, url);
          } catch {
            const fetched = await fetchMediaAsBase64(url);
            fallbackLen = fetched.byteLength;
            raw = await MediaLibrary.cacheMp4Bytes(vKey, fetched.base64);
          }
        } else {
          const fetched = await fetchMediaAsBase64(url);
          fallbackLen = fetched.byteLength;
          raw = await MediaLibrary.cacheMp4Bytes(vKey, fetched.base64);
        }
        const parsed = JSON.parse(raw) as {
          mp4Path?: string;
          mp4Bytes?: number;
          mp4Sanitized?: boolean;
        };
        if (!parsed.mp4Path) {
          throw new Error("Failed to cache MP4 locally");
        }
        const info: CachedMp4Info = {
          mp4Path: parsed.mp4Path,
          mp4Bytes: parsed.mp4Bytes ?? fallbackLen,
          mp4Sanitized: Boolean(parsed.mp4Sanitized),
        };
        urlMp4Cache.set(url, info);
        return info;
      })().finally(() => {
        inflightMp4Map.delete(url);
      });
      inflightMp4Map.set(url, inflight);
    }
    const info = await inflight;
    patchRuntime(vKey, {
      mp4Path: info.mp4Path,
      mp4Bytes: info.mp4Bytes,
      mp4Sanitized: info.mp4Sanitized,
    });
    return info;
  };

  /**
   * Ensures the converted GIF for `(item, variantIdx, quality)` exists in cache.
   * Reuses the single cached local MP4 file via `convertCachedMp4GifPreset` (zero redundant
   * download, zero repeated Base64 bridge transfer).
   */
  const ensureGifQuality = async (
    item: XMediaItem,
    variantIdx: number,
    quality: GifQuality,
    forceRetry = false,
  ): Promise<GifPresetMetrics | null> => {
    if (item.kind === "photo") return null;
    const vKey = variantKeyFor(item, variantIdx);
    const convKey = `${vKey}_${quality}`;
    const existing = runtimeMap()[vKey]?.presets?.[quality];
    if (existing && !forceRetry) return existing;
    const running = inflightConvMap.get(convKey);
    if (running) return running;

    const task = (async (): Promise<GifPresetMetrics | null> => {
      try {
        let cachedPath = runtimeMap()[vKey]?.mp4Path;
        let mp4Bytes = runtimeMap()[vKey]?.mp4Bytes;
        if (!cachedPath) {
          setConvStatus(convKey, { phase: "downloading" });
          const cached = await ensureCachedMp4(item, variantIdx);
          cachedPath = cached.mp4Path;
          mp4Bytes = cached.mp4Bytes;
        }

        setConvStatus(convKey, { phase: "converting" });
        const raw = await MediaLibrary.convertCachedMp4GifPreset(vKey, cachedPath, quality);
        const parsed = JSON.parse(raw) as {
          mp4Bytes?: number;
          mp4Path?: string;
          preset?: GifPresetMetrics;
        };
        if (!parsed.preset || !parsed.preset.path) {
          throw new Error("Empty GIF conversion result");
        }
        patchRuntime(vKey, {
          mp4Bytes: parsed.mp4Bytes ?? mp4Bytes,
          mp4Path: parsed.mp4Path ?? cachedPath,
          presets: { [quality]: parsed.preset },
        });
        setConvStatus(convKey, null);
        return parsed.preset;
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err);
        setConvStatus(convKey, { phase: "error", error: msg });
        return null;
      } finally {
        inflightConvMap.delete(convKey);
      }
    })();

    inflightConvMap.set(convKey, task);
    return task;
  };

  const runScan = async (overrideInput?: string) => {
    const raw = (overrideInput ?? urlInput()).trim();
    if (overrideInput !== undefined) {
      urlInput.set(overrideInput);
    }
    const s = strings(langSignal());
    if (!raw) {
      errorText.set(s.xDlInvalidUrl);
      return;
    }
    scanning.set(true);
    errorText.set(null);
    try {
      const post = await scanXPost(raw);
      scannedPost.set(post);
      selectedIndex.set(0);
      selectedVariantMap.set({});
      gifQuality.set("balanced");
      previewPaused.set(false);
      previewMuted.set(true);
      if (post.media.length === 0) {
        errorText.set(s.xDlNoMedia);
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      scannedPost.set(null);
      if (msg === "INVALID_X_URL") {
        errorText.set(s.xDlInvalidUrl);
      } else {
        errorText.set(s.xDlScanFailed(msg));
      }
    } finally {
      scanning.set(false);
    }
  };

  // Auto-scan whenever opened from a Share Intent payload with a fresh nonce.
  effect(() => {
    const payload = props.payload;
    if (!payload) return;
    if (payload.nonce === lastAutoScanNonce) return;
    lastAutoScanNonce = payload.nonce;
    fromShareBanner.set(payload.source === "share");
    const targetUrl = payload.matchedUrl ?? payload.rawText ?? "";
    if (targetUrl) {
      urlInput.set(targetUrl);
      if (payload.autoScan) {
        void runScan(targetUrl);
      }
    }
  });

  // Automatically convert on demand whenever the selected media, resolution variant, or GIF quality changes,
  // and quietly pre-cache sibling motion MP4s afterwards so switching thumbnails starts from local disk immediately.
  effect(() => {
    const item = activeItem();
    const vIdx = activeVariantIndex();
    const q = gifQuality();
    if (!item || item.kind === "photo") return;
    void ensureGifQuality(item, vIdx, q).then(() => {
      const siblings = activeMediaList();
      for (const other of siblings) {
        if (other.id !== item.id && other.kind !== "photo") {
          const ovIdx = selectedVariantMap()[other.id] ?? 0;
          void ensureCachedMp4(other, ovIdx).catch(() => {});
        }
      }
    });
  });

  const handlePaste = async () => {
    const s = strings(langSignal());
    try {
      const text = (await Clipboard.readText())?.trim() ?? "";
      if (!text) {
        showToast(s.xDlClipboardEmpty);
        return;
      }
      fromShareBanner.set(false);
      const extracted = extractXStatusUrl(text);
      const nextValue = extracted ? extracted.url : text;
      urlInput.set(nextValue);
      errorText.set(null);
      if (extracted) {
        void runScan(nextValue);
      }
    } catch (err) {
      showToast(s.xDlActionFailed(err instanceof Error ? err.message : String(err)), "error");
    }
  };

  const formatImportDoneToast = (
    count: number,
    targetCategoryId: string,
    targetCategoryName: string,
  ): string => {
    const s = strings(langSignal());
    const trimmedName = targetCategoryName.trim();
    if (
      targetCategoryId === IMPORT_CATEGORY_DEFAULT_CHOICE ||
      (!targetCategoryId && !trimmedName)
    ) {
      return s.importDoneUncategorized(count);
    }
    const existing = targetCategoryId
      ? categoriesSignal().find((c) => c.id === targetCategoryId)
      : undefined;
    const label = existing
      ? categoryLabel(existing, langSignal())
      : trimmedName;
    return label ? s.importDoneCategory(count, label) : s.xDlImportedOk(count);
  };

  const importSingleItemToCategory = async (
    item: XMediaItem,
    targetCategoryId: string,
    targetCategoryName: string,
  ): Promise<{ ok: boolean; count: number; error?: string }> => {
    try {
      let rawOutcome: string;
      const vIdx = selectedVariantMap()[item.id] ?? 0;
      if (item.kind === "photo") {
        const photoUrl = resolveMediaUrlFor(item, vIdx);
        const nativeLib = MediaLibrary as typeof MediaLibrary & {
          importMediaUrl?: (
            filename: string,
            url: string,
            targetCategoryId: string,
            targetCategoryName: string,
          ) => Promise<string>;
        };
        if (typeof nativeLib.importMediaUrl === "function") {
          try {
            rawOutcome = await nativeLib.importMediaUrl(
              item.suggestedFilename,
              photoUrl,
              targetCategoryId,
              targetCategoryName,
            );
          } catch {
            const { base64 } = await fetchMediaAsBase64(photoUrl);
            rawOutcome = await MediaLibrary.importMediaBytes(
              item.suggestedFilename,
              base64,
              targetCategoryId,
              targetCategoryName,
            );
          }
        } else {
          const { base64 } = await fetchMediaAsBase64(photoUrl);
          rawOutcome = await MediaLibrary.importMediaBytes(
            item.suggestedFilename,
            base64,
            targetCategoryId,
            targetCategoryName,
          );
        }
      } else {
        const vKey = variantKeyFor(item, vIdx);
        const q = gifQuality();
        let cachedPath = runtimeMap()[vKey]?.presets?.[q]?.path;
        if (!cachedPath) {
          const converted = await ensureGifQuality(item, vIdx, q);
          cachedPath = converted?.path;
        }
        if (!cachedPath) {
          throw new Error("GIF conversion unavailable");
        }
        rawOutcome = await MediaLibrary.importCachedGif(
          item.suggestedFilename,
          cachedPath,
          targetCategoryId,
          targetCategoryName,
        );
      }
      const outcome = JSON.parse(rawOutcome) as ImportOutcome;
      if (outcome.errors && outcome.errors.length > 0 && outcome.imported === 0 && outcome.skipped === 0) {
        return { ok: false, count: 0, error: outcome.errors[0] };
      }
      importedIds.set({ ...importedIds(), [item.id]: true });
      return { ok: true, count: Math.max(1, outcome.imported + outcome.updated) };
    } catch (err) {
      return { ok: false, count: 0, error: err instanceof Error ? err.message : String(err) };
    }
  };

  const executeImportItem = async (
    item: XMediaItem,
    targetCategoryId: string,
    targetCategoryName: string,
  ): Promise<boolean> => {
    const s = strings(langSignal());
    if (busyAction() || batchImporting() || batchSaving()) return false;
    busyAction.set("import");
    try {
      const result = await importSingleItemToCategory(item, targetCategoryId, targetCategoryName);
      if (!result.ok) {
        showToast(s.xDlActionFailed(result.error ?? "Unknown error"), "error");
        return false;
      }
      await refreshMediaLibrary();
      void persistSetting(KEY_LIBRARY_REV, String(Date.now()));
      showToast(formatImportDoneToast(result.count, targetCategoryId, targetCategoryName));
      return true;
    } finally {
      busyAction.set(null);
    }
  };

  const handleImportItem = (item: XMediaItem) => {
    if (busyAction() || batchImporting() || batchSaving()) return;
    openImportCategoryPicker({
      count: 1,
      onConfirm: async (targetCategoryId, targetCategoryName) => {
        await executeImportItem(item, targetCategoryId, targetCategoryName);
      },
    });
  };

  const saveSingleItemToAlbum = async (
    item: XMediaItem,
  ): Promise<{ ok: boolean; filename?: string; error?: string }> => {
    try {
      const vIdx = selectedVariantMap()[item.id] ?? 0;
      if (item.kind === "photo") {
        const photoUrl = resolveMediaUrlFor(item, vIdx);
        const nativeLib = MediaLibrary as typeof MediaLibrary & {
          saveMediaUrl?: (filename: string, url: string) => Promise<string>;
        };
        let raw: string;
        if (typeof nativeLib.saveMediaUrl === "function") {
          try {
            raw = await nativeLib.saveMediaUrl(item.suggestedFilename, photoUrl);
          } catch {
            const { base64 } = await fetchMediaAsBase64(photoUrl);
            raw = await MediaLibrary.saveMediaBytes(item.suggestedFilename, base64);
          }
        } else {
          const { base64 } = await fetchMediaAsBase64(photoUrl);
          raw = await MediaLibrary.saveMediaBytes(item.suggestedFilename, base64);
        }
        const parsed = JSON.parse(raw) as { filename?: string };
        return { ok: true, filename: parsed.filename || item.suggestedFilename };
      }
      const vKey = variantKeyFor(item, vIdx);
      const q = gifQuality();
      const gifName = `${stemFromFilename(item.suggestedFilename)}.gif`;
      let cachedPath = runtimeMap()[vKey]?.presets?.[q]?.path;
      if (!cachedPath) {
        const converted = await ensureGifQuality(item, vIdx, q);
        cachedPath = converted?.path;
      }
      if (!cachedPath) {
        throw new Error("GIF conversion unavailable");
      }
      const raw = await MediaLibrary.saveCachedFile(gifName, cachedPath);
      const parsed = JSON.parse(raw) as { filename?: string };
      return { ok: true, filename: parsed.filename || gifName };
    } catch (err) {
      return { ok: false, error: err instanceof Error ? err.message : String(err) };
    }
  };

  const handleSaveGif = async (item: XMediaItem) => {
    const s = strings(langSignal());
    if (busyAction() || batchImporting() || batchSaving()) return;
    busyAction.set("saveGif");
    try {
      const res = await saveSingleItemToAlbum(item);
      if (!res.ok) {
        showToast(s.xDlActionFailed(res.error ?? "Unknown error"), "error");
        return;
      }
      showToast(s.xDlSavedTo(res.filename || `${stemFromFilename(item.suggestedFilename)}.gif`));
    } finally {
      busyAction.set(null);
    }
  };

  const handleSaveOriginal = async (item: XMediaItem) => {
    const s = strings(langSignal());
    if (busyAction() || batchImporting() || batchSaving()) return;
    busyAction.set("saveOrig");
    try {
      const vIdx = selectedVariantMap()[item.id] ?? 0;
      let raw: string;
      if (item.kind === "photo") {
        const photoUrl = resolveMediaUrlFor(item, vIdx);
        const nativeLib = MediaLibrary as typeof MediaLibrary & {
          saveMediaUrl?: (filename: string, url: string) => Promise<string>;
        };
        if (typeof nativeLib.saveMediaUrl === "function") {
          try {
            raw = await nativeLib.saveMediaUrl(item.suggestedFilename, photoUrl);
          } catch {
            const { base64 } = await fetchMediaAsBase64(photoUrl);
            raw = await MediaLibrary.saveMediaBytes(item.suggestedFilename, base64);
          }
        } else {
          const { base64 } = await fetchMediaAsBase64(photoUrl);
          raw = await MediaLibrary.saveMediaBytes(item.suggestedFilename, base64);
        }
      } else {
        // Reuse the exact same locally cached MP4 file used for page preview & GIF conversion
        const cached = await ensureCachedMp4(item, vIdx);
        raw = await MediaLibrary.saveCachedFile(item.suggestedFilename, cached.mp4Path);
      }
      const parsed = JSON.parse(raw) as { filename?: string };
      showToast(s.xDlSavedTo(parsed.filename || item.suggestedFilename));
    } catch (err) {
      showToast(s.xDlActionFailed(err instanceof Error ? err.message : String(err)), "error");
    } finally {
      busyAction.set(null);
    }
  };

  const executeImportAll = async (
    items: XMediaItem[],
    targetCategoryId: string,
    targetCategoryName: string,
  ) => {
    if (items.length === 0 || batchImporting() || batchSaving() || busyAction()) return;
    batchImporting.set(true);
    batchImportProgress.set({ current: 0, total: items.length });
    let okCount = 0;
    let doneCount = 0;
    let firstError: string | undefined;
    try {
      await Promise.all(
        items.map(async (item) => {
          const res = await importSingleItemToCategory(item, targetCategoryId, targetCategoryName);
          if (res.ok) {
            okCount += 1;
          } else if (!firstError && res.error) {
            firstError = res.error;
          }
          doneCount += 1;
          batchImportProgress.set({ current: doneCount, total: items.length });
        }),
      );
      if (okCount > 0) {
        await refreshMediaLibrary();
        void persistSetting(KEY_LIBRARY_REV, String(Date.now()));
        showToast(formatImportDoneToast(okCount, targetCategoryId, targetCategoryName));
      } else if (firstError) {
        showToast(strings(langSignal()).xDlActionFailed(firstError), "error");
      }
    } finally {
      batchImporting.set(false);
      batchImportProgress.set(null);
    }
  };

  const handleImportAll = () => {
    const post = scannedPost();
    if (!post || post.media.length === 0 || batchImporting() || batchSaving() || busyAction()) return;
    const items = [...post.media];
    openImportCategoryPicker({
      count: items.length,
      onConfirm: async (targetCategoryId, targetCategoryName) => {
        await executeImportAll(items, targetCategoryId, targetCategoryName);
      },
    });
  };

  const handleSaveAllToAlbum = async () => {
    const post = scannedPost();
    if (!post || post.media.length === 0 || batchSaving() || batchImporting() || busyAction()) return;
    const items = [...post.media];
    batchSaving.set(true);
    batchSaveProgress.set({ current: 0, total: items.length });
    let okCount = 0;
    let doneCount = 0;
    let firstError: string | undefined;
    try {
      await Promise.all(
        items.map(async (item) => {
          const res = await saveSingleItemToAlbum(item);
          if (res.ok) {
            okCount += 1;
          } else if (!firstError && res.error) {
            firstError = res.error;
          }
          doneCount += 1;
          batchSaveProgress.set({ current: doneCount, total: items.length });
        }),
      );
      if (okCount > 0) {
        showToast(strings(langSignal()).xDlBatchSavedDone(okCount));
      } else if (firstError) {
        showToast(strings(langSignal()).xDlActionFailed(firstError), "error");
      }
    } finally {
      batchSaving.set(false);
      batchSaveProgress.set(null);
    }
  };

  const handleCopyLink = async (item: XMediaItem) => {
    const s = strings(langSignal());
    try {
      await Clipboard.writeText(resolveMediaUrlFor(item));
      showToast(s.xDlCopied);
    } catch (err) {
      showToast(s.xDlActionFailed(err instanceof Error ? err.message : String(err)), "error");
    }
  };

  return (
    <View testID="plugin-x-media-downloader" style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      {!props.floating ? (
        <>
          <AppBar
            testID="xdl-appbar"
            variant="small"
            containerColor="surfaceContainerLow"
            title={strings(langSignal()).xDlName}
            navigation={
              <IconButton
                testID="xdl-back"
                variant="text"
                accessibilityLabel={strings(langSignal()).backToPlugins}
                onPress={props.onBack}
              >
                <Icon source={ARROW_BACK} size={22} />
              </IconButton>
            }
          >
            <ThemeToggleButton variant="text" size="small" />
          </AppBar>
          <Divider />
        </>
      ) : null}

      <DragScroll
        style={{ flex: 1, backgroundColor: token("m3-surface") }}
        contentStyle={{ padding: 14, gap: 12, paddingBottom: 36 }}
      >
        {/* Auto-share recognition banner */}
        <If when={fromShareBanner()}>
          <Card
            testID="xdl-share-banner"
            variant="filled"
            shape="large"
            containerColor="secondaryContainer"
            style={{
              paddingHorizontal: 14,
              paddingVertical: 10,
              flexDirection: "row",
              alignItems: "center",
              gap: 10,
            }}
          >
            <Icon source={SHARE} size={18} color={token("m3-on-secondary-container")} />
            <Text
              style={{
                ...M3.typography("labelLarge"),
                color: token("m3-on-secondary-container"),
                flex: 1,
              }}
            >
              {strings(langSignal()).xDlShareAutoBanner}
            </Text>
          </Card>
        </If>

        {/* Compact top URL bar */}
        <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
          <View style={{ flex: 1, minWidth: 0 }}>
            <TextField
              testID="xdl-url-input"
              variant="outlined"
              placeholder={strings(langSignal()).xDlInputPlaceholder}
              value={urlInput()}
              onChange={(e) => {
                urlInput.set(e.value);
                if (errorText()) errorText.set(null);
              }}
              onSubmit={() => {
                void runScan();
              }}
              leadingIcon={<Icon source={LINK} size={20} color="onSurfaceVariant" />}
              trailingIcon={
                urlInput().trim().length > 0 ? (
                  <IconButton
                    testID="xdl-clear-btn"
                    variant="text"
                    size="small"
                    accessibilityLabel={strings(langSignal()).xDlClear}
                    onPress={() => {
                      urlInput.set("");
                      errorText.set(null);
                      scannedPost.set(null);
                      selectedIndex.set(0);
                      selectedVariantMap.set({});
                      fromShareBanner.set(false);
                    }}
                  >
                    <Icon source={CLOSE} size={18} />
                  </IconButton>
                ) : undefined
              }
            />
          </View>
          <IconButton
            testID="xdl-scan-btn"
            variant="filled"
            disabled={scanning() || urlInput().trim().length === 0}
            accessibilityLabel={strings(langSignal()).xDlScan}
            onPress={() => {
              void runScan();
            }}
          >
            <Icon source={scanning() ? REFRESH : SEARCH} size={22} />
          </IconButton>
        </View>

        {/* Link parsing progress bar */}
        <If when={scanning()}>
          <Card
            testID="xdl-scan-progress-card"
            variant="filled"
            shape="large"
            containerColor="surfaceContainerLow"
            style={{ paddingHorizontal: 14, paddingVertical: 12, gap: 8 }}
          >
            <Text style={{ ...M3.typography("labelMedium"), color: token("m3-on-surface-variant") }}>
              {strings(langSignal()).xDlScanningProgress}
            </Text>
            <LinearProgressIndicator
              testID="xdl-scan-progress"
              wavy
              accessibilityLabel={strings(langSignal()).xDlScanningProgress}
            />
          </Card>
        </If>

        {/* Error banner */}
        <If when={errorText() !== null}>
          <View
            testID="xdl-error-box"
            style={{
              paddingHorizontal: 12,
              paddingVertical: 10,
              borderRadius: 12,
              backgroundColor: token("m3-error-container"),
              flexDirection: "row",
              alignItems: "center",
              justifyContent: "space-between",
              gap: 8,
            }}
          >
            <Text style={{ ...M3.typography("bodySmall"), color: token("m3-on-error-container"), flex: 1 }}>
              {errorText()}
            </Text>
            <Button
              testID="xdl-retry-btn"
              variant="text"
              size="small"
              onPress={() => {
                void runScan();
              }}
            >
              {strings(langSignal()).xDlRetry}
            </Button>
          </View>
        </If>

        {/* Scanned Media Workspace (fully reactive — no frozen closures) */}
        <If when={hasScannedMedia()}>
          <View style={{ gap: 12 }}>
            {/* Multi-media horizontal thumbnail strip (only when post has >1 media item) */}
            <If when={activeMediaList().length > 1}>
              <DragScroll
                testID="xdl-thumb-strip"
                horizontal
                fadeColorToken="m3-surface"
                style={{ height: 64 }}
                contentStyle={{ flexDirection: "row", alignItems: "center", gap: 8, paddingVertical: 2 }}
              >
                <>
                  {activeMediaList().map((m, idx) => (
                    <View
                      testID={`xdl-thumb-${idx}`}
                      onPress={() => {
                        selectedIndex.set(idx);
                        previewPaused.set(false);
                        if (m.kind === "gif") {
                          previewMuted.set(true);
                        }
                      }}
                      style={{
                        width: 74,
                        height: 56,
                        borderRadius: 12,
                        overflow: "hidden",
                        position: "relative",
                        borderWidth: idx === activeIndexSafe() ? 2.5 : 1,
                        borderColor:
                          idx === activeIndexSafe()
                            ? token("m3-primary")
                            : token("m3-outline-variant"),
                        backgroundColor: token("m3-surface-container-highest"),
                      }}
                    >
                      <Image
                        src={m.thumbnailUrl}
                        style={{ width: "100%", height: "100%", objectFit: "cover" }}
                      />
                      <View
                        style={{
                          position: "absolute",
                          left: 4,
                          bottom: 4,
                          paddingHorizontal: 5,
                          paddingVertical: 1,
                          borderRadius: 6,
                          backgroundColor: "rgba(18,18,24,0.78)",
                        }}
                      >
                        <Text style={{ fontSize: 10, fontWeight: "700", color: "#ffffff" }}>
                          {kindBadgeLabel(m.kind)}
                        </Text>
                      </View>
                    </View>
                  ))}
                </>
              </DragScroll>
            </If>

            {/* Top Preview Card: Original MP4 Video (for GIF/Video) or Original Photo */}
            <Card
              testID="xdl-preview-card"
              variant="outlined"
              shape="extraLarge"
              containerColor="surfaceContainerLowest"
              style={{ overflow: "hidden" }}
            >
              <View
                style={{
                  width: "100%",
                  height: 260,
                  backgroundColor: token("m3-surface-container-highest"),
                  position: "relative",
                  alignItems: "center",
                  justifyContent: "center",
                  overflow: "hidden",
                }}
              >
                <If when={isMotion() && activePreviewVideoSrc().length > 0}>
                  <Video
                    testID="xdl-preview-video"
                    src={activePreviewVideoSrc()}
                    poster={activeItem()?.thumbnailUrl ?? ""}
                    paused={previewPaused()}
                    muted={activeItem()?.kind === "gif" ? true : previewMuted()}
                    repeat={true}
                    controls={false}
                    onLoad={(e) => {
                      const vKey = activeVariantKey();
                      if (!vKey) return;
                      patchRuntime(vKey, {
                        videoErrored: false,
                        videoDurationSec: e.duration > 0 ? e.duration : undefined,
                        videoWidth: e.size?.width > 0 ? e.size.width : undefined,
                        videoHeight: e.size?.height > 0 ? e.size.height : undefined,
                      });
                    }}
                    onError={() => {
                      const vKey = activeVariantKey();
                      if (!vKey) return;
                      patchRuntime(vKey, { videoErrored: true });
                    }}
                    style={{ width: "100%", height: "100%" }}
                  />
                </If>
                <If when={isMotion() && activePreviewVideoSrc().length === 0}>
                  <Image
                    testID="xdl-preview-poster"
                    src={activeItem()?.thumbnailUrl ?? ""}
                    style={{ width: "100%", height: "100%", objectFit: "contain" }}
                  />
                </If>
                <If when={!isMotion()}>
                  <Image
                    testID="xdl-preview-image"
                    src={activeItem()?.downloadUrl ?? ""}
                    style={{ width: "100%", height: "100%", objectFit: "contain" }}
                  />
                </If>
              </View>

              <Divider />
              <View
                style={{
                  paddingHorizontal: 10,
                  paddingVertical: 6,
                  flexDirection: "row",
                  alignItems: "center",
                  justifyContent: "space-between",
                  gap: 8,
                  backgroundColor: token("m3-surface-container-lowest"),
                }}
              >
                <View style={{ flexDirection: "row", alignItems: "center", gap: 4 }}>
                  <If when={isMotion()}>
                    <IconButton
                      testID="xdl-play-toggle"
                      variant="text"
                      size="small"
                      accessibilityLabel={
                        previewPaused()
                          ? strings(langSignal()).xDlPlay
                          : strings(langSignal()).xDlPause
                      }
                      onPress={() => previewPaused.set(!previewPaused())}
                    >
                      <Icon source={previewPaused() ? PLAY_ARROW : PAUSE} size={20} />
                    </IconButton>
                  </If>
                  <If when={activeItem()?.kind === "video"}>
                    <IconButton
                      testID="xdl-mute-toggle"
                      variant="text"
                      size="small"
                      accessibilityLabel={
                        previewMuted()
                          ? strings(langSignal()).xDlUnmute
                          : strings(langSignal()).xDlMute
                      }
                      onPress={() => previewMuted.set(!previewMuted())}
                    >
                      <Icon source={previewMuted() ? VOLUME_OFF : VOLUME_UP} size={19} />
                    </IconButton>
                  </If>
                  <Text
                    style={{
                      ...M3.typography("labelLarge"),
                      color: token("m3-primary"),
                      paddingLeft: isMotion() ? 2 : 6,
                    }}
                  >
                    {previewFooterLeftText()}
                  </Text>
                </View>

                <Text
                  testID="xdl-preview-meta"
                  style={{
                    ...M3.typography("labelMedium"),
                    color: token("m3-on-surface-variant"),
                  }}
                >
                  {previewFooterRightText()}
                </Text>
              </View>
            </Card>

            {/* Post Metadata & Related-Post Switcher Row */}
            <View
              style={{
                flexDirection: "row",
                alignItems: "center",
                justifyContent: "space-between",
                gap: 10,
                paddingHorizontal: 2,
              }}
            >
              <View style={{ flex: 1, minWidth: 0, gap: 2 }}>
                <Text style={{ ...M3.typography("titleSmall"), color: token("m3-on-surface") }}>
                  {postTitleText()}
                </Text>
                <Text style={{ ...M3.typography("bodySmall"), color: token("m3-on-surface-variant") }}>
                  {postSubtitleText()}
                </Text>
              </View>

              <If when={Boolean(scannedPost()?.parentPostUrl || scannedPost()?.quotedPost)}>
                <View style={{ flexDirection: "row", gap: 6 }}>
                  <If when={Boolean(scannedPost()?.parentPostUrl)}>
                    <Button
                      testID="xdl-switch-parent"
                      variant="tonal"
                      size="small"
                      onPress={() => {
                        const parentUrl = scannedPost()?.parentPostUrl;
                        if (parentUrl) void runScan(parentUrl);
                      }}
                    >
                      {strings(langSignal()).xDlSwitchParent}
                    </Button>
                  </If>
                  <If when={Boolean(scannedPost()?.quotedPost)}>
                    <Button
                      testID="xdl-switch-quoted"
                      variant="tonal"
                      size="small"
                      onPress={() => {
                        const quotedUrl = scannedPost()?.quotedPost?.url;
                        if (quotedUrl) void runScan(quotedUrl);
                      }}
                    >
                      {strings(langSignal()).xDlSwitchQuoted}
                    </Button>
                  </If>
                </View>
              </If>
            </View>

            {/* Converted GIF Preview + GIF Quality & Resolution Selector */}
            <If when={isMotion()}>
              <View style={{ gap: 12 }}>
                {/* Converted GIF Result Preview Card (always shown above GIF quality selector) */}
                <Card
                  testID="xdl-gif-preview-card"
                  variant="outlined"
                  shape="extraLarge"
                  containerColor="surfaceContainerLowest"
                  style={{ overflow: "hidden" }}
                >
                  <View
                    style={{
                      paddingHorizontal: 14,
                      paddingVertical: 10,
                      flexDirection: "row",
                      alignItems: "center",
                      justifyContent: "space-between",
                      gap: 8,
                    }}
                  >
                    <Text style={{ ...M3.typography("labelLarge"), color: token("m3-on-surface") }}>
                      {strings(langSignal()).xDlGifPreviewTitle}
                    </Text>
                    <View
                      style={{
                        paddingHorizontal: 8,
                        paddingVertical: 2,
                        borderRadius: 999,
                        backgroundColor: token("m3-secondary-container"),
                      }}
                    >
                      <Text
                        testID="xdl-gif-preview-badge"
                        style={{
                          ...M3.typography("labelSmall"),
                          color: token("m3-on-secondary-container"),
                        }}
                      >
                        {gifPreviewBadgeText()}
                      </Text>
                    </View>
                  </View>
                  <Divider />

                  {/* Converting / Downloading progress state */}
                  <If when={isConvertingCurrent()}>
                    <View
                      testID="xdl-convert-progress-box"
                      style={{
                        paddingHorizontal: 16,
                        paddingVertical: 28,
                        gap: 12,
                        alignItems: "center",
                        justifyContent: "center",
                        backgroundColor: token("m3-surface-container-low"),
                      }}
                    >
                      <Text
                        style={{
                          ...M3.typography("bodySmall"),
                          color: token("m3-on-surface-variant"),
                        }}
                      >
                        {gifStatusText()}
                      </Text>
                      <View style={{ width: "100%" }}>
                        <LinearProgressIndicator
                          testID="xdl-convert-progress"
                          wavy
                          accessibilityLabel={gifStatusText()}
                        />
                      </View>
                    </View>
                  </If>

                  {/* Conversion error state with Retry button */}
                  <If when={currentConvStatus()?.phase === "error"}>
                    <View
                      testID="xdl-convert-error-box"
                      style={{
                        paddingHorizontal: 14,
                        paddingVertical: 16,
                        gap: 10,
                        alignItems: "center",
                        backgroundColor: token("m3-error-container"),
                      }}
                    >
                      <Text
                        style={{
                          ...M3.typography("bodySmall"),
                          color: token("m3-on-error-container"),
                        }}
                      >
                        {gifStatusText()}
                      </Text>
                      <Button
                        testID="xdl-convert-retry-btn"
                        variant="tonal"
                        size="small"
                        onPress={() => {
                          const item = activeItem();
                          if (item) {
                            void ensureGifQuality(item, activeVariantIndex(), gifQuality(), true);
                          }
                        }}
                      >
                        {strings(langSignal()).xDlRetryConvert}
                      </Button>
                    </View>
                  </If>

                  {/* Ready converted GIF animated preview (always visible & looping) */}
                  <If when={!isConvertingCurrent() && currentPreset() !== undefined}>
                    <View
                      testID="xdl-gif-preview-stage"
                      onLayout={(e) => {
                        const w = e.bounds.size.width;
                        const h = e.bounds.size.height;
                        const cur = gifStageSize();
                        if (
                          w > 0 &&
                          h > 0 &&
                          (Math.abs(cur.width - w) > 0.5 || Math.abs(cur.height - h) > 0.5)
                        ) {
                          gifStageSize.set({ width: w, height: h });
                        }
                      }}
                      style={{
                        width: "100%",
                        height: 220,
                        position: "relative",
                        overflow: "hidden",
                        backgroundColor: token("m3-surface-container-highest"),
                      }}
                    >
                      <Image
                        testID="xdl-gif-preview-image"
                        src={currentPreset()?.path ?? ""}
                        fadeDuration={0}
                        style={computeGifPreviewImageStyle(
                          currentPreset(),
                          gifStageSize().width,
                          gifStageSize().height,
                          pixelRatio(),
                        )}
                      />
                    </View>
                  </If>
                </Card>

                {/* GIF Quality Selector + Exact Calculated Spec Line */}
                <View style={{ gap: 8 }}>
                  <View
                    style={{
                      flexDirection: "row",
                      alignItems: "center",
                      justifyContent: "space-between",
                      paddingHorizontal: 2,
                    }}
                  >
                    <Text style={{ ...M3.typography("labelLarge"), color: token("m3-on-surface") }}>
                      {strings(langSignal()).xDlQualityLabel}
                    </Text>
                    <If when={isConvertingCurrent()}>
                      <Text
                        style={{
                          ...M3.typography("labelSmall"),
                          color: token("m3-primary"),
                        }}
                      >
                        {strings(langSignal()).xDlComputingSizes}
                      </Text>
                    </If>
                  </View>

                  <ButtonGroup testID="xdl-quality-group" variant="connected" size="small">
                    <ButtonGroupItem
                      testID="xdl-quality-small"
                      label={presetButtonLabel("small")}
                      selected={gifQuality() === "small"}
                      onPress={() => gifQuality.set("small")}
                    />
                    <ButtonGroupItem
                      testID="xdl-quality-balanced"
                      label={presetButtonLabel("balanced")}
                      selected={gifQuality() === "balanced"}
                      onPress={() => gifQuality.set("balanced")}
                    />
                    <ButtonGroupItem
                      testID="xdl-quality-high"
                      label={presetButtonLabel("high")}
                      selected={gifQuality() === "high"}
                      onPress={() => gifQuality.set("high")}
                    />
                    <ButtonGroupItem
                      testID="xdl-quality-max"
                      label={presetButtonLabel("max")}
                      selected={gifQuality() === "max"}
                      onPress={() => gifQuality.set("max")}
                    />
                  </ButtonGroup>

                  <View style={{ alignItems: "center", paddingVertical: 2 }}>
                    <Text
                      testID="xdl-gif-spec-line"
                      style={{
                        ...M3.typography("labelMedium"),
                        color: token("m3-on-surface-variant"),
                      }}
                    >
                      {gifStatusText()}
                    </Text>
                  </View>

                  {/* Resolution variant switcher when multiple MP4 bitrates/resolutions exist */}
                  <If when={(activeItem()?.variants.length ?? 0) > 1}>
                    <View style={{ gap: 6 }}>
                      <Text
                        style={{
                          ...M3.typography("labelMedium"),
                          color: token("m3-on-surface-variant"),
                          paddingHorizontal: 2,
                        }}
                      >
                        {strings(langSignal()).xDlResolutionLabel}
                      </Text>
                      <View style={{ flexDirection: "row", flexWrap: "wrap", gap: 6 }}>
                        {(activeItem()?.variants ?? []).map((variant, vIdx) => (
                          <Button
                            testID={`xdl-variant-${activeIndexSafe()}-${vIdx}`}
                            variant={activeVariantIndex() === vIdx ? "tonal" : "outlined"}
                            size="small"
                            onPress={() => {
                              const item = activeItem();
                              if (!item) return;
                              selectedVariantMap.set({
                                ...selectedVariantMap(),
                                [item.id]: vIdx,
                              });
                            }}
                          >
                            {variant.label}
                          </Button>
                        ))}
                      </View>
                    </View>
                  </If>
                </View>
              </View>
            </If>

            {/* 2x2 Action Button Grid */}
            <If when={isMotion()}>
              <View style={{ gap: 8 }}>
                <View style={{ flexDirection: "row", gap: 8 }}>
                  <View style={{ flex: 1 }}>
                    <Button
                      testID="xdl-import-btn"
                      variant="filled"
                      disabled={Boolean(busyAction()) || batchImporting()}
                      style={{ width: "100%" }}
                      onPress={() => {
                        const item = activeItem();
                        if (item) void handleImportItem(item);
                      }}
                    >
                      <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                        <Icon
                          source={
                            activeItem() && importedIds()[activeItem()!.id]
                              ? CHECK
                              : ADD_PHOTO_ALTERNATE
                          }
                          size={18}
                        />
                        <Text style={M3.typography("labelLarge")}>
                          {busyAction() === "import"
                            ? strings(langSignal()).xDlImporting
                            : strings(langSignal()).xDlImportAsGif}
                        </Text>
                      </View>
                    </Button>
                  </View>
                  <View style={{ flex: 1 }}>
                    <Button
                      testID="xdl-save-gif-btn"
                      variant="tonal"
                      disabled={Boolean(busyAction()) || batchImporting()}
                      style={{ width: "100%" }}
                      onPress={() => {
                        const item = activeItem();
                        if (item) void handleSaveGif(item);
                      }}
                    >
                      <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                        <Icon source={DOWNLOAD} size={18} />
                        <Text style={M3.typography("labelLarge")}>
                          {busyAction() === "saveGif"
                            ? strings(langSignal()).xDlSaving
                            : strings(langSignal()).xDlSaveGif}
                        </Text>
                      </View>
                    </Button>
                  </View>
                </View>

                <View style={{ flexDirection: "row", gap: 8 }}>
                  <View style={{ flex: 1 }}>
                    <Button
                      testID="xdl-save-mp4-btn"
                      variant="outlined"
                      disabled={Boolean(busyAction()) || batchImporting()}
                      style={{ width: "100%" }}
                      onPress={() => {
                        const item = activeItem();
                        if (item) void handleSaveOriginal(item);
                      }}
                    >
                      <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                        <Icon source={DOWNLOAD} size={18} />
                        <Text style={M3.typography("labelLarge")}>
                          {busyAction() === "saveOrig"
                            ? strings(langSignal()).xDlSaving
                            : strings(langSignal()).xDlSaveMp4}
                        </Text>
                      </View>
                    </Button>
                  </View>
                  <View style={{ flex: 1 }}>
                    <Button
                      testID="xdl-copy-btn"
                      variant="outlined"
                      style={{ width: "100%" }}
                      onPress={() => {
                        const item = activeItem();
                        if (item) void handleCopyLink(item);
                      }}
                    >
                      <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                        <Icon source={CONTENT_COPY} size={18} />
                        <Text style={M3.typography("labelLarge")}>
                          {strings(langSignal()).xDlCopyLink}
                        </Text>
                      </View>
                    </Button>
                  </View>
                </View>
              </View>
            </If>

            <If when={!isMotion()}>
              <View style={{ gap: 8 }}>
                <View style={{ flexDirection: "row", gap: 8 }}>
                  <View style={{ flex: 1 }}>
                    <Button
                      testID="xdl-import-btn"
                      variant="filled"
                      disabled={Boolean(busyAction()) || batchImporting()}
                      style={{ width: "100%" }}
                      onPress={() => {
                        const item = activeItem();
                        if (item) void handleImportItem(item);
                      }}
                    >
                      <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                        <Icon
                          source={
                            activeItem() && importedIds()[activeItem()!.id]
                              ? CHECK
                              : ADD_PHOTO_ALTERNATE
                          }
                          size={18}
                        />
                        <Text style={M3.typography("labelLarge")}>
                          {busyAction() === "import"
                            ? strings(langSignal()).xDlImporting
                            : strings(langSignal()).xDlImportSticker}
                        </Text>
                      </View>
                    </Button>
                  </View>
                  <View style={{ flex: 1 }}>
                    <Button
                      testID="xdl-save-photo-btn"
                      variant="tonal"
                      disabled={Boolean(busyAction()) || batchImporting()}
                      style={{ width: "100%" }}
                      onPress={() => {
                        const item = activeItem();
                        if (item) void handleSaveOriginal(item);
                      }}
                    >
                      <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                        <Icon source={DOWNLOAD} size={18} />
                        <Text style={M3.typography("labelLarge")}>
                          {busyAction() === "saveOrig"
                            ? strings(langSignal()).xDlSaving
                            : strings(langSignal()).xDlSavePhoto}
                        </Text>
                      </View>
                    </Button>
                  </View>
                </View>

                <Button
                  testID="xdl-copy-btn"
                  variant="outlined"
                  style={{ width: "100%" }}
                  onPress={() => {
                    const item = activeItem();
                    if (item) void handleCopyLink(item);
                  }}
                >
                  <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                    <Icon source={CONTENT_COPY} size={18} />
                    <Text style={M3.typography("labelLarge")}>
                      {strings(langSignal()).xDlCopyLink}
                    </Text>
                  </View>
                </Button>
              </View>
            </If>

            {/* Batch actions when post has multiple media */}
            <If when={activeMediaList().length > 1}>
              <View style={{ gap: 8 }}>
                <Button
                  testID="xdl-import-all-btn"
                  variant="tonal"
                  disabled={batchImporting() || batchSaving() || Boolean(busyAction())}
                  style={{ width: "100%" }}
                  onPress={() => {
                    handleImportAll();
                  }}
                >
                  <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                    <Icon source={ADD_PHOTO_ALTERNATE} size={18} />
                    <Text style={M3.typography("labelLarge")}>
                      {batchImporting()
                        ? strings(langSignal()).xDlImporting
                        : `${strings(langSignal()).xDlImportAll} (${activeMediaList().length})`}
                    </Text>
                  </View>
                </Button>

                <If when={batchImporting() && batchImportProgress() !== null}>
                  <Card
                    testID="xdl-import-all-progress-card"
                    variant="filled"
                    shape="large"
                    containerColor="surfaceContainerLow"
                    style={{ paddingHorizontal: 14, paddingVertical: 10, gap: 8 }}
                  >
                    <Text
                      testID="xdl-import-all-progress-text"
                      style={{ ...M3.typography("labelMedium"), color: token("m3-on-surface-variant") }}
                    >
                      {(() => {
                        const p = batchImportProgress();
                        return p
                          ? strings(langSignal()).xDlBatchImportProgress(p.current, p.total)
                          : strings(langSignal()).xDlImporting;
                      })()}
                    </Text>
                    <LinearProgressIndicator
                      testID="xdl-import-all-progress"
                      value={(() => {
                        const p = batchImportProgress();
                        return p && p.total > 0 ? p.current / p.total : 0;
                      })()}
                      wavy
                      accessibilityLabel={strings(langSignal()).xDlImporting}
                    />
                  </Card>
                </If>

                <Button
                  testID="xdl-save-all-btn"
                  variant="outlined"
                  disabled={batchSaving() || batchImporting() || Boolean(busyAction())}
                  style={{ width: "100%" }}
                  onPress={() => {
                    void handleSaveAllToAlbum();
                  }}
                >
                  <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
                    <Icon source={DOWNLOAD} size={18} />
                    <Text style={M3.typography("labelLarge")}>
                      {batchSaving()
                        ? strings(langSignal()).xDlSaving
                        : `${strings(langSignal()).xDlSaveAllToAlbum} (${activeMediaList().length})`}
                    </Text>
                  </View>
                </Button>

                <If when={batchSaving() && batchSaveProgress() !== null}>
                  <Card
                    testID="xdl-save-all-progress-card"
                    variant="filled"
                    shape="large"
                    containerColor="surfaceContainerLow"
                    style={{ paddingHorizontal: 14, paddingVertical: 10, gap: 8 }}
                  >
                    <Text
                      testID="xdl-save-all-progress-text"
                      style={{ ...M3.typography("labelMedium"), color: token("m3-on-surface-variant") }}
                    >
                      {(() => {
                        const p = batchSaveProgress();
                        return p
                          ? strings(langSignal()).xDlBatchSaveProgress(p.current, p.total)
                          : strings(langSignal()).xDlSaving;
                      })()}
                    </Text>
                    <LinearProgressIndicator
                      testID="xdl-save-all-progress"
                      value={(() => {
                        const p = batchSaveProgress();
                        return p && p.total > 0 ? p.current / p.total : 0;
                      })()}
                      wavy
                      accessibilityLabel={strings(langSignal()).xDlSaving}
                    />
                  </Card>
                </If>
              </View>
            </If>
          </View>
        </If>

        {/* Bottom quick paste pill */}
        <View style={{ alignItems: "center", paddingTop: 4 }}>
          <Button
            testID="xdl-paste-btn"
            variant="tonal"
            size="small"
            disabled={scanning()}
            onPress={() => {
              void handlePaste();
            }}
          >
            <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
              <Icon source={CONTENT_PASTE} size={18} />
              <Text style={M3.typography("labelLarge")}>{strings(langSignal()).xDlPasteXLink}</Text>
            </View>
          </Button>
        </View>

        {/* Compact How-to-use guide shown only before a post is scanned */}
        <If when={scannedPost() === null && !scanning()}>
          <Card
            variant="outlined"
            shape="large"
            containerColor="surfaceContainerLowest"
            style={{ padding: 14, gap: 8 }}
          >
            <Text style={{ ...M3.typography("titleSmall"), color: token("m3-on-surface") }}>
              {strings(langSignal()).xDlHowToTitle}
            </Text>
            <Text style={{ ...M3.typography("bodySmall"), color: token("m3-on-surface-variant") }}>
              {strings(langSignal()).xDlHowToStep1}
            </Text>
            <Text style={{ ...M3.typography("bodySmall"), color: token("m3-on-surface-variant") }}>
              {strings(langSignal()).xDlHowToStep2}
            </Text>
            <Text style={{ ...M3.typography("bodySmall"), color: token("m3-on-surface-variant") }}>
              {strings(langSignal()).xDlHowToStep3}
            </Text>
          </Card>
        </If>
      </DragScroll>

      <SnackbarHost
        testID="xdl-snackbar-host"
        placement="bottomCenter"
        maxVisible={1}
        ref={(r) => {
          snackbarRef = r;
        }}
      />
    </View>
  );
}

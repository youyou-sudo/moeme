// Multi-select state, Google Photos / iOS Photos style range drag-select & drag-deselect,
// and gallery batch actions (Share, Load to Slot, Save, Delete, Move to Category).

import { batch, signal } from "nsh";
import { MediaLibrary } from "moemo-overlay";
import { langSignal } from "../grid/engine";
import { importedMetaForRecord, photos, type ImportedStickerInput } from "../grid/photos";
import { strings } from "../i18n";
import {
  KEY_LIBRARY_REV,
  persistSetting,
  saveSlotFolder,
  slotFolderSignal,
  slotSaveFormatSignal,
} from "../settings/store";
import {
  openImportCategoryPicker,
  pickSlotFolder,
  refreshMediaLibrary,
  saveStickerToSlot,
  showImportToast,
} from "./store";

/** Whether the main photo grid is in gallery multi-select mode. */
export const selectionModeSignal = signal(false);
/** Selected sticker IDs (immutable Set replaced on each toggle for reactive updates). */
export const selectedStickerIdsSignal = signal<ReadonlySet<string>>(new Set());
/** Whether a batch action (share / slot / save / delete / move) is currently running. */
export const selectionBusySignal = signal(false);
/** Whether the 3-dot overflow submenu ("删除" / "移动到分类") is open. */
export const selectionMoreOpenSignal = signal(false);

interface DragSelectSession {
  anchorIndex: number;
  lastIndex: number;
  action: "select" | "deselect";
  baseIds: Set<string>;
}

let dragSession: DragSelectSession | null = null;

/** Maps a global photo index to its stable sticker ID (or null if out of range). */
export function stickerIdForPhotoIndex(globalIndex: number): string | null {
  const meta = importedMetaForRecord(globalIndex);
  return meta ? meta.id : null;
}

/** Whether `globalIndex` is currently selected. */
export function isPhotoSelected(globalIndex: number): boolean {
  if (!selectionModeSignal()) return false;
  const id = stickerIdForPhotoIndex(globalIndex);
  return id !== null && selectedStickerIdsSignal().has(id);
}

/** Number of currently selected stickers. */
export function selectedCount(): number {
  return selectedStickerIdsSignal().size;
}

function applyDragRange(session: DragSelectSession, targetIndex: number): void {
  const start = Math.max(0, Math.min(session.anchorIndex, targetIndex));
  const end = Math.min(photos.length - 1, Math.max(session.anchorIndex, targetIndex));
  const next = new Set(session.baseIds);
  for (let i = start; i <= end; i++) {
    const id = stickerIdForPhotoIndex(i);
    if (!id) continue;
    if (session.action === "select") {
      next.add(id);
    } else {
      next.delete(id);
    }
  }
  session.lastIndex = targetIndex;
  batch(() => {
    selectionMoreOpenSignal.set(false);
    selectionModeSignal.set(true);
    selectedStickerIdsSignal.set(next);
  });
}

/**
 * Starts a gallery drag-select / drag-deselect session on long-press of `anchorGlobalIndex`:
 * - If not in selection mode yet, or `anchorGlobalIndex` is unselected: enters range-select mode.
 * - If already in selection mode and `anchorGlobalIndex` is selected: enters range-deselect mode
 *   so dragging across selected rows deselects them row by row.
 */
export function beginDragSelection(anchorGlobalIndex: number): boolean {
  const id = stickerIdForPhotoIndex(anchorGlobalIndex);
  if (!id) return false;
  const baseIds = new Set(selectedStickerIdsSignal());
  const alreadySelected = selectionModeSignal() && baseIds.has(id);
  const session: DragSelectSession = {
    anchorIndex: anchorGlobalIndex,
    lastIndex: anchorGlobalIndex,
    action: alreadySelected ? "deselect" : "select",
    baseIds,
  };
  dragSession = session;
  applyDragRange(session, anchorGlobalIndex);
  return true;
}

/** Updates the active drag-select / drag-deselect range `[min(anchor, current), max(anchor, current)]`. */
export function updateDragSelection(currentGlobalIndex: number): void {
  if (!dragSession) return;
  if (currentGlobalIndex === dragSession.lastIndex) return;
  applyDragRange(dragSession, currentGlobalIndex);
}

/** Finishes the active drag-select session on finger lift, exiting selection mode if 0 items remain. */
export function endDragSelection(): void {
  if (!dragSession) return;
  dragSession = null;
  if (selectedStickerIdsSignal().size === 0) {
    selectionModeSignal.set(false);
  }
}

/** Toggles selection for `globalIndex`. Exits selection mode if the last item is deselected. */
export function togglePhotoSelection(globalIndex: number): void {
  const id = stickerIdForPhotoIndex(globalIndex);
  if (!id) return;
  const next = new Set(selectedStickerIdsSignal());
  if (next.has(id)) {
    next.delete(id);
  } else {
    next.add(id);
  }
  batch(() => {
    selectionMoreOpenSignal.set(false);
    selectedStickerIdsSignal.set(next);
    if (next.size === 0) {
      selectionModeSignal.set(false);
    }
  });
}

/** Selects all photos inside `[startIndex, startIndex + count)`. */
export function selectAllInRange(startIndex: number, count: number): void {
  const end = Math.min(photos.length, startIndex + Math.max(0, count));
  const next = new Set<string>();
  for (let i = Math.max(0, startIndex); i < end; i++) {
    const id = stickerIdForPhotoIndex(i);
    if (id) next.add(id);
  }
  if (next.size === 0) return;
  batch(() => {
    selectionMoreOpenSignal.set(false);
    selectionModeSignal.set(true);
    selectedStickerIdsSignal.set(next);
  });
}

/** Selects all photos at the given non-contiguous global indices (e.g. Favorites / Recent). */
export function selectAllIndices(indices: readonly number[]): void {
  const next = new Set<string>();
  for (let i = 0; i < indices.length; i++) {
    const id = stickerIdForPhotoIndex(indices[i]);
    if (id) next.add(id);
  }
  if (next.size === 0) return;
  batch(() => {
    selectionMoreOpenSignal.set(false);
    selectionModeSignal.set(true);
    selectedStickerIdsSignal.set(next);
  });
}

/** Exits multi-select mode and clears all selections. */
export function exitSelectionMode(): void {
  dragSession = null;
  batch(() => {
    selectionMoreOpenSignal.set(false);
    selectionModeSignal.set(false);
    selectedStickerIdsSignal.set(new Set());
  });
}

/** Collects `(photoIndex, meta)` pairs for all currently selected sticker IDs. */
function collectSelectedEntries(): Array<{ index: number; meta: ImportedStickerInput }> {
  const ids = selectedStickerIdsSignal();
  if (ids.size === 0) return [];
  const entries: Array<{ index: number; meta: ImportedStickerInput }> = [];
  for (let i = 0; i < photos.length; i++) {
    const meta = importedMetaForRecord(i);
    if (meta && ids.has(meta.id)) {
      entries.push({ index: i, meta });
    }
  }
  return entries;
}

/** Resolves the best shareable / saveable local file path for a sticker. */
function bestExportFileFor(meta: ImportedStickerInput): { path: string; filename: string } | null {
  const path = (meta.gifPath || meta.originalPath || meta.webpL || "").trim();
  if (!path) return null;
  const fallbackExt = meta.gifPath ? "gif" : (meta.fileExt || "png");
  const rawName = (meta.originalFilename || meta.title || meta.id).trim();
  const hasExt = /\.[a-zA-Z0-9]{2,5}$/.test(rawName);
  let filename = hasExt ? rawName : `${rawName}.${fallbackExt}`;
  if (meta.gifPath && !filename.toLowerCase().endsWith(".gif")) {
    const dot = filename.lastIndexOf(".");
    filename = dot > 0 ? `${filename.slice(0, dot)}.gif` : `${filename}.gif`;
  }
  return { path, filename };
}

/** Action 1: Share selected sticker(s) via the Android system Share Sheet. */
export async function shareSelectedStickers(): Promise<void> {
  if (selectionBusySignal()) return;
  const entries = collectSelectedEntries();
  if (entries.length === 0) return;
  selectionMoreOpenSignal.set(false);
  selectionBusySignal.set(true);
  const s = strings(langSignal());
  try {
    const paths = entries
      .map((e) => bestExportFileFor(e.meta)?.path ?? "")
      .filter((p) => p.length > 0);
    if (paths.length === 0) return;
    const raw = await MediaLibrary.shareFiles(paths);
    const parsed = raw ? (JSON.parse(raw) as { status?: string; error?: string }) : null;
    if (parsed?.status === "unsupported") {
      showImportToast("info", s.selShareUnsupported);
    } else if (parsed?.status === "error") {
      showImportToast("error", s.selShareFailed(parsed.error ?? "unknown"));
    } else {
      exitSelectionMode();
    }
  } catch (e) {
    showImportToast("error", s.selShareFailed(String(e)));
  } finally {
    selectionBusySignal.set(false);
  }
}

/** Action 1b: Favorite (or unfavorite if all selected are already favorited) selected sticker(s).
 *  Favorites are independent of normal categories (adding to Favorites does not move or remove from categories). */
export async function favoriteSelectedStickers(): Promise<void> {
  if (selectionBusySignal()) return;
  const entries = collectSelectedEntries();
  if (entries.length === 0) return;
  selectionMoreOpenSignal.set(false);
  selectionBusySignal.set(true);
  const s = strings(langSignal());
  try {
    const allAlreadyFav = entries.every((e) => e.meta.isFavorite);
    const targetFav = !allAlreadyFav;
    const ids = entries.map((e) => e.meta.id);
    await MediaLibrary.setFavorites(ids, targetFav);
    await refreshMediaLibrary();
    void persistSetting(KEY_LIBRARY_REV, String(Date.now()));
    showImportToast(
      "success",
      targetFav ? s.selFavoritedCount(ids.length) : s.selUnfavoritedCount(ids.length),
    );
    exitSelectionMode();
  } catch (e) {
    showImportToast("error", s.selActionFailed(String(e)));
  } finally {
    selectionBusySignal.set(false);
  }
}

/** Action 2: Load selected sticker(s) into the configured slot directory ("装填"). */
export async function loadSelectedStickersToSlot(): Promise<void> {
  if (selectionBusySignal()) return;
  const entries = collectSelectedEntries();
  if (entries.length === 0) return;
  selectionMoreOpenSignal.set(false);
  selectionBusySignal.set(true);
  const s = strings(langSignal());
  try {
    let folder = slotFolderSignal().trim();
    if (!folder) {
      const picked = await pickSlotFolder();
      if (!picked) {
        showImportToast("info", s.selSlotNoFolder);
        return;
      }
      await saveSlotFolder(picked);
      folder = picked;
    }
    const format = slotSaveFormatSignal();
    let okCount = 0;
    let lastMsg = "";
    let lastErr = "";
    for (const entry of entries) {
      const res = await saveStickerToSlot(entry.index, folder, format);
      if (res?.kind === "success") {
        okCount++;
        lastMsg = res.message;
      } else if (res?.kind === "error") {
        lastErr = res.message;
      }
    }
    if (okCount > 0) {
      showImportToast("success", okCount === 1 && lastMsg ? lastMsg : s.selSlotLoadedCount(okCount));
      exitSelectionMode();
    } else if (lastErr) {
      showImportToast("error", lastErr);
    }
  } catch (e) {
    showImportToast("error", s.selActionFailed(String(e)));
  } finally {
    selectionBusySignal.set(false);
  }
}

/** Action 3: Save selected sticker(s) to the system gallery / Downloads/moemo. */
export async function saveSelectedStickersToAlbum(): Promise<void> {
  if (selectionBusySignal()) return;
  const entries = collectSelectedEntries();
  if (entries.length === 0) return;
  selectionMoreOpenSignal.set(false);
  selectionBusySignal.set(true);
  const s = strings(langSignal());
  try {
    let okCount = 0;
    let lastErr = "";
    for (const entry of entries) {
      const exp = bestExportFileFor(entry.meta);
      if (!exp) continue;
      try {
        await MediaLibrary.saveCachedFile(exp.filename, exp.path);
        okCount++;
      } catch (err) {
        lastErr = String(err);
      }
    }
    if (okCount > 0) {
      showImportToast("success", s.selSavedCount(okCount));
      exitSelectionMode();
    } else if (lastErr) {
      showImportToast("error", s.selActionFailed(lastErr));
    }
  } catch (e) {
    showImportToast("error", s.selActionFailed(String(e)));
  } finally {
    selectionBusySignal.set(false);
  }
}

/** Action 4a (Overflow): Delete selected sticker(s) from the library and disk. */
export async function deleteSelectedStickers(): Promise<void> {
  if (selectionBusySignal()) return;
  const ids = Array.from(selectedStickerIdsSignal());
  if (ids.length === 0) return;
  selectionMoreOpenSignal.set(false);
  selectionBusySignal.set(true);
  const s = strings(langSignal());
  try {
    const raw = await MediaLibrary.deleteStickers(ids);
    const parsed = raw ? (JSON.parse(raw) as { deleted?: number }) : null;
    const deleted = parsed?.deleted ?? ids.length;
    await refreshMediaLibrary();
    void persistSetting(KEY_LIBRARY_REV, String(Date.now()));
    showImportToast("success", s.selDeletedCount(deleted));
    exitSelectionMode();
  } catch (e) {
    showImportToast("error", s.selActionFailed(String(e)));
  } finally {
    selectionBusySignal.set(false);
  }
}

/** Action 4b (Overflow): Move selected sticker(s) to another category via the shared picker modal. */
export function moveSelectedStickersToCategory(): void {
  if (selectionBusySignal()) return;
  const ids = Array.from(selectedStickerIdsSignal());
  if (ids.length === 0) return;
  selectionMoreOpenSignal.set(false);

  openImportCategoryPicker({
    count: ids.length,
    onConfirm: async (targetCategoryId, targetCategoryName) => {
      selectionBusySignal.set(true);
      const s = strings(langSignal());
      try {
        const raw = await MediaLibrary.moveStickersToCategory(
          ids,
          targetCategoryId,
          targetCategoryName,
        );
        const parsed = raw
          ? (JSON.parse(raw) as { moved?: number; categoryName?: string | null })
          : null;
        const moved = parsed?.moved ?? ids.length;
        const destName = parsed?.categoryName || targetCategoryName || s.uncategorizedAlbum;
        await refreshMediaLibrary();
        void persistSetting(KEY_LIBRARY_REV, String(Date.now()));
        showImportToast("success", s.selMovedCount(moved, destName));
        exitSelectionMode();
      } catch (e) {
        showImportToast("error", s.selActionFailed(String(e)));
      } finally {
        selectionBusySignal.set(false);
      }
    },
  });
}

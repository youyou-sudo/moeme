// Frontend media library store bridging the Rust `MediaLibrary` native module to
// reactive category albums, 4-tier WebP wall sources, and the encrypted archive password dialog.

import { signal } from "nsh";
import { MediaLibrary } from "moemo-overlay";
import { COUNT, DAY_SIZE } from "../grid/constants";
import { engine, langSignal, primaryIndexMapSignal } from "../grid/engine";
import {
  applyImportedWallEntries,
  importedMetaForRecord,
  loadPhotos,
  photos,
  type ImportedStickerInput,
} from "../grid/photos";
import { en, strings, zh } from "../i18n";
import {
  activeCategorySignal,
  BUNDLED_CATEGORIES,
  categoriesSignal,
  categoryDetailSignal,
  importedTotalCountSignal,
  selectCategory,
  type CategoryItem,
} from "../ui/state";

export interface CategoryDto {
  id: string;
  name: string;
  sortOrder: number;
  count: number;
  thumbWebpS: string | null;
  createdAt: number;
}

export interface StickerDto {
  id: string;
  title: string;
  originalFilename: string;
  originalPath: string;
  gifPath: string | null;
  webpL: string;
  webpM: string;
  webpS: string;
  webpXs: string;
  animM?: string | null;
  animXs?: string | null;
  mimeType: string;
  fileExt: string;
  fileSize: number;
  width: number;
  height: number;
  isAnimated: boolean;
  frameCount: number;
  durationMs: number;
  sha256: string;
  categoryId: string | null;
  isFavorite: boolean;
  createdAt: number;
}

export interface LibrarySnapshot {
  revision: number;
  categories: CategoryDto[];
  stickers: StickerDto[];
  recentStickerIds: string[];
}

export interface ImportOutcome {
  status: "ok" | "cancelled" | "password_required" | "wrong_password" | "error";
  imported: number;
  updated: number;
  skipped: number;
  errors: string[];
  categoryId: string | null;
  categoryName: string | null;
  pendingId: string | null;
  archiveName: string | null;
}

export interface ImportTargetCategory {
  /** DB category ID (e.g. "cat_...") or "uncategorized" for 未分类. */
  id: string;
}

export interface ImportToast {
  kind: "success" | "info" | "error";
  message: string;
}

export const IMPORT_CATEGORY_DEFAULT_CHOICE = "uncategorized";
export const IMPORT_CATEGORY_FOLDER_NEW_CHOICE = "__folder_new__";
export const IMPORT_CATEGORY_CUSTOM_NEW_CHOICE = "__custom_new__";

export interface ImportCategoryPrompt {
  pendingId: string;
  kind: "images" | "folder";
  count: number;
  folderName: string;
  /** Selected target: `"uncategorized"` (默认分类), `"__folder_new__"` (new category from folder name), `"__custom_new__"` (user-created new category), or an existing DB category ID. */
  selectedChoice: string;
  /** Whether an existing category already matches `folderName` (so we don't show a duplicate "new" row). */
  folderMatchesExisting: boolean;
  /** User-entered name when `selectedChoice === IMPORT_CATEGORY_CUSTOM_NEW_CHOICE`. */
  customCategoryName?: string;
  submitting: boolean;
  /** Optional custom commit handler (e.g. plugin imports) instead of MediaLibrary.commitPendingImport. */
  onConfirm?: (targetCategoryId: string, targetCategoryName: string) => Promise<void>;
  /** Optional callback invoked when the user cancels/dismisses a custom picker prompt. */
  onCancel?: () => void;
}

export interface ArchivePasswordPrompt {
  pendingId: string;
  archiveName: string;
  password: string;
  errorText: string | null;
  submitting: boolean;
}

export interface StorageStats {
  totalBytes: number;
  originalsBytes: number;
  originalsFiles: number;
  webpStaticBytes: number;
  webpStaticFiles: number;
  webpAnimBytes: number;
  webpAnimFiles: number;
  gifsBytes: number;
  gifsFiles: number;
  databaseBytes: number;
  databaseFiles: number;
  tempBytes: number;
  tempFiles: number;
  stickerCount: number;
  categoryCount: number;
  dataDir: string;
}

export const importBusySignal = signal<boolean>(false);
export const importToastSignal = signal<ImportToast | null>(null);
export const importCategoryPromptSignal = signal<ImportCategoryPrompt | null>(null);
export const archivePasswordPromptSignal = signal<ArchivePasswordPrompt | null>(null);
export const libraryRevisionSignal = signal<number>(0);
export const recentStickerIdsSignal = signal<readonly string[]>([]);
export const favoriteStickerIdsSignal = signal<readonly string[]>([]);
export const storageStatsSignal = signal<StorageStats | null>(null);
export const storageStatsLoadingSignal = signal<boolean>(false);

let toastTimer: ReturnType<typeof setTimeout> | null = null;
let hydratedOnce = false;
let initInFlight: Promise<void> | null = null;
let overlayOpenForRecent = false;
let pendingRecentOverlayFlush = false;
const pendingRecentWrites = new Set<Promise<void>>();

export function setOverlayOpenForRecent(open: boolean): void {
  overlayOpenForRecent = open;
}

export function dismissImportToast(): void {
  if (toastTimer !== null) {
    clearTimeout(toastTimer);
    toastTimer = null;
  }
  importToastSignal.set(null);
}

export function showImportToast(
  kind: ImportToast["kind"],
  message: string,
  durationMs = 4500,
): void {
  if (toastTimer !== null) {
    clearTimeout(toastTimer);
    toastTimer = null;
  }
  importToastSignal.set({ kind, message });
  if (durationMs > 0) {
    toastTimer = setTimeout(() => {
      toastTimer = null;
      importToastSignal.set(null);
    }, durationMs);
  }
}

function parseOutcome(raw: string): ImportOutcome {
  const parsed = JSON.parse(raw) as Partial<ImportOutcome>;
  return {
    status: (parsed.status as ImportOutcome["status"]) ?? "error",
    imported: Number(parsed.imported ?? 0),
    updated: Number(parsed.updated ?? 0),
    skipped: Number(parsed.skipped ?? 0),
    errors: Array.isArray(parsed.errors) ? parsed.errors.map(String) : [],
    categoryId: typeof parsed.categoryId === "string" ? parsed.categoryId : null,
    categoryName: typeof parsed.categoryName === "string" ? parsed.categoryName : null,
    pendingId: typeof parsed.pendingId === "string" ? parsed.pendingId : null,
    archiveName: typeof parsed.archiveName === "string" ? parsed.archiveName : null,
  };
}

function parseSnapshot(raw: string): LibrarySnapshot | null {
  if (!raw) return null;
  const parsed = JSON.parse(raw) as Partial<LibrarySnapshot>;
  if (!parsed || typeof parsed !== "object") return null;
  return {
    revision: Number(parsed.revision ?? 0),
    categories: Array.isArray(parsed.categories) ? (parsed.categories as CategoryDto[]) : [],
    stickers: Array.isArray(parsed.stickers) ? (parsed.stickers as StickerDto[]) : [],
    recentStickerIds: Array.isArray(parsed.recentStickerIds)
      ? parsed.recentStickerIds.filter((v): v is string => typeof v === "string")
      : [],
  };
}

function toImportedInput(s: StickerDto, categoryName: string): ImportedStickerInput {
  return {
    id: s.id,
    title: s.title,
    originalFilename: s.originalFilename,
    originalPath: s.originalPath,
    gifPath: s.gifPath ?? null,
    webpL: s.webpL,
    webpM: s.webpM,
    webpS: s.webpS,
    webpXs: s.webpXs,
    animM: s.animM ?? null,
    animXs: s.animXs ?? null,
    mimeType: s.mimeType,
    fileExt: s.fileExt,
    fileSize: s.fileSize,
    width: s.width,
    height: s.height,
    isAnimated: Boolean(s.isAnimated),
    frameCount: s.frameCount,
    durationMs: s.durationMs,
    sha256: s.sha256,
    categoryId: s.categoryId ?? null,
    categoryName,
    isFavorite: Boolean(s.isFavorite),
    createdAt: s.createdAt,
  };
}

interface ApplySnapshotOptions {
  jumpToUncategorized?: boolean;
  jumpToCategoryId?: string | null;
}

async function applySnapshot(
  snap: LibrarySnapshot,
  options?: ApplySnapshotOptions,
): Promise<void> {
  await loadPhotos();
  const isFirstHydration = !hydratedOnce;
  hydratedOnce = true;
  libraryRevisionSignal.set(snap.revision);

  if (snap.stickers.length === 0 && snap.categories.length === 0) {
    importedTotalCountSignal.set(0);
    categoriesSignal.set([]);
    favoriteStickerIdsSignal.set([]);
    recentStickerIdsSignal.set([]);
    primaryIndexMapSignal.set(undefined);
    if (photos.length !== 0) {
      applyImportedWallEntries([]);
    }
    engine.syncWallCount(0);
    return;
  }

  const uncategorized: StickerDto[] = [];
  const byCat = new Map<string, StickerDto[]>();
  const knownCatIds = new Set(snap.categories.map((c) => c.id));
  const seenHashes = new Set<string>();

  for (const st of snap.stickers) {
    const uniqueKey = st.sha256 || st.id;
    if (seenHashes.has(uniqueKey)) continue;
    seenHashes.add(uniqueKey);
    if (st.categoryId && knownCatIds.has(st.categoryId)) {
      let arr = byCat.get(st.categoryId);
      if (!arr) {
        arr = [];
        byCat.set(st.categoryId, arr);
      }
      arr.push(st);
    } else {
      uncategorized.push(st);
    }
  }

  const orderedImported: ImportedStickerInput[] = [];
  const nextCategories: CategoryItem[] = [];

  if (uncategorized.length > 0) {
    nextCategories.push({
      id: "uncategorized",
      thumbIndex: 0,
      thumbSrc: uncategorized[0].webpS,
      dayIndex: 0,
      startIndex: 0,
      count: uncategorized.length,
      labelZh: zh.uncategorizedAlbum,
      labelEn: en.uncategorizedAlbum,
      isImported: true,
    });
    for (const st of uncategorized) {
      orderedImported.push(toImportedInput(st, ""));
    }
  }

  for (const cat of snap.categories) {
    const list = byCat.get(cat.id) ?? [];
    const startIdx = orderedImported.length;
    nextCategories.push({
      id: cat.id,
      thumbIndex: 0,
      thumbSrc: cat.thumbWebpS ?? list[0]?.webpS,
      dayIndex: Math.floor(startIdx / DAY_SIZE),
      startIndex: startIdx,
      count: list.length,
      labelZh: cat.name,
      labelEn: cat.name,
      isImported: true,
    });
    for (const st of list) {
      orderedImported.push(toImportedInput(st, cat.name));
    }
  }

  const importedOffset = orderedImported.length;
  const totalWall = applyImportedWallEntries(orderedImported);
  importedTotalCountSignal.set(importedOffset);
  categoriesSignal.set(nextCategories);
  const favIds: string[] = [];
  const validIds = new Set<string>();
  for (const item of orderedImported) {
    validIds.add(item.id);
    if (item.isFavorite) favIds.push(item.id);
  }
  favoriteStickerIdsSignal.set(favIds);
  recentStickerIdsSignal.set(snap.recentStickerIds.filter((id) => validIds.has(id)).slice(0, 30));

  // Keep any open CategoryDetailPage slice aligned with the updated wall indices.
  const openDetail = categoryDetailSignal();
  if (openDetail) {
    if (openDetail.id === "all") {
      categoryDetailSignal.set({ ...openDetail, startIndex: 0, count: totalWall });
    } else if (openDetail.id === "favorites") {
      const indices = resolveStickerIndicesByIds(favIds);
      categoryDetailSignal.set({ ...openDetail, startIndex: 0, count: indices.length, customIndices: indices });
    } else if (openDetail.id === "recent") {
      const indices = resolveStickerIndicesByIds(recentStickerIdsSignal());
      categoryDetailSignal.set({ ...openDetail, startIndex: 0, count: indices.length, customIndices: indices });
    } else if (openDetail.id.startsWith("album-")) {
      const rawId = openDetail.id.slice("album-".length);
      const matched = nextCategories.find((c) => String(c.id) === rawId);
      if (matched) {
        categoryDetailSignal.set({
          ...openDetail,
          startIndex: matched.startIndex,
          count: matched.count,
        });
      }
    }
  }

  const activeCat = activeCategorySignal();
  const hasExplicitJump =
    Boolean(options?.jumpToUncategorized && uncategorized.length > 0)
    || Boolean(options?.jumpToCategoryId);

  if (!hasExplicitJump && activeCat === "favorites") {
    const favIndices = resolveStickerIndicesByIds(favIds);
    primaryIndexMapSignal.set(favIndices);
    engine.syncWallCount(favIndices.length, 0);
    return;
  }
  if (!hasExplicitJump && activeCat === "recent") {
    const recentIndices = resolveStickerIndicesByIds(recentStickerIdsSignal());
    primaryIndexMapSignal.set(recentIndices);
    engine.syncWallCount(recentIndices.length, 0);
    return;
  }

  primaryIndexMapSignal.set(undefined);

  let jumpToRecord: number | null = null;
  if (options?.jumpToUncategorized && uncategorized.length > 0) {
    selectCategory("uncategorized");
    jumpToRecord = 0;
  } else if (options?.jumpToCategoryId) {
    const matched = nextCategories.find((c) => c.id === options.jumpToCategoryId);
    if (matched) {
      selectCategory(matched.id);
      if (matched.count > 0) {
        jumpToRecord = matched.startIndex;
      }
    }
  } else if (isFirstHydration && importedOffset > 0) {
    const firstNonEmpty = nextCategories.find((c) => c.isImported && c.count > 0);
    if (firstNonEmpty) {
      selectCategory(firstNonEmpty.id);
      jumpToRecord = firstNonEmpty.startIndex;
    }
  }

  engine.syncWallCount(totalWall, jumpToRecord);
}

/** Reads the persisted SQLite media library snapshot and populates categories + Home wall. */
export async function refreshMediaLibrary(options?: ApplySnapshotOptions): Promise<void> {
  try {
    const raw = await MediaLibrary.snapshot();
    const snap = parseSnapshot(raw);
    if (!snap) return;
    await applySnapshot(snap, options);
  } catch {
    // Ignore in headless tests that do not mock or provide MediaLibrary.
  }
}

/** Hydrates the persisted media library once at app startup. */
export function initMediaLibrary(): Promise<void> {
  if (!initInFlight) {
    initInFlight = refreshMediaLibrary().finally(() => {
      initInFlight = null;
    });
  }
  return initInFlight;
}

/** Reads real disk usage statistics from `MediaLibrary.storageStats()`. */
export async function refreshStorageStats(): Promise<void> {
  if (storageStatsLoadingSignal()) return;
  storageStatsLoadingSignal.set(true);
  try {
    const raw = await MediaLibrary.storageStats();
    if (!raw) return;
    const parsed = JSON.parse(raw) as Partial<StorageStats>;
    if (!parsed || typeof parsed !== "object") return;
    storageStatsSignal.set({
      totalBytes: Number(parsed.totalBytes ?? 0),
      originalsBytes: Number(parsed.originalsBytes ?? 0),
      originalsFiles: Number(parsed.originalsFiles ?? 0),
      webpStaticBytes: Number(parsed.webpStaticBytes ?? 0),
      webpStaticFiles: Number(parsed.webpStaticFiles ?? 0),
      webpAnimBytes: Number(parsed.webpAnimBytes ?? 0),
      webpAnimFiles: Number(parsed.webpAnimFiles ?? 0),
      gifsBytes: Number(parsed.gifsBytes ?? 0),
      gifsFiles: Number(parsed.gifsFiles ?? 0),
      databaseBytes: Number(parsed.databaseBytes ?? 0),
      databaseFiles: Number(parsed.databaseFiles ?? 0),
      tempBytes: Number(parsed.tempBytes ?? 0),
      tempFiles: Number(parsed.tempFiles ?? 0),
      stickerCount: Number(parsed.stickerCount ?? 0),
      categoryCount: Number(parsed.categoryCount ?? 0),
      dataDir: typeof parsed.dataDir === "string" ? parsed.dataDir : "",
    });
  } catch {
    // Ignore in headless tests that do not mock storageStats.
  } finally {
    storageStatsLoadingSignal.set(false);
  }
}

function showImportDoneToast(outcome: ImportOutcome, fallbackCategoryName?: string | null): void {
  const s = strings(langSignal());
  const added = outcome.imported + outcome.updated;
  if (added > 0) {
    if (outcome.categoryName) {
      showImportToast("success", s.importDoneCategory(added, outcome.categoryName));
    } else if (outcome.categoryId === null && !fallbackCategoryName) {
      showImportToast("success", s.importDoneUncategorized(added));
    } else {
      showImportToast(
        "success",
        s.importDoneCategory(added, fallbackCategoryName ?? s.uncategorizedAlbum),
      );
    }
  } else if (outcome.errors.length > 0) {
    showImportToast("error", s.importFailedPrefix(outcome.errors[0]));
  } else {
    showImportToast("info", s.importNoNewItems(outcome.skipped));
  }
}

interface PickPendingResponse {
  status: "picked" | "cancelled" | "error";
  pendingId?: string;
  kind?: "images" | "folder";
  count?: number;
  folderName?: string;
  error?: string;
}

function parsePickPending(raw: string): PickPendingResponse {
  try {
    const parsed = JSON.parse(raw) as Partial<PickPendingResponse>;
    return {
      status: parsed.status ?? "error",
      pendingId: typeof parsed.pendingId === "string" ? parsed.pendingId : undefined,
      kind: parsed.kind === "folder" ? "folder" : "images",
      count: typeof parsed.count === "number" ? parsed.count : 0,
      folderName: typeof parsed.folderName === "string" ? parsed.folderName : "",
      error: typeof parsed.error === "string" ? parsed.error : undefined,
    };
  } catch {
    return { status: "error", error: "Invalid picker response" };
  }
}

/** Multi-file image import (`png`, `jpg`, `jpeg`, `jpge`, `gif`, `webm`, `webp`, `avif`).
 *  - Inside a category sub-page (`target` provided): imports directly into `target.id` without a category dialog.
 *  - Elsewhere (`target` omitted): picks files first, then opens the category dialog defaulting to 默认分类. */
export async function runImportImages(target?: ImportTargetCategory): Promise<void> {
  if (importBusySignal() || importCategoryPromptSignal() !== null) return;
  if (target) {
    importBusySignal.set(true);
    try {
      const raw = await MediaLibrary.importImagesTo(target.id);
      const outcome = parseOutcome(raw);
      if (outcome.status === "cancelled") return;
      const s = strings(langSignal());
      if (outcome.status === "error") {
        showImportToast("error", s.importFailedPrefix(outcome.errors[0] ?? "Unknown error"));
        return;
      }
      await refreshMediaLibrary();
      showImportDoneToast(outcome);
    } catch (e) {
      showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
    } finally {
      importBusySignal.set(false);
    }
    return;
  }

  try {
    const raw = await MediaLibrary.pickImagesPending();
    const picked = parsePickPending(raw);
    if (picked.status === "cancelled" || !picked.pendingId) return;
    if (picked.status === "error") {
      showImportToast("error", strings(langSignal()).importFailedPrefix(picked.error ?? "Unknown error"));
      return;
    }
    importCategoryPromptSignal.set({
      pendingId: picked.pendingId,
      kind: "images",
      count: Math.max(1, picked.count ?? 1),
      folderName: "",
      selectedChoice: IMPORT_CATEGORY_DEFAULT_CHOICE,
      folderMatchesExisting: false,
      submitting: false,
    });
  } catch (e) {
    showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
  }
}

/** Folder batch import.
 *  - Inside a category sub-page (`target` provided): imports directly into `target.id` without a category dialog.
 *  - Elsewhere (`target` omitted): picks the folder first, then opens the category dialog defaulting to the folder's name. */
export async function runImportFolder(target?: ImportTargetCategory): Promise<void> {
  if (importBusySignal() || importCategoryPromptSignal() !== null) return;
  if (target) {
    importBusySignal.set(true);
    try {
      const raw = await MediaLibrary.importFolderTo(target.id);
      const outcome = parseOutcome(raw);
      if (outcome.status === "cancelled") return;
      const s = strings(langSignal());
      if (outcome.status === "error") {
        showImportToast("error", s.importFailedPrefix(outcome.errors[0] ?? "Unknown error"));
        return;
      }
      await refreshMediaLibrary();
      showImportDoneToast(outcome, null);
    } catch (e) {
      showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
    } finally {
      importBusySignal.set(false);
    }
    return;
  }

  try {
    const raw = await MediaLibrary.pickFolderPending();
    const picked = parsePickPending(raw);
    if (picked.status === "cancelled" || !picked.pendingId) return;
    if (picked.status === "error") {
      showImportToast("error", strings(langSignal()).importFailedPrefix(picked.error ?? "Unknown error"));
      return;
    }
    const folderName = (picked.folderName ?? "").trim() || strings(langSignal()).importFolder;
    const normalized = folderName.toLowerCase();
    const existing = categoriesSignal().find(
      (c): c is typeof c & { id: string } =>
        typeof c.id === "string"
        && c.id !== IMPORT_CATEGORY_DEFAULT_CHOICE
        && (c.labelZh.trim().toLowerCase() === normalized || c.labelEn.trim().toLowerCase() === normalized),
    );
    importCategoryPromptSignal.set({
      pendingId: picked.pendingId,
      kind: "folder",
      count: 0,
      folderName,
      selectedChoice: existing ? existing.id : IMPORT_CATEGORY_FOLDER_NEW_CHOICE,
      folderMatchesExisting: Boolean(existing),
      submitting: false,
    });
  } catch (e) {
    showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
  }
}

/** Opens the shared Home category-selection modal (`ImportCategoryDialog`) for custom callers
 *  such as plugins (e.g. X Media Downloader single or batch import). */
export function openImportCategoryPicker(options: {
  count: number;
  defaultChoice?: string;
  onConfirm: (targetCategoryId: string, targetCategoryName: string) => Promise<void>;
  onCancel?: () => void;
}): boolean {
  if (importBusySignal() || importCategoryPromptSignal() !== null) return false;
  importCategoryPromptSignal.set({
    pendingId: `custom_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`,
    kind: "images",
    count: Math.max(1, options.count),
    folderName: "",
    selectedChoice: options.defaultChoice ?? IMPORT_CATEGORY_DEFAULT_CHOICE,
    folderMatchesExisting: false,
    submitting: false,
    onConfirm: options.onConfirm,
    onCancel: options.onCancel,
  });
  return true;
}

export function selectImportCategoryChoice(choice: string): void {
  const current = importCategoryPromptSignal();
  if (!current || current.submitting) return;
  importCategoryPromptSignal.set({
    ...current,
    selectedChoice: choice,
  });
}

export function setImportCustomCategoryName(name: string): void {
  const current = importCategoryPromptSignal();
  if (!current || current.submitting) return;
  importCategoryPromptSignal.set({
    ...current,
    customCategoryName: name,
  });
}

export function cancelImportCategoryPrompt(): void {
  const current = importCategoryPromptSignal();
  importCategoryPromptSignal.set(null);
  if (!current) return;
  if (current.onConfirm) {
    current.onCancel?.();
    return;
  }
  if (current.pendingId) {
    void MediaLibrary.cancelPendingImport(current.pendingId).catch(() => {});
  }
}

export async function confirmImportCategoryPrompt(): Promise<void> {
  const current = importCategoryPromptSignal();
  if (!current || current.submitting) return;

  let targetCategoryId = "";
  let targetCategoryName = "";
  if (current.selectedChoice === IMPORT_CATEGORY_DEFAULT_CHOICE) {
    targetCategoryId = IMPORT_CATEGORY_DEFAULT_CHOICE;
  } else if (current.selectedChoice === IMPORT_CATEGORY_FOLDER_NEW_CHOICE) {
    targetCategoryName = current.folderName;
  } else if (current.selectedChoice === IMPORT_CATEGORY_CUSTOM_NEW_CHOICE) {
    targetCategoryName = (current.customCategoryName ?? "").trim();
    if (!targetCategoryName) return;
  } else {
    targetCategoryId = current.selectedChoice;
  }

  importCategoryPromptSignal.set({ ...current, submitting: true });

  if (current.onConfirm) {
    importCategoryPromptSignal.set(null);
    try {
      await current.onConfirm(targetCategoryId, targetCategoryName);
    } catch (e) {
      showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
    }
    return;
  }

  importBusySignal.set(true);
  try {
    const raw = await MediaLibrary.commitPendingImport(
      current.pendingId,
      targetCategoryId,
      targetCategoryName,
    );
    importCategoryPromptSignal.set(null);
    const outcome = parseOutcome(raw);
    if (outcome.status === "cancelled") return;
    const s = strings(langSignal());
    if (outcome.status === "error") {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0] ?? "Unknown error"));
      return;
    }
    const added = outcome.imported + outcome.updated;
    await refreshMediaLibrary(
      outcome.categoryId
        ? { jumpToCategoryId: outcome.categoryId }
        : { jumpToUncategorized: added > 0 },
    );
    showImportDoneToast(outcome, outcome.categoryId ? null : s.defaultCategory);
  } catch (e) {
    importCategoryPromptSignal.set(null);
    showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
  } finally {
    importBusySignal.set(false);
  }
}

let checkingSharedImages = false;

/** Polls Android's Share Receive inbox for images shared from external apps and opens the
 *  category selection dialog (defaulting to 默认分类) so the user can save single or multiple images. */
export async function checkPendingSharedImages(): Promise<void> {
  if (checkingSharedImages || importBusySignal() || importCategoryPromptSignal() !== null) return;
  checkingSharedImages = true;
  try {
    const raw = await MediaLibrary.takeSharedImagesPending();
    const picked = parsePickPending(raw);
    if (picked.status !== "picked" || !picked.pendingId) return;
    importCategoryPromptSignal.set({
      pendingId: picked.pendingId,
      kind: "images",
      count: Math.max(1, picked.count ?? 1),
      folderName: "",
      selectedChoice: IMPORT_CATEGORY_DEFAULT_CHOICE,
      folderMatchesExisting: false,
      submitting: false,
    });
  } catch {
    // Ignore in headless/non-Android runtimes where the native hook is absent.
  } finally {
    checkingSharedImages = false;
  }
}

/** Archive import (`.zip`, `.7z`, `.rar`) -> prompts password dialog if encrypted, then imports into archive-named or target category. */
export async function runImportArchive(target?: ImportTargetCategory): Promise<void> {
  if (importBusySignal()) return;
  importBusySignal.set(true);
  try {
    const raw = target
      ? await MediaLibrary.pickAndImportArchiveTo(target.id)
      : await MediaLibrary.pickAndImportArchive();
    const outcome = parseOutcome(raw);
    if (outcome.status === "cancelled") return;
    if (outcome.status === "password_required" && outcome.pendingId) {
      archivePasswordPromptSignal.set({
        pendingId: outcome.pendingId,
        archiveName: outcome.archiveName ?? "archive",
        password: "",
        errorText: null,
        submitting: false,
      });
      return;
    }
    const s = strings(langSignal());
    if (outcome.status === "error") {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0] ?? "Unknown error"));
      return;
    }
    await refreshMediaLibrary(
      target
        ? undefined
        : { jumpToCategoryId: outcome.categoryId },
    );
    showImportDoneToast(outcome, target ? null : outcome.archiveName);
  } catch (e) {
    showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
  } finally {
    importBusySignal.set(false);
  }
}

export function setArchivePasswordDraft(password: string): void {
  const current = archivePasswordPromptSignal();
  if (!current) return;
  archivePasswordPromptSignal.set({
    ...current,
    password,
    errorText: null,
  });
}

export function cancelArchivePassword(): void {
  const current = archivePasswordPromptSignal();
  archivePasswordPromptSignal.set(null);
  if (current?.pendingId) {
    void MediaLibrary.cancelPendingArchive(current.pendingId).catch(() => {});
  }
}

export async function submitArchivePassword(): Promise<void> {
  const current = archivePasswordPromptSignal();
  if (!current || current.submitting) return;
  const trimmedPassword = current.password;
  if (!trimmedPassword) {
    archivePasswordPromptSignal.set({
      ...current,
      errorText: langSignal() === "zh" ? "请输入压缩包密码" : "Please enter the archive password",
    });
    return;
  }

  archivePasswordPromptSignal.set({
    ...current,
    submitting: true,
    errorText: null,
  });
  importBusySignal.set(true);
  try {
    const raw = await MediaLibrary.importPendingArchive(current.pendingId, trimmedPassword);
    const outcome = parseOutcome(raw);
    if (outcome.status === "wrong_password" || outcome.status === "password_required") {
      archivePasswordPromptSignal.set({
        ...current,
        password: trimmedPassword,
        submitting: false,
        errorText:
          outcome.errors[0]
          ?? (langSignal() === "zh" ? "密码错误，请重新输入" : "Incorrect password, please try again"),
      });
      return;
    }

    archivePasswordPromptSignal.set(null);
    const s = strings(langSignal());
    if (outcome.status === "error") {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0] ?? "Unknown error"));
      return;
    }

    await refreshMediaLibrary(
      categoryDetailSignal() !== null
        ? undefined
        : { jumpToCategoryId: outcome.categoryId },
    );
    showImportDoneToast(outcome, categoryDetailSignal() !== null ? null : current.archiveName);
  } catch (e) {
    archivePasswordPromptSignal.set(null);
    showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
  } finally {
    importBusySignal.set(false);
  }
}

/** Opens the native folder picker for the floating-window single-slot save directory. */
export async function pickSlotFolder(): Promise<string | null> {
  try {
    const picked = await MediaLibrary.pickSlotFolder();
    const trimmed = typeof picked === "string" ? picked.trim() : "";
    return trimmed.length > 0 ? trimmed : null;
  } catch (e) {
    showImportToast("error", strings(langSignal()).slotPickFailedPrefix(String(e)));
    return null;
  }
}

/** Maps an ordered list of sticker IDs to their current `photos[]` indices (preserving order). */
export function resolveStickerIndicesByIds(ids: readonly string[]): number[] {
  if (ids.length === 0 || photos.length === 0) return [];
  const indexById = new Map<string, number>();
  for (let i = 0; i < photos.length; i++) {
    const meta = importedMetaForRecord(i);
    if (meta) indexById.set(meta.id, i);
  }
  const out: number[] = [];
  for (const id of ids) {
    const idx = indexById.get(id);
    if (idx !== undefined) out.push(idx);
  }
  return out;
}

/**
 * Records a sticker fill usage in the Recent list (max 30, evicting oldest).
 * - When `deferUiRefresh` is true (floating overlay is open), writes to SQLite silently so
 *   the Recent grid does NOT reorder while the user is actively picking stickers; the UI
 *   refreshes once `flushDeferredRecentUpdates()` runs when the floating window closes.
 * - When `deferUiRefresh` is false (main app), updates immediately.
 */
export async function recordStickerFilled(
  photoIndex: number,
  deferUiRefresh: boolean,
): Promise<void> {
  const meta = importedMetaForRecord(photoIndex);
  if (!meta) return;
  const shouldDefer = deferUiRefresh && overlayOpenForRecent;
  if (shouldDefer) {
    pendingRecentOverlayFlush = true;
  }
  const writeTask = (async () => {
    try {
      const raw = await MediaLibrary.recordRecentUsage(meta.id, !shouldDefer);
      if (!shouldDefer) {
        const parsed = raw ? (JSON.parse(raw) as { recentIds?: string[] }) : null;
        if (Array.isArray(parsed?.recentIds)) {
          recentStickerIdsSignal.set(parsed.recentIds.slice(0, 30));
        }
        await refreshMediaLibrary();
      }
    } catch {
      // Ignore in test environments without native MediaLibrary.
    }
  })();
  if (shouldDefer) {
    pendingRecentWrites.add(writeTask);
    void writeTask.finally(() => {
      pendingRecentWrites.delete(writeTask);
      if (!overlayOpenForRecent && pendingRecentOverlayFlush) {
        void flushDeferredRecentUpdates();
      }
    });
  }
  await writeTask;
}

/** Flushes any deferred Recent updates after the floating overlay closes. */
export async function flushDeferredRecentUpdates(): Promise<void> {
  if (pendingRecentWrites.size > 0) {
    await Promise.allSettled([...pendingRecentWrites]);
  }
  if (!pendingRecentOverlayFlush) return;
  pendingRecentOverlayFlush = false;
  try {
    await MediaLibrary.flushLibraryChanged();
  } catch {
    // Ignore if unavailable.
  }
  await refreshMediaLibrary();
}

/** Saves (or refreshes mtime of) the tapped sticker into `<folderPath>/slot/` as a single-image slot. */
export async function saveStickerToSlot(
  photoIndex: number,
  folderPath: string,
  format?: string,
  options?: { deferRecentRefresh?: boolean },
): Promise<{ kind: "success" | "error"; message: string } | null> {
  const folder = folderPath.trim();
  if (!folder) return null;
  const meta = importedMetaForRecord(photoIndex);
  if (!meta) return null;
  const normalizedFormat = (format ?? "").trim().toLowerCase();
  // Reuse the pre-generated companion GIF when targeting GIF to avoid redundant re-encoding.
  const sourcePath = (
    normalizedFormat === "gif" && meta.gifPath
      ? meta.gifPath
      : meta.originalPath || meta.gifPath || ""
  ).trim();
  if (!sourcePath) return null;
  const stickerKey = meta.sha256 || meta.id;
  try {
    const raw = await MediaLibrary.saveToSlot(folder, sourcePath, stickerKey, format ?? null);
    const parsed = raw ? (JSON.parse(raw) as { status?: string }) : null;
    // Only record recent usage when a sticker is actually filled into the slot.
    void recordStickerFilled(photoIndex, Boolean(options?.deferRecentRefresh));
    const s = strings(langSignal());
    return {
      kind: "success",
      message: parsed?.status === "touched" ? s.slotTouchedToast : s.slotSavedToast,
    };
  } catch (e) {
    return {
      kind: "error",
      message: strings(langSignal()).slotSaveFailedPrefix(String(e)),
    };
  }
}

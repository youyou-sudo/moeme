// Frontend media library store bridging the Rust `MediaLibrary` native module to
// reactive category albums, 4-tier WebP wall sources, and the encrypted archive password dialog.

import { signal } from "nsh";
import { MediaLibrary } from "moemo-overlay";
import { COUNT, DAY_SIZE } from "../grid/constants";
import { engine, langSignal } from "../grid/engine";
import {
  applyImportedWallEntries,
  loadPhotos,
  photos,
  thumbS,
  type ImportedStickerInput,
} from "../grid/photos";
import { en, strings, zh } from "../i18n";
import {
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
  categoryId: string | null;
  isFavorite: boolean;
  createdAt: number;
}

export interface LibrarySnapshot {
  revision: number;
  categories: CategoryDto[];
  stickers: StickerDto[];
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

export interface ImportToast {
  kind: "success" | "info" | "error";
  message: string;
}

export interface ArchivePasswordPrompt {
  pendingId: string;
  archiveName: string;
  password: string;
  errorText: string | null;
  submitting: boolean;
}

export const importBusySignal = signal<boolean>(false);
export const importToastSignal = signal<ImportToast | null>(null);
export const archivePasswordPromptSignal = signal<ArchivePasswordPrompt | null>(null);
export const libraryRevisionSignal = signal<number>(0);

let toastTimer: ReturnType<typeof setTimeout> | null = null;
let hydratedOnce = false;
let initInFlight: Promise<void> | null = null;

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
    categoriesSignal.set(BUNDLED_CATEGORIES);
    if (photos.length !== COUNT) {
      applyImportedWallEntries([]);
      engine.syncWallCount(COUNT);
    }
    return;
  }

  const uncategorized: StickerDto[] = [];
  const byCat = new Map<string, StickerDto[]>();
  const knownCatIds = new Set(snap.categories.map((c) => c.id));

  for (const st of snap.stickers) {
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
      thumbSrc: cat.thumbWebpS ?? list[0]?.webpS ?? thumbS[0],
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
  for (const b of BUNDLED_CATEGORIES) {
    const shiftedStart = importedOffset + b.dayIndex * DAY_SIZE;
    nextCategories.push({
      ...b,
      startIndex: shiftedStart,
      dayIndex: Math.floor(shiftedStart / DAY_SIZE),
    });
  }

  const totalWall = applyImportedWallEntries(orderedImported);
  importedTotalCountSignal.set(importedOffset);
  categoriesSignal.set(nextCategories);

  // Keep any open CategoryDetailPage slice aligned with the updated wall indices.
  const openDetail = categoryDetailSignal();
  if (openDetail) {
    if (openDetail.id === "all") {
      categoryDetailSignal.set({ ...openDetail, startIndex: 0, count: totalWall });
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

/** Multi-file image import (`png`, `jpg`, `jpeg`, `jpge`, `gif`, `webm`, `webp`, `avif`) -> Uncategorized. */
export async function runImportImages(): Promise<void> {
  if (importBusySignal()) return;
  importBusySignal.set(true);
  try {
    const raw = await MediaLibrary.importImages();
    const outcome = parseOutcome(raw);
    if (outcome.status === "cancelled") return;
    const s = strings(langSignal());
    if (outcome.status === "error") {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0] ?? "Unknown error"));
      return;
    }
    const added = outcome.imported + outcome.updated;
    await refreshMediaLibrary({ jumpToUncategorized: added > 0 });
    if (added > 0) {
      showImportToast("success", s.importDoneUncategorized(added));
    } else if (outcome.errors.length > 0) {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0]));
    } else {
      showImportToast("info", s.importNoNewItems(outcome.skipped));
    }
  } catch (e) {
    showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
  } finally {
    importBusySignal.set(false);
  }
}

/** Folder batch import -> finds or creates category named after the folder. */
export async function runImportFolder(): Promise<void> {
  if (importBusySignal()) return;
  importBusySignal.set(true);
  try {
    const raw = await MediaLibrary.importFolder();
    const outcome = parseOutcome(raw);
    if (outcome.status === "cancelled") return;
    const s = strings(langSignal());
    if (outcome.status === "error") {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0] ?? "Unknown error"));
      return;
    }
    const added = outcome.imported + outcome.updated;
    await refreshMediaLibrary({ jumpToCategoryId: outcome.categoryId });
    if (added > 0) {
      showImportToast(
        "success",
        s.importDoneCategory(added, outcome.categoryName ?? s.uncategorizedAlbum),
      );
    } else if (outcome.errors.length > 0) {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0]));
    } else {
      showImportToast("info", s.importNoNewItems(outcome.skipped));
    }
  } catch (e) {
    showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
  } finally {
    importBusySignal.set(false);
  }
}

/** Archive import (`.zip`, `.7z`, `.rar`) -> prompts password dialog if encrypted, then imports into archive-named category. */
export async function runImportArchive(): Promise<void> {
  if (importBusySignal()) return;
  importBusySignal.set(true);
  try {
    const raw = await MediaLibrary.pickAndImportArchive();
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
    const added = outcome.imported + outcome.updated;
    await refreshMediaLibrary({ jumpToCategoryId: outcome.categoryId });
    if (added > 0) {
      showImportToast(
        "success",
        s.importDoneCategory(added, outcome.categoryName ?? outcome.archiveName ?? ""),
      );
    } else if (outcome.errors.length > 0) {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0]));
    } else {
      showImportToast("info", s.importNoNewItems(outcome.skipped));
    }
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

    const added = outcome.imported + outcome.updated;
    await refreshMediaLibrary({ jumpToCategoryId: outcome.categoryId });
    if (added > 0) {
      showImportToast(
        "success",
        s.importDoneCategory(added, outcome.categoryName ?? current.archiveName),
      );
    } else if (outcome.errors.length > 0) {
      showImportToast("error", s.importFailedPrefix(outcome.errors[0]));
    } else {
      showImportToast("info", s.importNoNewItems(outcome.skipped));
    }
  } catch (e) {
    archivePasswordPromptSignal.set(null);
    showImportToast("error", strings(langSignal()).importFailedPrefix(String(e)));
  } finally {
    importBusySignal.set(false);
  }
}

// Typed floating ball & overlay window controller backed by `moemo-overlay` (Android JNI)
// and NSH cross-platform `Storage` persistence.

import { Storage, platform, signal } from "nsh";
import { MediaLibrary, Overlay } from "moemo-overlay";

export const FLOATING_SIZE_MIN = 44;
export const FLOATING_SIZE_MAX = 96;
export const FLOATING_SIZE_DEFAULT = 56;

export const FLOATING_RADIUS_MIN = 0;
export const FLOATING_RADIUS_MAX = 100;
export const FLOATING_RADIUS_DEFAULT = 100;

const KEY_SIZE = "floating_size";
const KEY_RADIUS = "floating_radius";
const KEY_ICON = "floating_icon";

export const floatingSizeSignal = signal<number>(FLOATING_SIZE_DEFAULT);
export const floatingRadiusSignal = signal<number>(FLOATING_RADIUS_DEFAULT);
export const floatingIconSignal = signal<string>("");
export const floatingRunningSignal = signal<boolean>(false);

let initStarted = false;

export function clampFloatingSize(value: number): number {
  if (!Number.isFinite(value)) return FLOATING_SIZE_DEFAULT;
  return Math.round(Math.min(FLOATING_SIZE_MAX, Math.max(FLOATING_SIZE_MIN, value)));
}

export function clampFloatingRadius(value: number): number {
  if (!Number.isFinite(value)) return FLOATING_RADIUS_DEFAULT;
  return Math.round(Math.min(FLOATING_RADIUS_MAX, Math.max(FLOATING_RADIUS_MIN, value)));
}

/** Corner radius in dp matching `BallView.kt`: `(sizeDp / 2) * (radiusPct / 100)`. */
export function floatingRadiusInDp(sizeDp: number, radiusPct: number): number {
  return Math.round((sizeDp / 2) * (radiusPct / 100));
}

async function pushFloatingConfig(size: number, radius: number, icon: string): Promise<void> {
  try {
    await Overlay.configure(size, radius, icon);
  } catch {
    // Non-Android or headless environments without native service ignore configure.
  }
}

/** Load persisted floating ball settings once and sync with any running Android service. */
export async function initFloatingSettings(): Promise<void> {
  if (initStarted) return;
  initStarted = true;

  let hasStored = false;
  try {
    const [rawSize, rawRadius, rawIcon] = await Promise.all([
      Storage.getItem(KEY_SIZE),
      Storage.getItem(KEY_RADIUS),
      Storage.getItem(KEY_ICON),
    ]);
    if (rawSize !== null) {
      hasStored = true;
      floatingSizeSignal.set(clampFloatingSize(Number(rawSize)));
    }
    if (rawRadius !== null) {
      hasStored = true;
      floatingRadiusSignal.set(clampFloatingRadius(Number(rawRadius)));
    }
    if (rawIcon !== null) {
      hasStored = true;
      floatingIconSignal.set(rawIcon);
    }
  } catch {
    // Keep defaults if storage is unavailable.
  }

  Storage.on("change", (event) => {
    if (event.key === KEY_SIZE && event.value !== null && event.value !== undefined) {
      floatingSizeSignal.set(clampFloatingSize(Number(event.value)));
    } else if (event.key === KEY_RADIUS && event.value !== null && event.value !== undefined) {
      floatingRadiusSignal.set(clampFloatingRadius(Number(event.value)));
    } else if (event.key === KEY_ICON) {
      floatingIconSignal.set(event.value ?? "");
    }
  });

  await refreshFloatingRunning();
  if (platform.os === "android" && hasStored) {
    await pushFloatingConfig(
      floatingSizeSignal(),
      floatingRadiusSignal(),
      floatingIconSignal(),
    );
  }
}

/** Query whether the Android floating ball foreground service is active. */
export async function refreshFloatingRunning(): Promise<boolean> {
  try {
    const running = await Overlay.running();
    floatingRunningSignal.set(running);
    return running;
  } catch {
    floatingRunningSignal.set(false);
    return false;
  }
}

/** Live non-persisting preview while dragging size or corner radius sliders. */
export async function previewFloating(size: number, radius: number): Promise<boolean> {
  try {
    return await Overlay.preview(clampFloatingSize(size), clampFloatingRadius(radius));
  } catch {
    return false;
  }
}

/** Persist floating ball diameter (44–96 dp) to SQLite and update the Android overlay service. */
export async function saveFloatingSize(size: number): Promise<number> {
  const next = clampFloatingSize(size);
  floatingSizeSignal.set(next);
  try {
    await Overlay.settingsSet(KEY_SIZE, String(next));
  } catch {
    // Ignore SQLite errors in headless environments.
  }
  try {
    await Storage.setItem(KEY_SIZE, String(next));
  } catch {
    // Ignore storage quota errors.
  }
  await pushFloatingConfig(next, floatingRadiusSignal(), floatingIconSignal());
  return next;
}

/** Persist floating ball corner radius (0–100%) to SQLite and update the Android overlay service. */
export async function saveFloatingRadius(radius: number): Promise<number> {
  const next = clampFloatingRadius(radius);
  floatingRadiusSignal.set(next);
  try {
    await Overlay.settingsSet(KEY_RADIUS, String(next));
  } catch {
    // Ignore SQLite errors in headless environments.
  }
  try {
    await Storage.setItem(KEY_RADIUS, String(next));
  } catch {
    // Ignore storage quota errors.
  }
  await pushFloatingConfig(floatingSizeSignal(), next, floatingIconSignal());
  return next;
}

/** Persist custom floating ball icon path (`""` for default) to SQLite and update the Android overlay service. */
export async function saveFloatingIcon(iconPath: string): Promise<string> {
  const next = iconPath.trim();
  floatingIconSignal.set(next);
  try {
    await Overlay.settingsSet(KEY_ICON, next);
  } catch {
    // Ignore SQLite errors in headless environments.
  }
  try {
    await Storage.setItem(KEY_ICON, next);
  } catch {
    // Ignore storage quota errors.
  }
  await pushFloatingConfig(floatingSizeSignal(), floatingRadiusSignal(), next);
  return next;
}

/** Opens the system image picker, saves the chosen image into `<dataDir>`, and updates the floating ball. */
export async function pickFloatingIcon(): Promise<string | null> {
  const picked = await MediaLibrary.pickFloatingIcon();
  const trimmed = typeof picked === "string" ? picked.trim() : "";
  if (!trimmed) return null;
  await saveFloatingIcon(trimmed);
  return trimmed;
}

/** Resets the floating ball icon back to the built-in default emblem and removes cached custom icon files. */
export async function resetFloatingIcon(): Promise<void> {
  await saveFloatingIcon("");
  try {
    await MediaLibrary.clearFloatingIcon();
  } catch {
    // Ignore cleanup errors in headless environments.
  }
}

/** Check Android `SYSTEM_ALERT_WINDOW` permission. */
export async function canDrawFloatingOverlay(): Promise<boolean> {
  return Overlay.canDraw();
}

/** Open Android's "Display over other apps" permission screen. */
export async function requestFloatingPermission(): Promise<boolean> {
  return Overlay.requestPermission();
}

/** Start the Android floating ball service and apply current size & corner radius. */
export async function startFloatingOverlay(): Promise<boolean> {
  const started = await Overlay.start();
  if (started) {
    await pushFloatingConfig(
      floatingSizeSignal(),
      floatingRadiusSignal(),
      floatingIconSignal(),
    );
  }
  floatingRunningSignal.set(started);
  return started;
}

/** Stop the Android floating ball service. */
export async function stopFloatingOverlay(): Promise<boolean> {
  const stopped = await Overlay.stop();
  floatingRunningSignal.set(false);
  return stopped;
}

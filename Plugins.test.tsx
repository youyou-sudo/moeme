// Tests for the Plugins bottom tab, installed plugin management, GifNom-inspired
// X / Twitter media downloader sub-page, URL recognition, and Share Intent routing.

import { expect, open, test } from "nsh/test";
import {
  installPlugin,
  matchSharedTextPlugin,
  routeSharedTextToPlugin,
  setPluginEnabled,
} from "./src/plugins/store";
import { X_MEDIA_DOWNLOADER_ID } from "./src/plugins/xMediaDownloader";
import { extractXStatusUrl, uint8ArrayToBase64 } from "./src/plugins/xMediaDownloader/parser";
import {
  activeTabSignal,
  closePluginSubPage,
  pluginSubPageSignal,
} from "./src/ui/state";

const SCHEME = "https:" + "//";
const X_HOST = ["x", "com"].join(".");
const MOBILE_TWITTER_HOST = ["mobile", "twitter", "com"].join(".");
const TCO_HOST = ["t", "co"].join(".");
const OTHER_HOST = ["example", "org"].join(".");

test("extracts X / Twitter status and short URLs from links and share text", () => {
  const fromX = extractXStatusUrl(`${SCHEME}${X_HOST}/moemo_dev/status/1890123456789012345?s=20`);
  expect(fromX?.kind).toBe("status");
  if (fromX?.kind === "status") {
    expect(fromX.screenName).toBe("moemo_dev");
    expect(fromX.tweetId).toBe("1890123456789012345");
  }

  const fromSharedText = extractXStatusUrl(
    `快看这个动图 ${SCHEME}${MOBILE_TWITTER_HOST}/cat_gifs/status/1234567890123456789！`,
  );
  expect(fromSharedText?.kind).toBe("status");
  if (fromSharedText?.kind === "status") {
    expect(fromSharedText.screenName).toBe("cat_gifs");
    expect(fromSharedText.tweetId).toBe("1234567890123456789");
  }

  const fromShort = extractXStatusUrl(`${SCHEME}${TCO_HOST}/AbCdEf1234`);
  expect(fromShort?.kind).toBe("short");

  const nonX = extractXStatusUrl(`${SCHEME}${OTHER_HOST}/posts/12345`);
  expect(nonX).toBeNull();
});

test("encodes Uint8Array bytes to Base64 accurately", () => {
  expect(uint8ArrayToBase64(new Uint8Array([]))).toBe("");
  expect(uint8ArrayToBase64(new Uint8Array([77]))).toBe("TQ==");
  expect(uint8ArrayToBase64(new Uint8Array([77, 111]))).toBe("TW8=");
  expect(uint8ArrayToBase64(new Uint8Array([77, 111, 101]))).toBe("TW9l");
  const bytes = new Uint8Array([77, 111, 101, 109, 111]); // "Moemo"
  expect(uint8ArrayToBase64(bytes)).toBe("TW9lbW8=");
});

test("routes shared X / Twitter links to the plugin sub-page and respects enable state", () => {
  installPlugin(X_MEDIA_DOWNLOADER_ID);
  activeTabSignal.set("home");
  closePluginSubPage();

  const nonMatch = routeSharedTextToPlugin(`${SCHEME}${OTHER_HOST}/hello`);
  expect(nonMatch).toBe(false);
  expect(activeTabSignal()).toBe("home");
  expect(pluginSubPageSignal()).toBeNull();

  const shareText = `Look at this! ${SCHEME}${X_HOST}/pixel_art/status/1900000000000000001?s=46`;
  const matchedObj = matchSharedTextPlugin(shareText);
  expect(matchedObj?.plugin.id).toBe(X_MEDIA_DOWNLOADER_ID);
  expect(matchedObj?.matchedUrl).toBe(`${SCHEME}${X_HOST}/pixel_art/status/1900000000000000001`);

  const matched = routeSharedTextToPlugin(shareText);
  expect(matched).toBe(true);
  expect(activeTabSignal()).toBe("plugins");
  const sub = pluginSubPageSignal();
  expect(sub?.pluginId).toBe(X_MEDIA_DOWNLOADER_ID);
  expect(sub?.payload?.source).toBe("share");
  expect(sub?.payload?.autoScan).toBe(true);
  expect(sub?.payload?.matchedUrl).toBe(`${SCHEME}${X_HOST}/pixel_art/status/1900000000000000001`);

  // Disabling the plugin stops share interception
  setPluginEnabled(X_MEDIA_DOWNLOADER_ID, false);
  activeTabSignal.set("home");
  closePluginSubPage();
  expect(routeSharedTextToPlugin(shareText)).toBe(false);
  expect(activeTabSignal()).toBe("home");

  // Restore default state
  setPluginEnabled(X_MEDIA_DOWNLOADER_ID, true);
});

test("Plugins tab lists installed plugins and opens X / Twitter media downloader sub-page", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("id:nav-plugins");
  expect(app.texts()).toContain("插件");

  await app.press("id:nav-plugins");
  await app.waitFor("id:plugin-card-x-media-downloader");
  expect(app.texts()).toContain("X / 推特媒体下载");

  await app.press("id:plugin-open-btn-x-media-downloader");
  await app.waitFor("id:plugin-x-media-downloader");
  expect(app.shows("id:xdl-url-input")).toBe(true);
  expect(app.shows("id:xdl-paste-btn")).toBe(true);
  expect(app.shows("id:xdl-scan-btn")).toBe(true);

  await app.press("id:xdl-back");
  await app.waitFor("id:plugins-root");
});

test("sizes GIF preview ImageBox to decoded pixel bounds and scales via transform", async () => {
  const { computeGifPreviewImageStyle } = await import(
    "./src/plugins/xMediaDownloader/XMediaDownloaderPage"
  );
  const style = computeGifPreviewImageStyle({ width: 360, height: 200 }, 360, 220, 3);
  expect(style.position).toBe("absolute");
  expect(style.width).toBeCloseTo(120, 3);
  expect(style.height).toBeCloseTo(200 / 3, 3);
  expect(style.transformOrigin).toBe("0 0");
  expect(style.transform).toEqual([
    { translateX: 0 },
    { translateY: 10 },
    { scaleX: 3 },
    { scaleY: 3 },
  ]);

  const fallback = computeGifPreviewImageStyle(undefined, 360, 220, 3);
  expect(fallback.width).toBe("100%");
  expect(fallback.height).toBe("100%");
});

test("openImportCategoryPicker opens shared category modal and forwards chosen category", async () => {
  const {
    cancelImportCategoryPrompt,
    confirmImportCategoryPrompt,
    IMPORT_CATEGORY_CUSTOM_NEW_CHOICE,
    IMPORT_CATEGORY_DEFAULT_CHOICE,
    importCategoryPromptSignal,
    openImportCategoryPicker,
    selectImportCategoryChoice,
    setImportCustomCategoryName,
  } = await import("./src/library/store");

  importCategoryPromptSignal.set(null);

  let confirmed: { id: string; name: string } | null = null;
  const opened = openImportCategoryPicker({
    count: 3,
    onConfirm: async (targetCategoryId, targetCategoryName) => {
      confirmed = { id: targetCategoryId, name: targetCategoryName };
    },
  });
  expect(opened).toBe(true);
  expect(importCategoryPromptSignal()?.count).toBe(3);
  expect(importCategoryPromptSignal()?.selectedChoice).toBe(IMPORT_CATEGORY_DEFAULT_CHOICE);

  selectImportCategoryChoice("cat_memes");
  await confirmImportCategoryPrompt();
  expect(importCategoryPromptSignal()).toBeNull();
  expect(confirmed).toEqual({ id: "cat_memes", name: "" });

  // Creating and selecting a brand-new category forwards empty id + trimmed name
  confirmed = null;
  openImportCategoryPicker({
    count: 2,
    onConfirm: async (targetCategoryId, targetCategoryName) => {
      confirmed = { id: targetCategoryId, name: targetCategoryName };
    },
  });
  selectImportCategoryChoice(IMPORT_CATEGORY_CUSTOM_NEW_CHOICE);
  setImportCustomCategoryName("  小猫表情  ");
  await confirmImportCategoryPrompt();
  expect(importCategoryPromptSignal()).toBeNull();
  expect(confirmed).toEqual({ id: "", name: "小猫表情" });

  let cancelled = false;
  openImportCategoryPicker({
    count: 1,
    onConfirm: async () => {},
    onCancel: () => {
      cancelled = true;
    },
  });
  cancelImportCategoryPrompt();
  expect(importCategoryPromptSignal()).toBeNull();
  expect(cancelled).toBe(true);
});

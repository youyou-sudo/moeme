// End-to-end UI tests for Home FAB import menu (导入图片 / 导入文件夹 / 导入压缩包),
// Uncategorized & dynamic folder/archive category creation, multi-tier WebP + GIF companion metadata,
// and the Material 3 password dialog for encrypted ZIP / 7z / RAR archives.

import { expect, open, test } from "nsh/test";
import { engine } from "./src/grid/engine";

interface MockSticker {
  id: string;
  title: string;
  originalFilename: string;
  originalPath: string;
  gifPath: string | null;
  webpL: string;
  webpM: string;
  webpS: string;
  webpXs: string;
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

interface MockCategory {
  id: string;
  name: string;
  sortOrder: number;
  count: number;
  thumbWebpS: string | null;
  createdAt: number;
}

function makeSticker(
  idx: number,
  title: string,
  ext: string,
  isAnimated: boolean,
  categoryId: string | null,
): MockSticker {
  const needsGifCompanion = isAnimated && (ext === "webm" || ext === "webp" || ext === "avif");
  return {
    id: `st_mock_${idx}`,
    title,
    originalFilename: `${title}.${ext}`,
    originalPath: `/mock/media/originals/${title}.${ext}`,
    gifPath: needsGifCompanion
      ? `/mock/media/gifs/${title}.gif`
      : ext === "gif" && isAnimated
        ? `/mock/media/originals/${title}.gif`
        : null,
    webpL: `/mock/media/webp_l/${title}.webp`,
    webpM: `/mock/media/webp_m/${title}.webp`,
    webpS: `/mock/media/webp_s/${title}.webp`,
    webpXs: `/mock/media/webp_xs/${title}.webp`,
    mimeType: ext === "webm" ? "video/webm" : `image/${ext === "jpge" ? "jpeg" : ext}`,
    fileExt: ext === "jpge" ? "jpg" : ext,
    fileSize: 12345,
    width: 512,
    height: 512,
    isAnimated,
    frameCount: isAnimated ? 24 : 1,
    durationMs: isAnimated ? 960 : 0,
    categoryId,
    isFavorite: false,
    createdAt: 1700000000000 + idx,
  };
}

test("导入图片 batch-imports png/jpge/gif/webm/webp/avif into 未分类 and shows WebP + GIF badges in viewer", async () => {
  let revision = 1;
  const categories: MockCategory[] = [];
  const stickers: MockSticker[] = [];

  const app = await open("./App.tsx", {
    modules: {
      "moemo-overlay": {
        "MediaLibrary.snapshot": () =>
          JSON.stringify({ revision, categories, stickers }),
        "MediaLibrary.importImages": () => {
          revision += 1;
          stickers.unshift(
            makeSticker(1, "dance_cat", "webm", true, null),
            makeSticker(2, "wink_fox", "webp", true, null),
            makeSticker(3, "spin_star", "avif", true, null),
            makeSticker(4, "wave_dog", "gif", true, null),
            makeSticker(5, "smile_photo", "jpge", false, null),
            makeSticker(6, "cute_badge", "png", false, null),
          );
          return JSON.stringify({
            status: "ok",
            imported: 6,
            updated: 0,
            skipped: 0,
            errors: [],
            categoryId: null,
            categoryName: null,
            pendingId: null,
            archiveName: null,
          });
        },
      },
    },
  });

  await app.waitFor("id:moemo-fab");
  await app.press("label:添加表情");
  await app.waitFor("id:fab-menu-import-images");
  await app.press("id:fab-menu-import-images");

  await app.waitFor("id:strip-cat-uncategorized");
  expect(app.texts()).toContain("已导入 6 张到「未分类」");
  expect(app.texts()).toContain("未分类");
  expect(app.viewStyle("id:strip-cat-uncategorized")?.borderWidths?.[0]).toBe(3);

  // Verify PhotoViewer displays converted multi-tier WebP & Original WEBM + GIF badges on imported animated WebM
  engine.openViewer(0);
  await app.waitFor("id:viewer-media-badges");
  expect(app.texts()).toContain("dance_cat");
  expect(app.texts()).toContain("多分辨率 WebP");
  expect(app.texts()).toContain("原片 WEBM + GIF");
  expect(app.shows("id:viewer-gif-companion-badge")).toBe(true);
  engine.closeViewer();
  await app.waitFor("id:viewer-media-badges", { state: "gone" });

  // Verify Categories page reflects 未分类 (6 张) and updated total (870 张)
  await app.press("id:nav-categories");
  await app.waitFor("id:categories-appbar");
  expect(app.shows("id:cat-album-uncategorized")).toBe(true);
  expect(app.texts()).toContain("未分类");
  expect(app.texts()).toContain("6 张");
  expect(app.texts()).toContain("870 张");
});

test("导入文件夹 auto-creates category named after folder and places imported stickers into it", async () => {
  let revision = 1;
  const categories: MockCategory[] = [];
  const stickers: MockSticker[] = [];

  const app = await open("./App.tsx", {
    modules: {
      "moemo-overlay": {
        "MediaLibrary.snapshot": () =>
          JSON.stringify({ revision, categories, stickers }),
        "MediaLibrary.importFolder": () => {
          revision += 1;
          const catId = "cat_neko_pack";
          categories.push({
            id: catId,
            name: "猫猫表情包",
            sortOrder: 0,
            count: 3,
            thumbWebpS: "/mock/media/webp_s/neko_1.webp",
            createdAt: 1700000000100,
          });
          stickers.unshift(
            makeSticker(11, "neko_1", "png", false, catId),
            makeSticker(12, "neko_2", "webp", true, catId),
            makeSticker(13, "neko_3", "avif", true, catId),
          );
          return JSON.stringify({
            status: "ok",
            imported: 3,
            updated: 0,
            skipped: 0,
            errors: [],
            categoryId: catId,
            categoryName: "猫猫表情包",
            pendingId: null,
            archiveName: null,
          });
        },
      },
    },
  });

  await app.waitFor("id:moemo-fab");
  await app.press("label:添加表情");
  await app.waitFor("id:fab-menu-import-folder");
  await app.press("id:fab-menu-import-folder");

  await app.waitFor("id:strip-cat-cat_neko_pack");
  expect(app.texts()).toContain("已导入 3 张到分类「猫猫表情包」");
  expect(app.texts()).toContain("猫猫表情包");

  // Open Categories tab -> tap 猫猫表情包 -> opens CategoryDetailPage with 3 张
  await app.press("id:nav-categories");
  await app.waitFor("id:cat-album-cat_neko_pack");
  await app.press("id:cat-album-cat_neko_pack");
  await app.waitFor("id:category-detail-appbar");
  expect(app.texts()).toContain("猫猫表情包");
  expect(app.texts()).toContain("3 张");
});

test("导入压缩包 prompts M3 password dialog for encrypted archive, validates wrong password, and unlocks into archive category", async () => {
  let revision = 1;
  const categories: MockCategory[] = [];
  const stickers: MockSticker[] = [];
  const receivedPasswords: string[] = [];

  const app = await open("./App.tsx", {
    modules: {
      "moemo-overlay": {
        "MediaLibrary.snapshot": () =>
          JSON.stringify({ revision, categories, stickers }),
        "MediaLibrary.pickAndImportArchive": () =>
          JSON.stringify({
            status: "password_required",
            imported: 0,
            updated: 0,
            skipped: 0,
            errors: [],
            categoryId: null,
            categoryName: null,
            pendingId: "arch_encrypted_7z",
            archiveName: "柴犬特典包",
          }),
        "MediaLibrary.importPendingArchive": (pendingId: string, password: string) => {
          receivedPasswords.push(`${pendingId}:${password}`);
          if (password !== "moemo2026") {
            return JSON.stringify({
              status: "wrong_password",
              imported: 0,
              updated: 0,
              skipped: 0,
              errors: ["密码错误，请重新输入"],
              categoryId: null,
              categoryName: null,
              pendingId,
              archiveName: "柴犬特典包",
            });
          }
          revision += 1;
          const catId = "cat_shiba_7z";
          categories.push({
            id: catId,
            name: "柴犬特典包",
            sortOrder: 0,
            count: 2,
            thumbWebpS: "/mock/media/webp_s/shiba_1.webp",
            createdAt: 1700000000200,
          });
          stickers.unshift(
            makeSticker(21, "shiba_1", "webp", true, catId),
            makeSticker(22, "shiba_2", "png", false, catId),
          );
          return JSON.stringify({
            status: "ok",
            imported: 2,
            updated: 0,
            skipped: 0,
            errors: [],
            categoryId: catId,
            categoryName: "柴犬特典包",
            pendingId: null,
            archiveName: "柴犬特典包",
          });
        },
      },
    },
  });

  await app.waitFor("id:moemo-fab");
  await app.press("label:添加表情");
  await app.waitFor("id:fab-menu-import-archive");
  await app.press("id:fab-menu-import-archive");

  // Password dialog pops up for encrypted archive
  await app.waitFor("id:archive-password-dialog");
  expect(app.texts()).toContain("输入压缩包密码");
  expect(app.texts().some((t) => t.includes("柴犬特典包"))).toBe(true);

  // Enter wrong password -> stays open with inline error message
  await app.type("id:archive-password-input", "wrongpass");
  await app.press("id:archive-password-submit");
  await app.waitFor("text:密码错误，请重新输入");
  expect(receivedPasswords).toContain("arch_encrypted_7z:wrongpass");

  // Clear and enter right password -> unlocks and creates 柴犬特典包 category
  await app.clear("id:archive-password-input");
  await app.type("id:archive-password-input", "moemo2026");
  await app.press("id:archive-password-submit");

  await app.waitFor("id:strip-cat-cat_shiba_7z");
  expect(receivedPasswords).toContain("arch_encrypted_7z:moemo2026");
  expect(app.texts()).toContain("已导入 2 张到分类「柴犬特典包」");
  expect(app.texts()).toContain("柴犬特典包");
});

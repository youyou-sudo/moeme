// Smoke tests of the Material 3 Expressive (nsh-m3) moemo shell, 2-tier Home header,
// bottom navigation, floating window settings (switch, size, corner radius), and overlay Home surface.

import { expect, open, test } from "nsh/test";

test("shows the compact 2-tier Home header, FAB, and bottom navigation bar", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("id:home-search-pill");
  const texts = app.texts();
  expect(texts).toContain("moemo");
  expect(texts).toContain("搜索表情");
  expect(texts).toContain("首页");
  expect(texts).toContain("分类");
  expect(texts).toContain("设置");
  expect(texts).not.toContain("EN");
  expect(texts).not.toContain("每行 3 张 · 864 张");
  expect(app.shows("id:home-category-strip")).toBe(true);
  expect(app.shows("id:home-search-pill")).toBe(true);
  expect(app.shows("id:moemo-fab")).toBe(true);
  expect(app.shows("id:moemo-navbar")).toBe(true);
  expect(texts).not.toContain("演示");
  expect(app.shows("label:播放照片网格缩放演示")).toBe(false);
  expect(app.shows("label:调整照片网格密度")).toBe(false);
});

test("the language toggle in Settings switches the app between Chinese and English", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("id:nav-settings");
  await app.press("id:nav-settings");
  await app.waitFor("id:settings-lang-toggle");
  await app.press("id:settings-lang-toggle");
  await app.waitFor("text:Settings");
  expect(app.texts()).toContain("Floating window");
  expect(app.texts()).toContain("Floating ball size");
  expect(app.texts()).toContain("Floating ball corner radius");
  await app.press("id:nav-home");
  await app.waitFor("text:Search stickers");
  const texts = app.texts();
  expect(texts).toContain("moemo");
  expect(texts).toContain("Search stickers");
  expect(texts).toContain("Home");
  expect(texts).toContain("Categories");
  expect(texts).toContain("Settings");
});

test("the bottom navigation bar switches between Home, Categories, and Settings pages", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("id:moemo-navbar");

  // Switch to Categories
  await app.press("id:nav-categories");
  await app.waitFor("id:categories-appbar");
  expect(app.texts()).toContain("表情相册");
  expect(app.texts()).toContain("日常精选");

  // Switch to Settings
  await app.press("id:nav-settings");
  await app.waitFor("id:settings-appbar");
  expect(app.texts()).toContain("外观与主题");
  expect(app.texts()).toContain("悬浮窗");
  expect(app.texts()).toContain("悬浮框");
  expect(app.texts()).toContain("悬浮框大小");
  expect(app.texts()).toContain("悬浮框圆角");
  expect(app.texts()).toContain("性能浮层");
  expect(app.texts()).toContain("moemo v1.3.1");

  // Selecting an album in Categories opens the standalone Category Detail sub-page
  await app.press("id:nav-categories");
  await app.waitFor("id:cat-album-1");
  await app.press("id:cat-album-1");
  await app.waitFor("id:category-detail-appbar");
  expect(app.texts()).toContain("情绪反应");
  expect(app.texts()).toContain("126 张");
  expect(app.shows("id:category-detail-grid")).toBe(true);

  // Back button returns to the Categories list
  await app.press("id:category-detail-back");
  await app.waitFor("id:categories-appbar");
  expect(app.texts()).toContain("表情相册");
});

test("the category pill displays the current category name and steps across categories", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("id:category-hud-pill");
  expect(app.texts()).toContain("摸鱼划水");

  await app.press("label:选择分类");
  await app.waitFor("text:上一分类");
  expect(app.texts()).toContain("下一分类");
  expect(app.texts()).toContain("完成");

  // Stepping to the next category updates the pill label immediately.
  await app.press("label:下一分类");
  await app.waitFor("text:贴贴互动");
  expect(app.texts()).not.toContain("摸鱼划水");

  await app.press("label:完成");
  expect(app.texts()).not.toContain("完成");
});

test("favorites/recent quick views release on scroll and top strip follows scrolled category", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("id:quick-favorites");

  // Clicking Favorites pins the floating pill to 收藏 at day 0
  await app.press("id:quick-favorites");
  await app.waitFor("text:收藏");

  // Clicking Recent pins the floating pill to 最近
  await app.press("id:quick-recent");
  await app.waitFor("text:最近");

  // Stepping via the category navigator jumps to another category and syncs both pill & top strip
  await app.press("label:选择分类");
  await app.waitFor("label:下一分类");
  await app.press("label:下一分类");
  await app.waitFor("text:情绪反应");
  expect(app.texts()).not.toContain("最近");
  expect(app.viewStyle("id:strip-cat-1")?.borderWidths?.[0]).toBe(3);
  expect(app.viewStyle("id:strip-cat-0")?.borderWidths?.[0]).toBe(1);
  await app.press("label:完成");
});

test("the Material 3 theme toggle switches light and dark surfaces", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("id:moemo-appbar");
  const lightBar = app.viewStyle("id:moemo-appbar")?.backgroundColor;
  expect(lightBar).toBeTruthy();

  await app.press("role:button[Dark theme]");
  await app.waitFor("role:button[Light theme]");
  const darkBar = app.viewStyle("id:moemo-appbar")?.backgroundColor;
  expect(darkBar).toBeTruthy();
  expect(darkBar).not.toBe(lightBar);

  await app.press("role:button[Light theme]");
  await app.waitFor("role:button[Dark theme]");
  expect(app.viewStyle("id:moemo-appbar")?.backgroundColor).toBe(lightBar);
});

test("the Home + button expands FabMenu import actions only", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("id:moemo-fab");
  expect(app.texts()).not.toContain("双指捏合，或 Ctrl + 滚轮缩放 · 拖动照片可上下浏览");

  await app.press("label:添加表情");
  await app.waitFor("id:fab-menu-import-images");
  expect(app.shows("id:fab-menu-import-images")).toBe(true);
  expect(app.shows("id:fab-menu-import-folder")).toBe(true);
  expect(app.shows("id:fab-menu-import-archive")).toBe(true);
  expect(app.shows("id:fab-menu-album")).toBe(false);
  expect(app.shows("id:fab-menu-category")).toBe(false);
  expect(app.shows("id:fab-menu-lang")).toBe(false);
  expect(app.texts()).toContain("导入图片");
  expect(app.texts()).toContain("导入文件夹");
  expect(app.texts()).toContain("导入压缩包");
  expect(app.texts()).not.toContain("查看全部分类");
  expect(app.texts()).not.toContain("按分类定位");
  expect(app.texts()).not.toContain("切换界面语言");
});

test("Settings floating window toggle, live preview, size and corner radius sliders work end-to-end", async () => {
  let running = false;
  let canDraw = false;
  let permRequested = 0;
  const previews: Array<[number, number]> = [];
  const configured: Array<[number, number, string]> = [];

  const app = await open("./App.tsx", {
    width: 420,
    height: 1500,
    platform: "android",
    modules: {
      "moemo-overlay": {
        "Overlay.running": () => running,
        "Overlay.canDraw": () => canDraw,
        "Overlay.requestPermission": () => {
          permRequested += 1;
          return true;
        },
        "Overlay.start": () => {
          running = true;
          return true;
        },
        "Overlay.stop": () => {
          running = false;
          return true;
        },
        "Overlay.preview": (size: number, radius: number) => {
          previews.push([size, radius]);
          return true;
        },
        "Overlay.configure": (size: number, radius: number, icon: string) => {
          configured.push([size, radius, icon]);
          return true;
        },
      },
    },
  });

  await app.waitFor("id:nav-settings");
  await app.press("id:nav-settings");
  await app.waitFor("id:settings-floating-switch");

  // Default values: 56 dp diameter, 100% corner radius (28 dp)
  expect(app.texts()).toContain("56 dp");
  expect(app.texts()).toContain("100% · 28 dp");

  // First toggle when overlay permission is missing requests permission
  await app.press("id:settings-floating-switch");
  await app.waitUntil(() => permRequested === 1, { timeout: 5000 });
  expect(app.texts().some((t) => t.includes("显示在其他应用上层"))).toBe(true);

  // Grant permission and toggle on -> starts floating service
  canDraw = true;
  await app.press("id:settings-floating-switch");
  await app.waitUntil(() => running === true, { timeout: 5000 });
  expect(app.texts()).toContain("悬浮窗已开启");

  // Dragging size slider previews live while held and persists on drop
  const countBefore = configured.length;
  await app.dragAndHold("label:悬浮框大小", { x: 60 });
  await app.waitUntil(() => previews.length > 0, { timeout: 5000 });
  expect(previews[previews.length - 1]![0]).toBeGreaterThan(56);
  expect(configured.length).toBe(countBefore);
  await app.drop();
  await app.waitUntil(() => configured.length > countBefore, { timeout: 5000 });
  const savedSize = configured[configured.length - 1]![0];
  expect(savedSize).toBeGreaterThan(56);
  expect(savedSize).toBeLessThanOrEqual(96);
  expect(app.texts()).toContain(`${Math.round(savedSize)} dp`);

  // Dragging corner radius slider updates percentage & dp radius and persists
  const countBeforeRadius = configured.length;
  await app.drag("label:悬浮框圆角", { x: -80 });
  await app.waitUntil(() => configured.length > countBeforeRadius, { timeout: 5000 });
  const savedRadius = configured[configured.length - 1]![1];
  expect(savedRadius).toBeGreaterThanOrEqual(0);
  expect(savedRadius).toBeLessThan(100);
  expect(app.texts().some((t) => t.includes(`${Math.round(savedRadius)}% ·`))).toBe(true);

  // Toggling off stops the service
  await app.press("id:settings-floating-switch");
  await app.waitUntil(() => running === false, { timeout: 5000 });
  expect(app.texts()).toContain("悬浮窗已关闭");
});

test("the floating overlay surface renders the current project's Home page directly", async () => {
  const app = await open("./App.tsx", {
    width: 320,
    height: 420,
    host: { params: { surface: "overlay" } },
  });
  await app.waitFor("id:overlay-home-surface");
  await app.waitFor("id:home-search-pill");

  // Renders overlay AppBar, category strip, quick-access filters, and HUD pill
  expect(app.shows("id:overlay-appbar")).toBe(true);
  expect(app.shows("id:home-category-strip")).toBe(true);
  expect(app.shows("id:quick-favorites")).toBe(true);
  expect(app.shows("id:quick-recent")).toBe(true);
  expect(app.shows("id:quick-all")).toBe(false);
  expect(app.shows("id:category-hud-pill")).toBe(true);
  expect(app.shows("id:moemo-fab")).toBe(false);

  // Does NOT render the 3-tab bottom navigation bar or desktop phone-frame help footer
  expect(app.shows("id:moemo-navbar")).toBe(false);
  expect(app.texts()).not.toContain("双指捏合，或 Ctrl + 滚轮缩放 · 拖动照片可上下浏览");

  // Tapping the search pill opens the Home category search overlay inside the floating window
  await app.press("id:home-search-pill");
  await app.waitFor("text:日常精选");
  expect(app.texts()).toContain("情绪反应");
});

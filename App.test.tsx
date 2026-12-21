// Smoke tests of the photo grid chrome and navigation.

import { expect, open, test } from "nsh/test";

test("shows the photo grid at three per row without demo or zoom dock controls", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("text:每行 3 张");
  const texts = app.texts();
  expect(texts).toContain("照片");
  expect(texts).toContain("864 张照片");
  expect(texts).toContain("每行 3 张");
  expect(texts).not.toContain("演示");
  expect(app.shows("label:播放照片网格缩放演示")).toBe(false);
  expect(app.shows("label:调整照片网格密度")).toBe(false);
  expect(app.shows("label:缩小照片，显示更多列")).toBe(false);
});

test("the language toggle switches the header between Chinese and English", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("label:Switch to English");
  await app.press("label:Switch to English");
  await app.waitFor("text:3 per row");
  expect(app.texts()).toContain("Photos");
  expect(app.texts()).not.toContain("Demo");
});

test("the date pill opens the date navigator", async () => {
  const app = await open("./App.tsx");
  await app.waitFor("label:选择日期");
  await app.press("label:选择日期");
  await app.waitFor("text:前一天");
  expect(app.texts()).toContain("后一天");
  expect(app.texts()).toContain("完成");

  // The panel walks the wall a day at a time and closes again.
  await app.press("label:后一天");
  await app.waitFor("text:2026年9月27日");
  // Both the pill and the panel followed the jump: the old date is gone.
  expect(app.texts()).not.toContain("2026年9月26日");
  await app.press("label:完成");
  expect(app.texts()).not.toContain("完成");
});

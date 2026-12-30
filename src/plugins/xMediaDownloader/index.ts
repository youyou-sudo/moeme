// X / Twitter Media Downloader plugin descriptor.
// Recognizes X/Twitter links shared from external apps and renders its GifNom-style sub-page.

import { DOWNLOAD } from "nsh-m3/icons/outlined";
import { strings, type Lang } from "../../i18n";
import type { MoemoPlugin } from "../types";
import { extractXStatusUrl } from "./parser";
import { XMediaDownloaderPage } from "./XMediaDownloaderPage";

export const X_MEDIA_DOWNLOADER_ID = "x-media-downloader";

export const xMediaDownloaderPlugin: MoemoPlugin = {
  id: X_MEDIA_DOWNLOADER_ID,
  version: "1.0.0",
  author: "moemo",
  icon: DOWNLOAD,
  name: (lang: Lang) => strings(lang).xDlName,
  summary: (lang: Lang) => strings(lang).xDlSummary,
  description: (lang: Lang) => strings(lang).xDlDesc,
  capabilities: (lang: Lang) =>
    lang === "zh"
      ? ["链接扫描", "分享自动识别", "转 GIF 导入", "保存原文件"]
      : ["Link scanner", "Share routing", "GIF import", "Save original"],
  matchSharedText: (text: string) => {
    const extracted = extractXStatusUrl(text);
    if (!extracted) return null;
    return {
      matchedUrl: extracted.url,
      label: "X / Twitter",
    };
  },
  renderSubPage: (props) => XMediaDownloaderPage(props),
};

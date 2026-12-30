// The two string tables of the prototype.

export type Lang = "zh" | "en";

export interface Strings {
  title: string;
  brand: string;
  heading: string;
  count: string;
  play: string;
  stop: string;
  density: (c: number) => string;
  densityAria: (c: number) => string;
  hint: string;
  loading: string;
  announce: (c: number) => string;
  zoomOut: string;
  zoomIn: string;
  size: string;
  demo: string;
  dock: string;
  viewport: string;
  help: string;
  datePicker: string;
  categoryPicker: string;
  previousCategory: string;
  nextCategory: string;
  openCategories: string;
  previousDay: string;
  nextDay: string;
  done: string;
  jumpTo: (date: string) => string;
  viewer: string;
  back: string;
  photoOf: (n: number, total: number) => string;
  imageFailed: string;
  empty: string;
  // Bottom navigation & pages
  navBarLabel: string;
  tabHome: string;
  tabCategories: string;
  tabSettings: string;
  // Home top bar structure
  quickFavorites: string;
  quickRecent: string;
  quickAll: string;
  searchPlaceholder: string;
  searchHint: (c: number, total: number) => string;
  searchEmpty: string;
  searchNoMatch: string;
  addSticker: string;
  addSheetTitle: string;
  addFromAlbum: string;
  addFromAlbumDesc: string;
  addCreateCategory: string;
  addCreateCategoryDesc: string;
  addJumpDate: string;
  addJumpDateDesc: string;
  // Media import & archive password dialog
  importImages: string;
  importFolder: string;
  importArchive: string;
  uncategorizedAlbum: string;
  importingBusy: string;
  archivePasswordTitle: string;
  archivePasswordDesc: (name: string) => string;
  archivePasswordLabel: string;
  archivePasswordPlaceholder: string;
  archivePasswordCancel: string;
  archivePasswordSubmit: string;
  defaultCategory: string;
  importCategoryTitle: string;
  importCategoryImagesDesc: (count: number) => string;
  importCategoryFolderDesc: (folderName: string) => string;
  importCategoryNewFromFolder: string;
  importCategoryDefaultDesc: string;
  importCategorySearchPlaceholder: string;
  importCategoryNoMatch: string;
  importCategoryCancel: string;
  importCategoryConfirm: string;
  importDoneUncategorized: (count: number) => string;
  importDoneCategory: (count: number, category: string) => string;
  importNoNewItems: (skipped: number) => string;
  importFailedPrefix: (msg: string) => string;
  viewerWebpMultiTier: string;
  viewerOriginalAndGif: (ext: string) => string;
  // Categories page
  categoriesTitle: string;
  backToCategories: string;
  quickAccessSection: string;
  albumsSection: string;
  itemsCount: (n: number) => string;
  // Settings page
  settingsTitle: string;
  backToSettings: string;
  appearanceSection: string;
  themeSettings: string;
  colorMode: string;
  colorModeSystem: string;
  colorModeLight: string;
  colorModeDark: string;
  colorScheme: string;
  schemeExpressive: string;
  schemeTonalSpot: string;
  schemeVibrant: string;
  schemeFidelity: string;
  schemeNeutral: string;
  themeColor: string;
  themeColorWallpaper: string;
  themeColorCustom: string;
  themeColorDialogTitle: string;
  themeColorHexLabel: string;
  themeColorCancel: string;
  themeColorApply: string;
  tabAnimation: string;
  tabAnimationSlide: string;
  tabAnimationFade: string;
  textScale: string;
  textScaleSystem: string;
  textScaleCustom: string;
  textScaleDesc: string;
  language: string;
  languageDesc: string;
  // Floating window settings
  floatingSection: string;
  floatingEntryDesc: string;
  floatingToggle: string;
  floatingToggleDesc: string;
  floatingCloseOnOutside: string;
  floatingCloseOnOutsideDesc: string;
  floatingOpenMain: string;
  floatingClosePanel: string;
  floatingAndroidNote: string;
  floatingDesktopNote: string;
  floatingStarted: string;
  floatingStopped: string;
  floatingStartFailed: string;
  floatingPermPending: string;
  floatingPermOpenFailed: string;
  floatingSize: string;
  floatingSizeDesc: string;
  floatingRadius: string;
  floatingRadiusDesc: string;
  floatingIcon: string;
  floatingIconDefaultDesc: string;
  floatingIconCustomDesc: string;
  floatingIconChoose: string;
  floatingIconChange: string;
  floatingIconReset: string;
  floatingIconUpdated: string;
  floatingIconResetDone: string;
  floatingIconPickFailed: (msg: string) => string;
  floatingPreviewCaption: (size: number, radius: number, radiusDp: number) => string;
  floatingPanelNote: string;
  gridSection: string;
  currentDensity: string;
  gridColumns: string;
  gridColumnOption: (c: number) => string;
  syncColumns: string;
  syncColumnsDesc: string;
  perfOverlay: string;
  perfOverlayDesc: string;
  navRailToggle: string;
  // Storage overview
  storageSection: string;
  storageTotal: string;
  storageSummary: (stickers: number, categories: number) => string;
  storageRefresh: string;
  storageLoading: string;
  storageEmpty: string;
  storageOriginals: string;
  storageWebpStatic: string;
  storageWebpAnim: string;
  storageGifs: string;
  storageDatabase: string;
  storageTemp: string;
  storageFilesCount: (n: number) => string;
  storageDataDir: string;
  // Floating window single-slot save folder
  slotFolderTitle: string;
  slotFolderUnset: string;
  slotFolderChoose: string;
  slotFolderClear: string;
  slotFormatTitle: string;
  slotFormatDescGif: string;
  slotFormatDescPng: string;
  slotFormatDescJpeg: string;
  slotFormatDescWebp: string;
  slotSavedToast: string;
  slotTouchedToast: string;
  slotSaveFailedPrefix: (msg: string) => string;
  slotPickFailedPrefix: (msg: string) => string;
  aboutSection: string;
  aboutDesc: string;
}

export const zh: Strings = {
  title: "moemo · 捏合缩放网格",
  brand: "moemo",
  heading: "照片",
  count: "864 张照片",
  play: "演示",
  stop: "停止",
  density: (c: number) => "每行 " + c + " 张",
  densityAria: (c: number) => "每行" + c + "张照片",
  hint: "双指捏合，照片跟着手指变大、变小",
  loading: "正在准备照片",
  announce: (c: number) => "现在每行显示" + c + "张照片",
  zoomOut: "缩小照片，显示更多列",
  zoomIn: "放大照片，显示更少列",
  size: "照片大小",
  demo: "播放照片网格缩放演示",
  dock: "调整照片网格密度",
  viewport: "照片网格。双指捏合缩放，单指拖动浏览。",
  help: "双指捏合，或 Ctrl + 滚轮缩放 · 拖动照片可上下浏览",
  datePicker: "选择日期",
  categoryPicker: "选择分类",
  previousCategory: "上一分类",
  nextCategory: "下一分类",
  openCategories: "查看全部分类",
  previousDay: "前一天",
  nextDay: "后一天",
  done: "完成",
  jumpTo: (date: string) => "已跳转到 " + date,
  viewer: "照片详情",
  back: "返回照片墙",
  photoOf: (n: number, total: number) => "第 " + n + " 张，共 " + total + " 张",
  imageFailed: "这张照片加载失败",
  empty: "没有照片",
  navBarLabel: "底部导航",
  tabHome: "首页",
  tabCategories: "分类",
  tabSettings: "设置",
  quickFavorites: "收藏",
  quickRecent: "最近",
  quickAll: "全部",
  searchPlaceholder: "搜索表情",
  searchHint: (c: number, total: number) => "每行 " + c + " 张 · " + total + " 张",
  searchEmpty: "输入关键词筛选分类或点击下方相册跳转",
  searchNoMatch: "没有匹配的分类",
  addSticker: "添加表情",
  addSheetTitle: "快捷操作",
  addFromAlbum: "查看全部分类",
  addFromAlbumDesc: "前往分类页浏览或切换表情相册",
  addCreateCategory: "切换界面语言",
  addCreateCategoryDesc: "在中文与英文界面之间快速切换",
  addJumpDate: "按分类定位",
  addJumpDateDesc: "打开分类导航器快速切换表情分组",
  importImages: "导入图片",
  importFolder: "导入文件夹",
  importArchive: "导入压缩包",
  uncategorizedAlbum: "未分类",
  importingBusy: "正在转换多分辨率 WebP 并导入…",
  archivePasswordTitle: "输入压缩包密码",
  archivePasswordDesc: (name: string) => "压缩包「" + name + "」受密码保护，请输入密码后继续导入：",
  archivePasswordLabel: "解压密码",
  archivePasswordPlaceholder: "输入 ZIP / 7z / RAR 密码",
  archivePasswordCancel: "取消",
  archivePasswordSubmit: "解锁并导入",
  defaultCategory: "默认分类",
  importCategoryTitle: "选择保存分类",
  importCategoryImagesDesc: (count: number) =>
    count === 1 ? "将所选 1 张图片保存到：" : "将所选 " + count + " 张图片保存到：",
  importCategoryFolderDesc: (folderName: string) =>
    "将文件夹「" + folderName + "」中的图片保存到：",
  importCategoryNewFromFolder: "按文件夹名称新建分类",
  importCategoryDefaultDesc: "保存到默认分类",
  importCategorySearchPlaceholder: "搜索分类名称",
  importCategoryNoMatch: "未找到匹配的分类",
  importCategoryCancel: "取消",
  importCategoryConfirm: "保存",
  importDoneUncategorized: (count: number) => "已导入 " + count + " 张到「未分类」",
  importDoneCategory: (count: number, category: string) => "已导入 " + count + " 张到分类「" + category + "」",
  importNoNewItems: (skipped: number) =>
    skipped > 0 ? "未新增图片（已跳过 " + skipped + " 张重复项）" : "未找到可导入的图片",
  importFailedPrefix: (msg: string) => "导入失败：" + msg,
  viewerWebpMultiTier: "多分辨率 WebP",
  viewerOriginalAndGif: (ext: string) => "原片 " + ext.toUpperCase() + " + GIF",
  categoriesTitle: "分类",
  backToCategories: "返回分类",
  quickAccessSection: "快捷视图",
  albumsSection: "表情相册",
  itemsCount: (n: number) => n + " 张",
  settingsTitle: "设置",
  backToSettings: "返回设置",
  appearanceSection: "外观与主题",
  themeSettings: "主题",
  colorMode: "深浅模式",
  colorModeSystem: "跟随系统",
  colorModeLight: "浅色",
  colorModeDark: "深色",
  colorScheme: "色彩风格",
  schemeExpressive: "表现力",
  schemeTonalSpot: "柔和",
  schemeVibrant: "鲜艳",
  schemeFidelity: "保真",
  schemeNeutral: "中性",
  themeColor: "主题色",
  themeColorWallpaper: "壁纸色",
  themeColorCustom: "自定义",
  themeColorDialogTitle: "自定义主题色",
  themeColorHexLabel: "HEX 色值",
  themeColorCancel: "取消",
  themeColorApply: "应用",
  tabAnimation: "选项卡动画",
  tabAnimationSlide: "滑动",
  tabAnimationFade: "淡入",
  textScale: "文本缩放",
  textScaleSystem: "跟随系统",
  textScaleCustom: "自定义",
  textScaleDesc: "拖动滑块自定义应用内文字大小比例（80%–140%）",
  language: "界面语言",
  languageDesc: "切换中文或英文界面显示",
  floatingSection: "悬浮窗",
  floatingEntryDesc: "悬浮球开关、图标、大小、圆角与交互行为",
  floatingToggle: "悬浮框",
  floatingToggleDesc: "在其他应用上层显示可拖动悬浮球，点击展开主页表情窗口",
  floatingCloseOnOutside: "点击外部自动关闭",
  floatingCloseOnOutsideDesc: "开启后点击悬浮窗以外区域会自动收起；关闭后仅通过 X 或悬浮球关闭",
  floatingOpenMain: "打开主应用",
  floatingClosePanel: "关闭悬浮窗",
  floatingAndroidNote: "需要「显示在其他应用上层」权限；未授权时会先打开系统设置",
  floatingDesktopNote: "悬浮窗仅在 Android 上显示；这里的设置会保存并在手机上生效",
  floatingStarted: "悬浮窗已开启",
  floatingStopped: "悬浮窗已关闭",
  floatingStartFailed: "悬浮窗启动失败",
  floatingPermPending: "请允许「显示在其他应用上层」，返回后自动开启",
  floatingPermOpenFailed: "无法打开悬浮窗权限设置",
  floatingSize: "悬浮框大小",
  floatingSizeDesc: "悬浮球的直径，范围 44–96 dp",
  floatingRadius: "悬浮框圆角",
  floatingRadiusDesc: "按当前大小等比换算：0% 是方角，100% 是正圆",
  floatingIcon: "悬浮球图标",
  floatingIconDefaultDesc: "当前使用默认萌贴纸图标；支持自定义任意图片",
  floatingIconCustomDesc: "已使用自定义图片（支持透明 PNG / JPG / WebP / GIF）",
  floatingIconChoose: "选择图片",
  floatingIconChange: "更换图片",
  floatingIconReset: "恢复默认",
  floatingIconUpdated: "悬浮球图标已更新",
  floatingIconResetDone: "已恢复默认悬浮球图标",
  floatingIconPickFailed: (msg: string) => "设置悬浮球图标失败：" + msg,
  floatingPreviewCaption: (size: number, radius: number, radiusDp: number) =>
    "预览 · " + size + " dp / " + radius + "%（" + radiusDp + " dp）",
  floatingPanelNote:
    "点击悬浮球打开主页小窗：拖动标题栏移动，拖动四周边框或四角无手柄缩放，闲置时悬浮球自动贴边半透明隐藏。",
  gridSection: "网格与调试",
  currentDensity: "当前网格密度",
  gridColumns: "网格列数",
  gridColumnOption: (c: number) => c + " 列",
  syncColumns: "同步悬浮窗列数",
  syncColumnsDesc: "开启后主应用与悬浮窗共享列数；关闭后各自独立记住列数",
  perfOverlay: "性能浮层",
  perfOverlayDesc: "显示帧率、视图池与解码统计",
  navRailToggle: "展开或折叠侧边导航栏",
  storageSection: "存储概览",
  storageTotal: "应用总占用",
  storageSummary: (stickers: number, categories: number) =>
    stickers + " 张表情 · " + categories + " 个分类",
  storageRefresh: "刷新",
  storageLoading: "正在统计存储占用…",
  storageEmpty: "暂无已存储的本地媒体文件",
  storageOriginals: "原图与原片",
  storageWebpStatic: "静态 WebP 缩略图",
  storageWebpAnim: "动图 WebP 缩略图",
  storageGifs: "伴随 GIF",
  storageDatabase: "数据库与配置",
  storageTemp: "临时文件",
  storageFilesCount: (n: number) => n + " 个文件",
  storageDataDir: "存储路径",
  slotFolderTitle: "图片插槽文件夹",
  slotFolderUnset: "未选择（选择后在悬浮窗点击图片将保存到其 slot 子文件夹）",
  slotFolderChoose: "选择",
  slotFolderClear: "清除",
  slotFormatTitle: "保存图片格式",
  slotFormatDescGif: "GIF · 最高质量动图，静图保存为单帧 GIF",
  slotFormatDescPng: "PNG · 自动转 PNG，动图截取第一帧",
  slotFormatDescJpeg: "JPEG · 自动转 JPEG，动图截取第一帧",
  slotFormatDescWebp: "WebP · 自动转换为高质量 WebP",
  slotSavedToast: "已保存到 slot 文件夹",
  slotTouchedToast: "已更新 slot 图片时间",
  slotSaveFailedPrefix: (msg: string) => "保存到 slot 失败：" + msg,
  slotPickFailedPrefix: (msg: string) => "选择文件夹失败：" + msg,
  aboutSection: "关于",
  aboutDesc: "Material 3 Expressive · 864 张照片网格",
};

export const en: Strings = {
  title: "moemo · Pinch-to-zoom grid",
  brand: "moemo",
  heading: "Photos",
  count: "864 photos",
  play: "Demo",
  stop: "Stop",
  density: (c: number) => c + " per row",
  densityAria: (c: number) => c + " photos per row",
  hint: "Pinch to bring your photos closer",
  loading: "Preparing your photos",
  announce: (c: number) => "Now showing " + c + " photos per row",
  zoomOut: "Smaller photos, more columns",
  zoomIn: "Larger photos, fewer columns",
  size: "Photo size",
  demo: "Play photo grid zoom demonstration",
  dock: "Adjust photo grid density",
  viewport: "Photo grid. Pinch to zoom, drag to scroll.",
  help: "Pinch, or Ctrl + scroll to zoom · Drag to browse",
  datePicker: "Choose a date",
  categoryPicker: "Choose a category",
  previousCategory: "Previous",
  nextCategory: "Next",
  openCategories: "All categories",
  previousDay: "Previous day",
  nextDay: "Next day",
  done: "Done",
  jumpTo: (date: string) => "Jumped to " + date,
  viewer: "Photo details",
  back: "Back to the wall",
  photoOf: (n: number, total: number) => "Photo " + n + " of " + total,
  imageFailed: "This photo could not be loaded",
  empty: "No photos",
  navBarLabel: "Bottom navigation",
  tabHome: "Home",
  tabCategories: "Categories",
  tabSettings: "Settings",
  quickFavorites: "Favorites",
  quickRecent: "Recent",
  quickAll: "All",
  searchPlaceholder: "Search stickers",
  searchHint: (c: number, total: number) => c + " per row · " + total,
  searchEmpty: "Type to filter categories or pick an album below",
  searchNoMatch: "No matching categories",
  addSticker: "Add sticker",
  addSheetTitle: "Quick actions",
  addFromAlbum: "Browse categories",
  addFromAlbumDesc: "Open the Categories tab to switch albums",
  addCreateCategory: "Switch language",
  addCreateCategoryDesc: "Toggle between Chinese and English UI",
  addJumpDate: "Jump by category",
  addJumpDateDesc: "Open the category navigator to switch albums",
  importImages: "Import images",
  importFolder: "Import folder",
  importArchive: "Import archive",
  uncategorizedAlbum: "Uncategorized",
  importingBusy: "Converting to multi-tier WebP & importing…",
  archivePasswordTitle: "Archive password required",
  archivePasswordDesc: (name: string) => "\"" + name + "\" is password-protected. Enter its password to import:",
  archivePasswordLabel: "Password",
  archivePasswordPlaceholder: "Enter ZIP / 7z / RAR password",
  archivePasswordCancel: "Cancel",
  archivePasswordSubmit: "Unlock & import",
  defaultCategory: "Default category",
  importCategoryTitle: "Choose category",
  importCategoryImagesDesc: (count: number) =>
    count === 1 ? "Save 1 selected image to:" : "Save " + count + " selected images to:",
  importCategoryFolderDesc: (folderName: string) =>
    "Save images from \"" + folderName + "\" to:",
  importCategoryNewFromFolder: "Create category from folder name",
  importCategoryDefaultDesc: "Save to the default category",
  importCategorySearchPlaceholder: "Search categories",
  importCategoryNoMatch: "No matching categories",
  importCategoryCancel: "Cancel",
  importCategoryConfirm: "Save",
  importDoneUncategorized: (count: number) => "Imported " + count + " to Uncategorized",
  importDoneCategory: (count: number, category: string) => "Imported " + count + " to \"" + category + "\"",
  importNoNewItems: (skipped: number) =>
    skipped > 0 ? "No new images (" + skipped + " duplicates skipped)" : "No supported images found",
  importFailedPrefix: (msg: string) => "Import failed: " + msg,
  viewerWebpMultiTier: "Multi-tier WebP",
  viewerOriginalAndGif: (ext: string) => "Original " + ext.toUpperCase() + " + GIF",
  categoriesTitle: "Categories",
  backToCategories: "Back to categories",
  quickAccessSection: "Quick access",
  albumsSection: "Albums",
  itemsCount: (n: number) => n + " items",
  settingsTitle: "Settings",
  backToSettings: "Back to settings",
  appearanceSection: "Appearance",
  themeSettings: "Theme",
  colorMode: "Theme mode",
  colorModeSystem: "System",
  colorModeLight: "Light",
  colorModeDark: "Dark",
  colorScheme: "Color scheme",
  schemeExpressive: "Expressive",
  schemeTonalSpot: "Tonal",
  schemeVibrant: "Vibrant",
  schemeFidelity: "Fidelity",
  schemeNeutral: "Neutral",
  themeColor: "Theme color",
  themeColorWallpaper: "Wallpaper",
  themeColorCustom: "Custom",
  themeColorDialogTitle: "Custom theme color",
  themeColorHexLabel: "HEX color",
  themeColorCancel: "Cancel",
  themeColorApply: "Apply",
  tabAnimation: "Tab animation",
  tabAnimationSlide: "Slide",
  tabAnimationFade: "Fade",
  textScale: "Text scale",
  textScaleSystem: "System",
  textScaleCustom: "Custom",
  textScaleDesc: "Drag to customize in-app text size (80%–140%)",
  language: "Language",
  languageDesc: "Switch between Chinese and English",
  floatingSection: "Floating window",
  floatingEntryDesc: "Floating ball toggle, icon, size, corner radius, and behavior",
  floatingToggle: "Floating ball",
  floatingToggleDesc: "Show a draggable floating ball over other apps that opens the Home grid",
  floatingCloseOnOutside: "Close when tapping outside",
  floatingCloseOnOutsideDesc: "Dismiss the floating panel when tapping outside it, or keep it open until closed",
  floatingOpenMain: "Open main app",
  floatingClosePanel: "Close panel",
  floatingAndroidNote: "Requires Display over other apps permission; opens system settings if needed",
  floatingDesktopNote: "Floating window runs on Android; settings saved here take effect on Android",
  floatingStarted: "Floating window enabled",
  floatingStopped: "Floating window disabled",
  floatingStartFailed: "Failed to start floating window",
  floatingPermPending: "Grant Display over other apps permission, then return to enable automatically",
  floatingPermOpenFailed: "Could not open overlay permission settings",
  floatingSize: "Floating ball size",
  floatingSizeDesc: "Ball diameter from 44 to 96 dp",
  floatingRadius: "Floating ball corner radius",
  floatingRadiusDesc: "Proportional to current size: 0% square, 100% circle",
  floatingIcon: "Floating ball icon",
  floatingIconDefaultDesc: "Using the default sticker emblem; pick any custom image",
  floatingIconCustomDesc: "Using a custom image (PNG / JPG / WebP / GIF supported)",
  floatingIconChoose: "Choose image",
  floatingIconChange: "Change",
  floatingIconReset: "Reset",
  floatingIconUpdated: "Floating ball icon updated",
  floatingIconResetDone: "Restored default floating ball icon",
  floatingIconPickFailed: (msg: string) => "Failed to set floating ball icon: " + msg,
  floatingPreviewCaption: (size: number, radius: number, radiusDp: number) =>
    "Preview · " + size + " dp / " + radius + "% (" + radiusDp + " dp)",
  floatingPanelNote:
    "Tap the ball to open the Home panel: drag the title bar to move, drag any edge or corner to resize.",
  gridSection: "Grid & diagnostics",
  currentDensity: "Current grid density",
  gridColumns: "Grid columns",
  gridColumnOption: (c: number) => c + " cols",
  syncColumns: "Sync floating window columns",
  syncColumnsDesc: "Share column count between main app and floating window, or remember each separately",
  perfOverlay: "Performance overlay",
  perfOverlayDesc: "Show FPS, pool size, and decode stats",
  navRailToggle: "Toggle navigation rail",
  storageSection: "Storage overview",
  storageTotal: "Total app storage",
  storageSummary: (stickers: number, categories: number) =>
    stickers + " stickers · " + categories + " categories",
  storageRefresh: "Refresh",
  storageLoading: "Calculating storage usage…",
  storageEmpty: "No local media files stored yet",
  storageOriginals: "Originals",
  storageWebpStatic: "Static WebP cache",
  storageWebpAnim: "Animated WebP cache",
  storageGifs: "Companion GIFs",
  storageDatabase: "Database & settings",
  storageTemp: "Temporary files",
  storageFilesCount: (n: number) => n + (n === 1 ? " file" : " files"),
  storageDataDir: "Data directory",
  slotFolderTitle: "Image slot folder",
  slotFolderUnset: "Not set (tapping an image in the floating window saves to its slot/ subfolder)",
  slotFolderChoose: "Choose",
  slotFolderClear: "Clear",
  slotFormatTitle: "Save format",
  slotFormatDescGif: "GIF · Highest quality; static images saved as 1-frame GIF",
  slotFormatDescPng: "PNG · Converts to PNG; extracts first frame for animations",
  slotFormatDescJpeg: "JPEG · Converts to JPEG; extracts first frame for animations",
  slotFormatDescWebp: "WebP · Automatically converts to high-quality WebP",
  slotSavedToast: "Saved to slot folder",
  slotTouchedToast: "Updated slot image timestamp",
  slotSaveFailedPrefix: (msg: string) => "Slot save failed: " + msg,
  slotPickFailedPrefix: (msg: string) => "Folder selection failed: " + msg,
  aboutSection: "About",
  aboutDesc: "Material 3 Expressive · 864-photo grid",
};

export function strings(lang: Lang): Strings {
  return lang === "zh" ? zh : en;
}

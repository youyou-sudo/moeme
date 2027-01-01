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
  tabRules: string;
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
  importCategoryCreateNew: string;
  importCategoryCreateNewDesc: string;
  importCategoryCreateNewSelectedDesc: string;
  importCategoryNewNameLabel: string;
  importCategoryNewNamePlaceholder: string;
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
  floatingAutoSnapEdge: string;
  floatingAutoHalfHide: string;
  floatingOpenMain: string;
  floatingClose: string;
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
  aboutTitle: string;
  aboutAuthor: string;
  aboutVersion: string;
  aboutLicensesSection: string;
  aboutLicenseApp: string;
  // Rules tab & per-app fill rules
  rulesTitle: string;
  rulesSearchPlaceholder: string;
  rulesPermissionTitle: string;
  rulesPermissionDesc: string;
  rulesGrantPermission: string;
  rulesBatchSelect: string;
  rulesBatchDone: string;
  rulesBatchSetFormat: string;
  rulesBatchSelected: (count: number) => string;
  rulesFormatDefault: string;
  rulesNoApps: string;
  rulesSavedToast: (app: string, fmt: string) => string;
  rulesBatchSavedToast: (count: number, fmt: string) => string;
  rulesAutoHabitHint: string;
  rulesCurrentAppBadge: (label: string) => string;
  // Plugins tab & plugin management
  tabPlugins: string;
  pluginsTitle: string;
  backToPlugins: string;
  pluginsSettingsTitle: string;
  pluginsSettingsDesc: string;
  pluginSourcesEmpty: string;
  pluginSourceAddTitle: string;
  pluginSourceUrlLabel: string;
  pluginSourceUrlPlaceholder: string;
  pluginSourceImport: string;
  pluginSourceCancel: string;
  pluginSourceRemove: string;
  pluginSourceRefresh: string;
  pluginSourceAdded: string;
  pluginSourceInvalid: string;
  pluginSourceFetchFailed: (msg: string) => string;
  pluginsTabInstalled: string;
  pluginsTabDiscover: string;
  pluginsDiscoverEmpty: string;
  pluginsInstalledBadge: string;
  pluginsInstalledSection: string;
  pluginsAvailableSection: string;
  pluginsCount: (installed: number, enabled: number) => string;
  pluginsEmpty: string;
  pluginEnabled: string;
  pluginDisabled: string;
  pluginOpen: string;
  pluginUninstall: string;
  pluginReinstall: string;
  pluginVersionLabel: (v: string) => string;
  pluginShareHint: string;
  pluginShareNoMatchTitle: string;
  pluginShareNoMatchDesc: string;
  pluginShareOpenApp: string;
  // X / Twitter Media Downloader plugin
  xDlName: string;
  xDlSummary: string;
  xDlDesc: string;
  xDlInputLabel: string;
  xDlInputPlaceholder: string;
  xDlPaste: string;
  xDlScan: string;
  xDlScanning: string;
  xDlRetry: string;
  xDlClear: string;
  xDlShareAutoBanner: string;
  xDlInvalidUrl: string;
  xDlNoMedia: string;
  xDlScanFailed: (msg: string) => string;
  xDlMediaFound: (count: number) => string;
  xDlSwitchParent: string;
  xDlSwitchQuoted: string;
  xDlQualityLabel: string;
  xDlQualitySmall: string;
  xDlQualityBalanced: string;
  xDlQualityHigh: string;
  xDlQualityMax: string;
  xDlCategoryLabel: string;
  xDlImportSticker: string;
  xDlImportAsGif: string;
  xDlImportAll: string;
  xDlSaveAllToAlbum: string;
  xDlBatchImportProgress: (done: number, total: number) => string;
  xDlBatchSaveProgress: (done: number, total: number) => string;
  xDlBatchSavedDone: (count: number) => string;
  xDlImporting: string;
  xDlSaveOriginal: string;
  xDlSaveGif: string;
  xDlSaveMp4: string;
  xDlSavePhoto: string;
  xDlSaving: string;
  xDlCopyLink: string;
  xDlCopied: string;
  xDlClipboardEmpty: string;
  xDlSavedTo: (name: string) => string;
  xDlImportedOk: (count: number) => string;
  xDlActionFailed: (msg: string) => string;
  xDlKindPhoto: string;
  xDlKindGif: string;
  xDlKindVideo: string;
  xDlOriginalMp4: string;
  xDlOriginalPhoto: string;
  xDlGifFrames: (frames: number) => string;
  xDlComputingSizes: string;
  xDlScanningProgress: string;
  xDlGifPreviewTitle: string;
  xDlDownloadingVideo: string;
  xDlConvertingGif: (qualityLabel: string) => string;
  xDlConvertFailed: (msg: string) => string;
  xDlRetryConvert: string;
  xDlResolutionLabel: string;
  xDlFromPost: string;
  xDlPasteXLink: string;
  xDlPlay: string;
  xDlPause: string;
  xDlMute: string;
  xDlUnmute: string;
  xDlHowToTitle: string;
  xDlHowToStep1: string;
  xDlHowToStep2: string;
  xDlHowToStep3: string;
  selCount: (count: number) => string;
  selSelectAll: string;
  selClearAll: string;
  selExit: string;
  selShare: string;
  selFavorite: string;
  selLoadSlot: string;
  selSave: string;
  selMore: string;
  selDelete: string;
  selMoveToCategory: string;
  selShareFailed: (msg: string) => string;
  selShareUnsupported: string;
  selSlotNoFolder: string;
  selSlotLoadedCount: (count: number) => string;
  selFavoritedCount: (count: number) => string;
  selUnfavoritedCount: (count: number) => string;
  selSavedCount: (count: number) => string;
  selDeletedCount: (count: number) => string;
  selMovedCount: (count: number, categoryName: string) => string;
  selActionFailed: (msg: string) => string;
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
  tabRules: "规则",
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
  importCategoryCreateNew: "创建新分类",
  importCategoryCreateNewDesc: "新建一个分类并选中",
  importCategoryCreateNewSelectedDesc: "将创建并保存到此新分类",
  importCategoryNewNameLabel: "新分类名称",
  importCategoryNewNamePlaceholder: "输入要创建的分类名称",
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
  floatingSection: "悬浮设置",
  floatingEntryDesc: "悬浮球开关、图标、大小、圆角与交互行为",
  floatingToggle: "悬浮球",
  floatingToggleDesc: "",
  floatingCloseOnOutside: "点击外部自动关闭",
  floatingCloseOnOutsideDesc: "",
  floatingAutoSnapEdge: "自动吸边",
  floatingAutoHalfHide: "贴边自动半隐藏",
  floatingOpenMain: "打开主应用",
  floatingClose: "关闭悬浮窗",
  floatingClosePanel: "关闭悬浮窗",
  floatingAndroidNote: "需要「显示在其他应用上层」权限；未授权时会先打开系统设置",
  floatingDesktopNote: "悬浮窗仅在 Android 上显示；这里的设置会保存并在手机上生效",
  floatingStarted: "悬浮窗已开启",
  floatingStopped: "悬浮窗已关闭",
  floatingStartFailed: "悬浮窗启动失败",
  floatingPermPending: "请允许「显示在其他应用上层」，返回后自动开启",
  floatingPermOpenFailed: "无法打开悬浮窗权限设置",
  floatingSize: "悬浮球大小",
  floatingSizeDesc: "悬浮球的直径，范围 44–96 dp",
  floatingRadius: "悬浮球圆角",
  floatingRadiusDesc: "按当前大小等比换算：0% 是方角，100% 是正圆",
  floatingIcon: "悬浮球图标",
  floatingIconDefaultDesc: "",
  floatingIconCustomDesc: "",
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
  syncColumns: "同步悬浮窗与主应用列数",
  syncColumnsDesc: "",
  perfOverlay: "性能浮层",
  perfOverlayDesc: "显示帧率、视图池与解码统计",
  navRailToggle: "展开或折叠侧边导航栏",
  storageSection: "存储",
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
  aboutTitle: "关于",
  aboutAuthor: "作者",
  aboutVersion: "版本号",
  aboutLicensesSection: "开源协议与依赖",
  aboutLicenseApp: "应用开源协议",
  rulesTitle: "规则",
  rulesSearchPlaceholder: "搜索应用名称或包名",
  rulesPermissionTitle: "需要「使用情况访问权限」",
  rulesPermissionDesc: "开启后，悬浮窗打开时会自动识别当前前台应用并切换为该应用的填充格式",
  rulesGrantPermission: "去授权",
  rulesBatchSelect: "多选",
  rulesBatchDone: "完成",
  rulesBatchSetFormat: "批量设置格式",
  rulesBatchSelected: (count: number) => "已选 " + count + " 个应用",
  rulesFormatDefault: "默认",
  rulesNoApps: "未检测到可配置的应用（请在 Android 设备上使用）",
  rulesSavedToast: (app: string, fmt: string) => "已为「" + app + "」设置填充格式：" + fmt,
  rulesBatchSavedToast: (count: number, fmt: string) => "已为 " + count + " 个应用设置格式：" + fmt,
  rulesAutoHabitHint: "悬浮窗开启时自动识别前台应用；在悬浮窗手动切换填充格式也会自动记录该应用的使用习惯",
  rulesCurrentAppBadge: (label: string) => "当前应用：" + label,
  tabPlugins: "插件",
  pluginsTitle: "插件",
  backToPlugins: "返回插件列表",
  pluginsSettingsTitle: "插件",
  pluginsSettingsDesc: "管理插件源 URL，导入后显示底部插件栏",
  pluginSourcesEmpty: "暂未导入插件源，点击右上角 + 添加插件源链接",
  pluginSourceAddTitle: "导入插件源",
  pluginSourceUrlLabel: "插件源 URL",
  pluginSourceUrlPlaceholder: "输入 JSON 插件源链接…",
  pluginSourceImport: "导入",
  pluginSourceCancel: "取消",
  pluginSourceRemove: "移除",
  pluginSourceRefresh: "刷新",
  pluginSourceAdded: "插件源已导入并刷新",
  pluginSourceInvalid: "请输入有效的 http:// 或 https:// 链接",
  pluginSourceFetchFailed: (msg: string) => "拉取插件源失败：" + msg,
  pluginsTabInstalled: "已安装",
  pluginsTabDiscover: "发现",
  pluginsDiscoverEmpty: "当前插件源暂无可发现插件",
  pluginsInstalledBadge: "已安装",
  pluginsInstalledSection: "已安装插件",
  pluginsAvailableSection: "可重新安装",
  pluginsCount: (installed: number, enabled: number) =>
    "已安装 " + installed + " 个 · 已启用 " + enabled + " 个",
  pluginsEmpty: "当前没有已安装的插件",
  pluginEnabled: "已启用",
  pluginDisabled: "已停用",
  pluginOpen: "进入插件",
  pluginUninstall: "卸载",
  pluginReinstall: "安装",
  pluginVersionLabel: (v: string) => "v" + v,
  pluginShareHint: "在 X / 推特中点击帖子分享并选择 moemo，已启用的插件会自动在悬浮窗中识别链接并进入扫描页。",
  pluginShareNoMatchTitle: "没有启用的插件可处理该链接",
  pluginShareNoMatchDesc: "请确认已在插件页安装并启用对应插件，或在主应用中查看。",
  pluginShareOpenApp: "打开 moemo",
  xDlName: "X / 推特媒体下载",
  xDlSummary: "解析 X / Twitter 帖子中的图片、GIF 与视频，一键导入表情库或保存原文件",
  xDlDesc: "支持粘贴帖子链接或从 X / 推特直接分享到 moemo，自动识别并扫描媒体文件。",
  xDlInputLabel: "帖子链接",
  xDlInputPlaceholder: "粘贴 x.com 或 twitter.com 帖子链接…",
  xDlPaste: "粘贴",
  xDlScan: "扫描媒体",
  xDlScanning: "正在扫描…",
  xDlRetry: "重试",
  xDlClear: "清空",
  xDlShareAutoBanner: "已通过系统分享自动识别 X / 推特链接",
  xDlInvalidUrl: "未识别到有效的 X / 推特帖子链接，请检查后重试",
  xDlNoMedia: "该帖子中没有检测到图片、GIF 或视频",
  xDlScanFailed: (msg: string) => "扫描失败：" + msg,
  xDlMediaFound: (count: number) => "检测到 " + count + " 个媒体文件",
  xDlSwitchParent: "↑ 切换到原帖",
  xDlSwitchQuoted: "↗ 切换到引用帖",
  xDlQualityLabel: "GIF 画质",
  xDlQualitySmall: "小体积",
  xDlQualityBalanced: "均衡",
  xDlQualityHigh: "高清",
  xDlQualityMax: "原帧",
  xDlCategoryLabel: "导入目标分类",
  xDlImportSticker: "导入表情库",
  xDlImportAsGif: "导入 GIF",
  xDlImportAll: "批量导入表情库",
  xDlSaveAllToAlbum: "批量保存到相册",
  xDlBatchImportProgress: (done: number, total: number) => `正在导入表情库 (${done}/${total})…`,
  xDlBatchSaveProgress: (done: number, total: number) => `正在保存到相册 (${done}/${total})…`,
  xDlBatchSavedDone: (count: number) => `已保存 ${count} 个文件到相册`,
  xDlImporting: "导入中…",
  xDlSaveOriginal: "保存原文件",
  xDlSaveGif: "保存 GIF",
  xDlSaveMp4: "保存 MP4",
  xDlSavePhoto: "保存原图",
  xDlSaving: "保存中…",
  xDlCopyLink: "复制链接",
  xDlCopied: "已复制媒体链接",
  xDlClipboardEmpty: "剪贴板为空",
  xDlSavedTo: (name: string) => "已保存到下载目录：" + name,
  xDlImportedOk: (count: number) => "已导入 " + count + " 个媒体到表情库",
  xDlActionFailed: (msg: string) => "操作失败：" + msg,
  xDlKindPhoto: "图片",
  xDlKindGif: "GIF",
  xDlKindVideo: "视频",
  xDlOriginalMp4: "原始 MP4",
  xDlOriginalPhoto: "原图",
  xDlGifFrames: (frames: number) => "GIF · " + frames + " 帧",
  xDlComputingSizes: "计算各画质大小…",
  xDlScanningProgress: "正在解析帖子链接，获取媒体信息…",
  xDlGifPreviewTitle: "GIF 转换预览",
  xDlDownloadingVideo: "正在下载原视频…",
  xDlConvertingGif: (qualityLabel: string) => "正在转换「" + qualityLabel + "」GIF…",
  xDlConvertFailed: (msg: string) => "GIF 转换失败：" + msg,
  xDlRetryConvert: "重试转换",
  xDlResolutionLabel: "视频分辨率",
  xDlFromPost: "来自本帖",
  xDlPasteXLink: "粘贴 X 链接",
  xDlPlay: "播放",
  xDlPause: "暂停",
  xDlMute: "静音",
  xDlUnmute: "取消静音",
  xDlHowToTitle: "使用方式",
  xDlHowToStep1: "1. 复制任意 X / 推特帖子链接粘贴到上方输入框，点击「扫描媒体」。",
  xDlHowToStep2: "2. 或在 X / 推特中点击帖子「分享」→ 选择 moemo，将自动跳转本页并开始扫描。",
  xDlHowToStep3: "3. 扫描完成后可一键转 GIF / 导入表情库，或直接保存原图与 MP4 到下载目录。",
  selCount: (count: number) => "已选 " + count + " 项",
  selSelectAll: "全选",
  selClearAll: "取消全选",
  selExit: "退出多选",
  selShare: "分享",
  selFavorite: "收藏",
  selLoadSlot: "装填",
  selSave: "保存",
  selMore: "更多",
  selDelete: "删除",
  selMoveToCategory: "移动到分类",
  selShareFailed: (msg: string) => "分享失败：" + msg,
  selShareUnsupported: "当前平台暂不支持系统分享",
  selSlotNoFolder: "请先在设置中选择装填目录",
  selSlotLoadedCount: (count: number) =>
    count > 1 ? "已装填 " + count + " 张图片到槽位" : "已装填到槽位",
  selFavoritedCount: (count: number) => "已收藏 " + count + " 张图片",
  selUnfavoritedCount: (count: number) => "已取消收藏 " + count + " 张图片",
  selSavedCount: (count: number) => "已保存 " + count + " 张图片到相册",
  selDeletedCount: (count: number) => "已删除 " + count + " 张图片",
  selMovedCount: (count: number, categoryName: string) =>
    "已将 " + count + " 张图片移动到「" + categoryName + "」",
  selActionFailed: (msg: string) => "操作失败：" + msg,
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
  tabRules: "Rules",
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
  importCategoryCreateNew: "Create new category",
  importCategoryCreateNewDesc: "Create a new category and select it",
  importCategoryCreateNewSelectedDesc: "Will create and save to this new category",
  importCategoryNewNameLabel: "New category name",
  importCategoryNewNamePlaceholder: "Enter new category name",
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
  floatingSection: "Floating settings",
  floatingEntryDesc: "Floating ball toggle, icon, size, corner radius, and behavior",
  floatingToggle: "Floating ball",
  floatingToggleDesc: "",
  floatingCloseOnOutside: "Close when tapping outside",
  floatingCloseOnOutsideDesc: "",
  floatingAutoSnapEdge: "Auto edge-snap",
  floatingAutoHalfHide: "Auto half-hide at edge",
  floatingOpenMain: "Open main app",
  floatingClose: "Close floating window",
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
  floatingIconDefaultDesc: "",
  floatingIconCustomDesc: "",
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
  syncColumns: "Sync floating & main app columns",
  syncColumnsDesc: "",
  perfOverlay: "Performance overlay",
  perfOverlayDesc: "Show FPS, pool size, and decode stats",
  navRailToggle: "Toggle navigation rail",
  storageSection: "Storage",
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
  aboutTitle: "About",
  aboutAuthor: "Author",
  aboutVersion: "Version",
  aboutLicensesSection: "Open Source Licenses & Dependencies",
  aboutLicenseApp: "Application License",
  rulesTitle: "Rules",
  rulesSearchPlaceholder: "Search app name or package",
  rulesPermissionTitle: "Usage Access required",
  rulesPermissionDesc: "Grant permission so the floating panel auto-detects the foreground app and applies its fill format",
  rulesGrantPermission: "Grant access",
  rulesBatchSelect: "Multi-select",
  rulesBatchDone: "Done",
  rulesBatchSetFormat: "Batch set format",
  rulesBatchSelected: (count: number) => count + " selected",
  rulesFormatDefault: "Default",
  rulesNoApps: "No installed apps found (available on Android)",
  rulesSavedToast: (app: string, fmt: string) => "Set " + fmt + " for " + app,
  rulesBatchSavedToast: (count: number, fmt: string) => "Set " + fmt + " for " + count + " apps",
  rulesAutoHabitHint: "Auto-detects the foreground app when opening the floating panel; manually switching format in the panel also saves your habit for that app",
  rulesCurrentAppBadge: (label: string) => "App: " + label,
  tabPlugins: "Plugins",
  pluginsTitle: "Plugins",
  backToPlugins: "Back to plugins",
  pluginsSettingsTitle: "Plugins",
  pluginsSettingsDesc: "Manage plugin source URLs; shows Plugins tab once imported",
  pluginSourcesEmpty: "No plugin sources yet. Tap + in the top right to import a source URL",
  pluginSourceAddTitle: "Import plugin source",
  pluginSourceUrlLabel: "Source URL",
  pluginSourceUrlPlaceholder: "Enter JSON plugin source URL…",
  pluginSourceImport: "Import",
  pluginSourceCancel: "Cancel",
  pluginSourceRemove: "Remove",
  pluginSourceRefresh: "Refresh",
  pluginSourceAdded: "Plugin source imported and refreshed",
  pluginSourceInvalid: "Please enter a valid http:// or https:// URL",
  pluginSourceFetchFailed: (msg: string) => "Failed to fetch plugin source: " + msg,
  pluginsTabInstalled: "Installed",
  pluginsTabDiscover: "Discover",
  pluginsDiscoverEmpty: "No plugins discovered from imported sources",
  pluginsInstalledBadge: "Installed",
  pluginsInstalledSection: "Installed plugins",
  pluginsAvailableSection: "Available to reinstall",
  pluginsCount: (installed: number, enabled: number) =>
    installed + " installed · " + enabled + " enabled",
  pluginsEmpty: "No plugins installed yet",
  pluginEnabled: "Enabled",
  pluginDisabled: "Disabled",
  pluginOpen: "Open",
  pluginUninstall: "Uninstall",
  pluginReinstall: "Install",
  pluginVersionLabel: (v: string) => "v" + v,
  pluginShareHint: "Share a post from X / Twitter to moemo and enabled plugins will open in a floating window to scan its media.",
  pluginShareNoMatchTitle: "No enabled plugin matches this link",
  pluginShareNoMatchDesc: "Make sure the matching plugin is installed and enabled in Plugins, or open the main app.",
  pluginShareOpenApp: "Open moemo",
  xDlName: "X / Twitter Media Downloader",
  xDlSummary: "Scan photos, GIFs & videos from X / Twitter posts, import to library or save originals",
  xDlDesc: "Paste a post link or share directly from X / Twitter to moemo for automatic media scanning.",
  xDlInputLabel: "Post URL",
  xDlInputPlaceholder: "Paste x.com or twitter.com post URL…",
  xDlPaste: "Paste",
  xDlScan: "Scan media",
  xDlScanning: "Scanning…",
  xDlRetry: "Retry",
  xDlClear: "Clear",
  xDlShareAutoBanner: "Recognized X / Twitter link from system Share",
  xDlInvalidUrl: "No valid X / Twitter post URL found",
  xDlNoMedia: "No photos, GIFs, or videos found in this post",
  xDlScanFailed: (msg: string) => "Scan failed: " + msg,
  xDlMediaFound: (count: number) => count + (count === 1 ? " media item found" : " media items found"),
  xDlSwitchParent: "↑ Parent post",
  xDlSwitchQuoted: "↗ Quoted post",
  xDlQualityLabel: "GIF quality",
  xDlQualitySmall: "Small",
  xDlQualityBalanced: "Balanced",
  xDlQualityHigh: "High",
  xDlQualityMax: "Max",
  xDlCategoryLabel: "Import to category",
  xDlImportSticker: "Import sticker",
  xDlImportAsGif: "Import GIF",
  xDlImportAll: "Batch import",
  xDlSaveAllToAlbum: "Batch save to album",
  xDlBatchImportProgress: (done: number, total: number) => `Importing to library (${done}/${total})…`,
  xDlBatchSaveProgress: (done: number, total: number) => `Saving to album (${done}/${total})…`,
  xDlBatchSavedDone: (count: number) => `Saved ${count} item(s) to album`,
  xDlImporting: "Importing…",
  xDlSaveOriginal: "Save file",
  xDlSaveGif: "Save GIF",
  xDlSaveMp4: "Save MP4",
  xDlSavePhoto: "Save photo",
  xDlSaving: "Saving…",
  xDlCopyLink: "Copy link",
  xDlCopied: "Media link copied",
  xDlClipboardEmpty: "Clipboard is empty",
  xDlSavedTo: (name: string) => "Saved to Downloads: " + name,
  xDlImportedOk: (count: number) => "Imported " + count + " item(s) to library",
  xDlActionFailed: (msg: string) => "Action failed: " + msg,
  xDlKindPhoto: "Photo",
  xDlKindGif: "GIF",
  xDlKindVideo: "Video",
  xDlOriginalMp4: "Original MP4",
  xDlOriginalPhoto: "Original photo",
  xDlGifFrames: (frames: number) => "GIF · " + frames + " frames",
  xDlComputingSizes: "Calculating sizes…",
  xDlScanningProgress: "Scanning post link and fetching media…",
  xDlGifPreviewTitle: "Converted GIF preview",
  xDlDownloadingVideo: "Downloading source video…",
  xDlConvertingGif: (qualityLabel: string) => "Converting " + qualityLabel + " GIF…",
  xDlConvertFailed: (msg: string) => "GIF conversion failed: " + msg,
  xDlRetryConvert: "Retry conversion",
  xDlResolutionLabel: "Video resolution",
  xDlFromPost: "From this post",
  xDlPasteXLink: "Paste X link",
  xDlPlay: "Play",
  xDlPause: "Pause",
  xDlMute: "Mute",
  xDlUnmute: "Unmute",
  xDlHowToTitle: "How to use",
  xDlHowToStep1: "1. Paste any X / Twitter post link above and tap Scan media.",
  xDlHowToStep2: "2. Or tap Share on a post in X / Twitter → pick moemo to open this page and scan automatically.",
  xDlHowToStep3: "3. Import directly to your sticker library (GIFs auto-convert) or save the original file to Downloads.",
  selCount: (count: number) => count + " selected",
  selSelectAll: "Select all",
  selClearAll: "Clear",
  selExit: "Exit selection",
  selShare: "Share",
  selFavorite: "Favorite",
  selLoadSlot: "Load",
  selSave: "Save",
  selMore: "More",
  selDelete: "Delete",
  selMoveToCategory: "Move to category",
  selShareFailed: (msg: string) => "Share failed: " + msg,
  selShareUnsupported: "System sharing is not supported on this platform",
  selSlotNoFolder: "Please choose a slot folder in Settings first",
  selSlotLoadedCount: (count: number) =>
    count > 1 ? "Loaded " + count + " stickers into slot" : "Loaded into slot",
  selFavoritedCount: (count: number) => "Favorited " + count + " stickers",
  selUnfavoritedCount: (count: number) => "Removed " + count + " from favorites",
  selSavedCount: (count: number) => "Saved " + count + " images to gallery",
  selDeletedCount: (count: number) => "Deleted " + count + " images",
  selMovedCount: (count: number, categoryName: string) =>
    "Moved " + count + " images to " + categoryName,
  selActionFailed: (msg: string) => "Action failed: " + msg,
};

export function strings(lang: Lang): Strings {
  return lang === "zh" ? zh : en;
}

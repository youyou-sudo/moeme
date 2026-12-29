# moemo

跨平台表情包管理器，内置 Rust 原生媒体导入/转换管线与 Android 悬浮球/悬浮窗快捷发图体验。

## 核心特性

### 1. 连续捏合缩放表情墙
- **5 档连续过渡**：支持 `1 / 3 / 5 / 9 / 13` 列无缝捏合缩放与单指惯性滚动，捏合时指尖按住的表情始终停留在当前位置。
- **无留白贴边布局**：采用 `drops[level]` 算法（`src/grid/layout.ts`）动态前移网格，缩放全程贴边无空白占位格，滚回顶部时自动平滑补回。
- **四级缩略图金字塔**：按列数自动匹配清晰度档位（1/3 列 `512px`，5 列 `256px`，9 列 `144px`，13 列 `72px`；动图按档位自动在 `webpL` / `animM` / `animXs` 间切换），3 列与 5 列采用中心优先渐进预解码，9 列与 13 列常驻轻量档位，兼顾清晰度与滚动帧率。

### 2. 本地表情库与批量导入
- **多格式与压缩包导入**：支持导入常见静图与动图（PNG、JPEG、GIF、WebP、AVIF、WebM 等）以及压缩包批量解包导入。
- **Rust 原生处理管线**：`ext/moemo-overlay` 并行完成原图归档、SHA-256 哈希去重、四级 WebP 缩略图与动图预览生成，并写入本地 SQLite 数据库。
- **分类与检索**：支持自定义分类管理、收藏与最近使用快捷视图、滚动同步的横向分类缩略图条，以及 Material 3 `SearchView` 快速搜索。

### 3. Android 悬浮球与悬浮窗
- **随时唤起**：提供带弹簧呼吸动效的桌面悬浮球，点击即可在聊天界面上方呼出悬浮表情墙，支持点击外部自动收起。
- **自由拖动与缩放**：按住顶栏空白区域或顶部外边缘可整体拖动悬浮窗（附带悬浮球同款弹簧呼吸缩放与主题色描边）；左、右、下外边缘及底角支持自由拖拽调整窗口大小。
- **一键转码保存**：点击悬浮窗内的表情即可按选定格式输出到目标槽位目录（支持自定义 SAF 目录），并通过 Material 3 `SnackbarHost` 提示结果。
- **多格式输出切换**：悬浮窗顶栏内置格式下拉菜单（并与设置页实时同步），支持：
  - **GIF**：保留最高质量动图；静态图自动封装为单帧 GIF。
  - **PNG / JPEG**：静态图自动转码，动图自动截取首帧输出。
  - **WebP**：自动转换为 WebP 输出。

### 4. 外观与体验
- **Material 3 Expressive**：支持浅色/深色主题、自定义种子色与多种配色方案，并实时同步至 Android 原生悬浮窗边框与顶栏。
- **中英双语**：内置完整中英文界面文案（`src/i18n.ts`）。

## 快速开始

```sh
# 运行开发版（支持 ios | android | macos | linux | windows）
nsh run

# 运行单元测试（App.test.tsx + Import.test.tsx + src/**/*.test.ts）
nsh test
```

### Android 悬浮窗模块与真机打包

修改 `android/overlay` 中的 Kotlin 代码后，先重新打包并更新 `android/libs/moemo-overlay.aar`：

```powershell
cd android\overlay
.\gradlew.bat stageAar
```

随后打包并安装到已连接的 Android 设备：

```sh
nsh package --target android --abi arm64-v8a --run
```

## 目录结构

```text
App.tsx                     应用入口与桌面/移动端窗口适配
src/grid/                   连续捏合缩放网格引擎、布局计算、多档位缓存与渲染
  ├── input/                捏合与滚轮输入换算
  ├── motion/               速度追踪与惯性滑行
  └── control/              drops 恢复与缩放控制
src/library/                表情库状态管理、导入与按格式导出槽位逻辑
src/settings/               应用设置与偏好持久化
src/overlay/                悬浮窗与原生宿主通信桥接
src/ui/                     界面层（Surface 主壳与共享 UI 状态）
  ├── pages/                页面（分类页、分类详情页、设置页）
  └── components/           通用组件（顶栏、分类浮标、拖拽滚动、导入弹窗、查看器等）
src/motion/                 动效策略与减少动态效果适配
src/debug/                  开发期性能采样与调试浮层
src/i18n.ts                 中英文语言包
ext/moemo-overlay/          Rust 原生扩展（SQLite 图库、压缩包解压、多格式转码与缩略图管线）
android/overlay/            Android 悬浮球、悬浮窗手势/动效与 SAF 存储模块（Gradle AAR）
```

## 平台与发布

| 目标 | 产物 | 说明 |
| --- | --- | --- |
| `android` | `.apk` | debug 签名，含完整悬浮球与悬浮窗功能 |
| `windows` | `.zip` | Release 附件 |
| `linux` | `.tar.gz` / `.deb` / `.rpm` | Release 附件 |
| `macos` / `ios` / `ios-simulator` | `.app` | ad hoc 签名，面向本地运行与模拟器 |

发布渠道与 CI（`.github/workflows/`）：

- **CI (`ci.yml`)**：Pull Request 自动运行类型检查与单元测试。
- **Release (`release.yml`)**：`master` 更新滚动构建 `nightly` 预发布；手动触发并指定版本标签（如 `v1.3.1` 或 `v1.4.0-beta.1`）时校验 `nsh.json` 版本号并附带 `SHA256SUMS`。

## 致谢

- [NSH](https://nsh.dev)：跨平台原生应用框架
- [nsh-m3](https://github.com/H2Sxxa/nsh-m3)：Material 3 Expressive 组件库

## 开源协议

[MIT](LICENSE)

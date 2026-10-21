# moemo

本地表情包管理器 — 原生 Android 应用（Kotlin + Jetpack Compose）。Gradle 根工程在仓库根目录，应用代码在 `app/`。

表情只存在手机上：导入相册或文件夹里的图片，用分类和标签整理，点一下就能保存回相册，也能在悬浮球里随手取用。搜索与文字识别全部在本机完成，完全离线。

## 功能

- **导入**：照片选择器多选，或 SAF 递归导入整个文件夹（按文件夹名建分类）；按 SHA-256 去重。静态图存 WebP、动画存 WebM，已是对应容器的文件原样保留
- **接收分享**：分享面板里的「保存到 moemo」直接收图，单张/多张都支持；类型按 mime → 扩展名 → 文件头依次判断，不是图片会明确提示
- **书架**：虚拟化网格（每行 1–9 列，双指捏合可调）、搜索（标题/标签/图片文字）、长按多选、按住扫选
- **分类**：增删改、拖拽排序、计数；多选后可批量归类、加标签、删除、装填、下载
- **分类标签条**：首页顶栏与悬浮窗底栏各一条，图标是该分类最新的一张表情
- **装填 / 下载**：装填写 `<保存目录>/Load`（只留最近一次），下载写 `<保存目录>/save`（持续累积）；默认 MediaStore，也可选任意文件夹
- **装填格式**：GIF / PNG / JPEG / webp/m 可切换并被记住；webp/m = 静态图 WebP + 动画 WebM。下载始终保留原格式
- **悬浮球 / 悬浮窗**：点表情即按当前格式装填；长按窗内表情在屏幕中央放大预览（背景压暗，按住拖动可换一张），松手即收；长按悬浮球按正在输入的文字推荐（需开启无障碍「输入读取」）
- **快捷设置磁贴**：一键开关悬浮窗
- **OCR**：本地 PaddleOCR（PP-OCRv5 + ONNX Runtime），导入后自动识别，结果进搜索
- **主题**：Material 3 动态配色，6 组种子色 × 4 种风格 × 明暗三档，可跟随系统壁纸

## 导航

首页 / 分类 / 设置是同一个横向 Pager 的三页，可左右滑动，底部导航栏点选也是同一次切换。二级页面（分类详情、外观、悬浮球、资源、关于）push 上去并隐藏底部导航。设置页只留入口，长内容各自二级页面。

## 构建

需要 Android SDK：platform 37.1、build-tools 37、NDK 30.0.15729638（arm64-v8a）。

```bash
./gradlew :app:assembleDebug          # debug APK
./gradlew :app:testDebugUnitTest      # 单元测试
./gradlew :app:lint
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

依赖仓库在国内优先走阿里云镜像（见 `settings.gradle.kts`）。

### 一键编译并安装

```bash
./scripts/install_on_device.ps1            # 编译 → 选设备 → 安装 → 启动
./scripts/install_on_device.ps1 -List      # 只看设备
./scripts/install_on_device.ps1 -Device 2  # 指定第 2 台
./scripts/install_on_device.ps1 -NoBuild   # 跳过编译
./scripts/install_on_device.ps1 -Uninstall # 先卸载（清空数据）
```

`.sh` 用同名长参数（`--device 2`、`--no-build`、`--list`）。测真实性能请用 release：debug 包带调试开销，卡顿结论不可信。

```bash
./scripts/install_production_on_device.ps1          # 编译 release、安装、启动
./scripts/install_production_on_device.ps1 -Aot    # 装完做一次 AOT，首开不卡
./scripts/install_production_on_device.ps1 -List   # 只看设备
```

release 故意用 debug 签名（可 `-r` 覆盖安装且不丢数据，不可对外发布），R8 已开启。APK 约 20 MiB，其中 `libonnxruntime.so` 占 17 MiB，模型不随包发布。

### OCR 模型（首次使用时下载）

检测 + 识别 + 字典约 20.5 MiB，放在应用私有目录 `files/models/ocr/`，**不随 APK 发布**。

- 有图待识别时才下载，全新安装且图库为空时不会白下
- `设置 → 资源` 可查看状态、下载、删除、取消下载
- 源为 `huggingface.co/PaddlePaddle`，失败自动回退 `hf-mirror.com`
- 每个文件先写 `.part` 再改名，中断不会留下坏模型
- 未下载时应用照常工作，只是搜索只匹配标题与标签

离线调试可放进 debug source set（release 永远不会包含）：

```bash
./scripts/download_ocr_models.sh        # Windows: ./scripts/download_ocr_models.ps1
```

模型来源：`PaddlePaddle/PP-OCRv5_mobile_det_onnx`、`PaddlePaddle/PP-OCRv5_mobile_rec_onnx`。

## 结构

```
app/src/main/java/com/moemo/app/
  core/          路径、哈希、搜索文本、前后台跟踪、分享接收
  data/db/       Room：stickers / categories
  data/repo/     仓库：表情、分类、设置（DataStore）
  data/migration/ 旧版数据一次性导入
  media/         导入引擎、GIF/WebP 解析、缩略图、导出、动画转码（JNI）、后台回填
  media/ocr/     PaddleOCR：检测/识别、CTC 解码、后台识别回填
  accessibility/ 无障碍「输入读取」服务
  overlay/       悬浮球与悬浮窗（前台服务 + Compose）
  tile/          快捷设置磁贴
  ui/            主题、导航、首页、分类、设置、关于
app/src/main/jni/   原样保留的 libwebp 与 webp_transcode.c
app/src/debug/assets/models/ocr/  可选：离线调试用的模型，只进 debug 包
```

## 从上一版迁移

上一版是 Capacitor + TanStack Start（React/WebView），数据存在 `moemoSQLite.db` 的 JSON 行里。首次启动读取旧库、保留 id 导入表情与分类（现有文件无需移动）、迁移保存目录与悬浮球设置，然后把旧库改名为 `moemoSQLite.db.migrated`，只迁移一次。旧实现见 git 历史第一个提交。

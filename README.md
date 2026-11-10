# moemo

本地表情包管理器 — 原生 Android 应用（Kotlin + Jetpack Compose）。Gradle 根工程在仓库根目录，应用代码在 `app/`。

表情只存在手机上：导入相册或文件夹里的图片，用分类和标签整理，点一下就能保存回相册，也能在悬浮球里随手取用。搜索与文字识别全部在本机完成，完全离线。

## 功能

- **导入**：照片选择器多选，或 SAF 递归导入整个文件夹（按文件夹名建分类）；按 SHA-256 去重。静态图存 WebP、动画存 WebM，已是对应容器的文件原样保留
- **接收分享**：分享面板里的「保存到 moemo」直接收图，单张/多张都支持；类型按 mime → 扩展名 → 文件头依次判断，不是图片会明确提示
- **书架**：一整个长列表（虚拟化网格，每行 3–9 列，双指捏合可调；悬浮窗是另一套 2–9 列），按分类分段，每段上方一行小标题写着分类名，跟着段落一起滚走；搜索命中时收成一条平铺的结果列表。支持搜索（标题/标签/图片文字）、长按多选、按住扫选
- **列表播放**：列表直接播库里的原文件——GIF / 动图 WebP 交给 Coil，WebM 由应用内的 libvpx 解码器逐帧解码绘制（不再为每张动图额外生成 256px 动图 WebP 副本；旧版本留下的副本启动时清掉）。静态图仍读 256px 静帧副本
- **分类**：增删改、拖拽排序、计数；多选后可批量归类、加标签、删除、装填、下载
- **分类标签条**：首页顶栏与悬浮窗底栏各一条，是这个长列表的目录——图标是该分类最新的一张表情，点一下直接跳到对应分段，滑动列表时高亮也跟着走；没有「全部」标签，因为列表本身就是全部。「最近使用」（时钟图标，用过才出现）按「上次打开时」的快照顺序排列，停留期间点击不会重排（避免表情乱动），下次进入才看到新顺序；长按分类图标（有震动反馈）后可拖动调整分类顺序
- **装填 / 下载**：装填写 `<保存目录>/Load`（只留最近一次），下载写 `<保存目录>/save`（持续累积）；默认 MediaStore，也可选任意文件夹
- **装填格式**：GIF / PNG / JPEG / webp/m 可切换并被记住；webp/m = 静态图 WebP + 动画 WebM。下载始终保留原格式
- **动态图转 GIF**：导入 WebM / 动图 WebP 后自动在后台转成 GIF（不阻塞导入，不再询问档位，与当前装填格式无关）；参数基于 moe-sticker-bot 的 webm→gif：FFmpeg `split[a][b];[a]palettegen=max_colors=128[p];[b][p]paletteuse=dither=atkinson`，原分辨率、原帧率、全片统一调色板 + Atkinson 抖动。调色板取 128 色（bot 用默认 256）：GIF 的索引从 8 bit 降到 7 bit，同一张 512x446 贴纸实测 1,342,723 B → 1,163,586 B（-13.3%），小尺寸贴纸 -30% 左右，画质约 -1 dB PSNR，帧数和每帧延时不变。试过再加 `stats_mode=diff`（再省 2.6%），但它会让两帧的动图 WebP 转换塌成一帧，因此不用。点装填时直接拷这份文件，不再每次编码。bot 后半段的 `gifsicle --batch -O2 --lossy=60` 也照搬：gifsicle 以独立可执行文件打包（GPL-2.0，见下文），在 FFmpeg 产出后原地重写，文件明显更小
- **悬浮球 / 悬浮窗**：点表情即按当前格式装填；长按窗内表情在屏幕中央放大预览（背景压暗，按住拖动可换一张），松手即收；长按悬浮球按正在输入的文字推荐（需开启无障碍「输入读取」）
- **快捷设置磁贴**：一键开关悬浮窗
- **OCR**：本地 PaddleOCR（PP-OCRv5 + ONNX Runtime），导入后自动识别，结果进搜索
- **主题**：Material 3 动态配色，6 组种子色 × 4 种风格 × 明暗三档，可跟随系统壁纸
- **存储使用量**：设置 → 存储使用量，按表情原图、缩略图、动图小副本、优化暂存、缓存、识别模型、数据库列出各自占用，合计是应用私有目录的总大小
- **图片优化**：存储使用量页面底部的入口。按文件类型与大小（≥2/3/4 MB 或自定义）筛选，单张或批量选择高/中/低质量压缩。动图沿用 webm→GIF 那套参数（palettegen 128 色 + gifsicle `-O2 --lossy=60`），静态图输出 WebP（无损来源走无损、JPEG 走高质量有损）。结果先放在暂存目录：点开可左右拖动或并排对比前后画质，选择放弃或保存替换原文件；优化列表支持长按多选批量处理
- **隐藏后台**：设置 → 隐私，开启后最近任务里不显示 moemo，桌面图标与启动照常

## 导航

首页 / 分类 / 设置是同一个横向 Pager 的三页，可左右滑动，底部导航栏点选也是同一次切换。二级页面（分类详情、外观、悬浮球、存储使用量、图片优化、资源、关于）push 上去并隐藏底部导航。设置页只留入口，长内容各自二级页面。

## 构建

需要 Android SDK：platform 37.1、build-tools 37、NDK 30.0.15729638（arm64-v8a）。

```bash
./gradlew :app:assembleDebug          # debug APK
./gradlew :app:testDebugUnitTest      # 单元测试
./gradlew :app:lint
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

依赖仓库在国内优先走阿里云镜像（见 `settings.gradle.kts`）。

### 性能基准

纯 Kotlin 热路径（OCR 检测框解码、CTC 解码、GIF 编码）的耗时与分配量。它只打印数字、不设阈值——机器噪声不该让构建变红——所以默认跳过，需要手动打开：

```bash
./gradlew :app:testDebugUnitTest --tests "com.moemo.app.perf.*" -PmoemoBench=true
```

检测框那一组会同时测 `ReferenceDetBoxDecoder`（改造前的实现）与 `DetBoxDecoder`，两个实现跑在同一个 JVM 里，前后对比不依赖两次运行之间机器状态一致。

### FFmpegKitNext（GIF 转换）

webm / 动图 → GIF 交给 [FFmpegKitNext](https://github.com/arthenica/ffmpeg-kit-next)（FFmpegKit 的官方续作）。它不发布 Maven 包，必须本地构建 AAR 后放进 `third_party/ffmpeg-kit-next-maven/`（该目录是构建产物，不进版本库）：

```bash
# 在 Linux（或 ubuntu:24.04 容器）里准备 Android SDK + NDK r27 + cmake，然后：
git clone https://github.com/arthenica/ffmpeg-kit-next
cd ffmpeg-kit-next
./android.sh --enable-lib-libvpx --disable-arch-arm-v7a --disable-arch-arm-v7a-neon --disable-arch-x86 --disable-arch-x86-64
# 产物：prebuilt/bundle-android-aar-24-maven/com/arthenica/ffmpeg-kit-next/9.0.2/
mkdir -p <moemo>/third_party/ffmpeg-kit-next-maven
cp -r prebuilt/bundle-android-aar-24-maven/* <moemo>/third_party/ffmpeg-kit-next-maven/
```

`--enable-lib-libvpx` 是必须的：只有 libvpx 解码 VP9 时保留 WebM 的透明通道。没放 AAR 时 Gradle 会报找不到 `com.arthenica:ffmpeg-kit-next:9.0.2`。

### gifsicle（GIF 二次优化）

bot 的第二步是 `gifsicle --batch -O2 --lossy=60`，moemo 会把 gifsicle 作为**独立可执行文件**打包：编译成 `libgifsicle.so` 放进 `app/src/main/jniLibs/<abi>/`，运行时从 `nativeLibraryDir` 执行（Android 10+ 只允许执行只读的原生库目录，且必须开启 `jniLibs.useLegacyPackaging`）。它按 GPL-2.0 单独分发，完整许可证在 `app/src/main/assets/licenses/gifsicle-GPL-2.0.txt`。

**版本固定在 1.94**：1.96 起 `--lossy` 改成按 sRGB 色差衡量（`--gamma` 默认 sRGB），同样的 `--lossy=60` 会比旧版多出约 66% 的体积（512x446 贴纸：1.94 = 1,342,723 B，1.98 = 2,226,793 B；与 bot 输出逐字节一致的是 1.94）。1.94 也正是 Ubuntu 24.04 自带的版本，即 bot 实际运行的版本。

```bash
# NDK r27 + autotools（Linux 或 ubuntu:24.04 容器）
curl -fsSL -o gifsicle.tar.gz https://github.com/kohler/gifsicle/archive/refs/tags/v1.94.tar.gz
tar -xzf gifsicle.tar.gz && cd gifsicle-1.94
autoreconf -fi
CC=$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android24-clang \
  ./configure --host=aarch64-linux-android --without-x --disable-gifview --disable-gifdiff \
  CFLAGS="-O2 -fPIE" LDFLAGS="-pie"
make -j8
cp src/gifsicle <moemo>/app/src/main/jniLibs/<abi>/libgifsicle.so
```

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

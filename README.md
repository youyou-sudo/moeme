# moemo（Android）

本地表情包管理器 — 原生 Android 应用（Kotlin + Jetpack Compose）。本仓库就是一个单体 Android
项目：Gradle 根工程在仓库根目录，应用代码在 `app/` 模块里。

表情默认只存在手机上：导入相册或文件夹里的图片/GIF/WebM，用分类和标签整理，点一下就能保存回相册，
也可以在悬浮球里随手取用。搜索、文字识别都在本机完成，完全离线。

## 功能

- **导入**：系统照片选择器多选，或用 SAF 选择整个文件夹递归导入（首页按文件夹名新建分类，
  已有同名分类就归进去；分类详情页里则整批归入当前分类）；导入时按 SHA-256 去重
- **接收分享**：在其他应用里点「分享」→「其他应用打开」，面板里会出现**「保存到 moemo」**
  （一个专门的 `activity-alias`，读起来是动作而不是应用名——阿里云盘、荣耀网盘也是这么做的），
  选它图片就直接收进书库：单张（`ACTION_SEND`）和一次多张（`ACTION_SEND_MULTIPLE`）都支持，
  走的是同一个导入引擎（同样按 SHA-256 去重），落到「未分类」并用消息条说明收了几张。
  面板对**任何内容**开放（带类型的，以及完全不带类型的纯文本分享都接）：只声明 `image/*` 时
  系统相册里能看到，QQ 之类应用里看不到——它们给文件报的类型是 `application/octet-stream` 或
  `*/*`。类型判断因此挪到了导入路径里：先看 mime、再看扩展名，都不确定时读文件头
  （PNG/JPEG/GIF/WebP/BMP/HEIC/AVIF 的魔数），所以 QQ 把图片报成
  `application/octet-stream`、文件名还可能是 `download` 也能收下；确实不是图片（或者根本没带
  文件）时提示「该文件不是图片」，不会存成一个打不开的「表情」。
  面板里的**先后顺序**由系统按使用次数排，新装的 app 排在后面：第一次要「其他应用打开」之后翻一页
  找到「保存到 moemo」，用过一次就会往前浮（这条顺序应用自己改不了——`android:priority` 对
  Activity 的 intent-filter 已被系统忽略，实测 API 33 与 37 上 APK 写 1000、PackageManager 读 0）
- **书架**：虚拟化网格（每行 1–9 列可调，默认 5 列，双指捏合也能直接调：张开手指是把图放大、
  列数变少，捏拢相反，每过一列轻震一下，松手才写进设置）、搜索、长按多选、按住扫选（像选中文本那样连续选中）
- **分类**：新建/重命名/删除、拖拽排序、每类计数；多选后可批量归类、加标签、删除、装填、下载
- **分类标签条**：Telegram 表情面板那种图标条——首页在顶栏、悬浮窗在底栏各一条，图标就是该分类里
  最新的一张表情（与分类列表用的是同一套取图机制）；点一下只看这一类，搜索和导入也落在这一类里，
  「未分类」有内容时才占一个位置。切换标签时底板、图标大小和透明度由同一个弹簧一起过渡，底板
  也是从圆盘长成方板的同一个形状，不会先变色再长大、或者两层同色叠在一起；点按不叠材料波纹，
  选择本身的动效就是那次点击的反馈
- **装填 / 下载**：点按表情或「装填」写入 `<保存目录>/Load`（默认 `DCIM/moemo/Load`）—— 只留最近
  一次，下次装填会先清掉上一次；「下载」写入 `<保存目录>/save` 并持续累积。默认用 MediaStore
  （无需存储权限，系统相册立即可见），也可选任意文件夹（SAF）；同一文件重复保存只刷新时间戳，
  不会产生重复文件
- **装填格式**：悬浮窗顶部中间（全屏与小窗隐藏按钮之间）的按钮可展开选择列表，切换 GIF / PNG /
  JPEG / webp/m，按钮上显示当前模式。装填时按该格式写出：原图是 PNG、JPEG 等静态图时，
  选 GIF 会生成**保留透明通道的单帧 GIF**；动画 GIF 选 GIF 原样保留动画；PNG / webp/m 保留透明通道，
  JPEG 不支持透明，透明区域以白色填充；动画源选 PNG / JPEG 时取首帧。选择会被记住，主页的「装填」
  也使用同一格式；「下载」始终保留原格式。**webp/m** 是书库自己的那一对：静态图装 WebP，动画（GIF、
  动画 WebP）装 WebM（libvpx 的 VP9，帧和每帧时长都保留），源文件已经是对应容器时按字节原样写出
- **导入格式**：导入的图片统一成规范容器——静态图存 WebP（源本来无损时用无损 WebP；JPEG/HEIC 这类
  已经是有损的用接近无损的高质量有损，透明通道和边沿都保留），动画存 WebM（libvpx 的 VP9 + alpha，每一帧和
  每帧时长都留下）。本来就是 WebP / WebM 的文件按字节原样存，不再重新编码。单选导入走系统文件选择器（图片 + video/webm）。画质优先
  即使结果比原文件略大也照常采用，不会为了省空间把无损降成有损。SVG、APNG、动画 HEIC/AVIF，以及设备没有原生
  编码器时的动画，也保留原容器（拍平成一张等于把用户存的东西弄丢）；文件夹导入也会收图内的 .webm
- **动画**：网格、悬浮窗和详情里的动图一直在跑（滚动/多选时暂停）。书库里的动图存的是 WebM，
  而图片解码器读不了 WebM，所以每个动图还会带一份 256px 的动画 WebP（JNI + libwebp）供播放：第一次被看到就当场生成，后台休闲时再把路径回写到数据库。原图不会被重新编码
- **悬浮球 / 悬浮窗**：在其他应用上显示悬浮球，点开就是搜索 + 网格，点表情直接按当前装填格式
  写入 `Load`；顶部中间的格式按钮可随时切换 GIF / PNG / JPEG / webp/m。悬浮窗、气泡这类由服务通过
  `WindowManager` 添加的窗口会显式开启硬件加速（Activity 的窗口由框架代劳）：没有这个 flag 时整窗
  每帧都在 UI 线程上软件光栅化，动画一碰上主线程工作（比如切标签时重建网格）就会掉帧。小窗里的网格
  同样可以用双指捏合改列数，改的是**同一个**「每行图片数量」，所以小窗里调好的排布打开主界面也是它
  （小窗的大小只决定每张图多大，不会自己增减列数——那是拖边框时最容易让人疑惑的一种「自动」）
- **长按悬浮球推荐**：长按悬浮球弹出气泡，按你正在输入的文字推荐表情（命中标题、标签或图片文字），
  点一下即装填到 `Load`；需在设置里开启无障碍「输入读取」
- **快捷设置磁贴**：一键开关悬浮窗——打开时直接弹出小窗（不是只放一个悬浮球），关闭时收起全部悬浮层
- **图片文字识别（OCR）**：导入后自动用本地 PaddleOCR（PP-OCRv5 + ONNX Runtime）识别图片里的
  文字，结果存进数据库的 `ocr_text` 字段；书架搜索同时命中标题、标签和图片文字。识别全程在
  本机进行，不上传任何数据
- **主题**：Material 3 动态配色，6 组种子色 × 4 种配色风格（柔和/表现力/鲜艳/单色）× 明暗三档；
  也可开启「系统壁纸取色」直接跟随系统壁纸（Android 12 及以上，此时配色风格不适用并隐藏）

## 导航

- **三个顶层页面可以左右滑动**：首页 / 分类 / 设置 是同一个横向 `HorizontalPager` 的三页，
  手指停在哪一页就是哪一页；底部的导航栏仍然保留，点选时是同一次切换（把 pager 动画到那一页），
  而不是另一种交互。相邻页面始终处于组合状态（`beyondViewportPageCount`），所以滑走再滑回来时
  网格还停在原来的滚动位置，不会重新播放进场动画。
- **二级、三级页面不再显示底部导航**：分类详情、外观、悬浮球、资源、关于都是 push 上去的页面，
  覆盖住三个顶层页面，此时底部的「首页 / 分类 / 设置」整体隐藏，只能用返回箭头或系统返回手势
  退出层级；平板上的侧边导航栏同理。长按多选时的操作栏不是导航，仍然照常显示。
- **设置收成入口页**：设置本身只留入口，长内容各自二级页面。外观（颜色模式、系统壁纸取色、
  主题色、配色风格、每行图片数量）与悬浮球（开关、大小、圆角、图片、以及依赖的权限）都是一行
  入口，副标题直接写出当前值；资源与关于同样是入口。保存仍留在设置页内——它本来就短。

## 构建

需要 Android SDK（platform 37、build-tools 37、NDK 30.0.15729638，arm64-v8a）。
Gradle 根工程就是仓库根目录，命令直接在根目录执行：

```bash
./gradlew :app:assembleDebug          # debug APK
./gradlew :app:testDebugUnitTest      # 单元测试
./gradlew :app:lint
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

依赖仓库在国内用阿里云镜像优先（见 `settings.gradle.kts`），需要时删掉镜像条目即可。

### 一键编译并安装到真机

`scripts/install_on_device.ps1`（Windows）和 `scripts/install_on_device.sh`（macOS / Linux /
Git Bash）把「编译 → 安装 → 启动」串成一条命令；同时插着多台设备（比如手机 + 平板 + 模拟器）
时会列出设备让你选，装哪台由你决定：

```bash
./scripts/install_on_device.ps1            # 编译 debug、选设备、安装、启动
./scripts/install_on_device.ps1 -List      # 只看当前连接了哪些设备，不安装
./scripts/install_on_device.ps1 -Device 2  # 直接指定第 2 台；也可写序列号前缀或机型名
./scripts/install_on_device.ps1 -NoBuild   # 跳过编译，重装已经打好的 APK
./scripts/install_on_device.ps1 -Uninstall # 先卸载再装（会清空应用数据）
./scripts/install_on_device.ps1 -Variant release
```

`.sh` 用同名长参数（`--device 2`、`--no-build`、`--release`、`--uninstall`、`--list`）。
adb 依次从 `ANDROID_HOME` / `ANDROID_SDK_ROOT`、`local.properties` 的 `sdk.dir`、`PATH` 里找，
所以只要 Gradle 能编译，脚本就能安装。

#### 生产（release）构建

debug 包是 `debuggable` 的：ART 会挂着 profiler，Compose 也保留调试用的检查器，在真机上就是
肉眼可见的卡顿，所以「应用很卡」这个结论在 debug 包上基本测不出真实情况。看真实性能要用 release，
`scripts/install_production_on_device.ps1` 和 `install_on_device.ps1` 是同一套「编译 → 选设备 →
安装 → 启动」流程，只是默认打 release（目前只有 PowerShell 版）：

```bash
./scripts/install_production_on_device.ps1                # 编译 release、选设备、安装、启动
./scripts/install_production_on_device.ps1 -List          # 只看当前连接了哪些设备
./scripts/install_production_on_device.ps1 -Device 2      # 直接指定第 2 台
./scripts/install_production_on_device.ps1 -Aot           # 装完让系统 AOT 编译一遍，第一次打开就不卡
./scripts/install_production_on_device.ps1 -NoBuild       # 跳过编译，重装已经打好的 APK
./scripts/install_production_on_device.ps1 -DebugVariant  # 还是要 debug 包（慢，仅调试用）
```

装之前脚本会用 `aapt2` 确认这个 APK 不是 debuggable（免得把 debug 包当成生产包测了半天），再用
`apksigner` 报一下签名证书，最后打印 APK 路径和体积；`-SkipChecks` 可以跳过这两项检查。

注意 release 目前是**故意用 debug 签名**的（见 `app/build.gradle.kts`）：同一个密钥才能用 `-r`
覆盖安装到已经在手机上的 debug 包，导入的表情和本地库都不会丢。自己手机侧载完全够用，但这不是
可以对外发布的签名。

release 开了 R8（`isMinifyEnabled` + `isShrinkResources`），这是体积的大头：关掉时
`material-icons-extended` 里那约 3.2 万个用不到的图标类会整包进 dex，光 `classes.dex` 就 28 MB。
Room / kotlinx.serialization / FloatingX 由各自的 AAR consumer 规则负责；需要自己写的保留规则
（ONNX Runtime 的 JNI 入口等）都在 `app/proguard-rules.pro`。

### APK 体积

release 包约 **20 MiB**（实测 19.9 MiB），OCR 的模型不随包发布（见下面「OCR 模型」）：

| 内容 | 打包前 | APK 内 |
| --- | --- | --- |
| `libonnxruntime.so`（arm64-v8a） | 17.1 MiB | 17.1 MiB（未压缩存放） |
| 全部代码（压缩后只剩一个 `classes.dex`） | 3.7 MiB | 1.9 MiB |
| 自编译的 `libmoemo_webp.so` | 0.54 MiB | 0.54 MiB |
| PaddleOCR 模型（det + rec + 字典） | 20.5 MiB | **0**（首次使用时下载） |

除推理库和 dex 外的应用本体（资源、manifest、kotlin builtins 等）不到 0.5 MiB。体积上限由 OCR
推理库决定：`libonnxruntime.so` 一项就占 APK 的 86%。想再压下去只有三条路，都有代价：

- 换 `onnxruntime-mobile`（arm64 原生库约 4.5 MB），但它只认 ORT 格式模型、需要离线转换，
  版本也停在 2024 年的 1.18.0，现成的 `.onnx` 模型用不了；
- 把 `libonnxruntime.so` 也改成首次使用 OCR 时下载（APK 可降到约 3 MiB），代价是 OCR 首次
  使用必须联网、要自己托管/镜像 18 MiB 的 `.so`，而且从应用私有目录加载原生库比现在直接打
  进 APK 更脆弱；
- 换掉 PaddleOCR（例如 ML Kit），但这会改变「完全离线」的承诺，也会把识别能力交给 GMS。

另外，`android:extractNativeLibs` 为 `false`，原生库按页对齐直接放在 APK 里，安装时不会在
`lib/` 下再解压一份，所以系统设置里看到的「应用大小」大致就是 APK + ART 编译产物。debug 包
因为不跑 R8、且可能带上调试用的 OCR 模型，会明显更大；对比体积请用 release。

装到手机上后，系统设置里的「应用大小」大约是 20 MiB APK 加上几 MB 的 ART 编译产物（25 MB
量级）；已下载的 OCR 模型算在「用户数据」里，另占约 20.5 MiB。之前看到 50 多 MB，是因为旧包
把 20.5 MiB 的模型打进了 APK，安装后再加上 ART 产物就到了 50 MB 量级。

### OCR 模型（首次使用时下载）

图片文字识别依赖两个 ONNX 模型（检测 + 识别）加一份字符表，合计约 20.5 MiB。它们**不随 APK 发布**，
而是放在应用私有目录 `files/models/ocr/`，在第一次真的需要识别时下载：

- 触发时机是**有图等着识别**，而不是每次启动。全新安装、图库还是空的时候不会白下这 20.5 MiB；
  导入第一批图、或已有图但从没识别过时才会去取。
- `设置 → 资源` 里能看到当前模型的状态（`未下载` / `已下载`），已下载时模型名下面显示占用大小，
  并提供「下载模型」「删除模型」和下载中的「取消下载」。
- 下载走 PaddleOCR 官方 ONNX 仓库（`huggingface.co/PaddlePaddle`），连不上时自动改用
  `hf-mirror.com` 镜像——国内网络下这层回退是必需的，不是可选优化。
- 每个文件先落到 `.part` 再改名，中断只会留下半截文件而不是一个「已下载但加载不了」的模型。
- 没下下来时应用照常工作，只是不做文字识别（搜索只匹配标题与标签），日志里提示
  `OCR model not downloaded yet`。

想离线调试时仍可把模型放进 `app/src/debug/assets/models/ocr/`：

```bash
./scripts/download_ocr_models.sh        # 或 Windows: ./scripts/download_ocr_models.ps1
```

脚本写的是 debug source set，release 包永远不会包含它：运行时优先用已下载的模型，只有 debug
包会回退到 `src/debug/assets` 里的那份。如果有人把模型放回 `src/main/assets/models/ocr/`，
`preReleaseBuild` 会让构建直接失败，避免又打出一个 38 MiB 的包。模型来源：

- 检测：`PaddlePaddle/PP-OCRv5_mobile_det_onnx`
- 识别：`PaddlePaddle/PP-OCRv5_mobile_rec_onnx`（含 `inference.yml` 字典）

## 结构

```
app/src/main/java/com/moemo/app/
  core/         路径、哈希、搜索文本、前后台与交互跟踪、分享接收（ShareIntake）
  data/db/      Room：stickers / categories 两张表
  data/repo/    仓库：表情、分类、设置（DataStore）
  data/migration/ 旧版（Capacitor + SQLite JSON 行）一次性导入
  media/        导入引擎、GIF/WebP 解析、缩略图、导出、动画转码（JNI）、后台回填
  media/ocr/    PaddleOCR（ONNX Runtime）：检测/识别引擎、CTC 解码、后台识别回填
  accessibility/ 无障碍「输入读取」服务：把当前输入框文字镜像给悬浮球长按推荐用
  overlay/      悬浮球与悬浮窗（前台服务 + Compose）
  tile/         快捷设置磁贴
  ui/           主题、导航、首页、分类、设置、关于与复用组件
app/src/main/jni/  原样保留的 libwebp 与 webp_transcode.c
app/src/debug/assets/models/ocr/  可选：离线调试用的 OCR 模型，只进 debug 包
```

## 从上一版迁移

上一版是 Capacitor + TanStack Start（React/WebView）实现，数据存在 `moemoSQLite.db` 的 JSON 行里。
本版本首次启动会：

1. 读取旧库中的表情与分类（保留 id，因此现有 `files/stickers/...` 无需移动）
2. 跳过已删除的记录，并清理它们残留的文件
3. 迁移保存目录、悬浮球设置
4. 把旧库重命名为 `moemoSQLite.db.migrated`，只迁移一次

旧实现保存在 git 历史的第一个提交里（`chore: baseline — Capacitor + TanStack Start web app`）。

# 地平线上（OnStepGuider）

> 当前开发版本为 **V1.5.14**，版本号遵循语义化规范 `MAJOR.MINOR.PATCH`。

> **发版版本号约定（务必遵守）**：每次发版必须递增版本号，绝不能下一版还显示旧号。
> 唯一版本号来源是 `app/build.gradle.kts` 里的 `versionName`（语义化 `MAJOR.MINOR.PATCH`）与
> `versionCode`（每次发版 +1）。App 顶栏左上角的 `Vx.y.z` 标记在运行时读取 `versionName` 自动显示，
> 无需改界面代码。发版流程：① 改这两处版本号 → ② 重新构建 APK → ③ 核对左上角标记已更新。

面向 **OnStep / OnStepX** 赤道仪与深空天文摄影的原生 Android 一体化控制应用（Kotlin + Jetpack Compose）。

在手机端整合 **UVC 导星闭环、赤道仪全功能控制、主相机 USB PTP 控制（含自动 B 门超长曝光）与离线互动星图** 四个工作台，摆脱笔记本电脑即可在野外完成寻星、对焦、导星与长时间曝光拍摄。

---

## 核心功能

### 取景与快捷操作

- **一键连接导星相机（V1.3.2）**：「工具 → 相机来源」顶部的「一键连接相机」按钮自动完成「扫描 → 选通道 → 打开 → 等待真实出画面」。普通 OTG / UVC 相机优先走**系统 Camera2 外部相机通道**——只要一次「相机」权限、不需要 USB 授权框（和那些能直接出画面的 OTG 相机 App 一样）；系统没把它注册成外部相机时才降级到「USB 授权 + AUSBC」，普通用户无需再在识别策略 / 授权 / UVC 打开 / 手动识别之间反复尝试；繁琐选项收进「高级」折叠。本次同时修复了「显示已连接却不出画面」的问题：连接状态改为以真实出帧为准（AUSBC 的 `isCameraOpened()` 会在未出帧时误报），授权后持续强制重开直到出帧或超时，并给出诊断指引。
- **导星**可以点击或拖动曲线旁的把手，在完整面板、误差曲线和收起之间切换。收起后，从右侧靠内的画面向左划即可拉出，屏幕最边缘留给系统返回。小屏点方向键入口会先收起曲线。
- **单反**点取景空白处或「净屏」收起参数，点「参数」或再次点空白恢复。右划收起，靠右向内左划展开，短划切换一档，长划直达。中间档可调快门与 ISO。净屏仍可按快门、停止拍摄和取消定时。
- **星图**点天体查看详情，点空白清除选中并收起坐标栏，再点空白恢复。拖动和双指缩放不会切换净屏。
- **STOP** 沿用赤道仪的 `:Q#` 命令，针对 GOTO 和导星脉冲。恒星跟踪、导星任务和相机曝光各有独立的停止操作。

### 1. 导星（Autoguiding）
- **多品牌导星相机驱动**：
  - **ZWO 振旺**（ASI120MM / 220MM / 290MM / 174MM / 178 / 585 等，官方 Android SDK，支持真实硬件曝光、增益、Binning）
  - **Player One 玩家一号**（Ceres-M / Mars-M / Sedna-M / Xena-M 等，官方 AAR SDK，独立 SONAME `libusb-1.0-po.so`）
  - **ToupTek 图谱及贴牌生态**（GPM462M/C、GPM585M、RisingCam、Altair、Ogma、欧尼等，官方 `libtoupcam.so` + 轻量 C++ JNI）
  - **QHY5-II、QHY5L-II-M / C（实验性，待实机验证）**。USB OTG 直连，支持硬件曝光、增益、软件 Bin 1/2/4 和彩色转灰度。在「工具 → 相机来源」选择「一键连接相机」。冷启动会向相机 RAM 加载临时固件，设备从 `1618:0920` 变为 `1618:0921` 后可能再次申请授权。请等到预览出图再选星。如果连接失败，请保留「高级 → 复制诊断」中的 USB 编号、传感器型号与报错。暂未接入 QHY5III、同编号的其他传感器和相机 ST-4 输出。固件与时序表见 [来源说明](app/src/main/assets/qhy/NOTICE.txt)。
  - **通用 UVC 与手机 Camera2**（SVBONY SV105 / SV205、免驱 USB 摄像头及手机自带相机）
  - 插上 USB 自动按 VID/PID 精准分流（隔离单反 PTP、赤道仪串口、AM5 串口、电调焦）；
- **星点检测与多星追踪**：背景直方图噪声估计 + 亚像素加权质心、多星追踪（`MultiStarTracker`）、跟丢自动重捕；
- **PHD2 算法移植**：内置 Hysteresis、ResistSwitch、Lowpass / Lowpass2、ZFilter、PPEC 等导星算法，以及基于焦距 / 像元 / Binning 的物理角秒换算、2×2 校准矩阵与 Dec 空程补偿；
- **实时监控**：误差曲线、散点图、星点剖面 / HFD 监控与内置 `GuideServer` 服务；
- **新手引导**可从导星页未连接时的按钮或「工具中心 → 新手引导」打开。它会根据相机画面、赤道仪连接和选星状态提示下一步。没有设备时可用演示模式练习，正式导星需要手动开始。
- **切页保活**：切换至赤道仪、单反或星图页面时，导星预览与导星闭环持续在后台原地运行不中断。

### 2. 赤道仪控制（OnStep / OnStepX）
- **四种通信链路**：
  | 方式 | 协议 / 实现 | 默认参数 | 说明 |
  | --- | --- | --- | --- |
  | WiFi | TCP 直连 | `192.168.0.1:9999` | 支持赤道仪 AP 热点或局域网 STA 模式 |
  | USB 串口 | OTG 串口 | `9600, 8N1`（可调） | 支持 CH340 / CP210x / FTDI / CDC-ACM（ESP32 等） |
  | 蓝牙 SPP | 经典蓝牙串口 | SPP UUID `00001101-…` | 适配 HC-05 / HC-06 / ESP32 经典蓝牙 |
  | 蓝牙 BLE | GATT 透传 | 自动匹配 NUS / 可写特征 | 适配 HM-10 / nRF / ESP32 BLE |
- **完整控制中心**：手机对时、N 星对齐、Home / 停泊、恒星/月球/太阳/King 跟踪与微调、3×3 方向手控、调焦器与旋转器控制、B1900 / B1950 / J2000 / JNow 历元坐标转换与 Goto / Sync、多站点与限位配置；
- **轮询互斥保护**：仅当前可见页面执行 `:GU#` 状态轮询，避免多页面并发争抢同一串口/蓝牙互斥锁。

### 3. 单反 / 微单相机控制（USB OTG PTP）

#### 电子光圈与望远镜对焦

- 「单反 → 光圈」按当前连接的机身与镜头读取可调能力。建议使用照片 A 或 M 档。索尼 SDIO 3 可选档或输入 F 值，SDIO 2 可用「F 值 − / +」逐档调节。尼康和标准 PTP 相机共用光圈选档与回读逻辑。每次写入前重新核对档位，结果以机身回读为准。只读、固定光圈或无电子触点时会说明原因。
- 「单反 → 对焦」（左侧对焦框图标）可单独使用 OnStep 电调焦。先在「赤道仪」连接已配置调焦器的 OnStep 控制器，回到对焦面板按住「− / +」移动，松手请求停止，每次最多按住 3 秒。可点「刷新」读取位置，或点「停止调焦」。这个入口不需要相机支持 AF，也不直接驱动独立 USB 电调焦器。
- 望远镜手动调焦时开启实时取景，用 1×、2×、4× 放大中心画面观察焦点。放大仅影响预览。使用电子镜头时点「镜头 AF」向相机发出对焦请求。不根据光圈读数自动切换调焦设备。
- 新的光圈和电调焦控制已做模拟协议测试，仍需实机验证。反馈问题可附「单反 → 诊断」中的光圈行，分享前请遮盖序列号。

#### 索尼 Alpha · USB PC Remote（实验性）

优先适配 **α7 IV（ILCE-7M4 / A7M4）** 和较新的机身。应用按相机返回的能力协商 SDIO 3.0 或 2.0，没有按型号限制连接。协议测试使用模拟数据，实体机兼容性仍待验证。

1. 在相机上退出回放，切换到静态照片、单张拍摄。建议先用 M 档、手动对焦和 1 秒曝光试拍。
2. 使用支持数据传输的 USB 线连接支持 OTG 的 Android 设备。在相机上选择「遥控拍摄」或「电脑遥控 / PC Remote」。MTP、海量存储和 USB 直播模式无法用于遥控。
3. 应用按机身能力显示「SD」「手机」「双存」或「待确认」，不会修改机身保存设置。α7 II（ILCE-7M2）等没有保存目的地菜单的机身请选择 [USB 连接 → 电脑遥控](https://helpguide.sony.net/ilc/1450/v1/zh-cn/contents/TP0000244413.html)。首次建议单张 JPEG 试拍，确认手机收到照片后再拍摄重要内容。Android 10 及以上保存到 `Download/OnStepGuider`，更早版本使用应用专属 DCIM/单反照片目录。等待接收完成再拔线，手机接收模式不保证机身也有副本。
4. 打开应用「单反」页，点连接图标并允许 USB 访问。确认型号、快门与 ISO 后开启取景，试拍并按应用显示的保存位置检查照片。取景、对焦、参数写入和 B 门取决于机身及当前拍摄模式。部分旧机需在机身调节参数后刷新。
5. 如果连接失败，关闭其他占用相机的应用，重新插拔并确认 USB 模式。可在「诊断」查看型号、固件、握手和属性读取结果。分享报告前请遮盖序列号。

参见索尼 α7 IV 的[遥控拍摄连接说明](https://helpguide.sony.net/ilc/2110/v1/zh-cn/contents/TP1000656546.html)和[遥控拍摄设置](https://helpguide.sony.net/ilc/2110/v1/zh-cn/contents/TP1000659904.html)。

#### 尼康与标准 PTP
- 面向 **尼康单反（如 D610）** 及标准 PTP 机身的原生 Android USB Host 驱动（`PtpCameraLink`）；
- 支持快门、ISO、光圈、电量读取与参数写入、LiveView 实时取景、最新照片预览与下载到手机；
- **尼康光圈控制（Z5 待实机验证）**。变焦后重新打开选档窗口即可更新可用档位。若写入未生效，可在「诊断」中查看「光圈」一行的响应码和回读值。
- **深空自动 B 门（Bulb）超长曝光**：
  - 超过机身常规快门上限（30s）时自动切换至 **Bulb（`0xFFFFFFFF`）** 模式，支持单张最长 **3600s**（内置 `60s / 120s / 180s / 300s` 快捷挡位及自定义输入）；
  - 通过 `0x9207` 开启快门、单调时钟精准计时并定时轮询 `0x90C7` 保活，到期或手动中止时强制发送 `0x920C TerminateCapture` 安全关闭快门并等待写卡就绪；
- 支持 24 小时制定时启动与连续间隔拍摄，切页时 PTP 会话与拍摄任务全程保活。

### 4. 离线互动星图（Sky Chart）
- 内置星表、星座连线、深空天体（DSO）与太阳系天体位置计算；
- 支持手势缩放/平移、罗盘指向（切页自动停用传感器省电）、目标搜索与一键发送 GOTO / Sync 到赤道仪。

### 5. 天文野外交互设计
- **单窗口四页横向切换**：竖屏底部常驻 Dock（支持轻扫切页）+ 横屏双栏自适应布局；
- **218° 深蓝极光主题 + 夜间红光滤镜**：全局一键红光护眼，保护暗适应视力；
- 顶栏常驻连接状态、追踪/锁定胶囊与急停 `■ STOP`（`:Q#`）。

---

### 6. 三点极轴对准（TPPA）

在 **工具中心 → 三点极轴** 打开。流程参考 [N.I.N.A. 三点极轴插件](https://github.com/isbeorn/nina.plugin.polaralignment/blob/master/PolarAlignment/FAQ.md) 和 [IndigoObservatory Android 采样流程](https://github.com/Indigo2233/IndigoObservatory/blob/main/docs/POLAR_ALIGNMENT_DIAGNOSTICS.md)。不需要看见北极星。

1. 停止导星和拍摄计划，先粗调极轴、对焦并校准手机时间。选高度超过 15°、远离正东正西及天顶的星区。检查转轴全程的线缆、限位、翻转和碰撞风险。
2. 打开导星相机，或在进入页面前连接能回传原图 JPEG 的主相机。按实际相机设置焦距、像元尺寸和硬件合并倍率。内置星表需要近似指向及至少 4 颗可匹配的星，窄视场或星少时可换星区或使用更深的星表。
3. **自动转轴** 会开启恒星速跟踪，从当前视场采第 1 点，再让 OnStep 沿赤经轴同向转两次。默认每次 15°，可选 5°–40°。**手动采点** 需自行保持跟踪和赤纬不变，按提示转动赤经轴并确认停稳。没有架台读数时填写站点经纬度（东经为正）。使用 CSV 或附近解析时还要填写起点赤经、赤纬（度）。
4. 解析失败时可原位重拍。三点完成后保持跟踪，按实时提示微调高度和方位螺丝。连续两帧进入容差时停止刷新，容差设为 0 可持续刷新。若视场不适合校正或误差过大，请换天区或粗调后重测。
5. 点击 **STOP** 或离开页面可中止流程。自动模式结束后保留恒星速跟踪。若连接中断或无法确认停轴，请直接在架台上停机。可先在连接页开启演示模式练习。

#### ASTAP 解析与星库管理

支持 Android 8.0 及以上 ARM64 环境。APK 内含[官方 ASTAP Android CLI](https://sourceforge.net/projects/astap-program/files/android/)（Han Kleijn，MPL 2.0），源码见 [han-k59/astap](https://github.com/han-k59/astap)。引擎和 CSV 亮星表随包提供，ASTAP 分区星库单独安装。

进入 **工具中心 → 三点极轴 → 管理星库**（也可点右上角云图标）。输入实际拍摄图像的像素高度，结合焦距、传感器像元尺寸和拍摄 Bin 查看推荐。使用缩图回传时，请按原始拍摄尺寸估算。实际解析会计入应用内部的缩放。

| 星库 | 推荐垂直视场 | 压缩包大小 |
|---|---|---|
| D50 | 0.2° 到 0.3° | 901 MB |
| D20 | 0.3° 到 0.6° | 400 MB |
| D05 | 0.6° 到 3° | 102 MB |
| G05 | 3° 到 20° | 102 MB |
| W08 | 20° 以上 | 327 KB |

推荐表优先考虑下载体积。选中星库后点击 **下载并启用**，中断后可以继续下载。也可以从 [ASTAP 官方目录](https://sourceforge.net/projects/astap-program/files/star_databases/) 获取对应的原始 ZIP，点击 **导入 ZIP**。请勿解压或重新打包。D20、D50 优先尝试[IndigoObservatory镜像](https://github.com/Indigo2233/IndigoObservatory/blob/main/app/src/main/java/com/indigo/mobileobservatory/astrometry/PlateSolveModels.kt)。通过 SHA-256 校验并完成解压后可离线使用。星库和交互星图的数据相互独立。

- **附近解析** 使用约 8° 搜索半径，适合已知大致指向的架台。
- **首点全天盲解** 允许在未知起点坐标时测量，仍需正确的视场参数。后续按上一点和转轴角预测位置，使用附近解析。手动模式无需连接架台。自动转轴仍需有效的 OnStep 状态及坐标反馈。
- 使用 ASTAP 时不会在失败后静默切换解析器。如要切回内置亮星表，在星库管理中点 **使用 CSV 解析**。演示模式始终使用模拟星场。

设备测试使用 `AstapDeviceTest`。在 ARM64 调试应用的 `cache` 下分别放置官方 W08 和 D05 压缩包，命名为 `astap-test.zip` 和 `astap-d05.zip`，再运行 `:app:connectedDebugAndroidTest`。未提供对应文件时跳过该项。测试以应用亮星表生成两组已知中心的合成图像，验证 ZIP 安装、盲解、附近解析和 WCS 投影方向。

## 目录结构

```text
app/src/main/java/com/beichen/guider/
├── camera/   UVC（libuvc 串行引擎，V1.5.13 起；V1.5.14 加固）、Camera2 相机取流、帧中转与渲染
├── guide/    星点检测、多星追踪、PHD2 导星算法、校准矩阵、监控视图与 GuideServer
├── link/     WiFi TCP / USB 串口 / 蓝牙 SPP / 蓝牙 BLE 与单反 USB PTP 链路
├── onstep/   OnStep LX200 协议指令集、历元岁差转换（Epoch）与客户端封装
├── sky/      离线星表、深空天体/太阳系计算、星图渲染引擎与搜索
├── ui/       单窗口主舞台（MainActivity）、四大工作台 Fragment 与 Compose 组件/主题
├── util/     参数持久化、屏幕适配与设备配置
└── demo/     演示/调试辅助
```

---

## 环境要求与构建

### 工具链
- **JDK**: 17 或 21（Kotlin 2.0.21 建议使用 JDK 17 / 21）
- **Gradle**: 8.13（工程已内置 Gradle Wrapper）
- **Android SDK / NDK**: `compileSdk = 36`，`minSdk = 24`，`targetSdk = 30`，`NDK 25.1.8937393`，`CMake 3.22.1`

> **依赖与目标版本说明**：
> - 工程路径请使用纯英文/数字目录（Windows 下 AGP 不支持含中文路径）。
> - UVC 相机引擎（V1.5.13 起）：`UvcFragment` 直接驱动 libuvc 的 `USBMonitor` + `UVCCamera`，所有 native 开关/切分辨率/切格式操作都串行在一条专用线程上（替代 AUSBC `CameraClient` 的异步 close/open 重开模型），修复「连接 UVC 即闪退」「改分辨率瞬间闪退」；`libausbc 3.2.3` 仍作为原生库载体保留，其 POM 把 `libuvc` 标为 runtime，需在 `app/build.gradle.kts` 显式声明 `libuvc:3.2.3` 才能编译期可见。
> - UVC 连接/切换加固（V1.5.14）：预览面改用 `SurfaceView`（surface 销毁前同步停流，避免 native 持有失效窗口）；ui 启动不再重复重建 `UvcFragment`；`getSupportedSizeList()` 前先调 `getSupportedSize()` 拿到描述符尺寸表；切分辨率/格式失败不再自动 destroy+重开；保存的分辨率若在当前格式下不支持会自动回退「自动（≤640×480）」。
> - **UVC 传输格式可选**：设置 → 光学 → 「UVC 相机画面」或画面左下角分辨率胶囊 →「传输格式」，可选 自动（MJPEG 优先、失败回退 YUYV）/ MJPEG（压缩、省带宽）/ YUYV（未压缩、星点质心更稳），启动识别/旋转时会自动回退到可选格式并提示。
> - UVC 相机依赖固定在 `AUSBC 3.2.3`（`libausbc` / `libuvc` / `libnative` 同步锁定，避免 JitPack 上 3.3.x 原生模块缺失问题）。
> - 因 AUSBC 3.2.x 内部 `USBMonitor` 构造 `PendingIntent` 未附带 `FLAG_IMMUTABLE`，`targetSdk` 刻意保持 `30` 以确保 Android 12+ 侧载安装后 UVC 相机正常注册。

### 命令行构建与测试

```bash
# macOS / Linux
./gradlew assembleDebug testDebugUnitTest

# Windows (cmd / PowerShell)
.\gradlew.bat assembleDebug testDebugUnitTest
```

构建产物位于：`app/build/outputs/apk/debug/app-debug.apk`

单元测试覆盖 PHD2 导星算法、历元岁差转换、OnStep 协议解析、尼康 PTP / B 门编解码及索尼 PC Remote 模拟事务。

### GitHub Actions 自动编译与发布

仓库已配置 [release.yml](.github/workflows/release.yml)：每当推送以 `v` 开头的版本标签（例如 `v0.1.0-pre.1`）时，自动在云端运行单元测试、打包 APK 并创建对应 GitHub Release（`v0.*` 或含 `-pre`/`-beta`/`-rc` 的标签自动标记为 **Pre-release**）。

```bash
git tag v0.1.0-pre.1
git push origin v0.1.0-pre.1
```

> 如需在 Release 中输出正式签名包，只需在仓库 **Settings → Secrets and variables → Actions** 中配置 `RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD` 四个机密变量即可自动切换为正式签名构建；未配置时自动构建可直接侧载安装的预发布 APK。

---

## 硬件使用提示

1. **多 USB 外设供电**：若同时通过手机 USB-C 口接入 UVC 导星相机、单反相机或 USB 串口，请使用**带独立供电的 OTG Hub**；也可使用 WiFi / 蓝牙控制赤道仪，将 USB 口留给相机。
2. **导星前开启跟踪**：赤道仪需先开启恒星跟踪（`:Te#` / `:TQ#`）再执行校准与导星。
3. **尼康单反 >30s B 门**：请将相机机顶模式转盘旋至 **`M` 档**，并关闭机身自动 ISO；在 App 中输入大于 `30` 的秒数即可自动启用 B 门计时拍摄。

---

## 常用 OnStep 指令速查

| 功能 | 指令 | 说明 |
| --- | --- | --- |
| 脉冲导星 | `:MG<w/e/n/s><ms>#` | 返回 `1`/`0`；静默版为 `:Mg<dir><ms>#` |
| 方向点动 / 急停 | `:Mw# :Me# :Mn# :Ms#` / `:Q#` | 单轴停止为 `:Qw#` `:Qe#` `:Qn#` `:Qs#` |
| 导星速率档 | `:Rn#` / `:GX90#` | 设置速率档位 / 查询当前脉冲导星速率 |
| 跟踪控制 | `:Te#` / `:Td#` / `:TQ#` | 开跟踪 / 关跟踪 / 恒星时速率 |
| 状态与坐标 | `:GU#` / `:GR#` / `:GD#` | 查状态标志串、当前 RA / Dec |
| Goto / Sync | `:Sr...#` `:Sd...#` `:MS#` / `:CM#` | 设置目标坐标并指向 / 同步 |

---

## 贡献者（Contributors）

- **泡面不放辣就好了**：项目提出者与初期维护者，负责整体工程框架搭建及核心底层算法撰写（导星算法、协议封装与星图底层框架等）。
- **tifisht**：后期加入维护，负责缺陷排查与修复（Bug Fix）、现代界面与交互优化、硬件外设适配（单反 USB PTP / 自动 B 门 / 多设备兼容）及项目管理。


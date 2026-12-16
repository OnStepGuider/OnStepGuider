# 地平线上（OnStepGuider）

> 当前开发版本为 **V1.1.0**，版本号遵循语义化规范 `MAJOR.MINOR.PATCH`。

> **发版版本号约定（务必遵守）**：每次发版必须递增版本号，绝不能下一版还显示旧号。
> 唯一版本号来源是 `app/build.gradle.kts` 里的 `versionName`（语义化 `MAJOR.MINOR.PATCH`）与
> `versionCode`（每次发版 +1）。App 顶栏左上角的 `Vx.y.z` 标记在运行时读取 `versionName` 自动显示，
> 无需改界面代码。发版流程：① 改这两处版本号 → ② 重新构建 APK → ③ 核对左上角标记已更新。

面向 **OnStep / OnStepX** 赤道仪与深空天文摄影的原生 Android 一体化控制应用（Kotlin + Jetpack Compose）。

在手机端整合 **UVC 导星闭环、赤道仪全功能控制、单反相机 USB PTP 控制（含自动 B 门超长曝光）与离线互动星图** 四个工作台，摆脱笔记本电脑即可在野外完成寻星、对焦、导星与长时间曝光拍摄。

---

## 核心功能

### 1. 导星（Autoguiding）
- **多品牌主流导星相机原厂 SDK 适配**：
  - **ZWO 振旺**（ASI120MM / 220MM / 290MM / 174MM / 178 / 585 等，官方 Android SDK，支持真实硬件曝光、增益、Binning）
  - **Player One 玩家一号**（Ceres-M / Mars-M / Sedna-M / Xena-M 等，官方 AAR SDK，独立 SONAME `libusb-1.0-po.so`）
  - **ToupTek 图谱及贴牌生态**（GPM462M/C、GPM585M、RisingCam、Altair、Ogma、欧尼等，官方 `libtoupcam.so` + 轻量 C++ JNI）
  - **通用 UVC 与手机 Camera2**（SVBONY SV105 / SV205、免驱 USB 摄像头及手机自带相机）
  - 插上 USB 自动按 VID/PID 精准分流（隔离单反 PTP、赤道仪串口、AM5 串口、电调焦）；
- **星点检测与多星追踪**：背景直方图噪声估计 + 亚像素加权质心、多星追踪（`MultiStarTracker`）、跟丢自动重捕；
- **PHD2 算法移植**：内置 Hysteresis、ResistSwitch、Lowpass / Lowpass2、ZFilter、PPEC 等导星算法，以及基于焦距 / 像元 / Binning 的物理角秒换算、2×2 校准矩阵与 Dec 空程补偿；
- **实时监控**：误差曲线、散点图、星点剖面 / HFD 监控与内置 `GuideServer` 服务；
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

#### 索尼 Alpha · USB PC Remote（实验性）

优先适配 **α7 IV（ILCE-7M4 / A7M4）** 和较新的机身。应用按相机返回的能力协商 SDIO 3.0 或 2.0，没有按型号限制连接。协议测试使用模拟数据，实体机兼容性仍待验证。

1. 在相机上退出回放，切换到静态照片、单张拍摄。建议先用 M 档、手动对焦和 1 秒曝光试拍。
2. 使用支持数据传输的 USB 线连接支持 OTG 的 Android 设备。在相机上选择「遥控拍摄」或「电脑遥控 / PC Remote」。MTP、海量存储和 USB 直播模式无法用于遥控。
3. 在机身的「遥控拍摄设置」中将「静态影像保存目的地」设为「仅拍摄装置」，插入可写存储卡。应用不自动修改保存目的地，当前不支持索尼照片回传手机。
4. 打开应用「单反」页，点连接图标并允许 USB 访问。确认型号、快门与 ISO 后开启取景，试拍并在机身上检查照片。取景、对焦、参数写入和 B 门取决于机身及当前拍摄模式。部分旧机需在机身调节参数后刷新。
5. 如果连接失败，关闭其他占用相机的应用，重新插拔并确认 USB 模式。可在「诊断」查看型号、固件、握手和属性读取结果。分享报告前请遮盖序列号。

参见索尼 α7 IV 的[遥控拍摄连接说明](https://helpguide.sony.net/ilc/2110/v1/zh-cn/contents/TP1000656546.html)和[遥控拍摄设置](https://helpguide.sony.net/ilc/2110/v1/zh-cn/contents/TP1000659904.html)。

#### 尼康与标准 PTP
- 面向 **尼康单反（如 D610）** 及标准 PTP 机身的原生 Android USB Host 驱动（`PtpCameraLink`）；
- 支持快门、ISO、光圈、电量读取与参数写入、LiveView 实时取景、最新照片预览与下载到手机；
- **尼康光圈控制（Z5 待实机验证）**。在照片模式下选择 A 或 M 档，连接可由机身控制光圈的镜头，点「单反 → 光圈」选择机身返回的档位。变焦后重新打开选档窗口即可更新可用档位。若写入未生效，可在「诊断」中查看「光圈」一行的响应码和回读值。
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

## 目录结构

```text
app/src/main/java/com/beichen/guider/
├── camera/   UVC (AUSBC) 与 Camera2 相机取流、帧中转与渲染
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


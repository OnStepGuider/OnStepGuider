<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="112" alt="地平线上 OnStepGuider Logo" />

<h1>地平线上 · OnStepGuider</h1>

<p><strong>面向 OnStep / OnStepX 赤道仪与深空天文摄影的原生 Android 一体化控制应用</strong></p>

<p>
  在手机端整合自动导星、赤道仪控制、主相机拍摄、离线互动星图、三点极轴与离线双镜仿真，<br/>
  摆脱笔记本电脑，在野外完成寻星、对轴、导星与长曝光拍摄。
</p>

<p>
  <a href="https://github.com/OnStepGuider/OnStepGuider/releases">
    <img src="https://img.shields.io/badge/Beta-v0.1.1-7C6AF6?style=flat-square" alt="测试版 v0.1.1" />
  </a>
  <a href="https://github.com/OnStepGuider/OnStepGuider/actions/workflows/ci.yml">
    <img src="https://github.com/OnStepGuider/OnStepGuider/actions/workflows/ci.yml/badge.svg?branch=master" alt="Android CI" />
  </a>
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024%20%C2%B7%20arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 7.0+ arm64-v8a" />
  <img src="https://img.shields.io/badge/Kotlin%20%C2%B7%20Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin and Jetpack Compose" />
</p>

<p>
  <a href="#界面预览">界面预览</a> ·
  <a href="#核心功能">核心功能</a> ·
  <a href="#设备支持">设备支持</a> ·
  <a href="#下载与安装">下载安装</a> ·
  <a href="https://github.com/OnStepGuider/OnStepGuider/wiki">使用手册 (Wiki)</a> ·
  <a href="CONTRIBUTING.md">参与开发</a>
</p>

</div>

---

## 界面预览

<div align="center">
  <img src="docs/assets/preview-guiding.png" width="92%" alt="导星工作台实时闭环预览" />
  <br/>
  <sub>导星工作台：实时 RMS 误差曲线、多星追踪、100×100 星点放大窗、散点图与悬浮方向键</sub>
</div>

<br/>

| 离线互动星图（Stellarium 引擎 · GOTO 自动居中） | 导星助手（PHD2 指标对齐 · 后台极轴监测） |
| :---: | :---: |
| <img src="docs/assets/preview-skychart.png" width="100%" alt="离线互动星图" /> | <img src="docs/assets/preview-guiding-assistant.png" width="100%" alt="导星助手报告" /> |

---

## 核心功能

- **自动导星（Autoguiding）**：移植 PHD2 核心导星算法（Hysteresis、ResistSwitch、Lowpass / Lowpass2、ZFilter、PPEC）与检星指标；支持多星追踪、按相机及采集格式隔离暗场、UVC 多帧降噪、丢星手动/自动重选、内置 PHD2 兼容 JSON-RPC 服务（`GuideServer`），切换工作台时后台原地持续运行。
- **赤道仪控制（OnStep / OnStepX）**：支持 WiFi TCP、USB 串口、经典蓝牙 SPP 与 BLE 四种链路；提供手机对时、N 星对齐、Home / 停泊、多速率跟踪、限位告警锁定、调焦器与旋转器控制，以及 B1900 / B1950 / J2000 / JNow 历元转换。
- **天文相机双用途**　启动时已连接或重新插入受支持的相机后，按型号和 USB 编号逐台选择「作为导星相机」或「作为主相机」。取消后可从「相机来源」的 USB 列表点「选择用途」。同一台相机一次只承担一种用途，切换前请停止当前任务。
- **采集位深**　在导星页点曝光参数，或在天文主相机页选择「自动 / 8 位 / 高位深」。导星自动模式按画幅和曝光估算传输量，拍摄自动模式优先高位深。导星、校准或暗场采集中禁止切换。QHY5 当前只接收 8 位。各天文相机的导星与扣暗场计算统一到 16 位数值范围，8 位输入仍保留原有精度。升级或切换格式后请检查暗场匹配，未匹配时需重拍。
- **天文主相机拍摄**　在「主相机」页设置曝光（0.001–300 秒，受机型限制）、增益和张数（1–999），点「实时预览」检查构图，停止预览后单拍或连拍。预览为灰度自动拉伸，照片以 Bin 1 保存为 8 位或 16 位容器的 FITS，不套用导星暗场。Android 10 及以上保存到 `Download/OnStepGuider`，更早系统保存到应用外部文件目录的 `DCIM/天文照片`。SDK 无法区分同型号设备时，请只接入其中一台。
- **主相机拍摄（USB OTG）**：支持尼康标准 PTP 与自动 B 门超长曝光（最长 3600s）、尼康 D5100 原生 14 位 FReLIT RAW14（直出 `.fits` + `.jpg`）、索尼 Alpha USB PC Remote（实验性）；支持 24 小时定时、间隔连拍、OnStep 电调焦联动与手机相册直览。
- **离线互动星图（Sky Chart）**：基于 Stellarium Web Engine 离线渲染星表、星座与深空影像；支持罗盘指向、多编号搜索与 GOTO 后单反拍照自动解析居中。
- **三点极轴对准（TPPA）与观测工具**：无需看见北极星，支持导星相机或单反/微单，内置星表与 ASTAP 均支持首点全天盲解；配套 PHD2 导星助手、后台极轴监测及离线双镜观测仿真（手机端与桌面端共用同一模型）。
- **天文野外交互**：单窗口四页横向切换与横竖屏自适应布局；支持锁定、日出日落及三时段自动配色，提供一键全局夜间红光护眼滤镜与常驻 `:Q#` 急停按钮。

---

## 设备支持

> 各类相机的 USB 模式设置、驱动分流、UVC 降噪与供电提示将在正式开源后随 [使用手册 (GitHub Wiki)](https://github.com/OnStepGuider/OnStepGuider/wiki) 一并上线。

| 类别 | 支持范围 | 说明 |
| --- | --- | --- |
| **导星相机** | ZWO 振旺 · Player One 玩家一号 · ToupTek 图谱及贴牌生态 · QHY5-II / 5L-II（实验性） · 通用 UVC / Camera2 | 一键扫描分流；天文相机统一使用 16 位导星数据；UVC 支持多帧降噪与格式选择 |
| **天文主相机（OTG）** | ZWO ASI · Player One · ToupTek · 已适配的 QHY5 | 预览、单拍与连拍，实际位深和曝光范围取决于驱动和机型 |
| **主相机（OTG）** | 尼康标准 PTP（如 D610） · 尼康 D5100（FReLIT RAW14 / 普通 PTP） · 索尼 Alpha PC Remote（实验性） | 尼康超 30s 自动切 B 门；D5100 原生 14 位输出 FITS/JPEG；切页保活不中断拍摄 |
| **赤道仪链路** | WiFi TCP · USB OTG 串口（CH340 / CP210x / FTDI / CDC-ACM） · 经典蓝牙 SPP · 蓝牙 BLE | 兼容 OnStep / OnStepX LX200 协议；支持单反页联动 OnStep 电调焦 |

---

## 下载与安装

- **GitHub Releases**：前往 [Releases 页面](https://github.com/OnStepGuider/OnStepGuider/releases) 下载最新正式版或预发布 APK（仅支持 `arm64-v8a`，Android 7.0+）。
- **国内镜像（CNB）**：[正式版发布页](https://cnb.cool/OnStepGuider/releases/-/releases) · [测试版发布页](https://cnb.cool/OnStepGuider/beta/-/releases)
- **应用内更新**：安装后可在 **工具中心 → 应用更新**（或点击首页版本号）切换正式版 / 测试版通道，检查更新并离线回看本版说明。详见 [应用更新与首发迁移](docs/APP_UPDATES.md)。

> 多台 USB 设备同时接入手机时，建议使用**带独立供电的 OTG Hub**；也可通过 WiFi / 蓝牙连接赤道仪，将 USB 口留给相机。

---

## 文档导航

### 用户手册（GitHub Wiki · 开源后上线）

> 仓库目前尚未公开发布，完整用户手册将在正式开源后同步上线至 GitHub Wiki。

| 指南 | 内容 |
| --- | --- |
| [Wiki 首页](https://github.com/OnStepGuider/OnStepGuider/wiki) | 使用手册总览与观测入门路线 |
| [快速上手与硬件准备](https://github.com/OnStepGuider/OnStepGuider/wiki/Quick-Start-and-Hardware) | 工具中心、手势与净屏、赤道仪四种连接、供电与安全边界 |
| [导星相机、降噪与暗场](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras) | 一键连接、各品牌导星相机、UVC 分辨率/降噪、丢星重选与导星助手 |
| [主相机拍摄与对焦](https://github.com/OnStepGuider/OnStepGuider/wiki/Main-Camera-DSLR) | OnStep 电调焦、索尼 PC Remote、尼康 PTP/B 门、D5100 FReLIT RAW14 |
| [三点极轴（TPPA）与 ASTAP](https://github.com/OnStepGuider/OnStepGuider/wiki/Three-Point-Polar-Alignment) | 7 步标准对轴流程、单反校准与 ASTAP 星库推荐 |
| [离线星图与观测仿真](https://github.com/OnStepGuider/OnStepGuider/wiki/Sky-Chart-and-Simulation) | GOTO 自动解析居中、安全边界与双镜仿真入门 |
| [历史版本变更记录](https://github.com/OnStepGuider/OnStepGuider/wiki/Changelog) | 近期各版本修复细节与演进归档 |

### 开发者与维护文档（仓库内）

| 文档 | 内容 |
| --- | --- |
| [CONTRIBUTING.md](CONTRIBUTING.md) | 新开发者入门、环境准备、**架构与硬件红线**、PR 提交流程 |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 目录与原生层结构、UVC 引擎设计、FReLIT 构建链路、OnStep 指令速查 |
| [docs/CI.md](docs/CI.md) | `verify.ps1` 本地检查、12 条 GUI 自动化测试与 GitHub Actions 流程 |
| [docs/GUIDING_ASSISTANT.md](docs/GUIDING_ASSISTANT.md) | 导星助手 PHD2 数值对照、后台极轴监测算法与回归验证 |
| [simulator/README.md](simulator/README.md) | 离线双镜观测仿真模型、桌面 GUI 与命令行批量回归 |
| [docs/APP_UPDATES.md](docs/APP_UPDATES.md) | 版本号规则、应用内更新校验、CNB 镜像分发与首发迁移运维 |

---

## 参与开发与快速构建

欢迎提交 Issue 和 Pull Request！开始改代码前请先阅读 [**CONTRIBUTING.md**](CONTRIBUTING.md) 了解架构约束（如 `targetSdk = 30`、UVC 原地保活与 Lint 基线约定）。

### 环境要求

- **JDK 17**（推荐）或 21 · **Python 3.10+** · **Git**
- **Android SDK**：`compileSdk = 36`，`Build Tools 35.0.0`，`NDK 25.1.8937393`，`CMake 3.22.1`
- Windows 下请将仓库放在**纯英文路径**（AGP 不支持含中文目录）

### 常用验证命令

日常开发推荐使用与 [Android CI](.github/workflows/ci.yml) 一致的统一入口（报告输出至 `build/verify/`）：

```powershell
# 1. 日常快速验证（App 与仿真 JVM 单测 + Lint + Debug APK + ARM64 原生库校验）
.\verify.ps1 quick

# 2. 连接专用 Android 模拟器后运行非界面设备测试 / 全量 GUI 流程
.\verify.ps1 device
.\verify.ps1 full
```

macOS / Linux 将 `.\verify.ps1` 替换为 `python3 -B tools/ci/verify.py`；仅构建 Debug APK 或单跑 JVM 单测也可直接执行 `./gradlew assembleDebug testDebugUnitTest :simulator:test`。更多排查与 GUI 流程说明详见 [docs/CI.md](docs/CI.md)。

### 项目结构

```text
OnStepGuider/
├── app/src/main/java/com/beichen/guider/
│   ├── camera/    # ZWO / Player One / ToupTek / QHY / UVC / Camera2 取流与帧分发
│   ├── guide/     # 星点检测、多星追踪、PHD2 导星算法、暗场、导星助手与 GuideServer
│   ├── dslr/      # 尼康 D5100 FReLIT RAW14 桥接、去马赛克与 FITS 输出
│   ├── link/      # WiFi TCP / USB 串口 / 蓝牙 SPP / BLE 与单反 USB PTP 链路
│   ├── onstep/    # OnStep LX200 协议封装与历元岁差转换
│   ├── polar/     # 三点极轴（TPPA）工作流、内置星表解析与 ASTAP 封装
│   ├── sim/       # 离线双镜观测仿真核心（与 :simulator 模块共享源码）
│   ├── sky/       # 离线星图桥接、天体计算与搜索
│   ├── ui/        # 单窗口主舞台、四大工作台页面与 Jetpack Compose 组件/主题
│   ├── update/    # 应用内更新策略、清单校验与安装引导
│   ├── util/      # 持久化配置、设备档案与屏幕适配
│   └── demo/      # 无设备演示星场与测试桩
├── app/src/main/cpp/  # ToupTek JNI 桥接与 FReLIT D5100 原生驱动（CMake / arm64-v8a）
├── simulator/         # 桌面端离线双镜仿真 GUI 与批处理回归工具
├── docs/              # 架构、CI、导星助手与发布运维文档
└── tools/             # CI 验证脚本、CNB 发布工具、Stellarium 补丁与 FReLIT 生成脚本
```

---

## 开源致谢与许可说明

本项目站在众多优秀开源天文项目的肩膀上，在此致谢：

- [OnStep / OnStepX](https://github.com/hjd1964/OnStepX) · [PHD2](https://github.com/OpenPHDGuiding/phd2)（导星算法与导星助手参照，见 [THIRD_PARTY_PHD2_GA.txt](app/src/main/assets/licenses/THIRD_PARTY_PHD2_GA.txt)）
- [Stellarium Web Engine](https://github.com/Stellarium/stellarium-web-engine)（离线星图引擎，**AGPL-3.0**，声明与重建说明见 [THIRD_PARTY_STELLARIUM_WEB_ENGINE.txt](app/src/main/assets/stellarium/THIRD_PARTY_STELLARIUM_WEB_ENGINE.txt) 与 [tools/stellarium/README.md](tools/stellarium/README.md)）
- [ASTAP](https://github.com/han-k59/astap)（Android CLI 离线解析引擎，**MPL-2.0**，见 [ASTAP-MPL-2.0.txt](app/src/main/assets/licenses/ASTAP-MPL-2.0.txt)）
- [N.I.N.A. TPPA](https://github.com/isbeorn/nina.plugin.polaralignment) · [IndigoObservatory](https://github.com/Indigo2233/IndigoObservatory)（三点极轴流程与星库镜像参考）
- [FReLIT-D5100-Main](https://github.com/Cubeastron/FReLIT-D5100-Main) / [FReLIT-CMOS](https://github.com/Narrowcat/FReLIT-CMOS)（尼康 D5100 原生 14 位驱动，**PolyForm Noncommercial 1.0.0**，仅限非商业用途，见 [THIRD_PARTY_FRELIT.txt](app/src/main/assets/licenses/THIRD_PARTY_FRELIT.txt)）
- [Open Astro Project](https://github.com/openastroproject/openastro) & QHYCCD SDK（QHY5-II 时序与临时固件来源，见 [NOTICE.txt](app/src/main/assets/qhy/NOTICE.txt)）

---

## 贡献者（Contributors）

- **泡面不放辣就好了**：项目提出者与初期维护者，负责整体工程框架搭建及核心底层算法撰写（导星算法、协议封装与星图底层框架等）。
- **tifisht**：后期加入维护，负责缺陷排查与修复、现代界面与交互优化、硬件外设适配（单反 USB PTP / 自动 B 门 / 多设备兼容）及项目管理。

> 期待更多天文与 Android 开发者加入，欢迎先看 [CONTRIBUTING.md](CONTRIBUTING.md) 并提交你的第一个 PR！

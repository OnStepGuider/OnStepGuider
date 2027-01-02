# 地平线上 · 开发者手册

这本手册随主仓库的代码一起维护。首次贡献可以从本地构建开始，处理设备问题可以直接跳到对应模块。手机上的操作步骤单独收录在 [GitHub 用户手册](https://github.com/OnStepGuider/OnStepGuider/wiki)。

[贡献流程](../CONTRIBUTING.md) · [架构与协议](ARCHITECTURE.md) · [测试与 CI](CI.md) · [日志与回放](DEVELOPER_MODE.md) · [更新与发布](APP_UPDATES.md)

## 第一次跑通工程

1. 准备 Git、JDK 17、Python 3.10 或以上，以及 Android SDK。按 [CI 环境](CI.md) 安装 Android 36、Build Tools 35.0.0 和 36.0.0、NDK 25.1.8937393、CMake 3.22.1。设置 `ANDROID_HOME` 或在本机 `local.properties` 指定 `sdk.dir`。
2. 参与开发时先 [Fork](https://github.com/OnStepGuider/OnStepGuider/fork)，克隆自己的 Fork。只想阅读和验证可以直接克隆主仓库。Windows 建议使用纯英文目录。
3. 在仓库根目录跑下方命令。项目自带 Gradle Wrapper，日常验证用 Debug 构建，无需发布签名或分发凭据。

```powershell
git clone https://github.com/OnStepGuider/OnStepGuider.git
cd OnStepGuider
.\verify.ps1 quick
```

macOS / Linux 在仓库根目录执行 `python3 -B tools/ci/verify.py quick`。通过后打开终端提示的 `build/verify/<UTC 时间>/index.html`，检查本次实际执行的项目。构建参数以 [app/build.gradle.kts](../app/build.gradle.kts) 为准，原生库只打包 arm64-v8a。

## 按任务找代码

| 要改的功能 | 从哪里开始 | 优先验证 |
| --- | --- | --- |
| 相机识别、授权与分配 | [USB 扫描](../app/src/main/java/com/beichen/guider/camera/UsbScan.kt) → [厂商匹配](../app/src/main/java/com/beichen/guider/camera/astro/AstroVendorRegistry.kt) → [用途选择](../app/src/main/java/com/beichen/guider/camera/astro/AstroRoles.kt) | 热插拔、同型号双机、拒绝授权、重复广播、断开后重新分配 |
| 位深、导星帧与暗场 | [位深协商](../app/src/main/java/com/beichen/guider/camera/astro/AstroDepth.kt) → [帧转换](../app/src/main/java/com/beichen/guider/camera/astro/AstroFrameConverter.kt) → [帧分发](../app/src/main/java/com/beichen/guider/camera/FrameHub.kt) → [暗场匹配](../app/src/main/java/com/beichen/guider/guide/DarkFrameManager.kt) | [位深测试](../app/src/test/java/com/beichen/guider/camera/astro/AstroDepthTest.kt)、[传感器组合测试](../app/src/test/java/com/beichen/guider/guide/GuideSensorMatrixTest.kt) |
| UVC 画幅、选星、丢星和修正 | [采样比例](../app/src/main/java/com/beichen/guider/guide/UvcSampling.kt) · [检星](../app/src/main/java/com/beichen/guider/guide/StarDetector.kt) · [多星追踪](../app/src/main/java/com/beichen/guider/guide/MultiStarTracker.kt) · [导星循环](../app/src/main/java/com/beichen/guider/guide/GuideEngine.kt) | [采样测试](../app/src/test/java/com/beichen/guider/guide/UvcSamplingTest.kt)、[饱和星回归](../app/src/test/java/com/beichen/guider/guide/GuideSaturationTest.kt)、熄屏后恢复 |
| 主相机、连拍与抖动 | [天文主相机](../app/src/main/java/com/beichen/guider/ui/AstroMainPanel.kt) · [单反与微单](../app/src/main/java/com/beichen/guider/ui/DslrControlFragment.kt) · [USB PTP](../app/src/main/java/com/beichen/guider/link/PtpCameraLink.kt) · [抖动等待](../app/src/main/java/com/beichen/guider/guide/CaptureDither.kt) | 曝光结束、写入失败、导星中断、稳定超时和末张后不再移动 |
| 三点极轴、转轴和寻星 | [采点流程](../app/src/main/java/com/beichen/guider/polar/PolarAlignController.kt) · [转轴](../app/src/main/java/com/beichen/guider/polar/PolarSweep.kt) · [星图](../app/src/main/java/com/beichen/guider/ui/StelSkyFragment.kt) · [自动居中](../app/src/main/java/com/beichen/guider/onstep/GotoCenter.kt) | [中断恢复](../app/src/test/java/com/beichen/guider/polar/PolarRecoveryTest.kt)、[GOTO 限制](../app/src/test/java/com/beichen/guider/onstep/GotoCenterTest.kt) |
| 工作区、引导和工具入口 | [主界面](../app/src/main/java/com/beichen/guider/ui/MainActivity.kt) · [工具中心](../app/src/main/java/com/beichen/guider/ui/ToolsSheet.kt) · [引导步骤](../app/src/main/java/com/beichen/guider/ui/TourPlan.kt) | [GUI 用例](../app/src/androidTest/java/com/beichen/guider/gui/GuiFlowsTest.kt) 与 [场景登记](../tools/ci/gui.py) |

## 示例 · 适配一台 USB 天文相机

1. **收集兼容性信息。** 从[设备支持 Issue](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml)整理型号、固件、USB 厂商与产品编号、用途和同机连接的其他设备。区分已实测、厂商标称与尚未验证的能力。
2. **先测识别，再接驱动。** 给识别规则补一个应命中的型号和一个容易误判的反例，尤其留意同厂的串口、调焦器和滤镜轮。同一设备一次插入可触发多次通知，按本次连接区分实体设备，避免同时交给两个用途。
3. **核对数据流。** 从 [AstroGuideCamera](../app/src/main/java/com/beichen/guider/camera/astro/AstroGuideCamera.kt) 查曝光、增益、合并和取帧接口。分别记录标称位深、实际输出、有效位数及左右对齐。未知时保留未知。导星用统一量程，主镜 [FITS 采集](../app/src/main/java/com/beichen/guider/camera/astro/MainAstroCapture.kt) 单独验证，检查预览拉伸没有写入成片。
4. **验证并发和释放。** 分别测试 A 导星、B 拍摄，再同时运行。拍摄回传期间观察 A 的到帧间隔，停止 B 后确认 A 仍在工作。再测单独断开、重连、切页和取消授权。没有实机时在 PR 里写明哪些组合未测。
5. **交付可复现结果。** 在[设备适配 PR](../.github/PULL_REQUEST_TEMPLATE/device_support.md)记录复现步骤、测试范围和已知限制。若操作入口改变，在 PR 里列出应同步的用户手册页面。

## 复现导星问题

先查[开发者模式与诊断包](DEVELOPER_MODE.md)。记录里用时间和帧号对齐相机、选星、丢星、回捕、修正与指令回包。只有主动抓取过图像的包才能离线重跑检星。把下方路径换成已脱敏的本地 ZIP。

```powershell
.\gradlew.bat :simulator:run --args="replay C:\logs\OnStepGuider.zip"
.\gradlew.bat :simulator:run --args="replay C:\logs\OnStepGuider.zip --raw"
```

两次结果分别使用检星输入和校正前的亮度。单帧回放只验证检星，时间顺序、原星回捕与脉冲输出还要查事件记录。没有现场图像时，按[双镜仿真说明](../simulator/README.md)固定天区、时间和种子，分别改变月光、丢帧或周期误差。对照时同时检查 RMS、丢失次数与主镜拖线。

算法调整前阅读 [PHD2 与 N.I.N.A. 对照](ALGORITHM_REVIEW.md)、[固定星点比较](STAR_COMPARISON.md) 和[导星助手与后台极轴监测](GUIDING_ASSISTANT.md)。优先用可重复的输入证明原问题，再添加回归用例。

## 选择验证范围

| 改动 | 在仓库根目录运行 |
| --- | --- |
| 快速验证算法和仿真 | `.\verify.ps1 jvm` |
| 提交前验证单测、Lint、APK 和原生库 | `.\verify.ps1 quick` |
| 检查某条 GUI 路径 | `.\verify.ps1 gui --scenario astroMain`，也可选 `uvcSampling`、`backgroundGuide` 或 `guide` |
| 完整设备和界面测试 | `.\verify.ps1 full --serial emulator-5554`，把序列号换成专用模拟器的实际值 |

设备和 GUI 模式会安装测试包，请使用专用 Android 模拟器。普通 PR 和 master 推送由 [Android CI](../.github/workflows/ci.yml) 执行快速验证。非界面设备测试可手动加跑，完整 GUI 流程在本地执行。模拟通过后，真实 USB 时序、硬件指令和整夜稳定性仍需实机验证。

## 提交与发布

- 贡献者按[贡献指南](../CONTRIBUTING.md)从自己的分支提交 PR。请写明改动目的、验证结果和未测项目，截图及日志先脱敏。
- 维护者按[发布流程](APP_UPDATES.md)处理签名、版本号与 GitHub / CNB 分发。推送版本标签会触发发布。文档更新只需推送对应仓库，保留当前版本号。
- 技术说明和本手册放在主仓库 `docs/`，与代码一起评审。观测操作与故障排查单独在 [GitHub Wiki](https://github.com/OnStepGuider/OnStepGuider/wiki) 维护，详见[文档分工](../CONTRIBUTING.md#文档放在哪里重要)。

## 项目主页（GitHub Pages）

本地直接打开 [index.html](index.html) 即可预览，无需构建。首次发布时，在仓库的 **Settings → Pages** 选择 **Deploy from a branch**，分支设为 `master`，目录选 `/docs`。[GitHub Pages 发布源说明](https://docs.github.com/zh/pages/getting-started-with-github-pages/configuring-a-publishing-source-for-your-github-pages-site)

- [设备支持页](devices.html)按品牌维护型号、用途、验证状态与实测范围。保留型号的链接锚点，同步首页速查和[独立官网](https://github.com/OnStepGuider/onstepguider.github.io)的页面、脚本和样式，并在官网更新站点地图。
- 更新版本时同步修改 `index.html` 的版本号、Release 链接和相机实测范围。截图与说明在 [site.js](site.js) 中维护，演示星场和仿真画面需保留标注。
- 首屏使用 [M42 猎户座大星云观测照片](https://www.eso.org/public/images/eso1723a/)（ESO/G. Beccari，[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)），通过 CSS 裁切并叠色。照片仅作背景，署名和许可链接保留在图旁。

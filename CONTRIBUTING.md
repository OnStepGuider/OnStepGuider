# 参与开发与贡献指南

不写代码也能帮上忙。比如你手里的老相机接上手机后能出图，告诉大家型号和接法，下一位星友就少走一段弯路。

- **试过设备**　[提交实测结果](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml)，第一项选「分享兼容性实测结果」。写清 App 版本、型号、接法和试过的功能。没试过的部分写「未测」就行。
- **遇到故障**　[报告断联、丢星或拍摄异常](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=equipment.yml)，写下出问题前的操作。发图前请遮住观测位置、设备序列号等隐私信息。
- **想补文档**　[查看文档分工](#文档放在哪里重要)。可以从补一段接线步骤、纠正一个过时的菜单名称开始。
- **想写代码**　从[搭建开发环境](#一环境准备)开始，或直接看[设备适配](#设备适配)和[提交 PR 的步骤](#通过-fork-提交-pr)。

提交原创代码前，请确认你有权按 [AGPL-3.0-only](LICENSE)（仅第 3 版）授权。引入第三方代码、SDK 或固件时，请在 PR 中注明来源和许可，保留原有版权声明，并核对能否随项目一起分发。

---

## 一、环境准备

| 工具 | 要求 | 说明 |
| --- | --- | --- |
| **JDK** | 17（推荐）或 21 | Kotlin 2.0.21 与 Gradle 8.13 推荐 JDK 17 |
| **Android SDK** | `compileSdk = 36`，`Build Tools 35.0.0` | 设置 `ANDROID_HOME` 或在 `local.properties` 填写 `sdk.dir` |
| **NDK / CMake** | `NDK 25.1.8937393`，`CMake 3.22.1` | 用于编译 ToupTek JNI 与 FReLIT D5100 原生库（仅 `arm64-v8a`） |
| **Python** | 3.10+ | 仅用标准库，运行统一验证与 CI 脚本 |
| **Git** | 任意现代版本 | **Windows 请将仓库克隆到纯英文路径**（AGP 不支持中文路径） |

> 本项目已内置 Gradle Wrapper，无需额外安装全局 Gradle。

---

## 二、本地构建与提交前检查

提交 PR 前，请使用与 [Android CI](.github/workflows/ci.yml) 相同的统一入口验证改动：

```powershell
# 日常快速检查：App 与仿真 JVM 单测 + Android Lint + Debug APK + ARM64 原生库与签名核对
.\verify.ps1 quick

# 模拟云端干净检出检查（存在未提交改动或 app/simulator/tools 下未跟踪文件时会报错）
.\verify.ps1 quick --clean

# 修改算法时快速只跑 JVM 单测
.\gradlew.bat :app:testDebugUnitTest :simulator:test
```

macOS / Linux 将 `.\verify.ps1` 换为 `python3 -B tools/ci/verify.py`。检查报告保存在 `build/verify/<UTC 时间>/index.html`。

如果改动涉及界面交互、生命周期或设备端行为，建议启动专用 Android 模拟器再跑设备/GUI 流程：

```powershell
# 非界面 Android 设备测试
.\verify.ps1 device --serial emulator-5554

# 首页与全部 GUI 自动化流程
.\verify.ps1 full --serial emulator-5554

# 单独复现某一条 GUI 流程（如 guide、saveSettings、mount）
.\verify.ps1 gui --scenario guide
```

> 完整的测试分层、GUI 场景列表以及红灯排查指南，请查阅 [**docs/CI.md**](docs/CI.md)。

---

## 三、必读架构与硬件红线

天文外设（USB 相机、串口、单反 PTP）对线程与生命周期非常敏感。修改代码时请严格遵守以下约束：

1. **保留应用统一处理 USB 授权的路径**
   - 当前 `targetSdk = 36`、`minSdk = 24`。插拔和授权交给 `MainActivity` 与 `UsbScan`。禁止调用旧版 `USBMonitor.register()`、`requestPermission()`，避免 Android 12+ 的 PendingIntent 异常和 Android 14+ 的广播注册异常。升级依赖后请按 [设备验收清单](docs/CI.md#android-设备验收) 回归。
   - `libausbc` / `libuvc` / `libnative` 同步锁定在 **`3.2.3`**（JitPack 上 `3.3.x` 缺失原生模块），且需显式声明 `libuvc:3.2.3` 使其编译期可见。
2. **导星取景与 `UvcFragment` 必须原地保活**
   - 切换工作台标签页或旋转屏幕时，**严禁销毁、移除或重新挂载** `previewBox` 及其内部的 `UvcFragment`（重建 USB Surface 会导致 UVC 相机掉线或 native 闪退）。
   - 所有 libuvc 的打开、关闭、切换分辨率与传输格式操作均在单条专用串行线程执行。取流窗口由 `UvcPreviewSink` 持有，释放原生相机后才可关闭窗口。详见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。
3. **赤道仪 `:GU#` 状态轮询严格互斥**
   - 蓝牙、TCP、USB 串口共用一条命令互斥锁。仅当前可见工作台执行状态轮询；切换离开星图时必须立即注销加速度与地磁传感器监听。
4. **单反会话与长曝光跨页保活**
   - 离开主相机页时需保持 `PtpCameraLink`、心跳保活、自动 B 门计时及间隔连拍持续运行；`MainActivity` 收到 `USB_DEVICE_ATTACHED` 广播需正确分流，避免导星相机、单反与串口互相抢占。
5. **保持安全锁定与无人值守保护边界**
   - 不得绕过或弱化 `LimitAlarm` 全局限位监测与 `LimitLockoutActivity` 安全锁定。
   - 星图 GOTO 自动解析居中需保留停稳确认（无有效应答不视作停稳）、解析偏差 > 15° 拒绝修正以及切页/退后台自动中止等安全边界。
6. **不要直接覆盖 Lint 基线**
   - CI 和发布通过 `-PciLintBaseline` 共用 [app/lint-baseline.xml](app/lint-baseline.xml)（仅包含经逐条审核的 7 条历史问题）。修复历史问题后请删去对应条目；新增 Lint 错误必须在代码中修复，禁止直接重生成基线掩盖问题。
7. **尊重第三方组件许可边界**
   - 离线星图使用 **Stellarium Web Engine（AGPL-3.0）**，修改原生排版需按 [tools/stellarium/README.md](tools/stellarium/README.md) 保留补丁与对应源码说明。
   - 尼康 D5100 原生 14 位驱动融合自 **FReLIT（PolyForm Noncommercial 1.0.0，仅限非商业用途）**，相关声明文件见 `app/src/main/assets/licenses/`，切勿删除或挪作商业分发。

---

## 四、测试与回归建议

- **优先写可离线复现的 JVM 测试**：导星算法、星点检测、极轴数学、OnStep 协议解析、PTP/PC Remote 模拟事务与更新策略均可在无真机环境下通过 `:app:testDebugUnitTest` 覆盖。
- **善用离线双镜观测仿真**：涉及检星、导星闭环、极轴漂移或星表解析的改动，推荐使用 `:simulator:test` 和 `Observatory` 构造固定种子场景做对比回归（详见 [simulator/README.md](simulator/README.md) 与 [docs/GUIDING_ASSISTANT.md](docs/GUIDING_ASSISTANT.md)）。
- **新增 GUI 测试流程**：涉及关键用户路径时，可在 `app/src/androidTest/java/com/beichen/guider/gui/GuiFlowsTest.kt` 补充用例并在 `tools/ci/gui.py` 的 `FLOWS` 登记。
- **实机验证如实标注**：USB 断流、实体相机出帧、FReLIT / 索尼真机握手与整夜稳定性无法被模拟器完全替代；若某项硬件改动仅通过模拟测试、尚未实机验证，请在 PR 说明中明确注明。

---

## 五、PR 提交与文档分工

### 设备适配

**帮地平线上兼容更多设备，测一台也行。** 先在[已有的设备需求](https://github.com/OnStepGuider/OnStepGuider/issues?q=is%3Aissue%20%22%E8%AE%BE%E5%A4%87%E6%94%AF%E6%8C%81%22%20in%3Atitle)里找找你的型号。有同款就直接回复，附上 App 版本、设备型号、接法和测试结果。

| 你要做的事 | 入口 | 最有用的信息 |
| --- | --- | --- |
| 我有设备，愿意帮忙测试 | [分享实测结果](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml) | 第一项选「分享兼容性实测结果」，写清可用、不可用和未测的功能 |
| 我能写驱动或补识别规则 | [USB 相机适配示例](docs/README.md#示例--适配一台-usb-天文相机) · [设备适配 PR 模板](.github/PULL_REQUEST_TEMPLATE/device_support.md) | 支持范围、接入方式、实机和模拟验证的结果、已知限制 |
| 我希望支持新型号或新功能 | [提交设备需求](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml) | 完整型号、用途、想完成的操作。没有实机也可以提需求 |
| 报告已有设备的断联、丢星或拍摄异常 | [设备故障 Issue](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=equipment.yml) | 每台设备怎样接、哪一步开始异常、其他设备还能否工作 |

例如，两台同型号相机接在同一个供电 Hub 上，A 导星、B 拍摄，赤道仪走蓝牙。请分别记录单机出图、双机同时工作、B 回传照片时 A 的导星状态，以及安全停止 B 后 A 是否继续工作。没有测过的项目写「未测」即可。日志、照片和截图公开前请遮盖坐标、设备序列号、账号、网络地址和凭据。

### 通过 Fork 提交 PR

仓库已公开。没有写权限也可以 [Fork 仓库](https://github.com/OnStepGuider/OnStepGuider/fork)，将开发分支推到自己的 Fork，再向 `OnStepGuider/OnStepGuider` 的 `master` 提交 PR。

普通 PR 默认加载[通用模板](.github/pull_request_template.md)。设备适配 PR 可以复制[专用模板](.github/PULL_REQUEST_TEMPLATE/device_support.md)，也可以在选好来源分支的比较页地址末尾加上 `?quick_pull=1&template=device_support.md`。如果地址已有 `?`，追加 `&template=device_support.md` 即可。请在填写正文前选择模板，避免丢失草稿。

维护者打开外部补丁前先审阅工作流、构建脚本、依赖、原生库与发布脚本的变化。在不含发布密钥的隔离环境验证后再导入。由维护者代开的 PR 请记录原作者与实际审阅人。当前没有 GitHub 原生强制合并检查，合并前需人工确认最新 PR 提交、审核结果和 **Android verification**。详见[签名与权限边界](docs/APP_UPDATES.md#发布触发与签名密钥)。

### 提交流程建议
1. 从最新 `master` 拉出独立功能或修复分支（如 `feat/...`、`fix/...`、`docs/...`）。
2. 提交信息保持简洁清晰（推荐 Conventional Commits 风格，如 `feat:`、`fix:`、`test:`、`ci:`、`docs:`），一个 PR 尽量聚焦一个明确主题。
3. PR 描述中请说明：**改动背景与方案**、**本地已运行的验证命令与结果**、**涉及硬件或 UI 时附关键日志/截图**。
4. 使用 [PR 模板](.github/pull_request_template.md) 记录验证范围。其他作者提交的 PR 由 `@tifisht` 审核当前提交。推送新提交后需要重新审批。所有者自己的 PR 无法自批，需要按上面的人工流程复核。

### 文档放在哪里（重要）

手册里的菜单和 App 对不上，或是接线步骤没写清楚？欢迎在 [Discussions](https://github.com/OnStepGuider/OnStepGuider/discussions) 贴出页面链接，告诉我们你卡在哪一步、建议怎么改。想自己动笔的星友，可以按内容选位置。

- **[README.md](README.md)**：只保留项目门面信息（定位、核心亮点、预览图、设备一览、下载与导航入口），**不要将单次 Bug 修复记录或长篇操作教程直接堆入 README**。
- **[开发者手册](docs/README.md)** 放在主仓库 `docs/` 下。源码入口、架构约束、驱动适配、算法对照、测试和发布说明随代码 PR 更新。
- **[用户手册](https://github.com/OnStepGuider/OnStepGuider/wiki)** 在独立的 GitHub Wiki 仓库维护，面向观测用户，介绍设备连接、实际操作和排障。若 PR 改变了操作方式，请在描述中注明涉及页面和适用版本。维护者可用 `git clone https://github.com/OnStepGuider/OnStepGuider.wiki.git wiki` 单独检出，核对首页、侧栏和页面链接后在该目录提交和推送。主仓库的推送不会更新 Wiki。
- **[app/src/main/assets/release-notes.txt](app/src/main/assets/release-notes.txt)**：面向终端用户的当版更新摘要（打包进 APK 并自动同步到 Release 与应用内更新提示），通常在准备打标签发布前整理，详见 [填写本版更新内容](docs/APP_UPDATES.md#填写本版更新内容)。

---

## 六、延伸阅读

- [项目架构、驱动细节与 OnStep 指令速查](docs/ARCHITECTURE.md)
- [从一次提交学会看 CI（本地验证与 GUI 自动化）](docs/CI.md)
- [导星助手 PHD2 对照与回归测试](docs/GUIDING_ASSISTANT.md)
- [离线双镜观测仿真说明](simulator/README.md)
- [应用更新、CNB 分发与发布流程](docs/APP_UPDATES.md)

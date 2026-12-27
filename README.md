<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="84" alt="地平线上应用图标" />

# 地平线上 · OnStepGuider

**一台手机、一个扩展坞、几根数据线**，连上 OnStep / OnStepX 赤道仪、导星相机和主相机，就能边导星边拍摄。<br>
三点极轴对准 · 离线星图与 GOTO · 多星导星 · 长曝光连拍

**[下载测试版 APK · 国内 CNB](https://cnb.cool/OnStepGuider/beta/-/releases)** · **[GitHub 下载](https://github.com/OnStepGuider/OnStepGuider/releases)** · [版本记录](https://github.com/OnStepGuider/OnStepGuider/wiki/Changelog)

Android 7.0 及以上 · 64 位 ARM（`arm64-v8a`）· 连接 USB 设备需要 OTG

[硬件与接线](https://github.com/OnStepGuider/OnStepGuider/wiki/Quick-Start-and-Hardware#需要哪些硬件) · [设备支持](#设备支持) · [用户手册](https://github.com/OnStepGuider/OnStepGuider/wiki) · [常见问题](https://github.com/OnStepGuider/OnStepGuider/wiki/Troubleshooting) · [出野分享](#出野分享) · [开发者手册](docs/README.md) · [参与贡献](CONTRIBUTING.md)

</div>

![无设备演示中，导星工作台锁定主星，右侧显示赤经和赤纬误差曲线](docs/assets/preview-guiding.png)

**没有设备也能试导星。** 上图来自 App 的离线演示星场。首次引导中点「目录 → 无设备演示」，看到星点后点「自动选星 → 开始导星」，双轴校准完成后就能看到误差曲线。退出后可从「工具中心 → 使用引导」再次进入。

想看月光和光污染的影响？在「工具中心 → [观测仿真](https://github.com/OnStepGuider/OnStepGuider/wiki/Sky-Chart-and-Simulation)」选 M45，改变天空亮度，比较主镜拍到的星数和导星镜的信噪比。

## 从连接设备到拍摄

内置亮星表可离线解算。如果拍摄视场较小，建议出发前[按视场大小下载 ASTAP 星库](https://github.com/OnStepGuider/OnStepGuider/wiki/Three-Point-Polar-Alignment#怎么选星库)。

1. **[连接设备](https://github.com/OnStepGuider/OnStepGuider/wiki/Quick-Start-and-Hardware)**　核对赤道仪的时间和位置。分别确认导星相机能连续出图、主相机能保存照片，再让两台相机同时工作。
2. **[对准极轴](https://github.com/OnStepGuider/OnStepGuider/wiki/Three-Point-Polar-Alignment)**　对好焦，打开「工具中心 → 三点极轴」。用导星相机、单反或微单拍三处星场，按提示调整高度和方位。看不到北极星也能用。
3. **[找到目标](https://github.com/OnStepGuider/OnStepGuider/wiki/Sky-Chart-and-Simulation)**　先检查镜筒和线缆的转动空间。赤道仪连接后，**点星图搜索结果会请求转向（GOTO）**。搭配单反或微单还可拍照解算、自动居中。
4. **[开始导星](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras)**　等架台停稳，确认恒星时跟踪已开启。点「自动选星 → 开始导星」，等校准通过、主星锁定、误差曲线稳定。
5. **[主相机拍摄](https://github.com/OnStepGuider/OnStepGuider/wiki/Main-Camera-DSLR)**　试拍一张，放大检查星点和构图，再设置曝光和张数。天文相机和单反连拍可开启[导星抖动](https://github.com/OnStepGuider/OnStepGuider/wiki/Main-Camera-DSLR#连拍时开启导星抖动)，每次抖动后等导星稳定再拍。

在导星页再点一次「导星 ▾」，可以打开导星设置、星点侦测、校准数据和导星助手。

| 三点极轴 · D5100 实拍（开发版） | 离线星图 · 猎户座大星云 M42 |
| :---: | :---: |
| ![D5100 直读 RAW14，前两点已解算，正转向第三点](docs/assets/preview-polar-d5100.png) | ![星图选中 M42，显示猎户座连线和目标坐标](docs/assets/preview-skychart.png) |
| **导星助手 · 演示星场测量报告** | **观测仿真 · M45 双镜画面** |
| ![导星助手根据两分钟漂移采样给出参数建议](docs/assets/preview-guiding-assistant.png) | ![主镜和导星镜同时观测昴星团 M45，下方显示导星误差曲线](docs/assets/preview-simulation.png) |

## 出野分享

**[看看大家拍了什么](https://github.com/OnStepGuider/OnStepGuider/discussions/categories/出野分享)** · **[分享我的出野记录](https://github.com/OnStepGuider/OnStepGuider/discussions/new?category=出野分享)**

一张架好设备的现场照、一幅星云成片，或是等了一夜云才散的故事，都欢迎发到这里。贴上照片，写几句当晚的经历，也可以聊聊器材和曝光参数。

## 设备支持

- **双相机**　手机通过 OTG 连接扩展坞，导星相机和主相机各接一根 USB 数据线。建议选带独立供电、至少有两个 USB 数据口的扩展坞。
- **赤道仪**　可通过 Wi-Fi、经典蓝牙 SPP 或 BLE 连接手机。若用 USB 串口，再留一个数据口和一根数据线。
- **单相机**　赤道仪用无线连接、相机供电充足时，手机可通过 OTG 直连相机，省去扩展坞。

| 相机 | 导星 | 主相机拍摄 |
| --- | --- | --- |
| ZWO ASI、Player One、ToupTek 图谱及部分贴牌机型 | 支持 | FITS 单拍、连拍 |
| QHY5-II、QHY5L-II（实验性） | 8 位采集 | 8 位采集，保存 FITS |
| UVC 免驱相机 | 支持多帧降噪 | JPEG 照片、无声 MP4 录像（开发版） |
| Android 系统相机（Camera2） | 支持 | — |
| 尼康单反 | — | USB PTP，部分机型支持自动 B 门，D5100 支持 RAW14 |
| 索尼 Alpha 微单（实验性） | — | USB PC Remote |

**同一台相机一次只能承担一种用途。** 接入天文相机或支持双用途的 UVC 相机时，选「作为导星相机」或「作为主相机」。切换前请先停止当前任务，再点「工具中心 → 相机来源 → 高级 → 选择用途」。

> **版本区别**　[v0.1.4 测试版](https://github.com/OnStepGuider/OnStepGuider/releases/tag/v0.1.4)中的 UVC 仅用于导星，D5100 做三点极轴和星图居中需用普通 PTP。开发版还支持 UVC 主相机和 D5100 RAW14 直读解算。

<details>
<summary>UVC · 后台导星、切换分辨率与录像保存位置</summary>

- **后台导星**　用 UVC 直连，在前台开始导星后再熄屏。仅预览时切到后台会释放相机。先短测手机能否维持 OTG 供电，请勿划掉应用。断流时会暂停修正，恢复后先核对原星场。
- **切换分辨率**　先停止导星，保持同一天区。画面中有至少 4 颗可匹配的星时，App 会尝试测量采样倍率。换画幅后重新校准。RMS 旁的「≈」表示估算，可在「画面分辨率 → 采样比例」填写当前画面的实测角秒/像素，仅本次连接有效。[测量条件](docs/ALGORITHM_REVIEW.md#uvc-分辨率与导星误差)
- **主相机拍摄**　接入时选「作为主相机」，在主相机页选分辨率。点「拍照」保存下一帧。点「录像」开始录制，点「停止录像」保存视频。离开主相机页或切到后台也会结束录像并保存。
- **保存位置**　Android 10 及以上的照片在 `Pictures/OnStepGuider`，视频在 `Movies/OnStepGuider`。旧系统请查看页面显示的应用专属路径。

</details>

<details>
<summary>尼康 D5100 · 普通 PTP 和 FReLIT RAW14 怎么选</summary>

机身拨到 M 档，在「主相机 → 设备 → 尼康 D5100 连接方式」选择模式，**断开并重连**后生效。

- **普通 PTP**　用拍照回传做解算时，在机身上选择全尺寸 JPEG，先试拍确认手机能收到照片。
- **FReLIT RAW14**　需匹配 v1.01b 固件和高速 USB。主相机拍照保存 JPEG 和全幅 FITS 到应用外部文件目录 `DCIM/单反照片`。支持直读解算的版本可在三点极轴选「单反 / 微单」，确认显示「D5100 · RAW14 直读」。极轴和星图居中直接读取机身内存中的新帧，无需 JPEG 回传，也不另存照片。

</details>

## 更新与反馈

**v0.x 通过测试渠道发布。** 手动下载时选 `.apk` 文件，`.sha256` 用于校验。已安装的用户可点首页版本号或「工具中心 → 应用更新」，选择「测试版」检查更新。[正式版](https://cnb.cool/OnStepGuider/releases/-/releases)单独发布。

本地 Debug 包与官方发布包的签名不同。遇到[安装冲突](https://github.com/OnStepGuider/OnStepGuider/wiki/Troubleshooting#安装问题)时，请先保留原安装，备份照片和设备参数。

- **常见问题**　[亮星选不上](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras#亮星为什么选不上) · [导星时丢星](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras#丢星后怎么办) · [采集位深](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras#采集位深怎么选) · [暗场与坏点](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras#拍暗场和修补坏点) · [照片保存位置](https://github.com/OnStepGuider/OnStepGuider/wiki/Main-Camera-DSLR#照片去哪儿找)
- **设备反馈**　[申请适配或分享实测](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml) · [报告故障](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=equipment.yml) · [导出现场记录](https://github.com/OnStepGuider/OnStepGuider/wiki/Troubleshooting#需要附记录时)

反馈时请写明 App 版本、设备型号、各自用途、连接顺序和供电方式。多设备问题请对比单独使用和同时运行的表现。公开日志或录屏前请隐去坐标、序列号等隐私信息。

## 开发与测试

[开发者手册](docs/README.md) 介绍本地构建和代码结构。按手册准备好环境后，在仓库根目录运行 `.\verify.ps1 quick`（Windows）或 `python3 -B tools/ci/verify.py quick`（macOS / Linux）。

- **适配设备**　[贡献指南](CONTRIBUTING.md#设备适配) · [架构与驱动](docs/ARCHITECTURE.md) · [设备适配 PR 模板](.github/PULL_REQUEST_TEMPLATE/device_support.md)
- **复现导星问题**　[诊断包回放](docs/DEVELOPER_MODE.md) · [双镜观测仿真](simulator/README.md) · [PHD2 选星对照](docs/STAR_COMPARISON.md) · [导星助手](docs/GUIDING_ASSISTANT.md) · [算法对照](docs/ALGORITHM_REVIEW.md)
- **构建与发布**　[测试指南](docs/CI.md) · [CI 状态](https://github.com/OnStepGuider/OnStepGuider/actions/workflows/ci.yml) · [应用更新](docs/APP_UPDATES.md) · [本版更新说明](app/src/main/assets/release-notes.txt)

## 贡献者与致谢

| 贡献者 | 主要工作 |
| --- | --- |
| [泡面不放辣就好了](https://space.bilibili.com/277748832) | 发起项目并负责早期维护，搭建工程框架，编写导星算法、赤道仪协议和星图底层代码 |
| [tifisht](https://github.com/tifisht) | 项目维护、问题修复、界面交互和硬件适配，包括单反 USB PTP、自动 B 门和多设备支持 |

感谢 **DIY谐波赤道仪的交流群群友** 带着不同的设备实测，分享观测记录、日志和改进建议。

<details>
<summary>第三方项目与许可声明</summary>

- [OnStep / OnStepX](https://github.com/hjd1964/OnStepX) 提供赤道仪控制协议。
- 自动选星和导星助手参考 [PHD2](https://github.com/OpenPHDGuiding/phd2)，见[导星助手声明](app/src/main/assets/licenses/THIRD_PARTY_PHD2_GA.txt)及[第三方许可目录](app/src/main/assets/licenses/)。
- 离线星图使用 [Stellarium Web Engine](https://github.com/Stellarium/stellarium-web-engine)，见 [AGPL-3.0 声明](app/src/main/assets/stellarium/THIRD_PARTY_STELLARIUM_WEB_ENGINE.txt) 和 [重建说明](tools/stellarium/README.md)。
- 离线解算使用 [ASTAP](https://github.com/han-k59/astap)，见 [MPL-2.0](app/src/main/assets/licenses/ASTAP-MPL-2.0.txt)。
- 三点极轴流程与星库镜像参考 [N.I.N.A. TPPA](https://github.com/isbeorn/nina.plugin.polaralignment) 和 [IndigoObservatory](https://github.com/Indigo2233/IndigoObservatory)。
- 尼康 D5100 原生 14 位驱动来自 [FReLIT-D5100-Main](https://github.com/Cubeastron/FReLIT-D5100-Main) 和 [FReLIT-CMOS](https://github.com/Narrowcat/FReLIT-CMOS)，依照 [PolyForm Noncommercial 1.0.0](app/src/main/assets/licenses/THIRD_PARTY_FRELIT.txt) **仅限非商业用途**。
- QHY5-II 时序与临时固件来自 [Open Astro Project](https://github.com/openastroproject/openastro) 和 QHYCCD SDK，见 [来源说明](app/src/main/assets/qhy/NOTICE.txt)。

</details>

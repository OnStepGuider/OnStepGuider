<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="84" alt="地平线上应用图标" />

# 地平线上 · OnStepGuider

用 Android 手机控制 OnStep / OnStepX 赤道仪和相机，完成极轴对准、离线寻星、多星导星和长曝光拍摄。

**[下载测试版 APK](https://cnb.cool/OnStepGuider/beta/-/releases)** · **[用户手册](https://github.com/OnStepGuider/OnStepGuider/wiki)** · **[开发者手册](docs/README.md)** · [本版更新](app/src/main/assets/release-notes.txt) · [设备支持](#设备支持) · [参与开发](CONTRIBUTING.md)

Android 7.0 及以上 · 仅支持 64 位 ARM（`arm64-v8a`）

</div>

> **第一次打开**　跟随提示认识四个工作区。点高亮处或「下一步」翻页，STOP 仍可急停。点「目录」选章节，点 × 暂时退出。以后可从「工具中心 → 使用引导」继续。
>
> **没有设备也能试导星**　在导览目录点「无设备演示」。等星点出现后，点「自动选星 → 开始导星」。双轴校准完成后，就能看到导星误差曲线。

![导星工作台，左侧显示锁定的星点，右侧显示实时导星误差曲线](docs/assets/preview-guiding.png)

## 从连接设备到拍摄

[用户手册](https://github.com/OnStepGuider/OnStepGuider/wiki) 提供分步操作说明。第一次使用可从[设备连接](https://github.com/OnStepGuider/OnStepGuider/wiki/Quick-Start-and-Hardware)开始，遇到丢星、断连或拍照回传失败可查[常见问题](https://github.com/OnStepGuider/OnStepGuider/wiki/Troubleshooting)。

1. **连接设备**　跟随「使用引导」连接导星相机和赤道仪。接入天文相机时，选择「作为导星相机」或「作为主相机」。
2. **对准极轴**　打开「工具中心 → 三点极轴」，用导星相机、单反或微单拍摄三处星场。看不到北极星也能对准。
3. **寻找目标**　核对赤道仪的时间和地理位置，在离线星图中搜索目标并点 GOTO。搭配单反可拍照解算并自动居中。
4. **导星拍摄**　点「自动选星 → 开始导星」。等误差曲线稳定后，切到「主相机」页设置曝光和张数。导星和极轴监测可在后台继续。

在导星页再点一次 **「导星 ▾」**，就能打开导星设置、星点侦测、校准数据和导星助手。主星峰值接近满量程时，优先缩短曝光或降低增益。若相机提前削顶，可到「导星设置 → 选星」调低饱和阈值。

| 离线星图 · 搜索目标并控制赤道仪 | 导星助手 · 查看极轴偏差和参数建议 |
| :---: | :---: |
| ![离线星图](docs/assets/preview-skychart.png) | ![导星助手测量报告](docs/assets/preview-guiding-assistant.png) |

## 设备支持

[申请适配或分享实测结果](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml) · [报告设备故障](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=equipment.yml) · [提交设备适配 PR](CONTRIBUTING.md#设备适配)

| 设备 | 支持范围 | 用途 |
| --- | --- | --- |
| 赤道仪 | OnStep / OnStepX | 通过 Wi-Fi、USB 串口、经典蓝牙 SPP 或 BLE 连接 |
| 天文相机 | ZWO ASI、Player One、ToupTek 图谱及部分贴牌机型 | 导星或主相机拍摄，主相机照片保存为 FITS |
| QHY（实验性） | QHY5-II、QHY5L-II | 导星或主相机拍摄，目前仅支持 8 位采集 |
| 通用相机 | USB UVC、Android Camera2 | 导星，UVC 支持多帧降噪 |
| 尼康单反 | USB PTP、D5100 FReLIT RAW14 | 主相机拍摄，部分机型可自动切换 B 门 |
| 索尼微单（实验性） | Alpha USB PC Remote | 主相机拍摄 |

- **切换用途**　同一台天文相机不能同时导星和拍摄。先停止当前任务，再点「工具中心 → 相机来源 → 选择用途」。
- **连接多台设备**　建议使用带独立供电的 OTG 集线器，或用 Wi-Fi、蓝牙连接赤道仪，把 USB 接口留给相机。
- **UVC 后台导星**　选择 UVC 直连，在前台开始导星后再切应用或熄屏。允许通知后可从通知栏返回。只预览时退到后台会释放相机。请勿划掉任务。首次使用建议先短测，确认手机熄屏后仍维持 OTG 供电和后台运行。

<details>
<summary>相机位深、暗场、UVC 丢星和照片保存位置</summary>

- 采集位深可选「自动 / 8 位 / 高位深」。自动模式下，导星会考虑传输带宽，拍摄优先使用高位深。
- 天文相机的导星和扣暗场计算统一使用 16 位数值范围，实际精度取决于相机和采集格式。升级或切换格式后，若提示暗场不匹配，请重拍暗场。
- 天文导星相机可在「暗场」一次拍多档，遮光后选曝光时长和每档张数。导星时只扣匹配当前设备、档案、尺寸、增益、Bin、位深及曝光的暗场。UVC 仍按取帧间隔工作，只拍当前档。
- **UVC 丢星**　断流时暂停修正，画面恢复后核对原星场。无法确认时可手动重选。换相机或分辨率后请重新确认校准。HFD 下限按实际画面像素生效，调高会排除小星点。反馈问题时请分别在两个分辨率下导出开发者日志，附上相同天区的原始帧。
- **UVC 分辨率与误差曲线**　停止导星，对准同一片星空，等低分辨率画面稳定后切到高分辨率。至少有 4 颗可匹配的星时，App 会比对两帧新画面，按实测倍率调整多星搜索范围。曲线、散点图和 RMS 统一显示角秒，≈ 表示估算。已知当前画面的解算比例时，点「画面分辨率 → 采样比例」填入实测角秒/像素，仅本次连接有效。[测量条件和限制](docs/ALGORITHM_REVIEW.md#uvc-分辨率与导星误差)
- 有固定亮点或暗点时，在「暗场 → 冷热像素缺陷图」分析已拍好的暗场，预览后保存并启用。缺陷图可以跨曝光和增益复用，与暗场减法二选一。[使用与限制](docs/ALGORITHM_REVIEW.md#冷热像素缺陷图)
- 在「导星 ▾ → 导星设置 → 光学」开启自动曝光后，可设范围和目标信噪比。启用暗场库后只在范围内有匹配暗场的档位间切换，无可用档时保持原曝光。手动设置曝光会退出自动调节。
- 单反「定时」和天文主相机连拍共用「导星抖动」，默认关闭。先开始导星，再开启抖动。按默认设置连拍 5 张时，第 2、4 张后移动锁点，等导星稳定再拍。拍暗场、平场时请关闭。[操作与限制](docs/ALGORITHM_REVIEW.md#连拍与导星抖动)
- 天文主相机预览和拍摄后可查看中央区域的可用星数、平均半通量半径（HFR）、背景中值和饱和像素数。保持同一视场和曝光，小步调焦，比较多帧 HFR，通常越小越清晰。
- 在「主相机」页停止实时预览后即可单拍或连拍。FITS 照片不套用导星暗场。Android 10 及以上保存到 `Download/OnStepGuider`，更早版本保存到应用外部文件目录下的 `DCIM/天文照片`。

</details>

## 更新与反馈

- **检查更新**　点首页版本号或打开「工具中心 → 应用更新」，选择测试版或正式版。手动下载可前往 [CNB 测试版](https://cnb.cool/OnStepGuider/beta/-/releases)、[CNB 正式版](https://cnb.cool/OnStepGuider/releases/-/releases) 或 [GitHub Releases](https://github.com/OnStepGuider/OnStepGuider/releases)。
- **[问题反馈](https://github.com/OnStepGuider/OnStepGuider/issues)**　多设备问题请写清每台设备的用途、连接顺序和供电方式，说明单独使用和同时工作时有什么不同。分享日志或录屏前，请隐去观测地点、设备序列号等个人信息。

## 开发与测试

[开发者手册](docs/README.md) 从本地构建开始，按任务列出源码、测试和设备适配流程。导星问题可用[诊断包回放](docs/DEVELOPER_MODE.md)或[双镜观测仿真](simulator/README.md)复现。

[贡献指南](CONTRIBUTING.md) · [架构与驱动](docs/ARCHITECTURE.md) · [算法对照](docs/ALGORITHM_REVIEW.md) · [导星助手](docs/GUIDING_ASSISTANT.md) · [构建与测试](docs/CI.md) · [更新与发布](docs/APP_UPDATES.md) · [CI 状态](https://github.com/OnStepGuider/OnStepGuider/actions/workflows/ci.yml)

## 贡献者与致谢

- **泡面不放辣就好了** 发起项目并负责早期维护，搭建工程框架，编写导星算法、赤道仪协议和星图底层代码。
- **tifisht** 负责项目维护、问题修复、界面交互与硬件适配，包括单反 USB PTP、自动 B 门和多设备支持。

<details>
<summary>第三方项目与许可声明</summary>

- [OnStep / OnStepX](https://github.com/hjd1964/OnStepX) 提供赤道仪控制协议。导星算法与导星助手参考 [PHD2](https://github.com/OpenPHDGuiding/phd2)，见 [PHD2 声明](app/src/main/assets/licenses/THIRD_PARTY_PHD2_GA.txt)。
- 离线星图使用 [Stellarium Web Engine](https://github.com/Stellarium/stellarium-web-engine)，见 [AGPL-3.0 声明](app/src/main/assets/stellarium/THIRD_PARTY_STELLARIUM_WEB_ENGINE.txt) 和 [重建说明](tools/stellarium/README.md)。
- 离线解算使用 [ASTAP](https://github.com/han-k59/astap)，见 [MPL-2.0](app/src/main/assets/licenses/ASTAP-MPL-2.0.txt)。
- 三点极轴流程与星库镜像参考 [N.I.N.A. TPPA](https://github.com/isbeorn/nina.plugin.polaralignment) 和 [IndigoObservatory](https://github.com/Indigo2233/IndigoObservatory)。
- 尼康 D5100 原生 14 位驱动来自 [FReLIT-D5100-Main](https://github.com/Cubeastron/FReLIT-D5100-Main) 和 [FReLIT-CMOS](https://github.com/Narrowcat/FReLIT-CMOS)，依照 [PolyForm Noncommercial 1.0.0](app/src/main/assets/licenses/THIRD_PARTY_FRELIT.txt) **仅限非商业用途**。
- QHY5-II 时序与临时固件来自 [Open Astro Project](https://github.com/openastroproject/openastro) 和 QHYCCD SDK，见 [来源说明](app/src/main/assets/qhy/NOTICE.txt)。

</details>

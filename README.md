<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="84" alt="地平线上应用图标" />

# 地平线上 OnStepGuider · 开源安卓手机导星软件

手机分析导星相机拍到的星点，自动修正 OnStep / OnStepX 赤道仪的跟踪误差，全程无需电脑。<br>
**一台手机、一个扩展坞、几根数据线**，接上导星相机和主相机，就能边导星边拍摄。<br>
三点极轴对准 · 离线星图与 GOTO · 多星导星 · 长曝光连拍

**[下载测试版 APK · 国内 CNB](https://cnb.cool/OnStepGuider/beta/-/releases)** · **[GitHub 下载](https://github.com/OnStepGuider/OnStepGuider/releases)** · [官网与设备查询](https://onstepguider.github.io/devices.html) · [版本记录](https://github.com/OnStepGuider/OnStepGuider/wiki/Changelog)

支持大部分符合以下要求的旧安卓设备。<br>
Android 7.0 及以上 · 64 位 ARM 系统（`arm64-v8a`）· 连接 USB 设备需要 OTG

**[手机导星入门 · 从接线到第一次锁星](https://onstepguider.github.io/mobile-guiding.html)**<br>
[硬件与接线](https://github.com/OnStepGuider/OnStepGuider/wiki/Quick-Start-and-Hardware#需要哪些硬件) · [设备支持](#设备支持) · [用户手册](https://github.com/OnStepGuider/OnStepGuider/wiki) · [常见问题](https://github.com/OnStepGuider/OnStepGuider/wiki/Troubleshooting) · [出野分享](#出野分享) · [开发者手册](docs/README.md)

[![提交希望兼容的设备，填写设备支持 Issue 表单](docs/assets/request-device.svg)](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml) [![帮助地平线上兼容更多设备，参与设备适配](docs/assets/contribute.svg)](CONTRIBUTING.md#设备适配)

**[提交实测](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml)&ensp;[报告故障](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=equipment.yml)&ensp;[完善文档](CONTRIBUTING.md#文档放在哪里重要)&ensp;[贡献代码](CONTRIBUTING.md#通过-fork-提交-pr)**

</div>

[![双相机接线图：安卓手机通过 USB OTG 连接扩展坞，导星相机和主相机各接一个 USB 数据口，手机通过蓝牙或 Wi-Fi 直连赤道仪](docs/assets/hardware-wiring.png)](docs/assets/hardware-wiring.svg)

## 星友实测

| 导星相机 | 主相机 | 实测功能 | 测试者 |
| --- | --- | --- | --- |
| 图谱 1200KPF | 尼康 D5100 单反 | 三点极轴对准、单反遥控拍摄、导星 | **0426** |
| — | 佳能 EOS R10 微单 | 测试通过，尚无分项记录 | **0426** |
| — | 富士 X-T3 微单 | 自动对焦下可遥控拍摄并回传 JPEG，手动对焦修复待复测 | **╄→遺莣Dê** |
| — | 索尼 A7M4 | USB PC Remote 连接与拍摄 | **tifisht** |
| — | 尼康 D610 单反 | 实测可用，尚无分项记录 | **泡面不放辣就好了** |

以下现场截图由 **0426** 提供，点击可查看原图。

<table>
  <tr>
    <th width="73%">三点极轴微调</th>
    <th width="27%">导星校准</th>
  </tr>
  <tr>
    <td>
      <a href="docs/assets/preview-polar-d5100-adjustment.png"><img src="docs/assets/preview-polar-d5100-adjustment.png" alt="D5100 直读 RAW14 星场，完成三点采样后的微调结果"></a>
      <p><strong>左图 · 尼康 D5100</strong><br>拍完三处星场后，这次测得的极轴误差为 6.4′。App 提示抬高 34″、向西调 6′21″。</p>
      <p><strong>右图 · 图谱 1200KPF</strong><br>曝光 1 秒，增益 100，检出 10 颗星。北向校准时丢星，截图中 App 正在等待重新锁定。</p>
    </td>
    <td><a href="docs/assets/preview-guiding-1200kpf.png"><img src="docs/assets/preview-guiding-1200kpf.png" alt="图谱 GPCMOS01200KPF 拍到的星场和导星校准状态"></a></td>
  </tr>
</table>

更多设备还在测试中。哪怕只试了一台相机，也欢迎[提交实测结果](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml)，或在 [Discussions](https://github.com/OnStepGuider/OnStepGuider/discussions) 里聊聊。写上 App 版本、设备型号、怎么接的、哪一步跑通了，就能帮到用同款设备的星友。

## 从连接设备到拍摄

首次从桌面进入观测首页，应用会询问是否允许使用大致位置，用于估算当地天文黑夜和日出日落配色。重新打开应用或从星图返回时，首页可先用系统最近 30 分钟内的手机定位估算，再尝试刷新。未授权、关闭系统定位或没有有效位置时，天文黑夜显示 `--`，月相照常显示。首页不会改动星图里的观测地或同步赤道仪。

首页右上角可直接打开「问题反馈」，旁边的四格图标是「工具中心」。在首页**左右滑动**可切换底部选中的导星、赤道仪或主相机，**向上滑动**进入选中的工作区。也可以直接点底栏进入。工作区和首页的选中项保持同步，返回首页后可上滑回到刚才的页面。

在导星、赤道仪或主相机页面**单指下滑**或按系统返回键，即可回到首页。页面跟随手指移动，短滑松手会回弹。列表优先滚动，滑到边界后再滑一次即可切页。导星过程中可回首页点「问题反馈」，查看日志并确认提交。回首页和打开反馈页面会保留设备连接和导星任务。星图仍需点按进入，点右上角的 **×** 或用系统返回键退出，保留之前的工作区选择。

内置亮星表可离线解算。如果拍摄视场较小，建议出发前[按视场大小下载 ASTAP 星库](https://github.com/OnStepGuider/OnStepGuider/wiki/Three-Point-Polar-Alignment#怎么选星库)。

1. **[连接设备](https://github.com/OnStepGuider/OnStepGuider/wiki/Quick-Start-and-Hardware)**　核对赤道仪的时间和位置。分别确认导星相机能连续出图、主相机能保存照片，再让两台相机同时工作。
2. **[对准极轴](https://github.com/OnStepGuider/OnStepGuider/wiki/Three-Point-Polar-Alignment)**　对好焦，打开「工具中心 → 三点极轴」。用导星相机、单反或微单拍三处星场，按提示调整高度和方位。看不到北极星也能用。
3. **[找到目标](https://github.com/OnStepGuider/OnStepGuider/wiki/Sky-Chart-and-Simulation)**　先检查镜筒和线缆的转动空间。赤道仪连接后，**点星图搜索结果会请求转向（GOTO）**。使用单反或微单自动居中时，先在「星图 → 显示设置」核对主镜焦距、原始像元和曝光。居中沿用三点极轴的星库，实拍偏差显示在目标卡片上。
4. **[开始导星](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras)**　等架台停稳，确认恒星时跟踪已开启。点「自动选星 → 开始导星」，等校准通过、主星锁定、误差曲线稳定。
5. **[主相机拍摄](https://github.com/OnStepGuider/OnStepGuider/wiki/Main-Camera-DSLR)**　试拍一张，放大检查星点和构图，再设置曝光和张数。天文相机和单反连拍可开启[导星抖动](https://github.com/OnStepGuider/OnStepGuider/wiki/Main-Camera-DSLR#连拍时开启导星抖动)，每次抖动后等导星稳定再拍。

在导星页再点一次「导星 ▾」，可以打开导星设置、星点侦测、校准数据和导星助手。

**[观测工作台](docs/OBSERVING.md)**　平板和展开的大屏进入导星页时，可同时看两路相机、拍摄进度、导星曲线和赤道仪状态。手机从「工具中心 → 观测工作台」打开。USB 导星时可从通知查看 RMS、SNR 和丢星时长，或点「导星小窗」切到画中画。点温度图标查看手机发热状态和降载说明。

**[应用设置](docs/OBSERVING.md#应用设置)**　在工具中心顶部点齿轮，可设置实时通知、自动画中画、智能温控、默认导星布局和 D5100 RAW14 预览拉伸。

从桌面冷启动时，白色线条先在黑底上勾出观星者和望远镜，再显出地平线、月牙和星点。Logo 淡去，壁纸渐显。等壁纸完全显示后，时钟和操作区再轻轻上浮。默认使用内置星空图，换壁纸后开屏也会沿用所选照片、明暗和夜间红光设置。从后台或工作区返回时不重播。

想用自己的星空照片做背景，打开「工具中心 → 壁纸」，从「相册」或「文件」选择图片。可在预览图上拖动调整照片位置，调整背景明暗，按需勾选「同时用于工具中心」，然后点「应用壁纸」。返回会放弃未应用的修改。「恢复默认」也需要点「应用壁纸」确认。壁纸副本仅保存在本机，不改变相机取景、导星和星图画面。

点「壁纸自动播放」，从「相册多选」或「文件多选」选 2 至 20 张照片，设置每 10、30 或 60 秒换图，点「应用壁纸」。在首页换图时会渐变过渡，使用「跟随壁纸」配色时主题色也会更新。离开首页、打开工具中心或切到后台时暂停轮播。

关闭自动播放并应用后，会保留当前画面和照片列表，重启也可继续使用。想释放空间，可以清空照片、换成单张壁纸或恢复默认，再点「应用壁纸」。这些操作只清理应用里的副本，原图仍在相册里。

默认配色为「跟随壁纸」。应用壁纸时，首页和工作区会一起换成图片的主色调，黑白照片使用银灰色。只调暗背景不会改变主题色。也可以在「工具中心 → 外观配色」选择锁定配色、日出日落或三时段。升级会保留原有的手动设置，夜间红光始终优先。

<details>
<summary>查看赤道仪连接和离线星图界面</summary>

| 赤道仪 · 蓝牙 SPP 连接 | 离线星图 · 猎户座大星云 M42 |
| :---: | :---: |
| ![赤道仪通过蓝牙 SPP 连接，右侧显示赤经、赤纬、高度和方位](docs/assets/preview-mount-bluetooth.png) | ![星图中选中 M42，显示猎户座连线和目标坐标](docs/assets/preview-skychart.png) |

</details>

<details>
<summary>星图 GOTO 提示「无法确认赤道仪已停稳」怎么办？</summary>

App 查询赤道仪的转动状态时没有收到应答，已请求停止转向。**请先确认架台实际停稳**，再检查手机与赤道仪的连接。关闭星图后，架台仍可能继续转动。

![星图转向天囷增十五时，App 提示转动状态查询无应答，已请求停止](docs/assets/preview-goto-unconfirmed.png)

</details>

## 出野分享

**[看看大家拍了什么](https://github.com/OnStepGuider/OnStepGuider/discussions/categories/出野分享)** · **[分享我的出野记录](https://github.com/OnStepGuider/OnStepGuider/discussions/new?category=出野分享)**

出野时，给架好的设备也拍一张吧。手机怎么接扩展坞、两台相机怎么供电，往往一张现场照就能说清楚。也欢迎晒单张原片或叠加成片，写上拍摄目标、器材组合和曝光参数。

## 设备支持

[按品牌、型号和用途查询兼容性](https://onstepguider.github.io/devices.html) · [提交设备实测](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml)

- **双相机**　手机通过 OTG 连接扩展坞，导星相机和主相机各接一根 USB 数据线。建议选带独立供电、至少有两个 USB 数据口的扩展坞。
- **赤道仪**　OnStep / OnStepX 支持 Wi-Fi TCP、蓝牙和 USB 串口。连接蓝牙时点「搜索附近设备」，选中赤道仪即可，应用自动选择 SPP 或 BLE。用串口时再留一个数据口。三点极轴自动转轴需要固定速率，使用自定义速率时请手动采点。
- **单相机**　赤道仪用无线连接、相机供电充足时，手机可通过 OTG 直连相机，省去扩展坞。

| 相机 | 导星 | 主相机拍摄 | 实机测试 |
| --- | --- | --- | --- |
| ZWO 振旺 ASI | 支持 | FITS 单拍、连拍 | 待实测 |
| Player One 玩家一号 | 支持 | FITS 单拍、连拍 | 待实测 |
| ToupTek 图谱及部分贴牌机型 | 支持 | FITS 单拍、连拍 | **GPCMOS01200KPF** 导星已实测，主相机拍摄待实测 |
| QHY5-II、QHY5L-II（实验性） | 8 位采集 | 8 位采集，保存 FITS | **QHY5L-II-M** 有导星取帧失败和主相机拍摄失败反馈 |
| UVC 免驱摄像头 | 支持多帧降噪 | JPEG 照片、无声 MP4 录像 | 已有导星试用反馈，具体型号及拍摄功能待核实 |
| Android 系统相机（Camera2） | 支持 | — | 待实测 |
| 尼康单反 | — | USB PTP，部分机型支持自动 B 门，FReLIT RAW14 直读仅适用于 D5100 | **D5100** 已实测三点极轴对准、遥控拍摄。**D610** 实测可用，具体功能待逐项确认 |
| 尼康 Z5 微单 | — | USB PTP | 已实测拍照回传 JPEG，有连接中断反馈，长时间稳定性待复测 |
| 尼康 Z30 微单（实验性） | — | USB MTP/PTP，按机身返回的能力识别 | 已加入专项识别，连接、拍照回传、取景和 B 门待实机复测 |
| [佳能 EOS 单反、EOS R 微单](docs/CANON_EOS.md)（实验性） | — | USB 遥控、存卡与 JPEG 回传。取景和 B 门取决于机身 | **EOS R10** 用户反馈实测通过，具体功能待逐项确认 |
| [富士 X 系列、GFX](docs/FUJIFILM_USB.md)（实验性） | — | USB 联机拍摄、JPEG 回传、三点极轴。快门、ISO、取景和 B 门按机身能力开放 | **X-T3** 用户反馈自动对焦下能拍摄并回传 JPEG，手动对焦和拍照后恢复取景待实机复测 |
| 索尼 Alpha 微单（实验性） | — | USB PC Remote | **A7M4** 已实测连接和拍摄，取景、B 门和回传待分项确认 |

实测结果仅适用于表中注明的机型和功能。其余机型和功能均待实测，项目暂未收录相应的实机记录。

**同一台相机一次只能承担一种用途。** 接入天文相机或支持双用途的 UVC 相机时，选「作为导星相机」或「作为主相机」。切换前请先停止当前任务，再点「工具中心 → 相机来源 → 高级 → 选择用途」。

用 UVC 导星时，可在「工具中心 → 三点极轴」单独调整**采样间隔**。例如填 2 秒，确认后预览约每 2 秒更新一次，测量时等架台停稳后再等 2 秒取新帧。实际刷新受相机出帧速度限制，硬件快门和导星页间隔保持不变。

> **版本提示**　UVC 主相机与 D5100 RAW14 直读解算从 v0.1.5 起提供，佳能 EOS 和富士联机拍摄分别从 v0.1.6 和 v0.1.8 起试用。更新入口在「工具中心 → 应用更新 → 测试版」。

<details>
<summary>OnStep 电调焦 · 手动粗调、细调和相机自动测焦（实验性）</summary>

主相机页连接单反或微单后点「对焦」。天文相机和 UVC 主相机的控制区直接显示调焦按钮。也可打开「赤道仪 → 高级设置 → 调焦/旋转」。电调焦全程无需读取电机位置。粗调需要固件支持连续移动和停止，细调与自动扫描需要支持相对移动。

点**细调中间的数值**可切换细调量和位移单位。默认使用步数，显示「5 步」时点右侧「+」会向 OnStep 发送 `:Fr5#`。已标定每微米步数的设备也可以选「微米」，此时 +5 发送 `:FR5#`，由固件换算。两种模式分别保留本次使用的细调量、扫描步长和等待时间。App 会记住选定的单位，换设备后请核对。

1. **先手动找焦**。按住粗调键连续移动，松手即发停止指令。没有 3 秒限制，请看住实际行程。细调量可选 1、5、10、25、50。初次使用请先小幅试动，核对方向和实际位移。
2. **试拍测焦**。点「自动调焦」。夜间选「星点」，先调到能看见至少 3 颗未饱和的星，HFR 越小越好。白天选「普通物体」，将静止的窗框或文字放在画面中央，保持构图和曝光不变，清晰度越高越好。点「试拍测焦」只取一帧，不转电机。
3. **检查行程再扫描**。在「自动调焦 → 扫描设置」里调整单位、步长和每步等待。单反和微单还可以设置测焦快门。关闭调焦温度补偿，确认起点两侧各有至少 3 倍步长的余量。默认步长 50 步，即向两侧各扫描 150 步。每步等待可选 0.5、1、2、4 秒，电机较慢时适当延长。点「开始扫描」会先在原位拍一帧，再扫描 7 点，最后复拍验焦，共 9 帧。

天文主相机先停止预览，沿用当前曝光与增益。UVC 在主相机页保持实时出图。单反和微单用 M 档、MF 并开启照片回传，测焦会停止取景并设置快门，可能保存照片。测完请核对快门再拍摄。

**停止与恢复**。按「停止调焦」、切到后台或测焦失败时，App 会尝试向原连接发出停止指令，不会自动回位。指令写出无法证明电机已经停下。若通信中断或没有到达预期焦点，请先查看设备，必要时从镜筒侧停止电机，再重新粗调。

</details>

<details>
<summary>主相机 · 照片保存到手机、机身还是两边</summary>

连接单反或微单，点「主相机 → 存储」。可选项取决于当前 USB 模式和机身报告的能力。先用 1 秒快门试拍，在手机打开照片，再用机身回放核对存储卡。

| 设备 | 可选位置 | 注意事项 |
| --- | --- | --- |
| 索尼 PC Remote | 最多三档 | 机身允许写入时可切换。回传格式由机身决定，选仅机身时无法用拍照回传解算 |
| 尼康普通 PTP | 最多三档 | 仅手机要求机身支持内存拍摄。老机型可能只支持常规快门回传 |
| [富士联机](docs/FUJIFILM_USB.md) | 最多三档 | 手机接收 JPEG。双存时请核对卡内文件。仅在能识别并核验实体卡时开放仅机身 |
| [佳能 EOS](docs/CANON_EOS.md)、普通 PTP | 仅机身、手机和机身 | 双存先写卡，再读取本次新增的 JPEG。需支持 USB 读图 |
| D5100 FReLIT、天文相机、UVC | 仅手机 | 分别保存 JPEG + FITS、FITS、JPEG 或无声 MP4 |

**自选手机目录**　点「主相机 → 存储 → 保存目录」。天文主相机和 UVC 拍照面板可以直接点「保存目录」。各主相机共用这些槽位，支持系统能授权的手机、SD 卡或 USB 存储目录。

首次可选三个预留槽位之一。需要更多目录时，点「添加槽位」，选好文件夹并允许访问后会自动切换。取消选择不会新增槽位。下次拍摄前点已有槽位即可切换，重启后保留选择。移除额外槽位后，其他槽位的编号保持不变，下次新增时优先复用空出的编号。

切换或移除槽位会保留已有文件。目录失效时请接回存储设备、重新授权或选「默认目录」。槽位只影响手机收到的照片，机身存卡和 UVC 录像设置保持原样。

富士、佳能和尼康普通 PTP 回传请开启 JPEG。要保留 RAW，建议选择双存并核对机身画质。默认情况下，这些机型的 JPEG 保存在应用专属目录 `DCIM/单反照片`，卸载前请备份。索尼在 Android 10 及以上默认保存到 `Download/OnStepGuider`。显示「待确认」表示机身未报告保存位置，请勿据此判断卡内是否有副本。

</details>

<details>
<summary>UVC · 后台导星、切换分辨率与录像保存位置</summary>

- **后台导星**　用 UVC 直连，在前台开始导星后再熄屏。仅预览时切到后台会释放相机。先短测手机能否维持 OTG 供电，请勿划掉应用。断流时会暂停修正，恢复后先核对原星场。
- **切换分辨率**　先停止导星，保持同一天区。画面中有至少 4 颗可匹配的星时，App 会尝试测量采样倍率。换画幅后重新校准。RMS 旁的「≈」表示估算，可在「画面分辨率 → 采样比例」填写当前画面的实测角秒/像素，仅本次连接有效。[测量条件](docs/ALGORITHM_REVIEW.md#uvc-分辨率与导星误差)
- **主相机拍摄**　接入时选「作为主相机」，在主相机页选分辨率。点「拍照」保存下一帧。点「录像」开始录制，点「停止录像」保存视频。离开主相机页或切到后台也会结束录像并保存。
- **保存位置**　Android 10 及以上的照片在 `Pictures/OnStepGuider`，视频在 `Movies/OnStepGuider`。旧系统请查看页面显示的应用专属路径。

</details>

<details>
<summary>尼康 Z30 · 安卓 USB 连接与排查</summary>

1. 机身切到照片模式。C 固件 1.10 起，在「设定菜单 → USB」选「MTP/PTP」。[尼康说明](https://onlinemanual.nikonimglib.com/z30/zh-cn/16-02.html)
2. 退出其他遥控、导图应用，用数据线直连手机。打开「工具中心 → 相机来源」，在「尼康 Z30」一行点「连接主相机」，允许 USB 访问。也可以直接在「主相机」页点连接。
3. 先用 M 档、手动对焦、JPEG 试拍 1 秒，确认能回传，再测取景和 B 门。若没有机身条目，复制「相机来源」的 USB 诊断，确认系统是否列出 `04B0:0452`。若已识别但连接失败，请附主相机设备日志中的失败阶段和响应码。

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

**报告故障**　遇到问题后，尽量在退出 App 前打开首页右上角「问题反馈」或「工具中心 → 问题反馈」。选择问题类型，写明设备、操作步骤和实际提示，点「预览报告」。

App 默认附上近 15 分钟内的相关记录，优先保留故障前 30 秒和后 10 秒的现场，无需打开开发者模式或设备统计。闪退后请在 24 小时内重开 App，进入「问题反馈」，有记录时可点「反馈闪退」或「清除闪退记录」。

点「查看诊断日志」核对内容，也可返回编辑关闭「附上诊断日志」。只有点「确认提交」才会发给维护者，服务端满 30 天后定期删除。提交受限时稍后用原报告重试，也可自行点「分享报告」。[了解记录范围和闪退限制](docs/DEVELOPER_MODE.md#故障报告自动附带的记录)

**设备使用统计默认关闭。** 配有接收服务的版本会在首次正常进入首页时询问。点「不开启」或按系统返回键，下次启动不会重复询问。随时可在「问题反馈」中更改选择，报告故障无需开启统计。

同意后，App 用本机生成的随机密钥签名，发送公钥作为安装编号。即使未连接设备，也会统计活跃日期、应用版本和 Android API。连接设备后，另按日汇总驱动、用途、USB 型号编号、连接方式、连接与拍摄结果、异常断联和富士拍后取景恢复次数。前台空闲时才发送，不自动提交照片、日志、位置、序列号或故障描述。

服务端按公钥摘要去重，保留最近 30 个自然日的新版统计。关闭会删除本机统计密钥和待发记录。旧版已同意的用户需重新选择，之前拒绝的用户保持关闭。手动故障报告不附带安装编号。[查看统计口径和部署说明](tools/feedback/README.md)

- **常见问题**　[亮星选不上](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras#亮星为什么选不上) · [导星时丢星](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras#丢星后怎么办) · [采集位深](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras#采集位深怎么选) · [暗场与坏点](https://github.com/OnStepGuider/OnStepGuider/wiki/Autoguiding-and-Cameras#拍暗场和修补坏点) · [照片保存位置](https://github.com/OnStepGuider/OnStepGuider/wiki/Main-Camera-DSLR#照片去哪儿找)
- **设备反馈**　[申请适配或分享实测](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml) · [报告故障](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=equipment.yml) · [导出现场记录](https://github.com/OnStepGuider/OnStepGuider/wiki/Troubleshooting#需要附记录时)

反馈时请写明 App 版本、设备型号、各自用途、连接顺序和供电方式。多设备问题请对比单独使用和同时运行的表现。公开日志或录屏前请隐去坐标、序列号等隐私信息。

## 开发与测试

[开发者手册](docs/README.md) 介绍本地构建和代码结构。按手册准备好环境后，在仓库根目录运行 `.\verify.ps1 quick`（Windows）或 `python3 -B tools/ci/verify.py quick`（macOS / Linux）。

- **适配设备**　[贡献指南](CONTRIBUTING.md#设备适配) · [架构与驱动](docs/ARCHITECTURE.md) · [设备适配 PR 模板](.github/PULL_REQUEST_TEMPLATE/device_support.md)
- **复现导星问题**　[诊断包回放](docs/DEVELOPER_MODE.md) · [双镜观测仿真](simulator/README.md) · [PHD2 选星对照](docs/STAR_COMPARISON.md) · [导星助手](docs/GUIDING_ASSISTANT.md) · [算法对照](docs/ALGORITHM_REVIEW.md)
- **构建与发布**　[测试指南](docs/CI.md) · [CI 状态](https://github.com/OnStepGuider/OnStepGuider/actions/workflows/ci.yml) · [应用更新](docs/APP_UPDATES.md) · [本版更新说明](app/src/main/assets/release-notes.txt)

## 核心开发者与贡献者

<table>
  <tr>
    <td width="84" align="center"><img src="app/src/main/res/drawable-nodpi/contributor_paomian.webp" width="56" alt=""></td>
    <td><strong><a href="https://space.bilibili.com/277748832">泡面不放辣就好了</a> · 项目发起人</strong><br>负责项目早期维护，搭建工程框架，移植导星算法、赤道仪协议和星图底层代码。</td>
  </tr>
  <tr>
    <td width="84" align="center"><img src="app/src/main/res/drawable-nodpi/contributor_tifisht.png" width="56" alt=""></td>
    <td><strong><a href="https://github.com/tifisht">tifisht</a> · 项目维护者</strong><br>长期维护项目，修复 GitHub Issues 中反馈的问题。重新设计用户界面与交互，负责算法移植测试与兼容性修复，以及单反 USB PTP 控制、自动 B 门、多设备协同等硬件适配。</td>
  </tr>
</table>

**实测与反馈**　感谢 **0426** 测试图谱 1200KPF、尼康 D5100 和佳能 EOS R10，提供现场截图、日志和录屏。感谢 **╄→遺莣Dê** 实测富士 X-T3，反馈手动对焦时无法拍摄的问题。也感谢 **DIY 谐波赤道仪交流群** 的星友分享设备组合、观测记录和改进建议。[查看代码贡献记录](https://github.com/OnStepGuider/OnStepGuider/graphs/contributors)

## 开源项目致谢

| 用途 | 项目与贡献 |
| --- | --- |
| 赤道仪控制 | 适配 [OnStep](https://github.com/hjd1964/OnStep) 和 [OnStepX](https://github.com/hjd1964/OnStepX) 的控制协议 |
| 导星 | 从 [PHD2](https://github.com/OpenPHDGuiding/phd2) 移植自动选星和导星助手的部分算法 |
| 离线星图与解算 | [Stellarium Web Engine](https://github.com/Stellarium/stellarium-web-engine) 渲染星图，[ASTAP](https://github.com/han-k59/astap) 解算星场 |
| 三点极轴对准 | 部分代码移植自 [IndigoObservatory](https://github.com/Indigo2233/IndigoObservatory)，算法参考 [N.I.N.A. TPPA](https://github.com/isbeorn/nina.plugin.polaralignment) |
| USB 设备 | [AndroidUSBCamera](https://github.com/jiangdongguo/AndroidUSBCamera) 提供 UVC 采集，[usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android) 提供串口通信 |
| QHY5L-II | 传感器时序数据来自 [Open Astro Project](https://github.com/openastroproject/openastro) |

## 开源协议

地平线上（OnStepGuider）的原创源代码采用 [GNU Affero 通用公共许可证](LICENSE)（`AGPL-3.0-only`，仅第 3 版）。

第三方代码、相机 SDK、固件和图片仍适用各自的许可。当前 APK 包含[仅限非商业用途的 FReLIT 驱动](app/src/main/assets/licenses/THIRD_PARTY_FRELIT.txt)，用于尼康 D5100 的 RAW14 直读。重新分发 APK 前，请核对所含组件的授权条件。

<details>
<summary>第三方项目与许可声明</summary>

- 双相机接线图中的[尼康 D5100 照片](https://commons.wikimedia.org/wiki/File:Nikon_D5100_18-55mm_front.jpg)由 Nikon 提供，采用 [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0/) 许可。
- 自动选星和导星助手的部分算法移植自 [PHD2](https://github.com/OpenPHDGuiding/phd2)，见[自动选星声明](app/src/main/assets/licenses/THIRD_PARTY_PHD2_AUTOFIND.txt)、[导星助手声明](app/src/main/assets/licenses/THIRD_PARTY_PHD2_GA.txt)及[第三方许可目录](app/src/main/assets/licenses/)。
- 离线星图使用 [Stellarium Web Engine](https://github.com/Stellarium/stellarium-web-engine)，见 [AGPL-3.0 声明](app/src/main/assets/stellarium/THIRD_PARTY_STELLARIUM_WEB_ENGINE.txt) 和 [重建说明](tools/stellarium/README.md)。
- 离线解算使用 [ASTAP](https://github.com/han-k59/astap)，见 [MPL-2.0](app/src/main/assets/licenses/ASTAP-MPL-2.0.txt)。
- 三点极轴对准的部分代码移植自 [IndigoObservatory](https://github.com/Indigo2233/IndigoObservatory#许可证)（`AGPL-3.0-only`），算法参考 [N.I.N.A. TPPA](https://github.com/isbeorn/nina.plugin.polaralignment)。星库镜像信息也来自 IndigoObservatory。
- 尼康 D5100 原生 14 位驱动来自 [FReLIT-D5100-Main](https://github.com/Cubeastron/FReLIT-D5100-Main) 和 [FReLIT-CMOS](https://github.com/Narrowcat/FReLIT-CMOS)，依照 [PolyForm Noncommercial 1.0.0](app/src/main/assets/licenses/THIRD_PARTY_FRELIT.txt) **仅限非商业用途**。
- QHY5-II 时序与临时固件来自 [Open Astro Project](https://github.com/openastroproject/openastro) 和 QHYCCD SDK，见 [来源说明](app/src/main/assets/qhy/NOTICE.txt)。

</details>

## GitHub Star 趋势

<a href="https://www.star-history.com/?repos=OnStepGuider/OnStepGuider&amp;type=date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=OnStepGuider/OnStepGuider&amp;type=date&amp;theme=dark&amp;legend=top-left" />
    <img alt="OnStepGuider 的 GitHub Star 数量随时间的变化" src="https://api.star-history.com/chart?repos=OnStepGuider/OnStepGuider&amp;type=date&amp;legend=top-left" />
  </picture>
</a>

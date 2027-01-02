# 从一次提交学会看 CI

比如你改了图谱相机的暗场处理，合作者改了导星算法。Git 能合并两份文本，合并后的程序能不能正确扣暗场、选星、发导星脉冲，要靠测试来回答。持续集成（CI）把这些检查放在每次合并前后自动执行。

## 先在本机跑一次

需要 Git、Python 3.10 以上、JDK 17 和 Android SDK。Python 只用标准库，Gradle 使用仓库内的 Wrapper。设置 `ANDROID_HOME` 或在 `local.properties` 指定 `sdk.dir`。云端使用 Android 36、Build Tools 35.0.0 和 36.0.0、NDK 25.1.8937393、CMake 3.22.1。首次运行会下载依赖。

```powershell
# 修改算法时只跑 App 和仿真单测，省去 Lint 和 APK 打包
.\verify.ps1 jvm

# 日常开发，有本地修改也可以运行
.\verify.ps1 quick

# 反馈协议与本机接收端测试，使用临时库，无需访问服务器
python -B -m unittest discover -s tools/feedback -v

# 与 Android CI 相同的星图温控测试，使用 Node.js 内置测试工具，无需安装 npm 依赖
node --test tools/ci/sky_frame_budget.test.cjs

# 在干净的 Git 检出里模拟 CI，遇到未提交改动或未跟踪构建输入会失败
.\verify.ps1 quick --clean

# 在 Android Studio 启动专用模拟器后，额外安装 APK 并跑非界面设备测试
adb devices
.\verify.ps1 device --serial emulator-5554

# 本地完整验证，再加测首页与 19 条 GUI 流程
.\verify.ps1 full --serial emulator-5554

# 单独复现一条 GUI 流程，同样先执行 quick 并核对已安装 APK
.\verify.ps1 gui --scenario guide
.\verify.ps1 gui --scenario backgroundGuide
.\verify.ps1 gui --scenario observationBoard
.\verify.ps1 gui --scenario uvcSampling
.\verify.ps1 gui --scenario uvcMain
.\verify.ps1 gui --scenario saveSettings

# 可选长测，在无密码的专用 AVD 上用 1080p 星场连续熄屏 60 秒
$env:ONSTEP_UVC_SOAK = '1'
try { .\verify.ps1 gui --scenario backgroundGuide } finally { Remove-Item Env:ONSTEP_UVC_SOAK }
```

macOS / Linux 把 `.\verify.ps1` 换为 `python3 -B tools/ci/verify.py`。Windows 也可直接运行 `python -B tools/ci/verify.py quick`。只有一个模拟器时可以省略 `--serial`。脚本会覆盖安装同包名的 Debug 应用和测试包，请用测试专用 AVD。它只接受 Android 模拟器，不向实体手机安装应用。

| 检查 | quick（云端默认） | device（云端手动可选） | full（仅本地） |
| --- | --- | --- | --- |
| 重新执行 App 和仿真模块的 JVM 测试 | ✓ | ✓ | ✓ |
| Android Lint、编译主 APK 与测试 APK | ✓ | ✓ | ✓ |
| 核对包名、版本、签名、SHA-256 和 11 个 ARM64 原生库的 ELF 头 | ✓ | ✓ | ✓ |
| 核对已安装 APK 的 SHA-256，运行非界面 Android 测试 | — | ✓ | ✓ |
| 冷启动首页，连续两次检查前台状态、页面容器和预览控件 | — | — | ✓ |
| 操作界面、跨进程检查设置、用演示星场校准和导星 | — | — | ✓ |

运行结束打开终端最后打印的 `build/verify/<UTC 时间>/index.html`，或查看同目录的 `report.json`。退出码 0 表示本轮检查通过。报告同时会说明哪些项目没有执行。

准备跑设备或界面测试时，直接选 `device`、`gui` 或 `full` 即可，它们已经包含快速检查。若刚在干净的同一提交上跑过 `jvm` 或 `quick`，可以显式复用自己的 Debug 单测报告，例如 `.\verify.ps1 gui --scenario guide --reuse-jvm build/verify/<时间>/report.json`。这仍会检查 Lint、构建和核对 APK。脚本拒绝跨提交、未提交改动、失败或二次转用的结果。修改过本地依赖或 SDK 时，请省略此参数重新执行。

## Android 设备验收

`device` 会运行 `AndroidTransportTest`，检查实际 APK 的目标 API、旧版 UVC 句柄管理器的创建与销毁、USB 授权回调和本机 TCP 指令收发。Android 模拟器有可用的 Wi-Fi 地址时，还会通过虚拟网卡验证赤道仪指令应答和断连。测试不会打开真实 USB 设备。用专用模拟器运行上面的 `backgroundGuide`、`uvcSampling` 和 `uvcMain`，可检查导星、切分辨率和主相机流程。

正式发布前，建议分别在 Android 11 或更早、Android 12/13、Android 14 至 16 的真机记录以下结果。记录系统版本、机型、固件、供电方式和失败所在步骤。

| 项目 | 操作和预期 |
| --- | --- |
| UVC 授权 | 冷启动带设备、运行中插入，分别拒绝和允许相机及 USB 授权。拒绝后不循环弹窗，重新选择可恢复。两台同型号相机分别选导星和主相机，拔出一台不影响另一台。 |
| UVC 取流 | 交替使用 MJPEG 和 YUY2，切换分辨率，再切回原档。确认持续出帧、录像可读、重连后没有黑屏或崩溃。 |
| 蓝牙 | 从赤道仪页选择蓝牙，点击「搜索附近设备」。确认已配对的设备先出现，同地址合并，同名不同地址分列。分别验证 SPP、BLE、双协议设备和仅支持 Indicate 或 Write Without Response 的模块。用指令日志确认正常通信。双协议首次握手失败时只切换一次，复连优先使用上次成功的协议。手动取消和运行中断连不能触发重试。 |
| Wi-Fi | 开启移动数据，再加入不能上网的赤道仪热点。确认指令应答，断开热点应报告断连。复连后只执行新指令。 |
| 后台导星 | UVC 和厂商 SDK 导星相机分别验证。先关闭导星输出，拒绝通知权限后起导，切后台、熄屏、唤醒，确认同一锁点持续收到新采样。随后停止或拔出导星相机，确认服务和唤醒锁均释放。 |
| 常驻通知与连拍 | 允许通知，核对工作台与通知的 RMS、SNR、曝光及张数。拍三张时在第一张曝光中点「暂停连拍」，确认保存后暂停、锁点保持，继续后总共三张。通知不支持实时提升时应有普通通知。 |
| 导星小窗 | 关闭脉冲输出，开启小窗并切到另一应用。短暂遮住导星镜，核对丢星、缺口与回捕。分别试放大、关闭小窗和结束导星。只关小窗应继续采样，结束导星后小窗消失。 |
| 工作台与温控 | 双相机同时取景时切横竖屏或展开、折叠，核对画面与锁点。若系统自然报告发热，比较开发者日志中温控变更前后的收帧、采样和拍摄张数。模拟高温只在专用模拟器上做。 |
| 原生库 | `adb shell getconf PAGE_SIZE` 可核实页面大小。若为 16384，单独记录系统兼容模式、UVC 取流、相机驱动加载和重连结果。 |

## 赤道仪协议联调

修改赤道仪通信或 GOTO 停稳判断时，可在专用 Android 模拟器上运行 [OnStepX 本地联调](../tools/mount_lab/README.md)。29 个场景覆盖真实 TCP 收发、丢包、断连、导星脉冲和限位回读。它需要 Linux 或 WSL 的虚拟串口，独立于上面的验证命令。

## 自动生成的导星与观测数据

App 单测覆盖校准、拥挤星场回捕、预测 PEC、抖动稳定、三点极轴、GOTO 居中和单反连拍。自动曝光还会模拟相机忙碌、拒绝设置和主星过曝，暗场会检查校正后暗星能否保留，主镜会检查 HFR、饱和与无星状态。见 [PHD2 与 N.I.N.A. 源码对照和复验方法](ALGORITHM_REVIEW.md)。本机可选跑 C++ 数值比对，常规 CI 不下载上游源码。

每次运行 JVM 测试都会在内存中生成固定种子的星场。GitHub 的 PR、主分支检查和本机 `jvm`、`quick` 使用同一组场景，无需下载图片、连接硬件或启动 Android 模拟器。

| 测试 | 场景 | 主要检查 |
| --- | ---: | --- |
| [相机与导星](../app/src/test/java/com/beichen/guider/guide/GuideSensorMatrixTest.kt) | 384 | 每组生成选星、移动、消失、原位过曝、偏移后回归 5 帧。首帧调用正式 AutoFind 和星群登记，随后检查跟踪位移、饱和保护、丢星与回捕。[PHD2 同帧对照](STAR_COMPARISON.md#自动选星同帧对照)可另在本地运行 |
| [固定星回归](../app/src/test/java/com/beichen/guider/guide/StationaryStarTest.kt) | 6 | 检查跨饱和阈值的质心和积分亮度、不同有效位深、同帧调整上限、静止零脉冲、真实位移正常修正和邻星干扰下过曝恢复 |
| [双镜观测](../simulator/src/test/kotlin/com/beichen/guider/sim/ObservatoryMatrixTest.kt) | 52 | 用内置星表模拟赤道仪、主镜和导星镜。检查双快门时序、锁星、丢帧后恢复、脉冲限制，以及只监测或无星时的零输出 |

相机测试覆盖 12 种输入格式，包括普通 8 位、RAW8、10/12/14 位左右对齐、RAW16、Bayer 8/12 位和 QHY 8 位。每种格式组合 4 组曝光、增益、天光、噪声和焦点参数，分别开关暗场，使用 Bin 1 和 Bin 2 及两个随机种子。合成信号用于检查算法，不代表具体相机的实测灵敏度。

固定星测试把星心放在像素中心右侧 0.25 px，扫描 RAW8 峰值 240–255，并在三个亚像素位置继续提高亮度直至星心连片过曝。引擎测试打开导星输出，通过模拟 OnStep 客户端检查收到的指令。峰值 249 锁定后，连续处理至少 12 次峰值 250 的测量，覆盖旧逻辑暂时拒绝亮度突变的窗口。单独的正对照要求星点右移 1 px 时发出对应修正。

邻星干扰场景会在主星旁加入一颗亮度为主星 12% 的星。主星由正常变为大片过曝时，应保持原锁定、暂停修正，在亮度恢复后响应真实位移。参见[原始问题和 PHD2 对照实验](STAR_COMPARISON.md)。CI 本身无需安装 PHD2 或 NumPy。

双镜测试覆盖 M45、M42、M31 和 M13，在暗夜、郊区、月光和城区条件下分别运行闭环导星、只监测和每三帧丢一帧。另有 4 组 M31 窄视场对照，检查没有检出导星时不会误锁或发出脉冲。

### 复现单个场景

GitHub Actions 摘要和本地报告分别列出三组测试的通过数、失败数和跳过数。它们已计入 JVM 总数。参数化场景失败时从测试名方括号内复制场景编号，替换下方命令中的编号即可。每次提交前再跑一次完整检查。

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "*GuideSensorMatrixTest*RAW12_R-CITY-bin2-dark-s17*"
.\gradlew.bat :app:testDebugUnitTest --tests "*StationaryStarTest*" --rerun
.\gradlew.bat :simulator:test --tests "*ObservatoryMatrixTest*M31-DARK-CROP-s323*"
```

macOS 和 Linux 使用 `./gradlew`。新增组合时请保持场景编号唯一。验证脚本会拒绝整组缺失、重名或跳过的模拟场景。固定星回归还会逐项检查用例名，复用 JVM 报告时同样生效。改名或增加必检项时同步更新 [STATIONARY_CASES](../tools/ci/checks.py)。

## 本地 GUI 测试会点哪些按钮

建议使用专用、无私人数据的 Android 36 手机 AVD，保持解锁，测试时不要手动操作。脚本通过 Android 的界面树找到文字、内容描述或控件 ID，点击、滚动或返回，再检查界面或引擎状态。用 `gui --scenario` 接下表的名字可单独复现。设置的两步会成对运行。

| 名字 | 实际检查 |
| --- | --- |
| `tour` | 首次进入遮罩导览，检查上一步、目录、跳过与继续、四页各步骤高亮、普通高亮只翻页、STOP 不翻页、完成后手动回看 |
| `mount` | 连接帮助、赤道仪、指令日志、站点与时间、停放与零位、调焦与旋转。在未授权的 Android 12 及以上系统上，检查蓝牙只有一个入口，连续两次取消授权后仍可重试，并验证赤道仪页能直接进入相应的蓝牙或 USB 页面。向模拟赤道仪上传四项限位，检查天顶回读不符、保留输入重试和全部成功反馈。验证粗调按住超过 3 秒、松手与手势取消停机、双向细调和原位试拍。模拟调焦器设为每微米 2 步，从细调数值进入设置，验证切换步数和微米不移动电机、两种单位保留各自细调量。打开扫描设置修改步长和等待时间，检查摘要更新、返回不启动电机及扫描全程使用选定的指令。分别扫描星点与普通物体，检查复拍结果和模拟电机终点，确认全程未查询调焦位置，返回导星页后检查系统返回只关闭脱困确认框，未确认的限位锁定页仍保持锁定 |
| `astroMain` | 选择主相机，开启连拍抖动但未导星时检查未打开相机且未写文件。用 8 位模拟帧检查预览仅有 1 颗可用星、HFR 在 1.6–2.1 px 且不存盘。停止后切回自动，再选高位深单拍，检查 14 位饱和像素计数、清空旧 HFR、FITS 像素与位深标记。两张连拍中途请求暂停，核对第一张写盘、重新开流和第二张独立 FITS，最后重新选择用途。USB 授权、热插拔与双机并行需真机验证 |
| `uvcMain` | 用模拟 UVC 帧打开实际主相机页，查分辨率列表，拍照、录像，返回首页、再进入主相机并切到工作台，确认录像继续计时、误触切页不会打断录像，返回主相机停止并断开，检查主相机未向导星通道送帧。另有 `device` 测试用系统编解码器回读 JPEG 和 MP4，检查颜色、尺寸、时长、退出保存及空录像处理。USB 授权、双机并行和热插拔仍需实机验证 |
| `dslr` | 用模拟 Z30 检查 PTP 设备行、连接按钮和授权状态显示，不申请真实 USB 权限。检查未连接时的保存位置弹窗。向同一弹窗提供模拟机身能力，点击仅手机、双存、仅机身并检查回调。另测定时触发、修改和保存连拍抖动设置、设备信息和返回 |
| `sky` | 首次位置提示、打开和关闭搜索与显示设置、返回 |
| `observationHome` | 预置连续 20 次未触发，验证开源致谢保底、跳过与计数清零。检查设备统计询问、首页直达问题反馈及返回。验证首页横滑只在三个模块内预选，上滑进入和工作区下滑返回时分段检查跟手位移，核对两处导航选中状态、短滑回弹与取消。工作区上滑、横滑、滚动列表、相机刻度尺、弹层和星图不触发返回。在线主相机可下滑或按系统返回键回首页，检查打开反馈后相机会话保持。工具子菜单关闭后保留工具中心。星图可用系统返回与关闭按钮退出，保留已显示的天文黑夜和原选中项。检查相机空列表。未授权定位时，天文黑夜应显示只读的 `--`，不能套用星图坐标。模拟手势中途接入 UVC 主相机和断开，验证页面不被打断。连接页接入模拟链路，检查赤道仪工作区与太阳观测安全提示 |
| `preparationTools` | 工具中心进入三点极轴、相机来源、设备档案。模拟 UVC 连续送帧，验证极轴预览切换 2 秒和 5 秒的实际刷新间隔、重进页面保留设置、导星间隔不变 |
| `guidingTools` | 星点侦测、校准数据、导星助手的主动测量、极轴监测、测量报告 |
| `diagnostics` | 链路总览、相机诊断、指令监视 |
| `shortcuts` | 保存工具中心截图 `gui-shortcuts.png`，确认首页不显示开发者名片。在「关于」核对核心开发者、致谢、版本与渠道、主页、反馈与分享。反馈页检查统计默认关闭、取消同意或未配置接收端。模拟拍摄失败，检查日志脱敏、预览后新增事件不会混入分享、返回编辑可关闭日志。拦截外部跳转，不提交报告。另检查应用更新、渠道与自动检查开关、使用引导、工具中心直达问题反馈、外观配色 |
| `cameraPanels` | 打开暗场库和 UVC 降噪面板，核对多档选取和切回单档。在模拟相机档案中载入含一个热像素和一个冷像素的主暗场，验证预览、保存、重新加载、跨曝光复用和独立删除 |
| `saveSettings` | 从「导星 ▾」打开二级菜单，检查导星设置五页、阈值冲突提示、取消和保存，确认导星设置页底部不显示开发者名片。取帧间隔改为 0.4 秒，保存 95% 饱和阈值、85% 选星上限，关闭削平检测并隐藏散点图 |
| `reopenSettings` | 用新进程读回上述设置，再用界面恢复默认选星参数、0.3 秒和散点图 |
| `developer` | 单击更新、十连点开关、事件标记、演示模式抓 5 帧、自动选星、停录与 ZIP 内容检查。用测试缓存文件代替系统文件选择器，其余走 App 导出流程。详见[开发者模式](DEVELOPER_MODE.md) |
| `backgroundGuide` | 专用 AVD 须关闭 USB 直通。经 UVC 取流开关向真实导星引擎注入 640×480 合成星场，使用预置校准并关闭脉冲输出。导星中下滑回首页、打开问题反馈、上滑返回导星，再通过系统返回键和底栏往返。以上操作以及切后台、熄屏和返回前台时检查新帧、星数、原锁点、前台服务和 CPU 唤醒锁。模拟“等待授权”状态后仍应能跟踪，停止后应释放服务和锁。仅无安全锁屏的 AVD 执行熄屏步骤，结束时唤醒。USB 驱动和手机厂商省电策略仍需真机验证 |
| `observationBoard` | 无真实 USB 的专用 AVD。注入两路合成星场和亚像素漂移，验证工作台布局、两轴曲线、温控降载、丢星和回捕、手动与自动画中画、从后台按通知意图返回及锁点保持。在导星中切换应用设置并读回 D5100 白点。Android 10+ 初始状态正常时暂时模拟严重发热，在 `finally` 中重置。可在兼容的 AOSP 模拟器上设 `ONSTEP_PIP_EXPAND=1` 追加系统放大按钮测试 |
| `uvcSampling` | 在无 USB 直通的专用 AVD 上，通过 UVC 回调与取帧通道注入同一片六星星场。640×480 升至 1280×960，检查旧校准作废、星距倍率匹配和多星搜索范围从 15 增到 30 像素。切回低档后检查范围恢复 15 像素，估算角秒/像素为标称值的两倍（允许 2% 偏差），同档重开仍保留。通过分辨率弹窗应用 4.25″/px，再恢复估算。真实相机的读出方式仍需实拍验证 |
| `guide` | 进入无设备演示、自动选星、启动双轴校准和导星。检查至少 3 帧有效采样、主星峰值和占比、模拟修正脉冲、RMS 数字和曲线变化。导星中尝试更新并切换渠道，确认更新被阻止且导星继续。调用连拍抖动计划，验证锁点改变并重新稳定。点停止后，确认星场继续出帧且 2 秒内没有新脉冲 |

每条流程由 [gui.py](../tools/ci/gui.py) 启动独立的测试进程。准备和恢复不计入用例数。开始前，在应用私有目录备份 `guider_prefs`、`sky_site` 和 `app_updates`，设置为横屏、关闭服务端和自动检查更新，初始取帧间隔为 0.3 秒。结束时尝试恢复这三组偏好。若模拟器被强制关机，下次执行会沿用保留的备份。请用专用 AVD，其他应用数据、系统弹窗和首次运行权限不在恢复范围。

报告的 GUI 部分可以展开每条操作记录。天文主相机、UVC 主相机、快捷入口、相机面板、设置读回、开发者模式、观测工作台和导星流程成功后会尝试保存对应的 `gui-<流程名>.png`。断言失败时会尽量保留当前 App 截图、当时可见的控件和筛选过的 Logcat。崩溃或超时可能只留下最后几步。失败后继续跑独立流程，保存失败则跳过依赖它的重启检查，整个任务仍然失败。分享本机报告前先检查截图和日志。

`device` 模式下，[CatalogDeviceTest](../app/src/androidTest/java/com/beichen/guider/polar/CatalogDeviceTest.kt) 还会向 UVC 导星通道连续输入三组模拟星场，用内置亮星表完成三点解算。`uvcSolvesThreeFieldsWithTwoSecondSampling` 检查每点至少等待 2 秒、三个解算中心与输入坐标一致、末次采样时间与解算帧对应。测试不需要外置星库或实体赤道仪。

前几组检查页面能否进入、显示关键控件和退出。打开三点极轴、暗场或相机设置没有实际转轴、扣暗场或拍照。导星使用 App 的无设备演示及正式导星引擎。实际 USB 传输、赤道仪运动、长时间丢星恢复、其他屏幕方向仍需另测。

通知对象、动作作用域和系统实时通知样式的条件由 `GuideNotificationDeviceTest` 检查，不会替用户授予通知权限。Android CI 另用 `node --test tools/ci/sky_frame_budget.test.cjs` 验证星图限帧、取消待绘制帧和解除限制。

新增流程时，在 [GuiFlowsTest.kt](../app/src/androidTest/java/com/beichen/guider/gui/GuiFlowsTest.kt) 中添加用例，在 [gui.py](../tools/ci/gui.py) 的 `FLOWS` 登记同名方法，再用 `gui --scenario 方法名` 检查。可参考 [GuiDriver.kt](../app/src/androidTest/java/com/beichen/guider/gui/GuiDriver.kt) 的点击与等待方法。普通 Android 测试会排除这个包，GUI 测试只在显式启用后执行。

### 观测工作台真机复测

记录机型、系统版本、两台相机的型号和 USB 供电方式。先在[完整导星页](OBSERVING.md)关闭导星输出，用稳定星场锁星。连拍测试先关闭抖动。需要排查中断时可开启[开发者日志](DEVELOPER_MODE.md)。

| 操作 | 预期结果 |
| --- | --- |
| 开启通知，启动 USB 导星，切到后台，再点通知 | 读数更新，点按回到原工作台，保留锁点。系统没有提升为实时更新时，普通通知仍可展开 |
| 主相机连拍 3 张，第一张曝光中在通知里点「暂停连拍」 | 第一张保存完成后等待。工作台和通知同步显示「继续连拍」。恢复后共得到 3 个不同的文件，导星持续采样 |
| 打开导星小窗，切换应用，短暂遮挡导星镜再移开 | 小窗丢星变红，旧 RMS、SNR 隐藏，回捕后重新显示。分别试放大和关闭，原导星任务保持运行 |
| 切换横竖屏或折叠状态，熄屏一段时间再唤醒 | 核对锁点、采样序号和已保存张数。若有中断，记录系统电池管理设置，并核对 `guide_service` 与帧时间 |
| 观测中出现系统发热提示 | 核对 `thermal` 等级与预览刷新变化，检查实际导星间隔、录像和文件。无需人为加热手机 |
| 在应用内停止导星 | 通知和小窗退出，开发者记录中出现服务停止事件 |

### 单反和微单存储复测

1. 运行 `.\gradlew.bat :app:testDebugUnitTest --tests "*NikonStorage*" --tests "*Canon*" --tests "*Fuji*" --tests "*Sony*" --tests "*Ptp*"`。模拟测试覆盖机身能力、设置读回、仅机身与双存、旧图和损坏文件。富士取景恢复另测慢写卡、内存与卡上 JPEG 顺序互换、残留取景帧、核对期间机身忙、取消等待和保护 RAF。GUI 测试不向 USB 设备发送快门指令。
2. 真机开启 JPEG，插入有空间的卡，记下卡内张数、手机目录和机身原设置。用不同构图逐档试拍，每档一次常规曝光。核对卡内新增文件、手机新图和取景恢复。富士双存需在机身回放核对，按[拍后取景步骤](FUJIFILM_USB.md#拍完第一张后检查取景)再拍一张，确认画面和新图都已更新。机身支持 B 门时再逐档试短时 B 门。
3. 连拍期间、定时等待和解算时应禁止切换。切换后改变机身设置，检查应用能发现不一致并停止快门。正常断开再重连，检查机身报告值和当前档。换另一型号后不应套用上一台的选择。

### 设备统计与问题反馈

默认调试包不配置接收服务，不显示统计询问。构建调试包和测试包时加上 `-PfeedbackOrigin=https://feedback.invalid` 可覆盖配置接收端的场景。`observationHome` 在跳过开源致谢后检查统计默认关闭，点「不开启」并验证选择已保存。`shortcuts` 只执行报告预览和分享拦截，不向线上服务提交数据。

`BugReportLogTest` 检查故障前后取样、字段过滤和大量正常事件后的故障标记。`CrashArchiveTest` 覆盖连续闪退、过期、损坏与回执匹配。`FeedbackClientTest` 使用本地替身检查 429 响应。`FeedbackUsageJournalTest` 验证跨重启与升级去重、跨午夜连接、重复回调和离线补传。`UsageSigningDeviceTest` 在 Android Keystore 中创建一次性测试密钥，验证公钥稳定、签名和删除后的拒签，不向服务器发送数据。

接收端先按 [反馈服务说明](../tools/feedback/README.md) 安装固定版本依赖。临时库测试覆盖签名与篡改、旧版隔离、重试幂等、按安装限额、并发写入和到期清理。联调时仅用隔离库和模拟设备，禁止向线上写入测试样本。

手工验证跨进程恢复时，只在专用测试模拟器中运行上述隔离调试包。启动应用后用 `adb -s <模拟器序列号> shell am crash com.beichen.guider` 触发系统测试异常。重新打开「问题反馈 → 反馈闪退」，填入测试描述并预览。检查「查看诊断日志」包含上次异常类型与事件，返回编辑关闭「附上诊断日志」后重新预览，确认不附上次记录。回到编辑页点「清除闪退记录」，再进页面检查提示已消失。无需提交。

### 主页壁纸

`shortcuts` 检查「跟随壁纸」与「锁定配色」的切换。`BeichenThemeTest` 检查相邻色相、灰度图、暗背景对比度和夜间红光优先级。`WallpaperStoreTest` 还会检查主色缓存、旧版设置迁移和缺图回退。更换内置 `observation_horizon.webp` 后，运行 `WallpaperStoreTest.builtInWallpaperHasMatchingStartupAccent`，按测试给出的色值同步 `WallpaperAccent.DEFAULT`。

`observationHome` 从工具中心进入「壁纸」，切换预览选项后直接返回，检查仍停留在工具中心。`WallpaperStoreTest` 使用隔离目录和偏好，检查大图缩放、EXIF 方向、损坏图片、覆盖保存、重启读取和恢复默认。启动时丢失或损坏的自选图片应回退到默认壁纸。`HomeRevealTest` 检查壁纸先于操作区显现、透明度单调递增且最终完整显示。

手工复测时，分别从「相册」和「文件」选择本机照片，确认取消选图保留当前预览。检查预览与实际主页的裁切，分别开关「同时用于工具中心」和夜间红光。退出重启后确认壁纸仍在，再点「恢复默认 → 应用壁纸」，确认相册原图未被更改。

`WallpaperStoreTest` 覆盖轮播取色、暂停后重启、重新开启、替换相册、损坏图片、取消导入和暂存丢失。`observationHome` 还检查没有照片时的提示和二级菜单返回。

手动复测时，使用「相册多选」和「文件多选」各选 2 至 20 张不同主色的照片。拖动预览后应用，分别检查 10、30、60 秒换图和渐变。确认「跟随壁纸」配色随图更新，夜视红光与手动配色不变。打开工具中心、进入工作区或切到后台应暂停。关闭后重启应保留当前图片和选图，重新开启应继续换图。恢复默认并应用后应清除轮播副本。

用无设备的测试机分别验证默认和自选壁纸。先停止应用进程，再从桌面点图标录屏。检查观星者、望远镜和三脚架画完后，地平线、月牙和星点才开始显现。Logo 淡出时壁纸渐显，壁纸完全显示后应短暂独占画面，随后文字和控件一起淡入上浮。Android 12 及以上检查系统启动页交接时没有重画或跳帧，Android 7–11 检查首帧后在屏幕中央描线。自选照片加载期间不应闪现默认星空。若触发开源致谢，跳过后应直接进入首页，再做一次普通冷启动。切到后台再回来时，不应重播启动动画。

验证天文黑夜时，给模拟器授予大致位置权限，提供一次手机定位后停止更新，进入星图停留超过 30 秒再返回。等待 15 秒定位超时，夜间时段应保持可见。结束进程，在原定位 30 分钟内重开应用，确认仍能显示时段。关掉系统定位，即使停留在首页也应变为 `--`，重新开启并提供新位置后应恢复。

### 手机照片目录槽位

普通 GUI 测试会检查「主相机 → 存储 → 保存目录」及「添加槽位」入口。要验证系统文件授权，请使用一次性模拟器，在系统文件选择器中把槽位 1、2 分别指向内部存储的空目录 `Pictures/OSGSlotTestA`、`Pictures/OSGSlotTestB`，再重启 App 确认选中状态。保持调试包和测试包已安装，单独运行以下用例。

```powershell
adb -s <模拟器序列号> shell am instrument -w -e slotCheck 1 -e class com.beichen.guider.storage.PhotoFolderDeviceTest com.beichen.guider.test/androidx.test.runner.AndroidJUnitRunner
```

用例会检查持久授权、同目录重复绑定、同名文件、写入中断、两目录切换、模拟索尼回传、UVC JPEG 和天文 FITS 的写入与读回。完成后恢复原选择并清理本次创建的测试文件。真机还应拔掉外置存储后尝试拍照，确认目录错误不会触发快门，再接回或切换至默认目录试拍。

增设槽位时先取消一次系统选择，再尝试选择已绑定的目录，确认槽位数量和当前目录都不变。接着用两个不同的空目录添加槽位 4、5，重启后移除 4，检查 5 仍为当前目录。再添加一次应复用编号 4。切回槽位 1，确认旧目录仍能读写。

### 天文相机真机复测

1. 分别测试先插相机再启动、启动后插入。确认每次连接只弹一次用途选择框。点「暂不连接」后等待 15 秒，确认不会重复弹窗。进入「工具中心 → 相机来源」可手动再选，重新插入也应再次询问。
2. 先选导星并授权，确认预览出帧。停止导星后从 USB 列表选择同一台作为主相机。测试拒绝授权和再次连接。QHY5 临时固件加载可能需要第二次 USB 授权，已选用途应保持不变。
3. 在主相机页预览并停止，再用短曝光拍 3 张。切到导星页后返回，检查进度和保存路径。用 FITS 查看器核对尺寸、曝光和增益。彩色机型在驱动报告阵列时检查 `BAYERPAT`，16 位文件检查 `BZERO=32768`。预览应不写文件。
4. 接入两台相机，按 USB 编号分别指定导星与拍摄。导星中尝试更换导星相机，应提示先停止。开始主相机连拍后停止或拔出主相机，确认导星继续出帧、锁星位置不被清空，已保存的文件可读。记录两台相机型号、手机、系统、Hub 供电和 USB 速率。
5. 在同一台天文相机上分别选 8 位和高位深，核对 SDK 回读、日志与界面。保证曝光、增益和 Bin 相同，验证两档不会套用彼此的暗场。采集暗场和导星时尝试切档，应被阻止。拍摄时用 FITS 查看器核对 `BITPIX` 与 `PIXFMT`，精度未知时应省略 `SRCBITS`。
6. 在「导星 ▾ → 导星设置 → 光学」开启自动曝光，先用固定增益和 1–5 秒范围，记录目标 SNR。核对 `auto_exposure`、`astro_settings` 和实际到帧间隔。普通波动须连续两帧同向才调节，已锁星出现连片削顶时应暂停修正并尝试缩短曝光。相机应答成功后仍需验证下一批画面确实改变。手动固定、抖动和丢星期间不应继续自动改曝光。
7. 主镜保持同一视场、曝光和增益，比较焦点附近及两侧各几帧的可用星数和 HFR。检查饱和星被剔除、空白画面不沿用上一帧读数。对照 FITS 时只取界面标注的中央区域。记录单色或 Bayer、原始位深和像素排列，避免将全幅统计和中央采样混用。

8. 遮光后在「暗场」选 0.5、1、2 秒，每档 3 张。第二档中途停止，检查首档可用、未完成档没有写入且恢复原曝光。补齐后设 1.5 秒，确认未误扣 2 秒暗场。启用暗场库和自动曝光，限 1–2 秒，检查只切到 1 或 2 秒，切换后第一张旧曝光未用于检星。
9. 导星稳定后分别用单反和天文主相机连拍 5 张亮场，每 2 张抖动。对照快门时间和导星记录，只应在第 2、4 张后移动，等稳定才开下一次快门。另测等待期间取消、停止导星及超时，不应继续出片或覆盖已保存文件。
10. 完全遮光后拍暗场。进入「冷热像素缺陷图」，改变冷热灵敏度，检查预览计数和位置。确认保存后重启，稳定标识的同相机应恢复匹配，无序列号设备重连后应失效。改变曝光和增益仍匹配，切换位深、分辨率、Bin 或设备档案后不混用。移动星点穿过已知坏点时核对质心和真实饱和状态。重新启用暗场库后验证不会再叠加缺陷图。

## 在 GitHub 里读一次结果

打开 [ci.yml](../.github/workflows/ci.yml)，从上往下看。

1. **on** 决定触发时机。PR 创建、更新或重新打开，以及推送到 `master` 或 `ci/**` 分支时运行快速检查。默认不安装模拟器镜像、不启动模拟器。重复推送会取消同一分支上同类事件的过时构建。
2. **jobs → verify** 在 Ubuntu 上检出代码，用 Python 自测报告解析器和发布判断逻辑，再准备 JDK、Gradle 缓存和 Android SDK。推送 `master` 时先执行 **Verify JVM tests**，通过后用该报告继续检查 Lint 与 Debug APK。两段耗时分开显示。其他分支和 PR 在一个步骤内完成相同检查。两组 JVM 单测均强制执行一次。
3. **steps** 中真正执行检查的是本地也能运行的 [verify.py](../tools/ci/verify.py)。看 PR 的 **Checks → Android verification**，点开第一个失败的步骤检查日志。CI 返回失败状态，是否禁止合并取决于仓库的分支规则。
4. **Actions → Android CI → 对应运行** 显示测试摘要。下载 **Artifacts** 里的 `verification-…`，解压后打开 `build/verify/<时间>/index.html`。报告保留 14 天。若在获取依赖、启动模拟器等前置步骤就失败，优先看步骤日志。
5. **Actions → Android CI → Run workflow** 默认运行 `quick --clean`。勾选“加测 Android 36 非界面设备用例”才会启动模拟器并运行 `device --clean`。它已包含快速检查，调用 AndroidJUnitRunner 时排除 GUI 包。GitHub 上没有首页检查和界面操作。报告里的“本模式不运行”表示该项不在本次范围内。

延伸阅读可参考 GitHub 的[工作流语法](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax)、[手动运行](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)和[构建产物说明](https://docs.github.com/en/actions/tutorials/store-and-share-data)。

## 如果检查变红

| 现象 | 排查入口 |
| --- | --- |
| 本机能编译，云端缺类或缺文件 | 在仓库根目录运行 `git status --short --untracked-files=all -- app simulator tools`，检查漏交的源码和文件名大小写 |
| App 或 Simulator 测试失败 | 查看失败类名和 `gradle.log`，用 `.\gradlew.bat :simulator:test --tests "*ObservatoryTest*"` 等命令单独复现 |
| Lint 新错误 | 打开 `lint.html`，按文件和行号修复。直接执行 `.\gradlew.bat :app:lintDebug` 可查看全部历史问题 |
| ARM64 缺库 | 检查 SDK 文件、CMake 输出和 APK 内的 `lib/arm64-v8a/`。文件存在和架构正确仅证明打包成功 |
| 模拟器启动超时 | 在 Actions 日志中向前查找首条 `FATAL`。若出现 `Not enough space to create userdata partition`，查看安装系统镜像后的磁盘余量。Android 36 镜像可能需要超过 7 GiB 的可用空间，启动限时 240 秒 |
| Android 测试中断或跳过 | 查 `android.log`。ASTAP 两个用例需要 ARM64 设备及 W08、D05 原版星库，缺少文件会单列为跳过 |
| 首页启动失败 | 查 `launch.log`。冷启动成功后查询失败会追加 `adb get-state`。若返回 `device`，排查应用及界面加载。若已离线或无法连接，先检查模拟器进程和图形配置 |
| GUI 失败 | 在报告中展开失败流程，按最后一次点击、截图、`gui-<名字>.log` 和 `.logcat.txt` 定位。若没有进入流程，检查 `gui-prepare.log`。恢复失败查 `gui-restore.log` |

仅手动勾选设备测试时，GitHub 托管的临时运行机会卸载项目未使用的 NDK 版本。装好系统镜像后若可用空间仍低于 9 GiB，才会清理该虚拟机预装的 .NET 和 GHCup。自托管机器和本地验证脚本都不会执行这一步。

手动设备测试使用 Android 36、Pixel 6、Google APIs、x86_64，Linux 模拟器使用 `-gpu swangle -feature -Vulkan`。Windows 模拟器可能将同一选项回退到 SwiftShader。若本机出现掉线，可在专用 AVD 启用硬件图形加速，或用 `-gpu host -feature -Vulkan` 启动。查看启动日志里的 `gles_mode_selected` 核对实际渲染器。详见 Android 的[模拟器图形加速说明](https://developer.android.com/studio/run/emulator-acceleration)和[图形故障排查](https://developer.android.com/studio/run/emulator-troubleshooting)。

Android CI 和 GitHub 签名构建通过 `-PciLintBaseline` 使用同一份 [Lint 基线](../app/lint-baseline.xml)。基线记录 5 条现存错误，涉及 ASTAP 对 Android 7 的兼容性和导航栏主题。发布构建仍执行 `lintVitalRelease`，新增的致命错误会阻止打包。可用 `.\gradlew.bat :app:assembleRelease -PciLintBaseline` 在本地复查，未配置签名时只生成未签名包。修复历史问题后应删除对应条目。不要为通过检查直接覆盖基线。详见 [Android Lint 文档](https://developer.android.com/studio/write/lint)。

## CI 与 CD 怎么分工

[ci.yml](../.github/workflows/ci.yml) 只读仓库，生成并检查 Debug 包，上传测试报告。它没有发布密钥，也不会推标签或创建 Release。测试报告中的哈希只对应当次构建。模拟器通过后，USB 断流、实体相机和整夜稳定性仍需单独验证。

[release.yml](../.github/workflows/release.yml) 负责构建候选包及发布。推送 `v*` 标签会触发发布，手动运行时两个发布选项默认关闭。需要直接交付本地已测 APK 时，请沿用手动上传路径，避免推送触发云端构建的标签。

### 测试版如何少等一次编译

一起推送 `master` 和测试标签时，CI 跑 Debug 单测，发布任务同时编译未签名的 Release 包。完成以下检查后，才将候选包作为本次运行的临时产物交给独立签名任务。标签单独推送也适用。

| 打包完成时的情况 | 发布任务的处理 |
| --- | --- |
| 测试版，主分支同一提交的单测步骤已通过 | [读取本仓库 CI 的运行记录](../tools/ci/release_gate.py)，在摘要给出原任务链接。后续 Debug Lint 和打包可以继续运行 |
| 已查到对应 CI 或单测失败、超时 | 停止发布，先修复问题或重跑 CI |
| 未查到结果、还没跑完、已取消或 GitHub 查询不可用 | 直接用候选包的构建类型补跑 App 和仿真单测，无需等待或反复查询 |
| 正式版，或出现 `app/src/release`、`app/src/testRelease` 专用代码 | 始终独立跑两组单测。可在本机用 `.\verify.ps1 jvm --variant Release` 复现正式包的测试 |

只接受 `ci.yml` 对 `master` 的 push、完全相同的提交和最近一次运行尝试里名为 **Verify JVM tests** 的成功步骤。PR、其他分支、手动 CI 和本地报告均无法让云端发布跳过单测。Release 构建始终执行 `lintVitalRelease`。

**单测复用只决定是否补测。** 独立的签名任务在接收未签名包后，仍要[确认主分支及完整 CI](../tools/ci/require_master.py)，包括 Lint 和 APK 检查。等待上限 15 分钟。检查失败时先修复问题，重跑对应的主分支 push CI，随后重试签名。若主分支已前进，请重新选择当前提交和新版本号。详见[发布权限与密钥](APP_UPDATES.md#发布触发与签名密钥)。

两个工作流共用[构建环境](../.github/actions/setup-android/action.yml)。只有 `master` 推送写入 Gradle 和原生工具缓存。NDK 和 CMake 按系统、架构和版本保存，未命中时由 SDK Manager 补装。Gradle 使用相同的缓存格式，能否复用具体编译任务由输入决定。参考 [GitHub 缓存作用域](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching#restrictions-for-accessing-a-cache) 和 [Gradle 缓存匹配规则](https://github.com/gradle/actions/blob/main/docs/setup-gradle.md#finding-a-matching-cache-entry)。

要演练发版，在 **Actions → Build & Release APK → Run workflow** 选择 `master`，填入测试版本名，保持 `publish_release`、`publish_cnb` 和 `stable_zero` 全部关闭。核对 **Check matching master JVM tests for beta** 和 **Test the built variant and simulator** 两步，再看 APK 校验与构建产物。演练会使用 Actions 运行序号，仅读取 CNB 清单，不创建标签、GitHub Release 或 CNB 版本。请勿将演练包分发给测试者。

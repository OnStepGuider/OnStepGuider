# 北辰导星（OnStep Guider for Android）

> **本源码包 = v5.9.16（versionCode 93，2026-12-11）**，对应已交付的「星图 GOTO 修复版」APK。
> 已剔除 `app/build/`、`.gradle/`、构建缓存和开发期一次性脚本；补齐了 Gradle Wrapper。
> **工程请解压到纯英文/数字路径**（AGP 在 Windows 上会拒绝含中文的路径，实测直接 BUILD FAILED）。
> 命令行编译：`./gradlew assembleDebug`（Windows 用 `gradlew.bat`），需 JDK 21、Android SDK 36、Gradle 8.13。
> 若 `services.gradle.org` 连不通，把 `gradle/wrapper/gradle-wrapper.properties` 里的
> `distributionUrl` 换成国内镜像，或直接用本机已装好的 Gradle 8.13 执行 `gradle assembleDebug`。
> 下方为工程早期（v1.2）的开发记录，版本与工具链信息以本段为准。

给 OnStep / OnStepX（MAXESP4 等）赤道仪用的安卓导星 App：

**UVC 摄像头取景 + 星点亚像素质心 + 脉冲导星闭环**，赤道仪侧支持 **WiFi / USB 串口 / 蓝牙 SPP / 蓝牙 BLE** 四种链路。

> 这是完整的 Android Studio 工程源码（Kotlin）。原生安卓的 USB 串口、蓝牙、UVC 摄像头都是系统级硬件接口，
> 只能在手机上跑，所以交付的是可编译工程本身，而不是一个能在这里点开就用的页面。

## 已经编译通过（2026-12-03）

`assembleDebug` **BUILD SUCCESSFUL**，产物 `app/build/outputs/apk/debug/app-debug.apk`（15.3 MB（v1.2），

arm64-v8a /armeabi-v7a /x86 /x86\_64 四套 `.so` 都在，debug 签名已用 `apksigner verify` 校验通过），可直接装到手机上跑。

本机实际用的工具链（不是猜的版本）：



| 项            | 值                                                                                                |
| ------------ | ------------------------------------------------------------------------------------------------ |
| JDK          | OpenJDK 21.0.2（`C:\Users\17278\jdk21`）。Studio 自带 JBR 是 25，Kotlin 2.0.21 的编译器解析不了 `25.0.4`，必须换 21 |
| Gradle       | 8.13（`C:\Users\17278\gradle-8.13`，从华为云镜像下的，`services.gradle.org` 在这台机器上连不通）                      |
| AGP / Kotlin | 8.13.0 / 2.0.21                                                                                  |
| SDK          | compileSdk 36、build-tools 36.0.0                                                                 |

编译中踩到并修掉的两个真实问题：



1. **JitPack 上 AUSBC 3.3.x 的&#x20;**`libnative`**&#x20;/&#x20;**`libuvc`**&#x20;没构建成功**（`libnative-3.3.3.aar` 直接 404）。

   **3.3.x 主库其实不可用**：`libausbc:3.3.3` 里引用 `com.jiangdg.usb.USBMonitor`，这个类只存在于 3.3.x 的 `libuvc` 里，而 `libuvc` 3.3.x 在 JitPack 全部 404；JitPack 上能拿到的 `libuvc:3.2.4` 包里放的是 `com.serenegiant.usb.*`，包名对不上。

真机 / 模拟器复现出来的崩溃栈就是 `NoClassDefFoundError: Lcom/jiangdg/usb/USBMonitor;`（`MultiCameraClient.<init>` ← `CameraFragment.registerMultiCamera`）。

**所以整套锁在 3.2.3**：`libausbc` + `libnative` + `libuvc` 全部 force 到 3.2.3，相机层按 3.2.x 的 API 重写过。

**附带第二个坑**：3.2.x 的 `USBMonitor.register()` 建 `PendingIntent` 时没带 `FLAG_IMMUTABLE`，`targetSdk ≥ 31` 会直接 `IllegalArgumentException` 崩在相机注册那一步。故 `targetSdk` 定 30（侧载安装不受影响，`compileSdk` 仍是 36）。

2. `libausbc` 会带出 `com.gyf.immersionbar:immersionbar:3.0.0`，随 jcenter 下架、mavenCentral 找不到 →

   `settings.gradle.kts` 加了阿里云公共仓库 `https://maven.aliyun.com/repository/public` 才解析得到。

本机重建命令（PowerShell）：



```
$env:JAVA_HOME="C:\Users\17278\jdk21"
cd C:\Users\17278\DoubaoWork\chats\2026-12-03\new-chat\OnStepGuider
C:\Users\17278\gradle-8.13\bin\gradle.bat assembleDebug
```



***

## 一、工程怎么跑起来

环境：Android Studio（自带 JDK 17）、Android SDK Platform 36、Gradle 8.13（工程里已写好 `gradle-wrapper.properties`，首次同步会自动下载）。



1. Android Studio → Open → 选这个 `OnStepGuider` 目录（**不要**打开它的上级目录）。

2. 首次同步会去 Maven Central 和 JitPack 拉依赖（UVC 引擎 AUSBC 在 JitPack，网络不通时挂代理）。

3. 手机开「USB 调试」连上，点 Run。

4. `local.properties` 里的 `sdk.dir` 已经按本机 SDK 路径写好，换电脑要改这一行。

### 如果卡在「Downloading gradle-8.13-bin.zip」

这台机器实测 `services.gradle.org` 连不上（HEAD 请求超时、`~/.gradle/wrapper/dists` 里留了个 0 字节的 `.part`），

所以首次同步很可能停在下载 Gradle 那一步。两条绕开的办法，任选其一：



* **指定本地 Gradle**：浏览器里手动下一个 `gradle-8.13-bin.zip`（官网或国内镜像都行），解压到例如 `C:\Gradle\gradle-8.13`，

  然后 Android Studio → Settings → Build, Execution, Deployment → Build Tools → Gradle →

  `Use Gradle from:` 选 **Specified location**，指到 `C:\Gradle\gradle-8.13`。

* **换个能下到的版本**：`gradle\wrapper\gradle-wrapper.properties` 里的 `distributionUrl` 换成你手上已有的版本

  （AGP 8.13 需要 Gradle ≥ 8.13；用更低的 Gradle 就把根 `build.gradle.kts` 里的 AGP 降到 8.7.3 / 8.9.2 这类匹配版本）。

依赖侧实测：`dl.google.com`（AGP）和 `jitpack.io`（AUSBC 3.3.3 的 pom）都能通，卡住的只有 Gradle 发行包本身。



```
app/src/main/java/com/beichen/guider/
├── link/        WiFi(TCP) / USB串口 / 蓝牙SPP / 蓝牙BLE 四套链路
├── onstep/      命令客户端 + 指令集常量与状态解析
├── guide/       星点检测、导星引擎（校准 + PID）、叠加层、误差曲线
├── camera/      UVC 相机 Fragment + 帧中转
├── ui/          主界面与连接页
└── util/        参数存储
```

依赖两件事：`usb-serial-for-android`（USB 串口）、`AUSBC`（UVC 取流，内含 libuvc 原生库）。



***

## 二、四种连接方式



| 方式     | 实现      | 默认参数                    | 说明                                               |
| ------ | ------- | ----------------------- | ------------------------------------------------ |
| WiFi   | TCP 直连  | `192.168.0.1:9999`      | 手机先连赤道仪的 WiFi 热点；STA 模式下连同一路由器                   |
| USB    | OTG 串口  | 9600, 8N1               | 支持 CH340 / CP210x / FTDI / CDC-ACM（ESP32 原生 USB） |
| 蓝牙 SPP | 经典蓝牙串口  | SPP UUID `00001101-…`   | HC-05/HC-06 需先在系统设置里配对                           |
| 蓝牙 BLE | GATT 透传 | 自动找 Nordic UART 或首个可写特征 | HM-10 /nRF/ ESP32 BLE 串口服务                       |

**端口和波特率不是我编的**：



* 命令口 9999 是 OnStep WiFi/Ethernet 侧的约定端口（另一路持久连接常用 9998）。

* USB 侧串口波特率取固件 `Config.h:23` 的 `SERIAL_A_BAUD_DEFAULT 9600`，界面上可改成 57600 / 115200 等，以你烧的固件为准。

* 蓝牙命令通道在固件里是 `CommandProcessor(9600,'T')`（`src/libApp/commands/ProcessCmds.cpp:77-79`），手机这端走 SPP 不需要关心这个波特率。

**注意一个硬限制**：手机通常只有一个 USB-C 口。**UVC 相机 + USB 串口同时接，必须用带供电的 OTG 分线器**；不想折腾就用 WiFi 或蓝牙控赤道仪、USB 口只留给相机。



***

## 三、指令对照表（全部对着你发的固件源码核过）



| 功能            | 指令                                    | 应答              | 源码位置                                                  |
| ------------- | ------------------------------------- | --------------- | ----------------------------------------------------- |
| 发脉冲导星         | `:MG<w/e/n/s><毫秒>#`                   | `1` / `0`       | `src/telescope/mount/guide/Guide.command.cpp:26-49`   |
| 静默脉冲导星        | `:Mg<方向><毫秒>#`                        | 无               | 同上（小写 g 不回应答）                                         |
| 连续按导星速率走      | `:Mw# :Me# :Mn# :Ms#`                 | 无               | `Guide.command.cpp:52-75`                             |
| 停单轴 / 全停      | `:Qw# :Qe# :Qn# :Qs#` / `:Q#`         | 无               | `Guide.command.cpp:87-106`                            |
| 设导星速率档        | `:Rn#`（0.25X / 0.5X / 1X / 2X / 4X …） | 无               | `Guide.command.cpp:160-189`                           |
| 读脉冲导星速率       | `:GX90#`                              | `n.nn`          | `Guide.command.cpp:16-21`                             |
| 跟踪开 / 关 / 恒星时 | `:Te#` / `:Td#` / `:TQ#`              | 无               | `Mount.command.cpp:385-402`                           |
| 读状态           | `:GU#`                                | 字母串             | `src/telescope/mount/status/Status.command.cpp:35-92` |
| 读赤经 / 赤纬      | `:GR#` / `:GD#`                       | `HH:MM:SS` 等    | `Mount.command.cpp:36-59`                             |
| 读子午线侧         | `:Gm#`                                | `E` / `W` / `N` | `Status.command.cpp:22-33`                            |

协议本身：命令和应答都以 `#` 收尾，状态类命令回 `1`/`0`（`src/libApp/commands/ProcessCmds.cpp:124-136`）。

`:GU#` 的字母含义也在源码里逐条标着：`n` 未跟踪、`N` 无 goto、`P` 已停泊、`G` 脉冲导星中、`E/K/A/L` 分别是 GEM / 叉臂 / 地平式 / ALTALT、`T/W/o` 是子午线东 / 西 / 无。



***

## 四、导星是怎么算的



1. **取帧**：AUSBC 打开 640×480 MJPEG 预览，同时开 `setRawPreviewData(true)` 拿 NV21 原始帧（Y 平面直接当灰度图，不靠截屏）。

2. **找星**：亮度直方图估背景中位数和噪声 σ（用 16%/84% 分位数的半宽，抗星点干扰），超过 `bg + 5σ` 的局部极大值当候选，再在 7×7 窗口里做 (亮度 - bg) 加权质心 → 亚像素精度。

3. **校准（强烈建议先做一次）**：

* 向西打 600ms 脉冲，量出星点位移 → `W 向量（px/ms）`；

* 向北打 600ms，量出 `N 向量`；

* 两条向量组成 2×2 矩阵求逆，之后任意像素误差都能直接解出 RA / Dec 各打多少毫秒。

* 这一步顺带把「相机装歪的角度」和「画面镜像方向」一起解掉，不用你手填正负号。

1. **闭环**：误差 → 目标毫秒（经校准矩阵）→ PID（Kp/Ki/Kd，可调）→ 死区判断 → 单次上限限幅 → `:MG<dir><ms>#`。

   Dec 换向时可加重空程补偿（设置项 `Dec 空程补偿`）。

2. **跟丢处理**：先在 45px 半径内找同一颗星，找不到就放宽到 120px 重新捕获，还不行就提示。

没有校准的兜底：按「导星速率 1X = 15″/s」和像元比例估 px/ms —— 能用，但方向符号是猜的，**建议校一次**。



***

## 五、界面



* 上半屏：UVC 实时画面 + 叠加层（中心十字、检出的星点绿圈、锁定的目标橙圈）

* 中间：RA/Dec、状态串（跟踪 / 转动 / 停泊 / 导星 / 子午线侧 / 错误码）、导星误差曲线（青 = RA，橙 = Dec）

* 按钮：开始导星 / 校准 / 跟踪开关 / 参数

* 手动微调：N/S/E/W 按住走、松手停（连续移动命令没有应答，必须显式 `:Qx#`，源码里就是这么设计的），中间 STOP 发 `:Q#`

* 参数页：像元比例、帧间隔、Kp/Ki/Kd、死区、脉冲上限、静置时间、导星档位、Dec 空程



***

## 六、已知限制（说清楚，别踩坑）



1. **这份代码没在这台机器上编译过**：本机没有 Gradle 命令行，而且 `services.gradle.org` 拉不动发行包（见第一节的办法）。所有依赖版本、AUSBC 接口签名、`usb-serial-for-android` API 都是按官方仓库当前实现核对的，但首次同步仍可能因为网络或 AGP 版本要求需要你在 Android Studio 里点一下「Upgrade AGP」。真报错了把错误贴我，我按报错改。

2. **UVC 相机能否识别取决于手机 OTG 供电**。很多手机的 USB 口带不动摄像头，需要外部供电 HUB；AUSBC 打不开时先看 `FrameHub.lastError`（界面上会打日志）。

3. **赤道仪必须先在跟踪状态**（`:Te#` 或按 `:TQ#`），否则校准量出来的位移全是漂移，校准会判「位移太小 / 共线」。

4. 星点检测只认点状星：**热噪点、卫星轨迹、双星靠太近**都会干扰；建议把增益压住、曝光别过曝。

5. 目前没有实现：dither、多星平均、PEC 联动、自动找星（Goto）、赤道仪时间 / 坐标设置。要加可以在这个工程上长。

6. BLE 单包按 20 字节切片发送，如果你的模块 MTU 更大也不影响正确性，只是稍慢。



***

## 七、换个赤道仪 / 改协议

所有指令串集中在 `onstep/OnStepCmd.kt`，改协议只动这一个文件；

链路在 `link/` 下各自独立，加「串口转 WiFi 盒子」之类只多写一个 `OnStepLink` 实现。

导星的数学在 `guide/GuideEngine.kt`，`errorToPulse()` 就是像素→毫秒的全部换算。

***

## 八、v1.2 新增：赤道仪控制中心（官方 App 的功能并进来）

主界面右上角多了「控制」按钮，进入 `ui/MountControlActivity`，5 个页签。
它不另开一套连接，而是直接用主界面当前那条链路（WiFi / USB / 蓝牙 SPP / 蓝牙 BLE 任选其一连上即可），
两页不会同时打串口：主界面在 `onResume` 才抢回日志回调，轮询只在 `RESUMED` 状态跑。

| 页签        | 做什么                        | 指令（固件源码位置）                                                                            |
| --------- | -------------------------- | ------------------------------------------------------------------------------------- |
| 初始化/停靠    | 手机时间对时、N 星对齐、Home/停泊、十字线、蜂鸣器、中天翻转 | `:SL` `:SC` `:SG`（Site.command.cpp:139-193）、`:A[n]` `:A+` `:AW` `:A?`（Goto.command.cpp:21-83）、`:hC` `:hF` `:hP` `:hR` `:hQ`（Home/Park）、`:B+` `:B-`、`:SX97,0\|1`、`:SX98,0\|1`、`:SX95,0\|1`、`:MN` |
| 跟踪        | 开关、恒星时/月亮/太阳/King、补偿模型、±0.02Hz 微调 | `:Te` `:Td`、`:TQ` `:TL` `:TS` `:TK`、`:To` `:Tr` `:Tn` `:T2` `:T1`、`:T+` `:T-` `:TR`（Mount.command.cpp:383-436） |
| 手控/对焦     | 3×3 手控（按住走松手停）、Sync、旋转器、对焦器 | `:Mn` `:Ms` `:Me` `:Mw` / `:Qn`（Guide.command.cpp:52-106）、`:CM`、`:r>` `:r<` `:rQ` `:rZ` `:rC` `:rG` `:r[n]`、`:F+` `:F-` `:FQ` `:FG` `:FS[n]` `:F[n]` |
| 坐标输入      | B1900/B1950/J2000/JNow 四种历元 + Goto / Sync | `:Sr` `:Sd` `:MS` `:CM`（Goto.command.cpp:328,352-379），时间戳按 IAU1976 岁差换到 JNow 再下发（`onstep/Epoch.kt`） |
| 设置        | 4 个站点、Goto 速度 5 档、限位、空程、保持亮屏/锁竖屏 | `:W0..3` `:St` `:Sg` `:Sv` `:SM..:SP`、`:SX93,n`（Goto.command.cpp:505-522）、`:Gh` `:Go` `:GXE9` `:GXEA` 与 `:Sh` `:So` `:SXE9` `:SXEA`（Limits.command.cpp:17-101）、`:$BR[n]` `:$BD[n]`（Mount.command.cpp:451-490） |

几个坑（都已处理）：

- 中文说明里带 `:` 开头的指令要写 `\$BR`，否则 Kotlin 把 `$BR` 当变量插值，编译直接报 `Unresolved reference 'BR'`。
- 页面控件工厂 `line()` 自己会 `addView`，外面再 `addView` 一次就是运行期的
  `IllegalStateException: The specified child already has a parent`——v1.2 第一版就是点「手控/对焦」页签即崩，已剔除 6 处重复添加。
- `:MS#` 返回 `0` 才是 Goto 成功（1 表示还在动），所以日志里显示原始返回值，别当错误码看。

模拟器实测（AVD `Medium_Phone_API_37.0`，API 37）：主界面 →「控制」→ 五个页签来回切换，logcat 无 FATAL。
真机才有意义的部分仍未验证：UVC 实际取流、四种链路真实连通、脉冲导星闭环精度。
***

## 九、v1.3：界面适配小屏 + 导星改成物理换算

按真机反馈改的三处：

1. **顶栏不再被遮挡**：标题、状态、按钮原本挤在一行，连上赤道仪后状态文字（"蓝牙SPP 配对 LX200 88:57:21:23..."）一长就把「控制」按钮顶出屏幕。现在拆成两行：第一行 = 标题（weight=1，超长自动省略）+「控制」+「连接」；第二行 = 链路状态单独一条，`ellipsize=middle`，点一下弹框看全文和校准信息。
2. **底部不再被切掉**：整个首页改成 `NestedScrollView`，相机取景固定 250dp 高，状态卡 / 按钮 / 方向键盘 / 日志全部按内容高度排，短屏（720×1280 实测）也能滑到底；方向键从"按 weight 分配剩余空间"改成固定 46dp 行高，不会再被压成一条缝。
3. **导星换算走物理量**：参数页删掉「像元比例（角秒/像素）」这种要自己算的输入，改成填三个真参数——

   | 输入 | 含义 | 默认 |
   | --- | --- | --- |
   | 导星镜焦距（mm） | 光学焦距 | 200 |
   | 像元尺寸（µm） | CMOS 单像素物理尺寸，ASI120=3.75、ASI290=2.9、ASI174=5.86 | 3.75 |
   | Binning | 1 / 2 / 4，等效像元翻倍 | 1 |

   换算链：`像元比例(″/px) = 206.265 × 像元(µm) × bin ÷ 焦距(mm)` →
   `星点偏差(px) × 像元比例 = 偏差角秒` → `偏差角秒 ÷ 当前档位角秒/毫秒 = 该打多少毫秒` →
   `:MGd[n]#` 脉冲。档位角秒/毫秒 = 15.041″/s × 档位倍率（0=0.25X … 2=1X）÷ 1000。

   默认设置下（200mm / 3.75µm / bin1）比例 3.87″/px，档位 2（1X）时 0.015″/ms，1 像素偏差约打 258ms。
   首页状态卡实时显示「比例 + 本帧误差（角秒）+ 本次发出的 W/N 脉冲毫秒」。

   校准仍然保留，但角色变了：它只用来修正相机装歪的角度（2×2 矩阵旋转）和实测增益（理论/实测之比，限幅 0.5–2），
   量程以焦距/像元算出来的物理值为准。所以**不校准也能直接导星**，校准只让方向更准。
   校准结束会打印「理论 X.Xpx vs 实测 W/N」，偏差超过 30% 会提示核对固件导星档位（`:Rn#`）和焦距/像元是否填错。

参数页里的死区也改成按**角秒**录入（内部再除回像素），不同焦距下同一个"0.5″"才有意义；
数值显示顺手修了 Float 存储导致的 `0.4499999988079071` 这种尾巴。
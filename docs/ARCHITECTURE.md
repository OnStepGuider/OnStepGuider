# 技术架构、驱动约束与指令速查

本文档面向开发者，集中记录「地平线上（OnStepGuider）」的模块结构、原生层构建、UVC / FReLIT / ASTAP 等底层实现细节，以及常用 OnStep LX200 指令速查。

---

## 一、工程模块与原生层

### Kotlin 源码结构

```text
app/src/main/java/com/beichen/guider/
├── camera/    # ZWO / Player One / ToupTek / QHY5-II / UVC / Camera2 驱动、FrameHub 帧分发与降噪
├── guide/     # 星点检测（对齐 PHD2）、多星追踪、PHD2 导星算法、16 位天文相机导星及暗场、导星助手与 GuideServer
├── dslr/      # 尼康 D5100 FReLIT RAW14 桥接、去马赛克/自动色阶与 16 位 FITS 输出
├── link/      # Wi-Fi TCP / USB 串口 / 蓝牙 SPP / BLE，尼康 PTP、佳能 EOS、富士 USB 联机拍摄与索尼 PC Remote
├── onstep/    # OnStep LX200 协议指令集、历元岁差转换（Epoch）与客户端封装
├── polar/     # 三点极轴（TPPA）工作流、内置星表盲解与 ASTAP 调用封装
├── sim/       # 离线双镜观测仿真核心（被 :simulator JVM 模块直接复用）
├── sky/       # 离线星图 WebView 桥接、天体计算、目标搜索与 GOTO 自动解析居中
├── ui/        # 单窗口主舞台（MainActivity）、四大工作台 Fragment 与 Compose 组件/主题
├── update/    # CNB 清单拉取、APK 签名与 SHA-256 校验、跨渠道更新策略
├── util/      # 参数持久化、设备档案与横竖屏适配
└── demo/      # 无设备演示星场与测试辅助
```

### 原生库与打包约束（`app/build.gradle.kts`）

- **ABI 限定**：仅编译并打包 `arm64-v8a`（与 ZWO ASI SDK 保持一致，避免 x86/x86_64 导致包体膨胀），CMake 使用 `-DANDROID_STL=c++_static`。
- **原生 JNI 源码（`app/src/main/cpp/`）**：
  - `toupcam_guide_jni.cpp` + `toupcam.h`：ToupTek 图谱相机官方 `libtoupcam.so` 的轻量 C++ JNI 桥接（支持位深回读、高位深采集与自动黑电平关闭）。
  - `frelit/`：尼康 D5100 原生 14 位驱动 `libfrelit_d5100.so`。
- **打包特殊项**：
  - `jniLibs.useLegacyPackaging = true`：压缩打包 `.so`（显著减小含 `libtoupcam.so` 后的 APK 体积，并兼容 `targetSdk = 30`）。
  - `keepDebugSymbols` 保留 `libusb-1.0.so`（ZWO 依赖，避免 strip 破坏符号）和 `libastap_cli.so`（按 Android 原生库规则打包的独立 PIE 可执行程序）。
  - Player One 官方 AAR 使用独立 SONAME `libusb-1.0-po.so`，避免与 ZWO 冲突。
  - `androidResources.noCompress` 包含 `wasm`、`js`、`css`、`html`、`json`、`dat`、`eph`、`utf8`、`txt`、`ttf`，确保 Stellarium Web Engine 的 WASM 与星表流式读取稳定。

---

### 天文相机位深与数据流

- `AstroDepth.kt` 将用户策略、型号能力、当前输出和样本排列分开。旧导星设置 12 迁移为高位深，显式设置的 8 保持不变。新安装使用自动，导星以每帧双字节数据量除以曝光时间估算带宽，预算为 24 MB/s。该预算是保守估计，不代表实测 USB 速度。主相机自动优先宽帧。仅在启动采集时决定格式。
- 图谱回读像素格式、RAW 格式、位深开关和补零方向。RAW 导星要求能确定精度和排列，否则单色使用 Grey16 或 Grey8，彩色使用灰度预览通道。ZWO 回读 ROI，Player One 回读格式、尺寸和 Bin。两者单独报告 RAW16 时，记录每像素两字节，保留精度未知状态。已适配 QHY5 协议固定 8 位。
- `DepthSession` 只抽样最初三帧。低位分布只用于提示，推测值不参与像素移位、暗场匹配或 FITS 元数据。已知右对齐样本左移到 16 位，已左对齐或未确认排列的宽帧保持原数值。8 位输入左移 8 位。星点检测、质心、SNR、HFD 和暗场读取无符号 16 位值，屏幕使用独立 8 位预览。
- 「导星 ▾ → 导星设置 → 选星」通过 [StarSaturation](../app/src/main/java/com/beichen/guider/guide/StarSaturation.kt) 配置导星检星器。饱和阈值输入 0 恢复自动（8 位 250，宽帧 64000），手动取 2–100 的整数百分比，按采集位深向上取整。自动选星优先使用低于亮度上限（默认 90%）的星，缺少此类目标时仍排除饱和星。顶部削平检测默认开启，RAW8 沿用 8 位判据。关闭此项仍检查亮度。独立解算和观测仿真沿用默认值。
- 星空图像合并时保留各格峰值，扣暗场时复用原始采样，UVC 使用多帧平均后、空间滤波前的读数。检星时按星核位置回查，质心仍使用校正后的像素。HUD 与星点侦测显示本帧实际匹配主星的原始 ADU 和满量程占比。已锁定的星短暂过曝时保持跟踪，丢星后等待未饱和星回到搜索范围。回归用例见 [GuideSaturationTest](../app/src/test/java/com/beichen/guider/guide/GuideSaturationTest.kt) 和 [GuideReselectTest](../app/src/test/java/com/beichen/guider/guide/GuideReselectTest.kt)。
- 暗场键包含相机来源、输出格式、已知位深、排列、Bin、尺寸、曝光、增益和设备档案。缺少序列号或采集精度未知时，仅在本次连接复用。旧版未标记格式的暗场需要重拍。
- 主相机通过独立的 `AstroPhotoInbox` 保存原始像素。FITS 的 `BITPIX` 表示文件容器，`PIXFMT` 表示输出格式，`SRCBITS` 和 `BITALIGN` 仅在已知时写入。预览拉伸和导星归一化不会写入照片。

## 二、UVC 导星引擎与依赖约束

普通 OTG / UVC 导星相机通过「一键连接相机」优先走系统 Camera2 外部相机通道；当系统未注册为外部相机时，降级到 USB 授权 + `UvcFragment`（基于 libuvc）。

### 为什么锁定 `AUSBC 3.2.3` 与 `targetSdk = 30`
- `AUSBC 3.2.3`（`libausbc` / `libuvc` / `libnative`）在 `app/build.gradle.kts` 中通过 `resolutionStrategy.force` 强制同步锁定，避免 JitPack 上 `3.3.x` 原生模块缺失（404）。
- `libausbc 3.2.3` 的 POM 将 `libuvc` 标为 runtime 依赖，因此在 `dependencies` 中显式声明 `libuvc:3.2.3` 以保证编译期直接调用 `USBMonitor` 与 `UVCCamera`。
- `AUSBC 3.2.x` 内部 `USBMonitor` 构造 `PendingIntent` 未附带 `FLAG_IMMUTABLE`，因此 `targetSdk` 必须保持为 **`30`**，确保 Android 12+ 侧载安装后正常注册 UVC 相机。

### 线程模型、预览面与自愈机制
- **串行引擎**：`UvcFragment` 直接驱动 libuvc 的 `USBMonitor` + `UVCCamera`，所有 native 开关、切换分辨率与切换传输格式均串行在一条专用线程执行，替代 AUSBC `CameraClient` 的异步 close/open 模型，消除连接与切档闪退。
- **预览面与生命周期**：固定使用 `SurfaceView`（surface 销毁前同步停流，避免 native 持有失效窗口）；主界面切页与旋屏期间原地保活，不重复重建 `UvcFragment`。
- **尺寸探测与过滤**：调用 `getSupportedSizeList()` 前先调用 `getSupportedSize()` 获取描述符尺寸表；因 libuvc 3.2.3 预览复制限制，自动过滤**高度非 8 的倍数**或**宽度为奇数**的档位。
- **默认分辨率与回退**：默认优先尝试 `1920×1080`，相机不支持或当前格式下不支持已保存分辨率时自动回退「自动（≤640×480）」。
- **切档验证与崩溃避坑**：切换分辨率或传输格式（自动 / MJPEG / YUYV）时，在同一 USB 授权下串行释放旧预览并新建原生相机实例，**连续收到 3 帧完整画面后才保存设置**；6 秒内未通过验证自动恢复原设置（首次连接退回自动档）。若预览启动期间进程异常退出，重连时按 USB VID/PID 避开未完成档位并保存恢复成功的档位。

---

## 三、尼康 D5100 FReLIT 原生驱动构建

本项目融合了 [Cubeastron/FReLIT-D5100-Main](https://github.com/Cubeastron/FReLIT-D5100-Main) v1.3.0 的 Android OTG 驱动（底层协议基于 [Narrowcat/FReLIT-CMOS](https://github.com/Narrowcat/FReLIT-CMOS)，许可 **PolyForm Noncommercial 1.0.0**，仅限非商业用途；声明见 [THIRD_PARTY_FRELIT.txt](../app/src/main/assets/licenses/THIRD_PARTY_FRELIT.txt)）。

- **上游源码归档**：位于 `third_party/frelit/`。
- **代码生成**：`tools/gen_frelit_native.py` 按上游 `android/build.py` 的同一套变换生成 `app/src/main/cpp/frelit/`（Rust 像素/快门函数逐行移植为 C++ `frelit_pixels.cpp` 并保留原始测试向量语义）。
- **编译产物**：由 CMake 编译为 `libfrelit_d5100.so`（`arm64-v8a`）。
- **运行时行为**：仅匹配尼康 D5100（`VID 04B0 / PID 0429`，机身固件 `v1.01b`），在相机 RAM 内运行 1792 字节 FR80 负载（SHA-256 / CRC32 与上游一致），输出 `4928×3264 RGGB14`（小端 16 位右对齐，32,169,984 字节/帧）。所有 USB 调用在单一后台线程串行执行，空闲每 4 秒心跳；断开时执行 `CMD_CLEANUP` 恢复机身状态。

- `FrelitD5100Camera` 在串行工作线程内复用一个全幅缓冲区。主相机先用本次 RAW 生成预览，再保存 FITS 和 JPEG。相机通信失败关闭会话，手机写入失败保留连接。若驱动打开失败，界面显示原因，手动选择「普通 PTP」并重连才切换驱动。
- `FrelitPolarSession` 复用主相机连接，三点极轴和 GOTO 居中先停预览再单独曝光。每次请求独立取消，过期会话和取消的曝光不能参与解析。将 4×4 像素求和归一到 16 位，按分位数生成解析用的 8 位图。解析时 `pixelScaleFactor = 4`、传感器 Bin 为 1，避免重复缩放。
- `FrelitTransferTest` 以全幅合成数据代替相机输出，用 `verify.ps1 device` 检查预览、文件写入、原始像素、曝光取消与断开。实机验收还需核对 M 档及固件匹配、USB 传输、连续曝光和断开后机身恢复。

---

## 四、离线星图与 ASTAP 设备测试

### Stellarium Web Engine
离线星图基于 [Stellarium Web Engine](https://github.com/Stellarium/stellarium-web-engine)（**AGPL-3.0**）。常规 Android 构建直接打包仓库内已生成的 JS 和 WASM；如需修改星图原生标签避让排版并重新编译，请见 [tools/stellarium/README.md](../tools/stellarium/README.md)。

### ASTAP 设备测试（`AstapDeviceTest`）
APK 内含官方 ASTAP Android CLI（MPL-2.0，源码见 [han-k59/astap](https://github.com/han-k59/astap)）。
在真机或 ARM64 调试环境中执行 ASTAP 集成测试：
1. 在调试应用的 `cache` 目录下放置官方 W08 和 D05 原始 ZIP 压缩包，分别命名为 `astap-test.zip` 与 `astap-d05.zip`。
2. 运行 `:app:connectedDebugAndroidTest`（未提供对应压缩包时该测试项自动跳过）。
3. 测试会基于内置亮星表生成两组已知中心的合成图像，验证 ZIP 安装校验、首点全天盲解、附近解析与 WCS 投影方向。

---

## 五、常用 OnStep LX200 指令速查

| 功能 | 指令 | 说明 |
| --- | --- | --- |
| 脉冲导星 | `:MG<w/e/n/s><ms>#` | 返回 `1`/`0`；静默版为 `:Mg<dir><ms>#`（纯写出不等待应答） |
| 方向点动 / 急停 | `:Mw# :Me# :Mn# :Ms#` / `:Q#` | 单轴停止为 `:Qw#` `:Qe#` `:Qn#` `:Qs#` |
| 导星速率档 | `:Rn#` / `:GX90#` | 设置速率档位 / 查询当前脉冲导星速率 |
| 跟踪控制 | `:Te#` / `:Td#` / `:TQ#` | 开跟踪 / 关跟踪 / 恒星时速率 |
| 状态与坐标 | `:GU#` / `:GR#` / `:GD#` | 查状态标志串、当前 RA / Dec |
| 转动状态 | `:D#` | OnStep / OnStepX 转动中返回 `0x7F 0x23`，结束时仅回 `0x23`（`#`）。仅此查询保留空帧，超时仍为未知。星图自动居中还会复核完整的 `:GU#` 和两轴坐标，连续两次静止、消振后再确认才拍照。 |
| Goto / Sync | `:Sr...#` `:Sd...#` `:MS#` / `:CM#` | 设置目标坐标并指向 / 同步 |

---

## 六、相关技术文档

- [CONTRIBUTING.md](../CONTRIBUTING.md)：开发环境、架构红线与 PR 规范
- [CI.md](CI.md)：统一验证脚本、11 条本地 GUI 自动化流程与 GitHub Actions 说明
- [GUIDING_ASSISTANT.md](GUIDING_ASSISTANT.md)：导星助手 PHD2 数值对照与后台极轴监测
- [APP_UPDATES.md](APP_UPDATES.md)：应用内更新校验、CNB 镜像分发与首发迁移
- [simulator/README.md](../simulator/README.md)：离线双镜观测仿真模型与桌面回归工具

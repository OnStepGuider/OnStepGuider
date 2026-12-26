# 地平线上 · 离线观测仿真

用一台虚拟赤道仪同时驱动主镜和导星镜，生成可用于检星、导星和解算测试的灰度照片。手机、电脑窗口和批处理共用 Kotlin 成像与运动模型。仿真保留独立时钟，不读写真实设备、手控或实机导星帧，也不会改变原来的演示模式。

## 快速开始

- **Android** 进入「工具中心 → 观测仿真」。首帧自动曝光。点「环境与设备」（窄屏为「设置」）切换目标和场景。点「应用并重置」后从初始时间重跑。预览圈标示锁定星。暂停后可导出当前快照 ZIP，在设置页也可单独保存或导入 `.properties` 文件。
- **桌面窗口** 解压整个分发包，安装 Java 17 或更新版本。Windows 双击根目录的 `gui.bat`，或执行 `.\bin\simulator.bat --gui`。Linux、macOS 使用 `./bin/simulator --gui`。左侧修改参数后点「单帧」或「连续运行」。选目标会同步修改赤经、赤纬和 UTC。想比较自选时间，请先选目标再改时间。
- **无界面** 在解压后的目录中运行下方命令。无须 Android SDK、相机、串口、网络或显示器。命令会写入新目录或空目录，避免覆盖原有记录。参数错误返回非零退出码。失星或丢帧是有效观测结果，自动化测试应检查 CSV。

```powershell
.\bin\simulator.bat --help
.\bin\simulator.bat --list
.\bin\simulator.bat --frames 20 --out runs\guided
.\bin\simulator.bat --config examples\unguided.properties --frames 20 --out runs\unguided
.\bin\simulator.bat --config examples\full-moon.properties --frames 4 --images all --out runs\moon
.\bin\simulator.bat --preset M31 --set sky=18 --set guide.angle=60 --seed 42 --frames 5 --out runs\m31
.\bin\simulator.bat --config runs\m31\scenario.properties --frames 5 --out runs\replay
.\bin\simulator.bat replay C:\logs\OnStepGuider.zip
```

用 `replay` 对[开发者模式](../docs/DEVELOPER_MODE.md)导出的导星帧重跑全图检星，追加 `--raw` 可对照扣暗场、空间滤波前的亮度。仅读取本地 ZIP，不连接设备。

每个 `--frames` 单位对应一次主镜曝光。省略时运行一帧。默认主镜 6 秒，导星镜 1.5 秒，20 帧主镜共推进 120 秒和 80 次导星。运行速度取决于计算耗时。两个快门各自按曝光时间连续工作，导星曝光可跨越多个主镜帧。主镜本次曝光期间没有新的导星读数时显示「曝光中」。

`--images last` 默认仅保存末帧照片，`all` 保存每次曝光，`none` 只写配置与 CSV。命令行从左向右应用 `--preset`、`--config`、`--set`、`--seed`，后面的同名值覆盖前面的值。配置为 UTF-8 文本，每行一个 `key=value`。用 `--list` 查看所有默认值。复现手机第 N 帧时，从快照解压 `scenario.properties`，指定 `--frames N`。导星包含历史状态，单独修改时间无法重建此前发出的脉冲。

## 对照场景

| examples 中的文件 | 主要变化 | 建议检查 |
| --- | --- | --- |
| dark.properties | 暗夜、关闭月光 | 作为背景基准 |
| city.properties | 天顶从 21.5 变成 16.5 mag/arcsec² | 同一指向的天空背景电子数约为暗夜的 100 倍 |
| full-moon.properties | 满月，高度 55°，角距 12° | 与暗夜比较背景和弱星信噪比 |
| unguided.properties | 仅恒星时跟踪，关闭修正 | 与默认闭环的 RMS、失星数和主镜拖线对比 |
| trails.properties | 同时关闭跟踪、导星 | 检查主镜星点拖线 |
| drops.properties | 每 5 次导星曝光丢失 1 次 | 第 5、10、15… 条应为 DROPPED，修正脉冲为零 |

对照时固定目标、UTC、设备和种子。可用下列命令读出两次运行的末帧。检查 RMS 时同时核对失星数，避免把采样不足当作精度升高。

```powershell
Import-Csv runs\guided\main.csv | Select-Object -Last 1 guide_rms_arcsec,trail_rms_arcsec,misses
Import-Csv runs\unguided\main.csv | Select-Object -Last 1 guide_rms_arcsec,trail_rms_arcsec,misses
```

## 参数和记录

| 组 | 键名与单位 |
| --- | --- |
| 指向 | `ra`、`dec` 为 J2000 度数，`latitude` 北正、`longitude` 东正，`utc` 如 `2025-12-20T13:00:00Z`。支持 M45、M42、M31、M13 预设，任意坐标可手填。 |
| 夜空 | `sky` 为无月天顶面亮度，数值越小越亮。暗夜、郊区、城区、市中心分别取 21.5、20、18、16.5。连同 `seeing` 视宁度角秒、`extinction` 消光系数和 `faint` 统计暗星开关一起保存。 |
| 月光 | `moon=auto` 使用时间和站点估算。手动用 `moon=manual`，设置 `illumination` 百分比、`moonAlt` 高度和 `moonDistance` 与目标的角距（度）。手动参数独立，可构造极端情形。月高不大于零、照亮比例为零或 `moon=off` 均无月光增量。 |
| 赤道仪 | `tracking`、`guiding` 可分别设为 true 或 false。`pe` 为赤经周期误差振幅角秒，`period` 为周期秒，`drift` 为赤经角秒/分钟，`altError` 和 `azError` 为极轴偏差角分，`backlash` 为赤纬回差角秒，`guideRate` 为恒星时倍数，`dropEvery` 为模拟导星丢帧间隔，0 表示关闭。 |
| 两镜 | 加 `main.` 或 `guide.` 前缀。焦距 `focal` 和口径 `aperture` 用毫米，`pixel` 用微米，`width`、`height` 用像素，`seconds` 为秒，`angle` 为旋转度数，`noise` 和 `well` 用电子数，`focus` 为离焦高斯 σ 像素。无前缀的 `offsetE`、`offsetN` 是导星镜相对于主镜的东、北偏心角分。 |

- `main.csv` 每次主镜曝光一行。时间按结束时刻记录，天光取曝光中点。`sky_e_px` 是画面中心期望天空电子数，`stars` 为实际检星数（最多 100），`axis_e_arcsec`、`axis_n_arcsec` 是曝光期间平均指向相对于初始指向的真值。`trail_rms_arcsec` 表示曝光内轨迹相对于其均值的二维均方根，反映运动导致的拖线。
- `guide.csv` 每次导星曝光一行。包含状态、质心、SNR、HFD、相对锁定点的实测位移、两轴脉冲毫秒和带偏心的指向真值。东和北为正。`MONITOR` 表示只测量，`LOST` 为检星或跟踪失败，`DROPPED` 表示未收到图像。缺失数据留空，绝不填入旧帧。
- `guide_rms_arcsec` 是自开始以来有效读数相对于初始锁定点的二维 RMS，`misses` 为累计失星和丢帧总数。导星修正只使用测到的星点，仿真真值仅用于记录和校验。
- FITS 为单色 16 位，采用 BZERO=32768，偏置 512 ADU。PNG 和界面使用相同的固定反双曲正弦拉伸。检星另取线性增益后的 8 位帧。手机快照收录本次主镜曝光、期间的导星记录及最后一张有效对应画面。末次丢帧或仍在曝光时省略导星图像。

## 模型依据及边界

1. `SkySurvey` 读取 App 的 Stellarium EPHE 恒星和深空天体瓦片，配合 `catalog/stars_compact.csv` 补充 7 等以后的星。按天球切平面投影。星系、星云和球状星团用星等、长短轴和位置角近似亮度轮廓。统计暗星由天区、银纬和种子生成，跨镜头共享位置。检验真实星表匹配时可设 `faint=false`。模拟图不包含真实星云纹理。
2. `NightSky` 使用项目的站点和时角变换。日月位置使用[低精度轨道近似](https://stjarnhimlen.se/comp/ppcomp.html)，考虑月球视差。夜空背景参考 [Krisciunas 与 Schaefer 的月光散射模型](https://iopscience.iop.org/article/10.1086/132921/pdf)和 [ING 技术说明](https://www.ing.iac.es/astronomy/observing/manuals/ps/tech_notes/tn127.pdf#page=12)。在通量域叠加背景，按视场插值。手动月亮假设在目标以东，角距小于 1° 按 1° 限幅。模拟散射光，不画月面。晨昏和白天仅有近似增亮。目标在地平线下时不会生成星点。
3. `EquatorialMount` 以偏离天极的转轴计算跟踪误差，叠加正弦蜗杆误差、漂移、导星脉冲和赤纬反转回差。`VirtualCamera` 按曝光时间积分轨迹，近似口径通量、消光、视宁度、衍射、离焦、渐晕、光子噪声、暗电流、读噪和饱和。零等星通量和整体效率为通用假设。亮度、噪声和跟踪结果仅用于相对比较，不能代替相机标定和实机测试。
4. `Observatory` 直接使用 App 的 `StarDetector` 和 `HysteresisAlgorithm`，从已知相机角度和像元比例换算导星修正。没有模拟全套 GuideEngine、USB/PTP、固件通信、机械限位或实机导星校准。丢帧是受控的输入缺失。该模型面向小视场和短时段，忽略视场旋转、镜筒差异挠曲与复杂天气。每台相机对角视场不超过 24°，主镜一次曝光最多覆盖 300 次导星周期。高分辨率与长曝光会增加耗时。

## 从源码构建与测试

使用项目现有 Android 构建环境和 JDK 17，在仓库根目录执行以下命令。Windows 将 `./gradlew` 换成 `.\gradlew.bat`。

```sh
./gradlew :simulator:test :app:testDebugUnitTest
./gradlew :simulator:installDist :simulator:distZip :app:assembleDebug
./gradlew :app:testDebugUnitTest --tests "*ObservatoryPolarTest*"
```

桌面目录位于 `simulator/build/install/simulator`，压缩包在 `simulator/build/distributions/`。核心代码在 `app/src/main/java/com/beichen/guider/sim`。JVM 模块直接编译这部分源码以及所需的 App 算法。扩展回归测试时可以在 Kotlin 中调用 `Observatory(config, survey).next { reading -> … }`，通过回调检查每次导星曝光。请固定场景、记录种子，并断言误差容限和失败状态。

`ObservatoryPolarTest` 让虚拟赤道仪分两次各转 15°，在三个站位生成灰度照片，使用 App 的 `CatalogPlateSolver` 匹配独立的内置 CSV 星表，再调用 `NinaPolarMath.determine` 还原极轴偏差。测试使用几何折射设置、近似指向和已停稳的虚拟站位。停轴判定、指令超时和真实设备连接另需协议测试与现场验证。

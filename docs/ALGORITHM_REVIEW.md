# 导星、校准与拍摄算法的对照和复验

本次按实际执行路径核对。控制器直接运行上游 C++ 和 App 的 Kotlin 对照输出。预测 PEC、三点极轴、居中和拍摄按源码核对关键条件，再用可控时钟、模拟星场或故障输入复验。没有在安卓上运行 N.I.N.A.，也没有测量实体赤道仪的响应。

## 对照版本

- [PHD2 v2.6.14](https://github.com/OpenPHDGuiding/phd2/tree/03374a8385f4f3a26c00858ffddbe94ce43f447f) 用于测星、校准、导星控制和导星助手。
- [N.I.N.A. 开发分支快照 217bd4c9](https://github.com/isbeorn/nina/tree/217bd4c91c3a87a5ea3bbce76006c3bccbc66912) 用于解算居中、抖动等待和曝光结果处理。
- [N.I.N.A. 三点极轴插件 56d2778a](https://github.com/isbeorn/nina.plugin.polaralignment/tree/56d2778a7f99ba94db814edd62bc43438a859f16) 单独发布，版本与主程序独立。

## 导星

| 环节 | 核对与选择 | 回归依据 |
| --- | --- | --- |
| 自动选星 | 移植 [PHD2 AutoFind](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/star.cpp#L718-L1154) 的中值滤波、PSF 排名、近双星筛选、动态边距与副星间距。原图复测，排除饱和星和跟踪器无法确认的弱峰 | [560 帧同图对照](STAR_COMPARISON.md#自动选星同帧对照)和 [384 组相机回归](../app/src/test/java/com/beichen/guider/guide/GuideSensorMatrixTest.kt) |
| 检星、饱和和质心 | 参考 [Star::Find](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/star.cpp#L227-L445) 先量位置再标记饱和。继续严格排除自动选星中的饱和星。已锁主星新出现严重平顶时保留锁定、暂停修正 | [固定星与亮度扫描](STAR_COMPARISON.md)，包括同帧改阈值、位深、邻星和脉冲回放 |
| 起导和校准 | [原星搜索](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/guider_multistar.cpp#L943-L990) 限制位置，再校验积分亮度、半流量直径和近邻歧义。按估算或实测速率限制单针位移至搜索半径的 80%，回程分针 | 原星消失时，旧版能改跟 70 px 外的星并继续发脉冲。现在等待原星，起始目标无法确认时拒绝启动 |
| 正常导星丢星 | 丢星后全图检星，每三帧一次、半径 120 px 的宽窗回捕。副星充足时，窄窗内的同亮候选也要通过相对位置核验。宽窗回捕后同步重建主副星参考，清空控制器历史并跳过当帧修正 | ±70 px 的单星仍可回捕。新增远处暗星、等距双星、主副星整体重建回归。缺少可比对的副星时，光度和形状相似的陌生星仍有误认风险 |
| 赤道仪停跟 | 默认开启「GOTO、停泊或停止跟踪时停导星」。起导读取一次 `:GU`，导星中复用界面状态回报，后台在取帧循环中约每 20 秒复查。已知停泊、停跟或回转就结束导星和稳定等待。没有有效回报时无法据此判停 | 模拟 `:Td` 后主星偏移 2 px，原先下发 `:MGe742`，修复后不发脉冲。覆盖丢星中停泊、停跟、回转、关闭保护和单字节应答。检测有延迟，无法撤回已发给赤道仪的指令 |
| 赤纬未校准 | 参照 [单轴校准](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/scope.cpp#L1391-L1400)。推算的垂直向量仅用于坐标投影。运行中开启赤纬时保留赤经导星，下一次启动补做校准 | 不发赤纬脉冲，抖动限赤经，禁用空程测量及依赖两轴的极轴估计，图表不显示推算的北向速度 |
| 赤纬补偿 | [相对速率](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/mount.cpp#L1375-L1409) 要求校准和当前赤纬均有效。App 沿用两者均在 ±60° 以内的保守条件 | 未知值不会被当作 0°，已知值使用 cos(校准赤纬) / cos(当前赤纬) |
| 导星助手 | [最小移动建议](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/guiding_assistant.cpp#L1143-L1262) 的 120 秒统计窗、60 秒重叠、采样比例、多星和编码器系数与 App 一致 | 保留现有实现。主动测量和后台极轴监测使用不同数据，后台估计不参与发脉冲 |
| 空程 | [PHD2 回程检测](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/backlash_comp.cpp#L791-L856) 以约九成北向步进为依据。App 保留反向检测、实测整步速率和漂移扣除 | 两端阈值及建议范围有差异，尚无同一机械回差的实测对照，暂不放宽补偿 |
| 抖动后等待 | [PHD2 连续稳定](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/phdcontrol.cpp#L514-L565) 和 [N.I.N.A. 等待导星器](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Equipment/Equipment/MyGuider/PHD2/PHD2Guider.cs#L307-L367) | 只接受移动后的递增帧号。断帧、负值、非有限距离和丢星打断稳定计时，重复帧不能触发完成，超时独立计时 |

### UVC 分辨率与导星误差

- 同一连接、传输格式和光学参数下，切档前取最近 2 秒内的有效亮场。按实际出帧尺寸比对切档后的两张不同帧，最多尝试 4 帧、等待 5 秒。单张超过 4,194,304 像素时跳过自动测量，以限制额外内存。
- 至少 4 颗未饱和且分布不共线的星共同支持等比缩放和平移，两次倍率差在 1.5% 以内才记录。仅裁切可以测得 1 倍。星太少、画面拉伸、旋转或匹配有歧义时保留该档此前的结果，未测过的档位沿用原参数。设备、格式或光学设置更换后重新测量。
- 星间距给出相对倍率。默认把已比对档中采样最密的一档当作标称像元比例，RMS 带 ≈。如果相机有插值或所有档位均缩小了画面，请用当前档的星图解算结果校正。每次锁星时固定换算比例，曲线、散点图、RMS、极轴监测及导星助手使用同一角秒比例。原始像素误差、校准向量和脉冲时长不会乘以这个倍率。
- 例如同一星场的星距实际放大 3 倍，常规搜索仍为 15 px，多星候选半径可到 45 px，上限 50 px。额外候选须有至少两颗不同副星且超过副星半数支持相同平移，同时通过亮度和星形检查。有冲突时不会用更近的副星替代。首次大位移仅更新跟踪位置，保留原锁点，跳过该帧脉冲和 RMS，下一帧正常命中才恢复修正。
- 开发者日志可查 `uvc_sampling` 的倍率、内点数和残差，以及导星时的 `arcsecPerPx`、`groupSearchPx`、`groupVerified`。实拍复验时固定镜头、对焦及天区，低档和高档分别重新校准并导星，保留两档日志与原始帧。新校准记录绑定实际画幅、设备来源和传输格式，自动挡也会检查。

### 常规控制器

固定随机种子 2614。每组使用同样的 200 个边界样本、800 个换向与漂移样本、9,000 个带离群点的周期噪声样本。比较逐帧像素输出、是否为零和符号。修改检测阈值、脉冲取整或限幅的效果需另测。

| 控制器 | 最大绝对差 px |
| --- | ---: |
| Hysteresis | 0 |
| ResistSwitch | 0 |
| Lowpass | 2.69 × 10⁻¹¹ 以下 |
| Lowpass2 | 2.21 × 10⁻¹⁴ 以下 |
| ZFilter，2× Bessel | 8.89 × 10⁻¹⁵ 以下 |
| ZFilter，1.25× Butterworth | 1.43 × 10⁻¹⁴ 以下 |

60,000 次比较全部低于 10⁻⁸ px，零输出和方向均无分歧，保留这五种控制器的实现。探针用本地源码提取数值函数，适配 wx 容器及日志，具体参数见[复验脚本](../tools/phd2_controller_compare.py)和 [App 探针](../tools/ControllerProbe.java)。

### 预测 PEC

对照 [GaussianProcessGuider](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/contributions/MPI_IS_gaussian_process/src/gaussian_process_guider.cpp#L137-L225) 与 [预测核](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/contributions/MPI_IS_gaussian_process/src/covariance_functions.cpp#L56-L82)。本帧齿轮位置按本帧残差加此前累计修正重建。导星引擎以确认后的整数毫秒脉冲反算像素量，回执状态不明则清空模型。回执只能确认命令被接收，不能证明机械位移。

- 独立保存最多 8,192 次测量，选取与预测时刻相关性高的至多 100 点求解高斯过程。时间取相邻读数中点，发生长中断重建。短时核只参与拟合。
- 自动模式至少观测两个当前设定周期，去掉线性漂移后使用实际采样时间、Hamming 窗和分两轮的频谱扫描。手机端每十帧合并一次学习，未引入 Eigen 或 FFT。
- 额外按频谱强度限制自动预测。归一化单边峰值超过 0.10 才学习周期，0.24 到 0.33 之间逐渐增加预测权重。它们是 App 对合成数据的保守选择。固定周期模式仍按指定权重和预热时间运行。

| 固定输入 | 修复前或参照 | 当前结果 |
| --- | ---: | ---: |
| 一次修正恰好消除 1 px 偏差，真实齿轮静止 | 误预测 0.01119 px | 0 px |
| 180 秒周期加线性漂移，初始 200 秒，900 帧 | 116.72 秒 | 180.37 秒 |
| 200 秒固定周期加三次谐波，每帧 2 秒，末 200 帧 RMS | 旧版 0.19566 px，关预测 0.25721 px | 0.07488 px |

另用固定种子 534 生成 1,500 帧，曝光 2 秒，另加随机延迟和随脉冲变化的等待。测量噪声标准差 0.25 px，取后 1,000 帧真实残差。没有周期项时，原先开启无条件预测会从 0.1625 增至 0.1681 px。加入权重后，开关预测均为 0.1625 px。周期振幅为 0.4 px 时两者均为 0.1637 px，为 3 px 时从 0.3481 降至 0.1915 px。这些值只代表对应的模拟输入。

## 极轴、自动居中和曝光

### 星图居中的同帧复核

星图沿用三点极轴选择的可用 ASTAP 星库和首帧盲解偏好。没有可用的 ASTAP 时，按星库设置使用自定义 CSV 或内置亮星表。选用 ASTAP 后若本次运行失败，保留错误并停止修正。其 WCS 不提供匹配率，界面单列参考星数。主镜参数缺失时先引导补填，居中曝光默认为 2 秒，可单独调整。

亮星表在附近解算时最多用 10 颗候选星。自动居中要求至少匹配 8 颗且匹配率达到 80% 才直接采用附近解。较弱的结果会用原图全天盲解，两解中心的大圆角距超过 40″ 或无法复核时不发修正指令。没有附近解时，若求解器允许则尝试一次盲解。盲解至少要匹配 6 颗，匹配率达到 60%。这些是本应用居中的保护阈值，三点极轴仍沿用自身的几何复核。

[M42、M45 回归测试](../app/src/test/java/com/beichen/guider/polar/GotoCenterFieldTest.kt) 用内置星表合成 1232 × 816 像素的图像。赤经、赤纬分别注入 +4°、−3° 偏差时，附近解可能匹配错误天区，两组都会触发复核并拒绝修正。注入 +0.15°、−0.10° 后，两组都能直接采用附近解。模拟数据不代表现场设备的实测精度。

### 其他算法对照

| 环节 | 选择 | 复现与处理 |
| --- | --- | --- |
| 三点极轴采点 | 参考 [TPPA 行程判断](https://github.com/isbeorn/nina.plugin.polaralignment/blob/56d2778a7f99ba94db814edd62bc43438a859f16/PolarAlignment/Instructions/PolarAlignment.cs#L288-L363)。自动和已连接架台的手动采点用架台赤经回读确认行程。未连接架台的手动采点才用照片赤经差估算 | `PolarMotionDeviceTest` 模拟架台转 15°、解算赤经变化 1.6°、停轴后减速约 1.8 秒。架台停稳满 3 秒后曝光，保留三点再检查几何关系。手动模式默认只读架台，按住页内方向键才转轴，松手停轴，确认采点时再核对位置 |
| 三点赤纬读数 | 参考 [TPPA 架台回读](https://github.com/isbeorn/nina.plugin.polaralignment/blob/56d2778a7f99ba94db814edd62bc43438a859f16/PolarAlignment/Instructions/PolarAlignment.cs#L606-L616)、[2″ 提醒线](https://github.com/isbeorn/nina.plugin.polaralignment/blob/56d2778a7f99ba94db814edd62bc43438a859f16/PolarAlignment/TPAPAVM.cs#L913-L917)和[精度提示](https://github.com/isbeorn/nina.plugin.polaralignment/blob/56d2778a7f99ba94db814edd62bc43438a859f16/PolarAlignment/Options.xaml#L1891-L1906)。只计算三个采点停稳时架台赤纬读数的最大值与最小值之差，缺少回读时不以照片解算值替代 | 差值超过 2″ 且大于本轮最粗的一档回读分辨率才提醒。重拍会替换该点的读数和分辨率。此项只提示精度，不能据此断定赤纬轴松动，不参与拟合或阻止微调。完成事件仅附加差值、回读分辨率和提醒状态，供反馈时核对 |
| 三点几何检查 | 参考 [TPPA 三点判据](https://github.com/isbeorn/nina.plugin.polaralignment/blob/56d2778a7f99ba94db814edd62bc43438a859f16/PolarAlignment/TPAPAVM.cs#L819-L851)。对 J2000 视场排重，按各点曝光中点转换到地平坐标，检查弦长、叉积和夹角 | 近天极时解算赤经变化可能很小甚至反向。只对疑似重复或球面角距超出行程的附近解析用原图复核一次。三点仍重复、过近、近共线或存在无法用架台运动解释的跳变时，不输出调节方向 |
| 三点极轴连续修正 | 采用 [TPPA 跟踪模型](https://github.com/isbeorn/nina.plugin.polaralignment/blob/56d2778a7f99ba94db814edd62bc43438a859f16/PolarAlignment/ContinuousPolarErrorEstimator.cs#L194-L288)，从参考曝光时刻出发，绕三点测得的实际轴按恒星时推进，北半球与南半球旋向相反 | 模拟不动旋钮跟踪 20 分钟，初始方位误差 0.5°，旧版北半球变为 0.55381°、南半球变为 0.55022°。独立旋转生成的两组参考值，现均在 1″ 以内 |
| 连续解质量 | 沿用 TPPA 的条件数 10⁶、最终残差 10″ 上限。缺失或非有限结果直接失败 | 条件数有限仍可能无法解释观测。拒绝这种解，不更新旋钮提示 |
| GOTO 后解算居中 | 对照 [CenteringSolver](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Platesolving/CenteringSolver.cs#L91-L145) 和 [Coordinates](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Astrometry/Coordinates.cs#L551-L568)。统一到 J2000 后算大圆角距，按球面最短旋转修正，再把指令转回 JNOW。沿用 App 无同步居中方式 | 目标 (0°, 88°) 与解算 (50°, 73.2°) 旧值 14.9025°，实为 15.5877°，应触发已有 15° 保护并停止二次 GOTO。另测跨极、跨零、无效坐标、停轴无回执 |
| 单反连拍 | 参考 [TakeExposure](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Sequencer/SequenceItem/Imaging/TakeExposure.cs#L153-L187) 的完成与失败处理，按每张结果计数 | 原逻辑提取后 7 项中 4 项失败。快门失败、非索尼 PTP 手机写入失败或仅拿到无法确认来源的兜底文件时停止并报告成功张数。取消、断连不报完成。索尼快门确认和 FReLIT 成片判断保留原协议，未新增机身 SD 卡回读或 RAW 完整性验证 |

## 第二轮实现与复验

### 导星与成像

| 功能 | 采用的做法 | 验证及边界 |
| --- | --- | --- |
| 天文导星相机自动曝光 | 参考 [PHD2 AdjustAutoExposure](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/myframe.cpp#L747-L779)，按目标与实测 SNR 比值的平方求期望曝光，变长用 0.20、变短用 0.15 的调整系数 | [控制器测试](../app/src/test/java/com/beichen/guider/guide/GuideAutoExposureTest.kt) 和 [引擎测试](../app/src/test/java/com/beichen/guider/guide/GuideSaturationTest.kt) 覆盖范围、收敛、过曝、相机拒绝与按暗场选档。仅在导星相机有硬件曝光接口时可用 |
| 暗场背景补偿 | [PHD2 Subtract](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/image_math.cpp#L650-L714) 使用暗场和当前画面中位数之差的正值，先抬高亮场背景再扣暗场。App 缓存暗场中位数，少于 9 个像素时不估计背景。原始峰值判断与校正后测星分离 | [暗场测试](../app/src/test/java/com/beichen/guider/guide/DarkFramePedestalTest.kt) 复现暗星被截掉、校正图亮于原图和色度污染等情况。另将 Y8 和 RAW8/10/12/14/16 的 36 张模拟图逐像素对照 PHD2 C++，Y8 按 255 截断，共 2,373,138 个值一致 |
| 多星辅助回捕 | 参考 [PHD2 副星偏移](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/guider_multistar.cpp#L807-L818)。有至少两颗已登记副星时，宽窗中的主星候选必须唯一，且至少两颗、超过半数的副星在 3 px 内支持同一平移。副星不足时沿用单星保护 | [拥挤星场回放](../app/src/test/java/com/beichen/guider/guide/StarRecoveryGeometryTest.kt) 主星位移 48–105 px，故意放入更近的同亮星。500 场中旧版误锁 449 次，改后正确 476 次、等待 24 次。移除真主星再测 500 场，误锁从 449 次降至 0 次。只表示这批检测坐标的表现 |
| 主镜调焦读数 | 参考 [N.I.N.A. StarDetection](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Image/ImageAnalysis/StarDetection.cs#L392-L421) 的 HFR 均值及样本标准差。使用原始数据和独立检星器，半通量半径按 App 的 HFD 除以二换算为原图像素 | [主镜测试](../app/src/test/java/com/beichen/guider/camera/astro/AstroImageQualityTest.kt) 覆盖焦点、位深与对齐、Bayer 单通道削顶、无星及过曝。中央单色至多 384×384，Bayer 至多 768×768，每帧最多统计 160 颗候选。未知有效位深不猜饱和上限。电机控制见下文 |
| N.I.N.A. 读取导星状态 | 对照 [获取设备档](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Equipment/Equipment/MyGuider/PHD2/PHD2Guider.cs#L1044-L1080) 及 [取景范围](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Equipment/Equipment/MyGuider/PHD2/PHD2Guider.cs#L429-L447) | [JSON-RPC 测试](../app/src/test/java/com/beichen/guider/guide/GuideServerReadOnlyTest.kt) 覆盖 get_profile、get_profiles、get_lock_shift_params、get_camera_frame_size。只返回当前档，相机断开或没有新鲜帧时不返回旧尺寸。不支持远程切档或非恒星时锁点移动 |

### 使用自动曝光

在「导星 ▾ → 导星设置 → 光学」开启。默认范围 1–5 秒，目标 SNR 为 10，高于 App 默认检星门槛 6。调节范围取用户范围和设备能力的交集。普通测量连续两帧同方向才调节，忽略范围内小于 3% 的变化。过曝直接尝试缩短一半，达到下限仍过曝需降低增益。

[固定星光模拟](../app/src/test/java/com/beichen/guider/guide/GuideAutoExposureTest.kt) 使用种子 2614，假设信噪比与曝光时长的平方根成正比。在 10,000 组用户范围、硬件范围和星光强度组合中，目标曝光均在可用范围内。每组输入 160 次测量，未出现调节反向，最终 SNR 相对目标的绝对误差中位数为 6.43%，第 95 百分位为 11.56%。这是为减少频繁切换曝光而留下的调节余量。此模拟不含传感器延迟、云层变化或读出噪声。

只在已锁星、脉冲输出开启且未进行抖动稳定时自动调节。启用暗场库时按下方规则选择有匹配暗场的曝光档。相机接口接受后记住最后曝光、忽略首张过渡帧，积分亮度按曝光时长归一化。用户手动应用曝光或远程设置成功会退出自动。UVC 的取帧间隔不参与调节。相机接口返回成功不能替代传感器读回，特别是 QHY 在采集线程应用设置。

### 多档暗场

参考 [PHD2 批量暗场](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/darks_dialog.cpp#L277-L324) 与[自动换档](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/camera.cpp#L1411-L1425)。PHD2 可以选首个不短于实际曝光的暗场，超出范围时用最长档。这里为保留高位深校正精度，**只扣曝光相差不超过 1 ms 的匹配暗场**。还要核对设备和采集格式、设备档案、有效位深、图像尺寸、增益及 Bin。手动设置 1.5 秒但只有 1、2 秒暗场时会显示「暗场不符」，原帧仍可导星。

1. 停止导星、校准和远程采集，遮好导星镜。在导星画面点「暗场」。支持硬件曝光的天文相机可以勾选批量拍摄，选择预设或添加秒数。一次最多 12 档，每档 3–60 张。UVC 只能采当前档。
2. 各档独立合成、保存。点进度可停止，只保留已完成档。结束时尝试恢复原曝光，恢复失败时按提示重连。更改相机、增益等参数后查看是否仍有匹配档。
3. 开启暗场库和自动曝光后，只在用户范围与硬件范围内有兼容暗场的档位间切换。按目标信噪比计算理想曝光，在对数尺度选最近档。正常换档需连续测量确认，过曝可直接降档。没有合适的档位时保持原曝光。自动曝光关闭时只匹配当前档。

过曝后以首个恢复正常的曝光档作为上限，避免逐档尝试相邻的过曝档。按曝光时长归一化后的信号下降超过 20% 时可以再次尝试升档。[分档测试](../app/src/test/java/com/beichen/guider/guide/DarkExposureTest.kt)用固定种子 2614 模拟 5 万组暗场库、硬件范围、曝光上限和恒定星光，每组 40 次测量，检查后 20 次测量不再来回换档。[暗场库测试](../app/src/test/java/com/beichen/guider/guide/DarkLibraryTest.kt)及[采集测试](../app/src/test/java/com/beichen/guider/guide/DarkCaptureBatchTest.kt)覆盖缺档、重复曝光、跨设备隔离、换档、停止、落盘失败和曝光恢复。

### 冷热像素缺陷图

适合导星画面中位置固定、随镜头移动仍留在原地的亮点或暗点。跟随星空移动的星点不应加入图中。缺陷图只修补标记坐标，对整幅随机噪声、漏光或放大器辉光的作用有限。暗场里无法分辨的低响应像素也无法仅靠暗场识别。

1. 停止导星和校准，完全盖住导星镜。在「暗场」拍摄 15–30 张。已有合适的主暗场可以直接使用。更换增益后建图需要相应增益的主暗场。
2. 打开「暗场 → 冷热像素缺陷图」，选择已拍的曝光档。冷热灵敏度默认都是 10。点「分析暗场」预览，红色标热像素，蓝色标冷像素。若误标过多，降低灵敏度或重新遮光拍摄。分析和取消均不会替换旧图。
3. 点「保存并启用」。参考 [PHD2 的校正顺序](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/camera.cpp#L1486-L1498)，启用缺陷图会关闭暗场减法，重新勾选暗场库会关闭缺陷图。两份数据各自保留。自动曝光在缺陷图模式下不受暗场档位限制。
4. 「缺陷图✓」表示匹配。相机来源和格式、设备档案、分辨率、位深、Bin 必须一致。曝光与增益可变，温度或增益大幅变化后建议重新检查。无法稳定识别设备时只在当前连接内复用。缺图、文件损坏或参数不符时跳过修补，不自动套用其他图或暗场。删除缺陷图不影响主暗场。

[建图](../app/src/main/java/com/beichen/guider/guide/DefectMapBuilder.kt)参考 [PHD2 DefectMapBuilder](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/image_math.cpp#L867-L1038)，只比较主暗场与其 31×31 邻域中位数的差值。阈值倍数为 2 的 `3 − 0.06 × 灵敏度` 次方，默认约 5.28 倍整帧标准差。另设两个原始量化单位的最小偏差，最多允许标记像素总数的 1%（下限 8、上限 100,000）。PHD2 的比较器仅按偏差值排序，相同偏差会合并。这里保留各个坐标，采用较保守的默认灵敏度。

[修补](../app/src/main/java/com/beichen/guider/guide/DefectMap.kt)参考 [PHD2 RemoveDefects](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/image_math.cpp#L1116-L1153)，取周围 8 个正常像素的中位数，边角处只用图内像素。相邻坏点互不参与插值，近邻全部损坏时向外找至半径 4。原始暗场采集绕过修补。用于饱和判断的峰值只替换坏点位置，正常格仍保留合并前的峰值。主相机照片不经过导星缺陷图。

### 连拍与导星抖动

参考 [N.I.N.A. 定期抖动](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Sequencer/Trigger/Guider/DitherAfterExposures.cs#L81-L112)。先锁星并开启导星输出，再在单反「定时」或天文主相机多张拍摄里点「导星抖动」。两种主相机共用设置，默认关闭，启动后本次连拍的参数固定。拍摄暗场、平场等校准帧时请关闭。

- 默认每 2 张移动一次，幅度 3 个导星像素。连续 5 秒误差不超过 1 个导星像素才继续，超时 90 秒中止。未校准赤纬、关闭赤纬或单向修正时只动赤经。末张后不移动。
- [单反](../app/src/test/java/com/beichen/guider/dslr/DslrBurstTest.kt)按拍摄接口的完成信号计数，各型号对快门结束和文件回传的支持不同。[天文主相机](../app/src/test/java/com/beichen/guider/camera/astro/MainAstroSequenceTest.kt)分组停止和重开采集，避免把稳定前已开始曝光的帧保存到下一组。
- [导星循环测试](../app/src/test/java/com/beichen/guider/guide/GuidePulseTest.kt)使用合成星点和模拟赤道仪。无效帧会打断连续稳定计时。取消、停导或超时不再触发下一组，已保存照片保留。真机复测见 [CI 文档](CI.md#天文相机真机复测)。

### 核对后保留的解算逻辑

- **解算**　[N.I.N.A. ASTAP](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Platesolving/Solvers/ASTAPSolver.cs#L60-L108) 和 [App 的 ASTAP 解析](../app/src/main/java/com/beichen/guider/polar/astap/AstapFormat.kt) 均读取 PLTSOLVD、CRVAL、CRPIX 和 CD 矩阵。保留本地坐标基准转换、退化矩阵拒绝及 [WCS 回归](../app/src/test/java/com/beichen/guider/polar/astap/AstapTest.kt)。此项未比对两端解算引擎识别同一天区的成功率。

## D5100 RAW14 自动拉伸

FReLIT 的取景和 JPEG 参考 N.I.N.A. 的 [GetStretchMap](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Image/ImageAnalysis/ImageUtility.cs#L75-L133) 和 [ImageSettings 默认值](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Profile/ImageSettings.cs)。红、绿、蓝独立估计中位数和中位绝对偏差（MAD），按 1.4826 × MAD 估计噪声，阴影裁剪系数取 −2.8。中间调传递函数（MTF）将背景中位数映射到 0.20，超过半量程时使用高亮端分支。

手机端每 4×4 取一个 RGGB 单元做直方图统计，噪声下限为 8 ADU，固定黑白端点。宽动态日景和接近饱和时平滑混入原有的白平衡和伽马曲线。缩略图在线性域合并同色像素后查表，避免漏掉小星点。FITS 与解算始终直接使用原始数据。

`FrelitRawTest` 覆盖两种中位数分支、半刻度统计、暗星、高光、固定色阶和线性输出。`FrelitTransferTest` 用模拟传感器检查预览、JPEG、FITS 和曝光请求。操作见[应用设置](OBSERVING.md#应用设置)。

## 电调焦

[扫描流程](../app/src/main/java/com/beichen/guider/focus/FocusRun.kt)参考 [N.I.N.A. 的测焦、拟合和复拍](https://nighttime-imaging.eu/docs/master/site/advanced/autofocus/)。[PHD2 的星点轮廓](https://openphdguiding.org/man/Visualization.htm)可用 HFD 辅助手动调焦。本应用只使用主相机画面判断调焦成败，不占用导星图像。

- **电机控制**　按住粗调发一次 `:F+` 或 `:F-`，松手、取消手势或退出时发 `:FQ`。点按细调与自动扫描使用 [OnStepX 相对移动](https://github.com/tifisht/OnStepX/blob/685c681d7734a83e56f08a84cb037e8d29ac4576/src/telescope/focuser/Focuser.command.cpp#L290-L295)。默认用小写 `:Fr` 按步移动，选微米时用大写 `:FR` 交给[固件换算](https://github.com/tifisht/OnStepX/blob/685c681d7734a83e56f08a84cb037e8d29ac4576/src/telescope/focuser/Focuser.command.cpp#L99-L109)。每轮开始时固定单位，反向预移和最终接近也沿用该单位。这些指令不等应答，也不会切换单位重发。调焦期间不查询位置、限位或温补，不改动固件配置。连接切换后旧任务不能控制新设备。
- **相机闭环**　原位试拍通过后，以起点为零依次扫描 −3 至 +3 倍步长。横坐标只累计相对指令量，电机实际位移未知。按移动量留出时间，每段至少等一个步长的时间，再发停并等 300 ms。拟合后先退到目标前一个步长，再沿扫描方向接近，最后用独立的第 9 帧验焦。单独试拍不需要连接赤道仪。
- **星点模式**　与 [N.I.N.A. 自动调焦](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.WPF.Base/ViewModel/AutoFocus/AutoFocusVM.cs#L676-L727) 使用同类测量思路。每帧至少 3 颗有效星，[本项目的曲线拟合](../app/src/main/java/com/beichen/guider/focus/FocusCurve.kt)比较抛物线与双曲线，要求焦点两侧都有采样支持，R² ≥ 0.92。复拍 HFR 不得比扫描最佳帧或原位试拍大 10% 以上。
- **普通物体**　[清晰度](../app/src/main/java/com/beichen/guider/focus/ObjectSharpness.kt)在中央最多 384 × 384 的灰度图上比较相邻行和列的多尺度梯度，拒绝纹理不足、纯噪声与明显曝光异常。分数只用于比较同一目标、相同取景和曝光的帧。要求两端均比峰值低至少 8%，排除多峰、孤立尖峰及平顶，在峰顶附近用三点插值。复拍至少达到扫描最佳值和起点值各自的 95%。
- **边界**　UVC 使用到帧时间，发停后额外丢弃两帧并等至少 250 ms，无法确认传感器的曝光起始时刻。写指令无法保证电机到位。若电机卡住、回差过大或等待时间太短，曲线和复拍可能不合格。失败、取消或断线后不按估算偏移回位。需要在真机确认安全行程、运动耗时和停机效果。

[测焦测试](../app/src/test/java/com/beichen/guider/focus)覆盖带噪星场、不同模糊程度的地面图案、任意电机原点与比例、堵转、换机、取消及验焦失败。[Android 协议测试](../app/src/androidTest/java/com/beichen/guider/onstep/FocusProtocolDeviceTest.kt)用无回复的虚拟串口驱动模拟电机，按离焦程度生成带噪星图，经正式星点检测器测量并完成 9 帧验焦。另有相机测试检查 JPEG 解码及设备占用释放。GUI 测试用模拟电机实际状态生成测量值，检查触摸和扫描流程。

## 仍有差距的场景

下表记录源码核对结果及建议的验收条件。最后一列是后续要补的测试，未计入当前通过数。

| 上游功能 | App 已有能力与缺口 | 建议先用仿真验证 |
| --- | --- | --- |
| [PHD2 校准天区推荐](https://github.com/OpenPHDGuiding/phd2/blob/03374a8385f4f3a26c00858ffddbe94ce43f447f/src/calibration_assistant.cpp#L488-L522) | 已在当前视场校准和消隙。尚未根据站点、时角推荐靠近天赤道且避免过低的校准区域 | 模拟纬度 ±70°，预期建议赤纬约 ±10°。检查时角跨零、缺站点及低高度情形。推荐步骤不发转轴指令 |
| [N.I.N.A. 预判中天翻转](https://github.com/isbeorn/nina/blob/217bd4c91c3a87a5ea3bbce76006c3bccbc66912/NINA.Sequencer/Trigger/MeridianFlip/MeridianFlipTrigger.cs#L179-L269) | 已能设置固件翻转、确认手动翻转，导星中可按架台侧变化反转 DEC。还缺曝光前的时长预算及翻转后对目标、架台侧与导星的复核 | 用虚拟时钟模拟剩 120 秒、下张需 180 秒。应暂缓开拍，架台侧已符合预期时避免重复翻转，未知或已停泊时不发指令 |

## 本机复验

常规验证运行 `.\verify.ps1 quick`。下列 JVM 用例由 CI 自动发现，不依赖外部仓库。需要单独定位时可执行以下命令。

```powershell
.\gradlew.bat :app:testDebugUnitTest --rerun --tests "*GuideSaturationTest" --tests "*GuideReselectTest" --tests "*GuideSettlingTest" --tests "*PHD2MoreAlgorithmsTest" --tests "*NinaTrackingAxisTest" --tests "*NinaEpochRegressionTest" --tests "*GotoCenterTest" --tests "*DslrBurstTest"
.\gradlew.bat :app:testDebugUnitTest --rerun --tests "*GuideAutoExposureTest" --tests "*DarkFramePedestalTest" --tests "*StarRecoveryGeometryTest" --tests "*AstroImageQualityTest" --tests "*GuideServerReadOnlyTest"
```

本机可用专用模拟器执行 `.\verify.ps1 gui --scenario astroMain`，检查主镜 8 位预览和 14 位 FITS 单拍。运行 `.\verify.ps1 device` 会在 Android 上直接调用 JSON-RPC 消息处理器，核对新增的四个只读查询。测试没有打开网络端口，尚未接入桌面版 N.I.N.A. 联调。

直接比对 C++ 为可选步骤，需要 Python 3.10 以上、JDK 17、g++、已编译的 Debug 类，以及固定版本的 PHD2 源码。暗场和测星比对还需 NumPy。已有检出时可跳过第一条，给脚本传入本地路径即可。脚本会先检查上游文件的 Git blob，未通过时拒绝编译。

```powershell
git clone --branch v2.6.14 --depth 1 https://github.com/OpenPHDGuiding/phd2.git build/algorithm-review/phd2
.\gradlew.bat :app:compileDebugKotlin
python -B tools/phd2_controller_compare.py build/algorithm-review/phd2
python -B tools/phd2_dark_compare.py build/algorithm-review/phd2
python -B tools/phd2_defect_compare.py build/algorithm-review/phd2
python -B tools/phd2_star_compare.py build/algorithm-review/phd2 --out build/algorithm-review/star.csv
python -B tools/phd2_autofind_compare.py build/algorithm-review/phd2 --out build/algorithm-review/autofind.csv
```

暗场脚本的种子为 2614，针对两种尺寸、三组背景和六种输入运行 36 帧全幅扣除。它只比较像素，不验证子帧、缺陷图或星库解算。测星输出的解释见[固定星点对照](STAR_COMPARISON.md)。

缺陷图脚本用 Y8 和 RAW8/10/12/14/16、两种尺寸、三组冷热灵敏度和五个星位对照 PHD2 C++。孤立点样本共 180 帧、1,980 次坐标判断和 1,537,290 个修补后像素。另用六组同偏差样本单独检查保留所有坐标的差异。脚本需要本机 NumPy 和上游源码，常规 CI 运行 Kotlin 回归用例。

本轮没有验证真实相机、不同赤道仪的机械回差、长时间跟踪或真实夜空下的视宁度。完整 N.I.N.A. 序列器、PHD2 全部远程接口和自动中天翻转均未在此次核对中实现或做端到端复验。

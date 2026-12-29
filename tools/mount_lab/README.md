# OnStepX 赤道仪联调

这组本地测试让 Android 模拟器上的 App 通过 `TcpLink` 和 `OnStepClient` 连接一个独立运行的 [OnStepX 模拟器](https://github.com/LuckyEddie47/onstepx-simulator/tree/8907d1afa8f8626a7730b589117b5b322a9bc965)。每个用例单独启动进程，桥接到 Linux 虚拟串口。模拟器源码和产物只放在项目的 `build/mount-lab/` 下。

## 运行

使用单独的 Android 模拟器，脚本会在其中覆盖安装 Debug APK 和测试 APK。准备好本项目的 Android 构建环境、Python 3.10+ 和 adb。Windows 默认使用 WSL 的 Ubuntu-22.04，要求支持 localhost 转发。Linux 或 WSL 内需有 Git、CMake、g++、Python 3 和 GoogleTest 开发包（Ubuntu 的 `libgtest-dev`）。首次准备需要联网。

```powershell
adb devices
python -B tools/mount_lab/run.py --serial emulator-5572
```

把示例序列号换成专用模拟器的序列号。Windows 可加 `--wsl 发行版名称`。脚本只接受 Android 模拟器，使用 `adb reverse` 转发回环端口 19762，拒绝覆盖现有转发。测试必须先收到桥接程序的专用握手才能发送设备设置和运动命令。每次运行都需要独占模拟器，请勿同时运行 GUI 测试。

默认运行 `ExternalMountTest` 的 25 项联调和 `MountCompatibilityProbe` 的 4 项兼容性回归。只想跑前一组时可加 `--no-probes`。任何失败、跳过、测试中断都会使脚本返回非零。Gradle 只在显式传入 `external.init.gradle` 时才会编译这组用例，普通构建和 CI 无需模拟器服务。

## 看结果

每轮输出在 `build/mount-lab/年月日-时分秒/`。

- `results.json` 按套件列出通过数和失败、跳过的用例。
- `wire.log` 按连接列出场景、使用的模拟器、从握手开始的秒数、指令和原始回包。箭头右侧是故障注入后送给 App 的字节。空字节串表示未发送回包，单独的 `#` 是有效的 `:D` 停转回包。
- `samples.log` 记录居中结果、运动状态采样次数、GOTO 次数和模拟拍照次数。
- `ExternalMountTest.log` 和 `MountCompatibilityProbe.log` 保存 AndroidJUnitRunner 原始结果。

## 模拟边界

固定使用上游提交 `8907d1a`。为区分上游行为与 App 问题，`prepare.py` 从同一份源码编译三种可执行文件，保留上游检出目录原样。

| 组别 | 处理 | 验证内容 |
| --- | --- | --- |
| stock | 原版命令行程序 | 默认处理器接收校准命令后未设置 `startupTrusted`，GOTO 返回 9，App 应拒绝进入曝光 |
| conflict | 让已有的 GotoHandler 优先处理命令 | 正常到位后状态停留在 DONE，`:D` 返回 # 而 `:GU` 缺少 N，App 应阻止曝光 |
| control | 在上一组基础上仅对 DONE 补发空闲标记 N | 在 gem_full 和 gem_basic 上验证一致回包、回读与故障注入 |

测试通过 `GotoMotion` 和 `GotoCenter` 执行停稳复查和迭代居中。使用固定测试站点和时间。目标取自现场报告的 03h38m17s、+00°29′，站点和时刻为仿真参数。拍照回调从模拟器读回赤经和赤纬，可叠加固定的 75″ 赤纬偏差。这里没有启动真实相机、星场解算或星图页面，单独运行的 GUI 用例也没有接入这条 PTY 链路。正常目标和全程无应答使用 App 默认轮询、消振与无应答等待时间，其余部分用例缩短了超时。模拟器加速转动，跟踪时赤经会随模拟时钟变化，角秒结果不能用于评价实体赤道仪精度。

## 四项兼容性回归

- 让 `:MS#` 回显与裸数字 `0` 同一次写入，和分开发送对照。TCP 可以重新分包，若结果波动应同时检查 Android 收包日志。
- 按 [OnStepX 自定义档位](https://github.com/hjd1964/OnStepX/blob/main/src/telescope/mount/guide/Guide.command.cpp#L127-L146) 和 [状态编码](https://github.com/hjd1964/OnStepX/blob/main/src/telescope/mount/status/Status.command.cpp#L79-L85) 注入 `NpEW1:0`。这个冒号在速率位，最后一位错误码仍为零。另有末位冒号的故障对照组。
- TCP 断开并通知 App 后直接调用底层 `fire(:Q)`，检查是否错误地报告写出成功。星图页面还会先检查会话是否连接。
- 收到运动应答后连续丢弃四次 `:D` 回包。第六次查询本应在 6 秒后收到有效状态，检查 App 是否在截止时中止且没有请求曝光。另有 JVM 测试模拟回包在 5999、6000、6001 毫秒到达。

居中测试使用星图的 40″ 容差。失败后的停止指令由用例自行发出，不能据此判断星图页面的自动停轴指令一定送达。

实体赤道仪的固件、蓝牙和 USB 转串口、机械惯性、齿隙、限位开关及线缆干涉仍需单独实测。

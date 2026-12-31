# 佳能 EOS 主相机试用

从 v0.1.6 测试版起，可以通过 USB OTG 控制 EOS 单反和 EOS R 微单。星友 **0426** 反馈 **EOS R10** 实测通过。目前没有分项记录，实时取景、B 门等功能及其他机型仍待逐项验证。

暂不支持 Wi-Fi 遥控、EOS M、PowerShot、手机直接接收 CR2 / CR3，以及通过佳能镜头自动对焦。

## 第一次试拍

1. 先插入可写、有剩余空间的存储卡。机身选照片模式、M 档、单拍、手动对焦，关闭反光板预升和自拍倒计时。画质先选大尺寸 JPEG（L），快门设为 1 秒。
2. 如果机身有「选择 USB 连接应用程序」，选「照片导入/遥控」。例如 [EOS R50 菜单](https://cam.start.canon/zh/C011/manual/html/UG-09_Set-up_0230.html)。退出无线连接和相册回放，再用数据线连接手机。首次测试建议直连，先排除扩展坞供电问题。
3. 在「主相机」连接设备并允许 USB 访问。确认机身型号，在「存储」选「仅机身」拍一张。检查卡上是否只增加了一次曝光的文件。
4. 选「手机和机身」再拍一张。机身仍会存卡，App 额外下载这次的 JPEG。用两次不同的构图核对回传结果。需要 RAW 时可设 RAW + JPEG，RAW 留在卡上。未声明 USB 读图能力的机身只开放「仅机身」。当前 EOS 驱动依靠写卡回读，不提供「仅手机」。
5. 若支持实时取景，试一次开启、关闭和再次拍摄。若只支持拍照，用试拍检查构图和焦点。拍摄时保持机身单拍，多张由 App 的定时拍摄控制。

三点极轴和星图自动居中共用这条主相机连接。用拍照回传解算时请保留全尺寸 JPEG，并选择机身支持的曝光时间。预览缩略图不会用于拍照解算。

## 机身差异与故障排查

| 现象 | 操作 |
| --- | --- |
| 能识别设备，无法开启遥控 | 确认 USB 连接用途和数据线，关闭占用相机的相册或其他遥控应用。只提供文件访问的模式不能遥控拍摄。 |
| 手机没有快门或 ISO 档位 | App 只写机身声明的档位。在机身调整后点刷新。部分老机身只支持在 M 档使用机身快门。 |
| 听到快门声，手机无图 | 先查卡内新文件和画质。仅 RAW、HEIF 或单张 JPEG 达到 32 MiB 时无法回传完整 JPEG。已存卡的照片无需重拍。 |
| 未确认存卡或快门状态 | 停止序列，确认机身快门已关闭、写卡已完成，再断开并重连。不要直接反复点拍摄。 |
| B 门无法选择 | 有独立 B 档的机身先切到 B 再刷新，其余机型检查 M 档是否有 BULB。机身需提供成对的开启和释放操作。每次连接都要明确设置超过常规档上限的时长。 |

首次验证 B 门时请在相机旁操作。先短测提前停止，再测完整曝光。USB 意外拔出后手机无法保证关门，请立即检查机身。使用机内长曝光降噪时，写卡等待可能接近额外一次曝光。

## 给适配者

- [PTP 会话](../app/src/main/java/com/beichen/guider/link/PtpCameraLink.kt) 读取机身操作集。[EOS 驱动](../app/src/main/java/com/beichen/guider/link/CanonRemote.kt) 优先使用成对的按下和释放，旧机型可用单次触发。快门应答丢失后不会换一条指令再拍。
- [事件解码](../app/src/main/java/com/beichen/guider/link/CanonEosCodec.kt) 区分存卡和主机接收请求。曝光期间由拍摄任务独占事件读取。优先使用新增对象通知，缺少通知时才比较曝光前后的卡内句柄。没有可靠基线时禁止直接拿卡内最后一张。
- [文件读取](../app/src/main/java/com/beichen/guider/link/CanonCard.kt) 优先分块读取 JPEG，核对长度和首尾标记。只对当前连接和当前曝光确认的照片执行回传，不删除卡内文件。
- 协议对照 [libgphoto2 的 EOS 拍摄流程](https://github.com/gphoto/libgphoto2/blob/303aa8e991d3e99e89b329206d9247918ebcdf0d/camlibs/ptp2/library.c#L6327-L6524)、[遥控初始化](https://github.com/gphoto/libgphoto2/blob/303aa8e991d3e99e89b329206d9247918ebcdf0d/camlibs/ptp2/config.c#L293-L485) 和 [事件格式](https://github.com/gphoto/libgphoto2/blob/303aa8e991d3e99e89b329206d9247918ebcdf0d/camlibs/ptp2/ptp-pack.c#L2025-L2132)。应用运行时无需安装 libgphoto2。
- 在 Windows 仓库根目录运行 `.\gradlew.bat :app:testDebugUnitTest --tests "*Canon*"`。假机身测试覆盖事件、档位、快门、取景、存卡、回传和中断，不验证真实 USB 时序。

欢迎通过[设备支持模板](https://github.com/OnStepGuider/OnStepGuider/issues/new?template=device_support.yml)记录机型、固件、手机、连接方式和上述各步结果。可附「主相机 → 诊断」中的操作码和响应码，公开前请遮住序列号、坐标和照片中的个人信息。

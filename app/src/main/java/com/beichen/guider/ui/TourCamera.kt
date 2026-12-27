package com.beichen.guider.ui

// 两种主相机共用步骤标识，重连换机后仍可从相应的操作继续。
internal val cameraTour = listOf(
    TourStop("camera.connect", "连接主相机",
        "单反或微单用 USB 连接并授权，索尼先选电脑遥控或遥控拍摄。天文相机接入时选「作为主相机」。"),
    TourStop("camera.preview", "实时取景",
        "点摄像机图标开始或停止取景。点空白处隐藏控件，再点空白处或「参数」恢复。"),
    TourStop("camera.focus", "放大星点调焦",
        "进「对焦」放大画面。OnStep 调焦器按住 ＋ 或 − 微调，松手即停。镜头可用「镜头 AF」，点「完成」返回。"),
    TourStop("camera.exposure", "设置快门和 ISO",
        "机身选 M 档，点快门或 ISO 后滑动刻度尺。自定义曝光超过常规快门上限，机身需支持 B 门。"),
    TourStop("camera.format", "选择保存位置",
        "可存到相机卡或手机，索尼按机身遥控设置保存。天文相机预览不保存，正式拍摄存为 FITS。"),
    TourStop("camera.capture", "试拍一张",
        "单张模式点圆形快门，写入后点「照片」或缩略图检查星点。长曝光中点方块可请求停止。"),
    TourStop("camera.mode", "设置连拍",
        "点快门旁的模式切换单张或连拍。「定时」设间隔和张数，填 0 不限张数。点圆形快门开始，点方块停止。"),
    TourStop("camera.sequence", "定时与导星抖动",
        "用 24 小时制，点「开始定时」后保持前台。导星稳定后可开「导星抖动」，每隔几张微移，稳定再拍。"),
    TourStop("camera.device", "查看设备与日志",
        "在「设备」核对机型和日志，可刷新参数或点虫形图标诊断。D5100 做三点极轴回传，选「普通 PTP」后重连。"),
)

internal val astroCameraTour = listOf(
    TourStop("camera.connect", "确认主相机",
        "多台设备同时接入时，先核对拍摄用的相机名称。要同时导星，请使用另一台相机。"),
    TourStop("camera.preview", "实时预览",
        "预览自动拉伸亮度，不保存照片。改参数或正式拍摄前，先点「停止」。"),
    TourStop("camera.focus", "观察星点调焦",
        "固定天区和曝光，微调焦点。画面下方的平均 HFR 越小，星点越紧凑。测不到星先查镜盖和焦点。"),
    TourStop("camera.exposure", "设置曝光与增益",
        "点数字设曝光秒数和增益，先选 1 张。预览检查暗星和饱和像素，过曝时缩短曝光或降低增益。"),
    TourStop("camera.format", "选择采集位深",
        "「自动」优先使用相机支持的高位深，USB 传输不稳可试 8 位。出图后在相机名下核对实际格式。"),
    TourStop("camera.capture", "保存一张 FITS",
        "停止预览后点「拍摄」，保存位置显示在下方。预览的亮度拉伸不会写入 FITS。"),
    TourStop("camera.mode", "设置连拍与抖动",
        "设 2 张以上可用「导星抖动」。先启动导星，再设微移间隔和稳定条件。拍暗场、平场请关闭抖动。"),
    TourStop("camera.sequence", "查看连拍进度",
        "连拍时可看曝光进度和已保存张数。切页仍会拍摄，点「停止」中断，已存照片保留。"),
    TourStop("camera.device", "切换相机用途",
        "先停止预览或拍摄。改作导星选「重新选择用途」，换单反或微单先「断开主相机」再连接。"),
)

package com.beichen.guider.ui

/** target 同时是跨重启的进度键。增删步骤时不依赖列表下标。 */
internal data class TourStop(
    val target: String,
    val title: String,
    val body: String,
    val settingsTab: Int? = null,
    val assistantTab: Int? = null,
)

internal enum class TourPage { GUIDE, MOUNT, SKY, CAMERA }

internal data class TourChapter(
    val title: String,
    val stops: List<TourStop>,
    val page: TourPage = TourPage.GUIDE,
)

internal class TourPlan(astro: Boolean, uvc: Boolean = false) {
    val chapters = listOf(
        TourChapter("认识工作台", listOf(
            TourStop("navigation", "欢迎使用地平线上",
                "点高亮处只翻页，STOP 仍可急停。\n想直接练习？在「目录」里选无设备演示。"),
            TourStop("tabs", "切换工作区",
                "点标签或图标切换。用星图找目标，赤道仪调指向，导星稳住星点，主相机拍摄。"),
            TourStop("tools", "打开工具中心",
                "点四格图标，查找拍摄准备、导星检查和故障排查工具。点空白处收起。"),
            TourStop("stop", "记住右上角的 STOP",
                "STOP 中止转向和导星脉冲，保留恒星时跟踪。结束导星请点「停止导星」。"),
            TourStop("night", "切换夜间红光",
                "月亮图标可切换红光，野外还要调低屏幕亮度。主题和定时切换在「工具中心 → 外观配色」。"),
        )),
        TourChapter("连接与光学", listOf(
            TourStop("link", "连接赤道仪",
                "点连接状态选蓝牙、USB 或 Wi-Fi，再点可断开。用 Wi-Fi 先连赤道仪热点。"),
            TourStop("tracking", "设置跟踪速率",
                "拍星空通常选恒星时。锁图标能锁住速率菜单和方向键，STOP 仍然有效。"),
            TourStop("pad", "微调指向",
                "展开方向键，点中间的倍率选低速。确认转动安全后按住微调，松手即停，调好后可锁定。"),
            TourStop("source", "选择导星相机",
                "接 OTG 后点相机名，允许 USB 访问。UVC 选免驱，天文相机在导星和主相机中二选一。"),
            TourStop("tool.相机来源", "切换相机用途",
                "结束任务后可重新识别或「选择用途」。单反、微单在「主相机」页连接 USB。"),
            TourStop("tool.设备档案", "保存设备档案",
                "保存焦距、像元尺寸和合并倍数，换设备时切换档案。换焦距或画幅后要复核校准，像素误差不能直接比较。"),
            TourStop("guide.menu", "再点一次「导星」",
                "在导星页再点「导星 ▾」，可查星点、校准和导星助手。先打开「导星设置 → 光学」。"),
            TourStop("optics", "核对光学与曝光",
                "核对光学参数和导星速率，按机型调增益和自动曝光，UVC 选画幅和格式。点「保存并应用」生效，返回则放弃。", 0),
            TourStop("nav.mount", "进入赤道仪控制页",
                "先给镜筒和线缆留出转动空间。在「赤道仪」核对站点、时间和跟踪，再对极轴。"),
        )),
        TourChapter("赤道仪控制", mountTour, TourPage.MOUNT),
        TourChapter("对极轴与寻星", listOf(
            TourStop("tool.三点极轴", "三点对极轴",
                "选导星相机或能回传的单反，核对站点、转向和安全路径。三次解算后，按提示调高度和方位螺栓，再复测。"),
            TourStop("nav.sky", "打开全屏星图",
                "对好极轴后进「星图」，工作区标签会隐藏。找目标前先核对观测地、时间和赤道仪状态。"),
        )),
        TourChapter("离线星图", skyTour, TourPage.SKY),
        TourChapter("选星与导星", listOf(
            TourStop("preview", "放大星点对焦",
                "跟踪稳定后，双指放大，调焦到星点小而清晰。「原始画面」可复位。无画面先查镜盖、连接和曝光。"),
            TourStop("exposure", "调整曝光或间隔",
                "点时间按钮调曝光和增益，UVC 调的是取帧间隔。星核过曝时，缩短曝光或降低增益。"),
            TourStop("noise", "减少 UVC 雪花",
                "先试多帧平均和热像素剔除，再试中值滤波。亮度只影响预览，改分辨率后请重新校准。"),
            TourStop("dark", "遮光拍暗场",
                "盖上镜盖拍暗场，拍完取下。天文相机可自动匹配多档暗场。也可生成冷热像素缺陷图，和扣暗场二选一。"),
            TourStop("pick", "选一颗导星",
                "可自动选星，或轻点远离边缘的清晰圆星。点星点信息查亮度和形状，系统会排除饱和星。"),
            TourStop("start", "校准并开始导星",
                "设备就绪后点「开始导星」。缺少校准时会自动测量两轴移动，请勿触碰设备，等曲线稳定。"),
            TourStop("graph", "读懂误差曲线",
                "RA 是赤经，DEC 是赤纬。RMS 反映近期误差，需填准光学参数。振荡先查对焦和修正力度，丢星先查云、遮挡和断帧。"),
            TourStop("panels", "放大查看星点",
                "点星点图或散点图放大，再点收起。在「导星设置 → 显示」可分别开关曲线和小图。"),
            TourStop("handle", "收起导星面板",
                "点或拖动把手，可展开、只看曲线或收起，导星会继续。调参数可点算法栏或再点「导星」。"),
        )),
        TourChapter("导星调优", listOf(
            TourStop("algorithm", "调整两轴修正",
                "两轴算法、力度和最小移动量先用默认值。只看误差可关脉冲输出，恢复导星前务必打开。", 1),
            TourStop("stars", "检查星点饱和",
                "饱和阈值先用自动，误判时查峰值和削平检测。自动选星亮度上限只影响优先级，仍会排除饱和星。", 2),
            TourStop("lost", "应对丢星",
                "可持续等待或设停止帧数，通量突变时可暂停修正。长期丢星先停止导星，检查画面后重选。", 3),
            TourStop("display", "显示与远程控制",
                "可锁定屏幕方向，开关靶心和小图。仅在可信网络按需启用 PHD2 兼容服务器，改完记得保存。", 4),
            TourStop("tool.星点侦测", "检查星点质量",
                "查看信噪比、峰值和半通量直径 HFD。固定曝光，逐步调焦，HFD 越小通常越清晰。"),
            TourStop("tool.校准数据", "检查两轴校准",
                "核对西向、北向位移和速率，夹角应接近 90°。换设备、转动相机或校准异常时，停导星后清除旧校准再测。"),
            TourStop("tool.导星助手", "打开导星助手",
                "从工具中心或「导星 ▾」进入。拍摄前可测赤道仪表现，拍摄中可看极轴偏差趋势。"),
            TourStop("assistant.monitor", "估算极轴偏差",
                "开启监测，稳定导星 5–10 分钟后看误差和可信度。风和折射会影响估算，调螺栓前用三点极轴复核。", assistantTab = 0),
            TourStop("assistant.measure", "测量漂移与空程",
                "测量会暂停导星修正，请先结束拍摄。测赤纬空程会转轴，需双轴校准、开脉冲输出、关赤道仪空程补偿，采样至少 2 分钟。", assistantTab = 1),
            TourStop("assistant.report", "查看测量报告",
                "结合星点质量、漂移和空程判断原因。只应用匹配当前设备的建议，再导一段时间验证。", assistantTab = 2),
            TourStop("nav.camera", "切到主相机",
                "导星稳定后切到「主相机」，导星会继续。先试拍一张，放大检查星点和构图。"),
        )),
        TourChapter("主相机拍摄", when {
            uvc -> uvcCameraTour
            astro -> astroCameraTour
            else -> cameraTour
        }, TourPage.CAMERA),
        TourChapter("排查与收尾", listOf(
            TourStop("tool.链路总览", "检查设备连接",
                "「链路总览」汇总设备连接和校准状态。也可从导星页的日志打开。"),
            TourStop("tool.相机诊断", "排查卡顿与断连",
                "核对实际分辨率、帧率和到帧间隔。间隔忽长忽短，先查供电和线缆，再试降低分辨率。"),
            TourStop("tool.指令监视", "查看指令与回包",
                "对照指令与回包。连点版本号 10 次打开开发者工具，开始记录，复现问题后停止并导出诊断包。"),
            TourStop("tool.问题反馈", "反馈设备问题",
                "从这里或主页右上角打开「问题反馈」。写下设备和复现步骤，预览后确认提交。自动发送设备统计可单独开关。"),
            TourStop("tool.更新", "查看应用更新",
                "点「应用更新」或左上角版本号，选渠道、看更新内容。请等观测结束再下载安装。"),
            TourStop("tool.使用引导", "结束观测",
                "先结束连拍，再停导星，按需停放赤道仪，确认停稳后断开设备。回看或演示请到「工具中心 → 使用引导」。"),
        )),
    )
    val stops = chapters.flatMap { it.stops }
    fun chapterOf(step: TourStop) = chapters.first { step in it.stops }
    fun resume(target: String?) = stops.indexOfFirst { it.target == target }.coerceAtLeast(0)
}

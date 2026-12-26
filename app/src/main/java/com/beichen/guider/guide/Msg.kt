package com.beichen.guider.guide

/**
 * 报错文案：逐条对着 PHD2 源码写的，措辞和判定条件都尽量照抄。
 *
 * 为什么集中在一处：这些字符串散在引擎各处，改起来容易走样；集中以后
 * 「哪一句对应 PHD2 的哪一行」一目了然，也方便以后补。
 *
 * 对照的 PHD2 源码（C:\Users\17278\phd2src\phd2-master\src）：
 *  - 丢星原因：guider_multistar.cpp:403-419（StarStatusStr）
 *  - 导星中丢星/校准中丢星：guider.cpp:1317-1364
 *  - 脉冲限长三档告警：scope.cpp:661-722（AlertLimitReached）
 *  - 校准失败三类：scope.cpp:1276（RA）、:1501（回差）、:1550（DEC）
 *  - 校准步骤状态：scope.cpp:1283 / 1356 / 1440 / 1479 / 1557 / 1755
 *  - 校准速率变了：mount.cpp:1280-1283
 *  - 自动选星失败：phdcontrol.cpp:403、guider_multistar.cpp:403-419
 */
object Msg {

    // ---------------------------------------------------------------- 丢星（guider_multistar.cpp:403-419）

    /** _("No star found") */
    val STAR_NO_STAR = "丢星：搜索区域里没有星（可能云、露水、抖动，或星点已跑出视场）"
    /** _("Star lost - low SNR") */
    fun starLowSnr(snr: Double, min: Double) =
        "丢星：SNR 不足（本帧 %.1f < 门槛 %.1f）".format(snr, min)
    /** _("Star lost - low mass") */
    fun starLowMass(mass: Double) = "丢星：星点质量不足（mass %.0f）".format(mass)
    /** _("Star lost - low HFD") / 反过来 HFD 过大也归这一类 */
    fun starBadHfd(hfd: Double, min: Double, max: Double) =
        "丢星：星点尺寸不对（HFD %.1f，要求 %.1f–%.1f）".format(hfd, min, max)
    /** _("Star too near edge") */
    val STAR_NEAR_EDGE = "丢星：星点太靠近画面边缘（PHD2 要求离边 ≥ 搜索区域 + 15px）"
    /** _("Star lost - mass changed") */
    fun starMassChanged(old: Double, now: Double, pct: Int) =
        "丢星：星点质量突变（%.0f → %.0f，超过 %d%%，可能是云/月面/热像素）".format(old, now, pct)
    /** _("No star selected") —— 还没选星就想导星 */
    val STAR_NOT_SELECTED = "还没选主星：先点一颗星或按「自动选星」"

    // ---------------------------------------------------------------- 导星/校准流程（guider.cpp、phdcontrol.cpp）

    /** _("star lost")，导星中（guider.cpp:1340-1359） */
    fun starLost(radius: Int, detected: Int) =
        "被导星丢失：主星不在 ±%dpx 搜索区域（本帧检出 %d 颗），正在重新搜索".format(radius, detected)
    /** _("Recovering")（guider_multistar.cpp:1016） */
    val RECOVERING = "重新捕获主星中…"
    fun reacquired(snr: Double, hfd: Double) =
        "重新捕获主星 SNR %.1f HFD %.1f，锁定点已移到当前位置".format(snr, hfd)
    /** 校准中丢星：guider.cpp:1336 "Star lost during calibration... blundering on" */
    fun starLostInCalib(step: String) =
        "校准中连续丢星（%s）：会继续发脉冲重新搜索，始终找不回才中止。检查云量/露水/赤道仪是否被碰"
    /** _("could not start calibration")（phdcontrol.cpp:463） */
    val CAL_CANNOT_START = "校准起不来：没有可用的星点或赤道仪不在跟踪"
    /** _("could not start guiding")（phdcontrol.cpp:491） */
    val GUIDE_CANNOT_START = "导星起不来：检查相机是否出图、赤道仪是否连上"
    /** pastel: _("timed-out waiting for guider to settle")（phdcontrol.cpp:560） */
    val SETTLE_TIMEOUT = "等稳定超时：星点一直在动，导星暂时没法开始"
    /** _("Stopped Guiding")（guider.cpp:1290） */
    val STOPPED = "导星已停止"

    // ---------------------------------------------------------------- 校准失败三类（scope.cpp）

    /** scope.cpp:1276 "RA Calibration Failed: star did not move enough" */
    fun calRaFailed(dist: Double, target: Double, steps: Int, max: Int) =
        "RA 校准失败：星点移动不足（%.1fpx / 目标 %.0fpx，已走 %d 步，上限 %d 步）。检查导星速率档位、线缆是否缠住、赤道仪是否在跟踪"
            .format(dist, target, steps, max)
    /** scope.cpp:1550 "DEC Calibration Failed: star did not move enough" */
    fun calDecFailed(dist: Double, target: Double, steps: Int, max: Int) =
        "DEC 校准失败：星点移动不足（%.1fpx / 目标 %.0fpx，已走 %d 步，上限 %d 步）。多半是 Dec 空程太大或减速比/导星速率不对"
            .format(dist, target, steps, max)
    /** scope.cpp:1501 "Backlash Clearing Failed: star did not move enough" */
    val CAL_BACKLASH_FAILED = "清除回差失败：星点几乎没动（PHD2 同判据：走不到 3px 就判失败）"
    /** scope.cpp:1376-1378 "Advisory: Little or no east movement..." */
    val CAL_EAST_LITTLE_MOVE = "提醒：往回打时星点几乎没动，回差可能很大，导星会受影响（详见「查看校准数据」）"
    /** scope.cpp:1669 "Advisory: Calibration successful but little or no south movement..." */
    val CAL_SOUTH_LITTLE_MOVE = "提醒：校准成功，但往南几乎没动 → 导星大概率不稳。多数是导星线接触不良或 Dec 空程过大"
    /** scope.cpp:1788 _("Calibration complete") */
    val CAL_COMPLETE = "校准完成"

    // ---------------------------------------------------------------- 校准步骤（scope.cpp 的 CalibrationStatus 文案）

    fun westStep(step: Int, dist: Double) = "西校准：第 %d 步，累计 %.1fpx".format(step, dist)
    fun eastStep(step: Int, dist: Double) = "东校准（回打）：第 %d 步，累计 %.1fpx".format(step, dist)
    fun clearBacklashStep(step: Int) = "清除回差：第 %d 步".format(step)
    fun northStep(step: Int, dist: Double) = "北校准：第 %d 步，累计 %.1fpx".format(step, dist)
    fun nudgeNorth(step: Int) = "回打补正：第 %d 步".format(step)

    // ---------------------------------------------------------------- 脉冲限长告警（scope.cpp:661-722）

    /** scope.cpp:706 "Your %s is preventing PHD from making adequate corrections..." */
    fun maxPulseTooSmall(axis: String, ms: Int) =
        "${axis}最大脉冲 ${ms}ms 偏小，正在挡住修正量，建议检查设置或恢复默认 2500ms"
    /** scope.cpp:668 / 683 "PHD2 is not able to make sufficient corrections in ..." */
    fun cantCorrect(axis: String) =
        "%s 修正量不足：已经用到最大脉冲还压不住。检查导星线是否缠住、重新校准、排查赤道仪机械".format(axis)
    /** scope.cpp:718 "Even using the maximum moves, PHD2 can't properly correct..." */
    fun cantCorrectAtMax(axis: String, ms: Int) =
        "${axis}就算用满 ${ms}ms 也追不上这次的星点位移，导星精度会一直受影响"

    // ---------------------------------------------------------------- 校准与当前设置不一致（mount.cpp:1280-1306）

    fun guideRateChanged(oldX: Double, nowX: Double) =
        "导星速率已改变（%.2f× → %.2f×）。停止导星后，前往「工具中心 → 校准数据 → 清除校准」，下次导星会重新校准。".format(oldX, nowX)
    val PIXEL_SCALE_MISMATCH = "像元比例和上次校准时不一致：重新校准才能恢复正确导星"

    // ---------------------------------------------------------------- 选星（phdcontrol.cpp:403）

    /** _("failed to find a suitable guide star") */
    val AUTOSELECT_FAILED = "自动选星失败：画面里没有满足条件的星（PHD2: failed to find a suitable guide star）"
    val AUTOSEL_NO_STAR = "自动选星失败：这一帧一颗星都没检出，先查曝光/对焦/增益"
    val AUTOSEL_SATURATED = "自动选星失败，候选星均已饱和，请缩短曝光或降低增益后重试"
    fun autoselNearEdge(n: Int) =
        "自动选星失败：%d 颗星全在边缘（离边小于校准位移余量），把星场挪到画面中间".format(n)
    fun autoselLowSnr(n: Int, min: Double) =
        "自动选星失败：%d 颗星 SNR 都不够（门槛 %.1f），把曝光或增益调高些".format(n, min)
    fun autoselBadHfd(n: Int, min: Double, max: Double) =
        "自动选星失败：%d 颗星 HFD 不在 %.1f–%.1f（对焦没对好）".format(n, min, max)
    fun selected(x: Double, y: Double) = "已选中星点 (%.1f, %.1f)".format(x, y)
    /** guider_multistar.cpp:512 _("Auto-selected star at (%.1f, %.1f)") */
    fun autoSelected(x: Double, y: Double) = "自动选星 (%.1f, %.1f)".format(x, y)

    // ---------------------------------------------------------------- 相机/取帧

    /** cam_wdm.cpp / camera.cpp 的对等说法：没帧就是相机停了 */
    val CAMERA_NO_FRAMES = "相机没有新帧：可能断线、被别的 App 占用，或曝光时间超过 4 秒"
    val CAMERA_BLACK_FRAMES = "相机连续出全黑帧：供电不足或曝光没起来，已自动丢弃"
}

package com.beichen.guider.ui

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.astro.AstroCameraController
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.guide.AlgoSpecs
import com.beichen.guider.guide.GuideEngine
import com.beichen.guider.util.Prefs
import java.util.Locale

internal data class DeveloperSnapshot(
    val camera: String,
    val stream: String,
    val mount: String,
    val performance: String,
    val guiding: String,
    val monitorSeq: Long?,
    val canCapture: Boolean,
    val config: String,
    val health: String,
)

/** 读取已发布的状态，不发设备命令，也不直接记录链路名、相机产品名或设备档案。 */
internal class DeveloperSampler {
    private var lastTime = 0L
    private var lastCpu = 0L

    private fun Double.one() = String.format(Locale.ROOT, "%.1f", this)

    fun read(
        prefs: Prefs, engine: GuideEngine, source: String, astro: AstroCameraController?,
        main: String, dark: String, frame: FrameHub.Frame?, uvcFormat: String?,
    ): DeveloperSnapshot {
        val now = SystemClock.elapsedRealtime()
        val cpu = Process.getElapsedCpuTime()
        val cpuPct = if (lastTime == 0L || now <= lastTime) null else 100L * (cpu - lastCpu) / (now - lastTime)
        lastTime = now
        lastCpu = cpu
        val heap = Runtime.getRuntime().run { (totalMemory() - freeMemory()) / 1048576 }
        val native = Debug.getNativeHeapAllocatedSize() / 1048576
        val s = FrameHub.stats()
        val format = astro?.format
        val m = engine.monitor
        val client = Core.client
        val uvc = prefs.uvcDenoise
        val sat = prefs.starSaturation
        val status = when {
            FrameHub.remoteStopped -> "远程停采"
            FrameHub.publishPaused -> "暂停送帧"
            astro?.recovering == true -> "恢复中"
            FrameHub.isStreamFresh() -> "收帧中"
            frame == null -> "等待首帧"
            else -> "暂无新帧"
        }
        val size = if (frame != null) "${frame.width}×${frame.height}" else "—"
        val mode = format?.description ?: when (source) {
            "UVC" -> "$uvcFormat · 8 位 · 平均 ${frame?.uvcSamples ?: 0} 帧"
            "Camera2", "Demo" -> "8 位"
            else -> "等待相机"
        }
        val age = frame?.let { (System.currentTimeMillis() - it.timestampMs).coerceAtLeast(0) }
        val (mean, corrected) = frame?.let { sampledLuma(it) } ?: (-1.0 to -1.0)
        val metrics = if (mean >= 0) "  ·  亮度 ${mean.one()} / ${corrected.one()}" else ""
        val transport = client.diagnosticTransport
        val link = if (client.isReady()) transport else "未连接"
        fun params(axis: String, id: Int) = AlgoSpecs.of(id).indices.joinToString(",") {
            AlgoSpecs.read(prefs, axis, id, it).toString()
        }
        val dec = if (prefs.decAlgo == 5) 4 else prefs.decAlgo
        val config = listOf(
            "source=$source", "main=$main", "depth=${prefs.guideDepthMode}", "output=${format?.let(ConnectionDiagnostics::output) ?: uvcFormat}",
            "bits=${format?.bits}", "estimate=${format?.estimate}", "align=${format?.alignment}",
            "hwBin=${format?.hardwareBin}", "bin=${prefs.binning}", "exposureMs=${prefs.exposureMs}",
            "astroGain=${prefs.astroGain}", "dark=$dark", "uvcRequested=${prefs.uvcFormat}",
            "average=${uvc.frames}", "hotPixels=${uvc.hotPixels}", "median=${uvc.median}",
            "whitePoint=${prefs.uvcWhitePoint}", "focalMm=${prefs.focalMm}", "pixelUm=${prefs.pixelUm}",
            "detectBin=${prefs.detectBin}", "minSnr=${prefs.minStarSnr}", "minHfd=${prefs.minStarHfd}",
            "maxHfd=${prefs.maxStarHfd}", "limitPercent=${sat.limitPercent}",
            "preferredPercent=${sat.preferredPercent}", "flatTop=${sat.detectFlatTop}",
            "multi=${prefs.useMultiStar}", "maxStars=${prefs.maxStars}", "regionPx=${prefs.searchRegionPx}",
            "massCheck=${prefs.massChangeDetect}", "massPct=${prefs.massChangePct}",
            "ra=${prefs.raAlgo}", "raParams=${params("RA", prefs.raAlgo)}",
            "dec=$dec", "decParams=${params("DEC", dec)}", "decMode=${prefs.decGuideMode}",
            "maxRaMs=${prefs.maxRaPulseMs}", "maxDecMs=${prefs.maxDecPulseMs}",
            "rateX=${prefs.pulseRateX}", "outputEnabled=${prefs.guideOutput}",
            "calibrated=${engine.calibrated}", "transport=$transport",
        ).joinToString("\t")
        val health = listOf(
            "seq=${frame?.seq}", "width=${frame?.width}", "height=${frame?.height}",
            "wideBits=${frame?.wideBits}", "scale=${frame?.pixelScaleFactor}", "samples=${frame?.uvcSamples}",
            "ageMs=$age", "streamFresh=${FrameHub.isStreamFresh()}", "publishedFresh=${FrameHub.isCameraFresh()}",
            "paused=${FrameHub.publishPaused}", "remoteStopped=${FrameHub.remoteStopped}",
            "recovering=${astro?.recovering == true}", "received=${s.frames}", "fps=${s.fps.one()}",
            "avgGapMs=${s.avgMs.one()}", "maxGapMs=${s.maxMs}", "expectedMs=${FrameHub.expectedFrameGapMs}",
            "mean8=${mean.one()}", "processed8=${corrected.one()}", "mount=${client.isReady()}",
            "tx=${client.txCount}", "rx=${client.rxCount}", "timeouts=${client.timeoutCount}", "rttMs=${client.lastRttMs}",
            "guide=${engine.state}", "monitorSeq=${m?.frameSeq}", "rms=${engine.lastRmsArcsec.one()}",
            "arcsecPerPx=${engine.arcsecPerPixel()}", "groupSearchPx=${engine.verifiedSearchLimit()}",
            "uvcAnchored=${engine.uvcSampling.scale()?.anchored}",
            "heapMiB=$heap", "nativeMiB=$native", "cpuPct=$cpuPct",
        ).joinToString("\t")
        return DeveloperSnapshot(
            "导星  $source  ·  $size  ·  $mode\n主相机  $main  ·  暗场 $dark$metrics",
            "$status  ·  ${s.fps.one()} fps  ·  平均 / 最长间隔 ${s.avgMs.one()} / ${s.maxMs} ms\n" +
                "最近发布 #${frame?.seq ?: "—"}  ·  ${age?.let { "$it ms 前" } ?: "未收到"}  ·  累计 ${s.frames} 帧",
            "赤道仪  $link  ·  往返 ${client.lastRttMs.takeIf { it >= 0 } ?: "—"} ms  ·  超时 ${client.timeoutCount}\n" +
                "发送 ${client.txCount}  ·  接收 ${client.rxCount}",
            "进程 CPU ${cpuPct ?: "—"}%（单核）  ·  Java 堆 $heap MiB  ·  原生堆 $native MiB",
            "${engine.state}  ·  ${if (engine.calibrated) "已校准" else "未校准"}  ·  RMS ${engine.lastRmsArcsec.one()}″\n" +
                (m?.let { "#${it.frameSeq}   ${it.brief()}\n${it.primaryPeak?.detail.orEmpty()}" } ?: "暂无星点测量"),
            m?.frameSeq, FrameHub.recorder?.let(FrameHub::canCapture) == true, config, health,
        )
    }

    // 采样至多约 4096 个点，归一到 8 位，避免周期性变暗排查时把显示拉伸当作入流变化。
    private fun sampledLuma(f: FrameHub.Frame): Pair<Double, Double> {
        val size = minOf(f.width * f.height, f.data.size)
        if (size <= 0) return -1.0 to -1.0
        val input = f.sourceLuma?.takeIf { it.size >= size } ?: f.data
        val wide = f.sourceWide ?: f.wide
        var raw = 0L
        var processed = 0L
        var n = 0
        for (i in 0 until size step (size + 4095) / 4096) {
            raw += wide?.getOrNull(i)?.let { (it.toInt() and 65535) ushr 8 } ?: (input[i].toInt() and 255)
            processed += f.wide?.getOrNull(i)?.let { (it.toInt() and 65535) ushr 8 } ?: (f.data[i].toInt() and 255)
            n++
        }
        return raw.toDouble() / n to processed.toDouble() / n
    }
}

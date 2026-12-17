package com.beichen.guider.camera.astro

import java.security.MessageDigest
import kotlin.math.pow
import kotlin.math.roundToInt

/** QHY5-II 系列 FX2 控制传输。端点、时钟和固件来源见 assets/qhy/NOTICE.txt。 */
internal fun interface QhyControl {
    fun transfer(type: Int, request: Int, value: Int, index: Int, data: ByteArray): Int
}

internal enum class QhySensor(val model: String, val height: Int, val pixelUm: Double, val color: Boolean = false) {
    M001("QHY5-II", 1024, 5.2),
    M034("QHY5L-II-M", 960, 3.75),
    M034_COLOR("QHY5L-II-C", 960, 3.75, true);

    fun caps() = AstroCameraCapabilities(
        AstroVendor.QHY, model, 1280, height, pixelUm, color,
        10_000L, 30_000_000L, 0, 1000, listOf(1, 2, 4)
    )
}

internal class Qhy5Protocol(private val usb: QhyControl) {
    companion object {
        const val VID = 0x1618
        const val BOOT = 0x0920
        const val READY = 0x0921
        const val FIRMWARE = "qhy/qhy5ii_fx2.bin"
        const val SEQUENCE = "qhy/mt9m034_linear.bin"
    }

    private fun checked(request: Int, data: ByteArray, index: Int = 0, value: Int = 0, read: Boolean = false) {
        val n = usb.transfer(if (read) 0xc0 else 0x40, request, value, index, data)
        check(n == data.size) {
            "QHY USB 请求 0x%02X，地址 0x%04X，传输 %d/%d 字节，请检查 OTG 供电或重新插拔".format(
                request, if (request == 0xa0) value else index, n, data.size
            )
        }
    }

    private fun verify(data: ByteArray, hash: String) {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        check(digest.joinToString("") { "%02x".format(it) } == hash) { "QHY 初始化数据校验失败" }
    }

    /** 只允许已确认的 1618:0920。FX2 固件写入易失 RAM，断电即清除。 */
    fun boot(vid: Int, pid: Int, image: ByteArray) {
        require(vid == VID && pid == BOOT)
        verify(image, "a2c0cd28e1e6fe3d1a6ebbc6c170dddf9490644cb6fbcd7c31ec1823ed8c197c")
        checked(0xa0, byteArrayOf(1), value = 0xe600)
        for (addr in image.indices step 64) {
            checked(0xa0, image.copyOfRange(addr, minOf(addr + 64, image.size)), value = addr)
        }
        // 不在 finally 中启动 CPU，传输不完整时必须重新插拔。
        checked(0xa0, byteArrayOf(0), value = 0xe600)
    }

    fun identify(): QhySensor {
        val id = ByteArray(16)
        checked(0xca, id, index = 0x10, read = true)
        val subtype = id[0].toInt() and 255
        val color = id[1].toInt() and 255
        return when {
            subtype == 1 -> QhySensor.M001
            subtype == 6 && color == 0 -> QhySensor.M034
            subtype == 6 && color == 1 -> QhySensor.M034_COLOR
            else -> error("暂不支持此 QHY 子型号（传感器 $subtype，颜色 $color），请提供相机型号和诊断")
        }
    }

    private fun reg(address: Int, value: Int) =
        checked(0xbb, byteArrayOf((value ushr 8).toByte(), value.toByte()), index = address)

    private fun registers(vararg pairs: Int) {
        for (i in pairs.indices step 2) reg(pairs[i], pairs[i + 1])
    }

    fun initialize(sensor: QhySensor, readAsset: (String) -> ByteArray) {
        val linear = if (sensor != QhySensor.M001) readAsset(SEQUENCE).also {
            verify(it, "8b24c1249b712ca69c8d43af3c6ff01dfa6e1ca3acf8d78916458f7167710e6d")
        } else null
        stop()
        if (linear != null) checked(0xcd, byteArrayOf(0)) // RAW8
        checked(0xc8, byteArrayOf(1)) // 24 MHz
        if (linear == null) {
            // MT9M001 全幅，水平消隐 1509，快门延迟 0。
            registers(1, 20, 2, 12, 3, 1023, 4, 1279, 5, 1509, 0x0c, 0, 0x22, 0, 0x23, 0)
            return
        }
        registers(0x301a, 1, 0x301a, 0x10d8)
        Thread.sleep(100)
        reg(0x3088, 0x8000)
        for (i in linear.indices step 2) {
            reg(0x3086, ((linear[i].toInt() and 255) shl 8) or (linear[i + 1].toInt() and 255))
        }
        // MT9M034 线性读出、黑电平和模拟前端推荐值。
        registers(
            0x309e, 0x018a, 0x301a, 0x10d8, 0x3082, 0x0029, 0x301e, 0x00c8,
            0x3eda, 0x0f03, 0x3ede, 0xc007, 0x3ed8, 0x01ef, 0x3ee2, 0xa46b,
            0x3ee0, 0x067d, 0x3edc, 0x0070, 0x3044, 0x0404, 0x3ee6, 0x4303,
            0x3ee4, 0xd208, 0x3ed6, 0x00bd, 0x3ee6, 0x8303, 0x30e4, 0x6372,
            0x30e2, 0x7253, 0x30e0, 0x5470, 0x30e6, 0xc4cc, 0x30e8, 0x8050
        )
        Thread.sleep(1)
        // PLL 42/(14*1*3) = 1，全幅 1280×960，行长 3150。
        registers(
            0x302a, 14, 0x302c, 1, 0x302e, 3, 0x3030, 42, 0x3082, 0x29,
            0x30b0, 0x1330, 0x305e, 32, 0x3012, 32, 0x3064, 0x1802,
            0x3002, 4, 0x3004, 4, 0x3006, 963, 0x3008, 1283,
            0x300a, 990, 0x300c, 3150, 0x301a, 0x10dc
        )
    }

    fun configure(sensor: QhySensor, exposureUs: Long, gain: Int) {
        val m001 = sensor == QhySensor.M001
        val clocks = exposureUs.coerceIn(10_000L, 30_000_000L) * 24 + if (m001) 180 else 0
        val row = if (m001) 1280 + 225 + 1509 else 3150
        val maxLines = if (m001) 15_000 else 65_000
        val lines = ((clocks + row / 2) / row).toInt().coerceIn(1, maxLines)
        val extraMs = ((clocks - lines * row + 12_000) / 24_000).coerceAtLeast(0).toInt()
        stop() // 清除之前的长曝光计时
        reg(if (m001) 9 else 0x3012, lines)
        val level = gain.coerceIn(0, 1000) / 1000.0
        if (m001) {
            val step = (level * 47).roundToInt()
            reg(0x35, if (step <= 24) 8 + step else 0x51 + step - 25)
        } else {
            // 优先使用模拟增益，其余由全局数字增益补足（单位 1/32）。
            val factor = (if (sensor.color) 31.0 else 63.0).pow(level)
            val analog = when {
                factor >= 8 -> 3
                factor >= 4 -> 2
                factor >= 2 -> 1
                else -> 0
            }
            reg(0x30b0, (if (extraMs > 0) 0x5300 else 0x1300) or (analog shl 4))
            reg(0x305e, (32 * factor / (1 shl analog)).roundToInt())
        }
        if (extraMs > 0) {
            checked(0xc1, byteArrayOf(0, (extraMs ushr 16).toByte(), (extraMs ushr 8).toByte(), extraMs.toByte()))
        }
    }

    fun start() = checked(0xb3, byteArrayOf(100))
    fun stop() = checked(0xc1, ByteArray(4))
}

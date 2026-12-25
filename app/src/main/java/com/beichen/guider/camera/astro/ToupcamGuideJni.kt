package com.beichen.guider.camera.astro

import android.util.Log

/**
 * ToupTek（图谱及贴牌生态）原生 JNI 桥接（仅 arm64-v8a 存在 libtoupcam_guide.so）。
 */
internal object ToupcamGuideJni {
    private const val TAG = "ToupcamGuideJni"

    @Volatile
    private var loaded: Boolean? = null

    fun isAvailable(): Boolean {
        loaded?.let { return it }
        val ok = try {
            System.loadLibrary("toupcam_guide")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "libtoupcam_guide unavailable on this ABI: ${t.message}")
            false
        }
        loaded = ok
        return ok
    }

    external fun nativeOpen(fd: Int, vid: Int, pid: Int): Long
    external fun nativeGetModelName(handle: Long): String
    external fun nativeQueryCaps(handle: Long): IntArray
    external fun nativeGetPipelineInfo(handle: Long): String
    external fun nativeSetTriggerMode(handle: Long, on: Boolean): Boolean
    external fun nativeTrigger(handle: Long): Boolean
    external fun nativeCancelTrigger(handle: Long)
    external fun nativeStartPull(handle: Long): Boolean
    external fun nativeDepthInfo(handle: Long): IntArray
    external fun nativeRawPattern(handle: Long, wide: Boolean): String?
    external fun nativeSetBitDepth(handle: Long, bits: Int): Boolean
    external fun nativeWaitGrey8(handle: Long, waitMs: Int, outBuf: ByteArray, outDim: IntArray): Int
    external fun nativeWaitGrey16(handle: Long, waitMs: Int, outBuf: ByteArray, outDim: IntArray): Int
    external fun nativeSetExposureUs(handle: Long, exposureUs: Long): Boolean
    external fun nativeSetGain(handle: Long, gain: Int): Boolean
    external fun nativeSetBinning(handle: Long, bin: Int): Boolean
    external fun nativeStop(handle: Long)
    external fun nativeClose(handle: Long)
}

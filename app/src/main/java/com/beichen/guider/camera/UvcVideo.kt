package com.beichen.guider.camera

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.Closeable

/** 单线程使用。按实际采集时间写无声 AVC，慢 USB 或丢帧不会导致快放。 */
internal class UvcVideo(context: Context, private val w: Int, private val h: Int) : Closeable {
    private val info = MediaCodec.BufferInfo()
    private val row = ByteArray(2 * w)
    private val media = UvcMedia(context, video = true)
    private val codec: MediaCodec
    private val muxer: MediaMuxer
    private var track = -1
    private var firstAttemptUs = -1L
    private var originUs = -1L
    private var lastPts = -1L
    private var samples = 0
    private var closed = false

    init {
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 5).coerceIn(1_000_000, 40_000_000))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                muxer = media.muxer()
            } catch (e: Throwable) {
                codec.release()
                throw e
            }
        } catch (e: Throwable) {
            media.close()
            throw e
        }
    }

    /** 编码器忙时丢弃本帧，不能在相机回调中等它。 */
    fun write(bytes: ByteArray, timeUs: Long) {
        if (firstAttemptUs < 0) firstAttemptUs = timeUs
        drain()
        val slot = codec.dequeueInputBuffer(10_000)
        if (slot < 0) {
            val lastSuccess = if (originUs < 0) firstAttemptUs else originUs + lastPts
            check(timeUs - lastSuccess < 3_000_000) { "视频编码超时" }
            return
        }
        val image = checkNotNull(codec.getInputImage(slot)) { "编码器不支持 YUV 输入" }
        check(image.planes.size == 3)
        image.planes.forEachIndexed { i, plane ->
            UvcPixels.writePlane(bytes, w, h, i, plane.buffer, plane.rowStride, plane.pixelStride, row)
        }
        if (originUs < 0) originUs = timeUs
        lastPts = maxOf(timeUs - originUs, lastPts + 1)
        codec.queueInputBuffer(slot, 0, bytes.size, lastPts, 0)
        drain()
    }

    fun finish(): UvcSaved {
        check(lastPts >= 0) { "未收到可保存的视频帧" }
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (true) {
            check(SystemClock.elapsedRealtime() < deadline) { "视频编码超时" }
            drain()
            val slot = codec.dequeueInputBuffer(10_000)
            if (slot >= 0) {
                codec.queueInputBuffer(slot, 0, 0, lastPts + 33_333, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
        }
        drain(deadline)
        check(samples > 0) { "视频没有有效画面" }
        muxer.stop()
        return media.publish()
    }

    private fun drain(deadline: Long? = null) {
        while (true) {
            if (deadline != null) check(SystemClock.elapsedRealtime() < deadline) { "视频保存超时" }
            val slot = codec.dequeueOutputBuffer(info, if (deadline == null) 0L else 10_000L)
            when {
                slot == MediaCodec.INFO_TRY_AGAIN_LATER -> if (deadline == null) return
                slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(track == -1)
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                slot >= 0 -> {
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            muxer.writeSampleData(track, checkNotNull(codec.getOutputBuffer(slot)), info)
                            samples++
                        }
                    } finally {
                        codec.releaseOutputBuffer(slot, false)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            codec.release()
        } finally {
            try { muxer.release() } finally { media.close() }
        }
    }
}

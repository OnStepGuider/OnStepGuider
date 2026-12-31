package com.beichen.guider.camera

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import kotlin.math.abs
import kotlin.math.max

/**
 * 系统相机预览（Camera2）。
 *
 * 为什么走 Camera2 而不是自己啃 UVC：Android 9 起系统允许把 UVC 摄像头注册成「外部相机」
 * （CameraCharacteristics.LENS_FACING == LENS_FACING_EXTERNAL）。走这条通道只要 CAMERA
 * 运行时权限，一次「允许」就够，不需要 UsbManager 那个总被 ROM 拦掉的 USB 授权框。
 * 手机上那些能直接出画面的 OTG 相机 App，多数就是这么做的。
 *
 * 预览走 TextureView；同一会话再挂一路 ImageReader(YUV_420_888)，把 Y 平面送进 FrameHub，
 * 星点检测只认前 w*h 字节当灰度图，刚好对得上。
 */
class Camera2Preview(private val ctx: Context, private val host: FrameLayout) {

    /** (是否已开着, 给日志的一句话) */
    var onState: ((Boolean, String?) -> Unit)? = null

    private val manager = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    @Volatile private var reader: ImageReader? = null
    @Volatile private var streamingReader: ImageReader? = null
    private var texture: TextureView? = null

    @Volatile private var wantId: String? = null
    private var opening = false
    private var frameSize: Size = Size(640, 480)
    private var lastNote = ""

    val isRunning: Boolean get() = device != null

    val currentCameraId: String? get() = wantId

    // ------------------------------------------------------------------ 预览控件

    private fun ensureTexture(): TextureView {
        texture?.let { if (it.parent == null) host.addView(it, 0, match()); return it }
        val tv = TextureView(ctx).apply {
            layoutParams = match()
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    wantId?.let { openNow(it) }
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    // 用户已切至 UVC 时，旧 TextureView 的销毁不能再重置正在导星的 FrameHub。
                    if (wantId != null) closeSession(keepSelection = true)
                    return true
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        host.addView(tv, 0, match())
        texture = tv
        return tv
    }

    private fun match() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    )

    // ------------------------------------------------------------------ 开关

    fun open(cameraId: String) {
        wantId = cameraId
        val tv = ensureTexture()
        if (tv.isAvailable) {
            Thread { if (!openNow(cameraId) && wantId == cameraId) wantId = null }.start()
        }
    }

    private fun ensureHandler(): Handler {
        var h = handler
        if (h == null) {
            val t = HandlerThread("ext-cam").also { it.start() }
            thread = t
            h = Handler(t.looper)
            handler = h
        }
        return h!!
    }

    @Suppress("MissingPermission")
    @Synchronized
    private fun openNow(cameraId: String): Boolean {
        if (wantId != cameraId) return false
        if (device?.id == cameraId) return true
        closeSession(keepSelection = true)
        val tv = texture ?: return false
        if (!tv.isAvailable) {
            // 等 SurfaceTextureListener 回调里再开
            return false
        }
        opening = true
        EquipmentUsage.systemCamera(Stage.OPEN)
        return try {
            val chars = manager.getCameraCharacteristics(cameraId)
            val external = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_EXTERNAL
            val source = if (external) DarkSource.temporary() else DarkSource.stable("camera2:$cameraId")
            val uvc = if (external) FrameHub.UvcInput(darkSource = source) else null
            frameSize = pickSize(chars)
            val st = tv.surfaceTexture ?: return false
            st.setDefaultBufferSize(frameSize.width, frameSize.height)
            reader?.close()
            reader = ImageReader.newInstance(
                frameSize.width, frameSize.height, ImageFormat.YUV_420_888, 3
            ).also { r -> r.setOnImageAvailableListener({ pushFrame(it, uvc, source) }, ensureHandler()) }

            val target = reader
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    synchronized(this@Camera2Preview) {
                        if (reader !== target || wantId != cameraId) {
                            cam.close()
                            return
                        }
                        device = cam
                        opening = false
                    }
                    createSession(cam)
                }

                override fun onDisconnected(cam: CameraDevice) {
                    if (reader !== target) return cam.close()
                    EquipmentUsage.systemCamera(if (streamingReader === target) Stage.LOST else Stage.FAILED)
                    device = null
                    opening = false
                    cam.close()
                    note("相机被拔出或抢占")
                }

                override fun onError(cam: CameraDevice, error: Int) {
                    if (reader !== target) return cam.close()
                    EquipmentUsage.systemCamera(if (streamingReader === target) Stage.LOST else Stage.FAILED)
                    device = null
                    opening = false
                    cam.close()
                    note("相机打开失败（错误码 $error）")
                }
            }, ensureHandler())
            true
        } catch (t: Throwable) {
            opening = false
            EquipmentUsage.systemCamera(Stage.FAILED)
            note("打不开相机 $cameraId：${t.javaClass.simpleName} ${t.message ?: ""}")
            false
        }
    }

    private fun createSession(cam: CameraDevice) {
        try {
            val surfTexture = Surface(texture!!.surfaceTexture)
            val outputs = mutableListOf<Surface>(surfTexture)
            reader?.surface?.let { outputs.add(it) }
            cam.createCaptureSession(outputs, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (cam !== device) return s.close()
                    session = s
                    try {
                        val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surfTexture)
                            reader?.surface?.let { addTarget(it) }
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        }.build()
                        s.setRepeatingRequest(req, null, ensureHandler())
                        note("预览已开（${frameSize.width}×${frameSize.height}）")
                        onState?.invoke(true, "预览已开（${frameSize.width}×${frameSize.height}）")
                    } catch (t: Throwable) {
                        if (cam === device) EquipmentUsage.systemCamera(Stage.FAILED)
                        note("出图失败：${t.message}")
                    }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    if (cam === device) EquipmentUsage.systemCamera(Stage.FAILED)
                    note("会话配置失败")
                    onState?.invoke(false, "会话配置失败")
                }
            }, ensureHandler())
        } catch (t: Throwable) {
            if (cam === device) EquipmentUsage.systemCamera(Stage.FAILED)
            note("建会话失败：${t.message}")
            onState?.invoke(false, "建会话失败")
        }
    }

    @Synchronized
    fun closeSession(keepSelection: Boolean = false) {
        if (!keepSelection) wantId = null
        try {
            session?.stopRepeating()
            session?.close()
        } catch (_: Throwable) {
        }
        session = null
        try {
            device?.close()
        } catch (_: Throwable) {
        }
        device = null
        try {
            reader?.close()
        } catch (_: Throwable) {
        }
        reader = null
        streamingReader = null
        FrameHub.reset()
    }

    fun release() {
        closeSession()
        try {
            texture?.let { host.removeView(it) }
        } catch (_: Throwable) {
        }
        texture = null
        thread?.quitSafely()
        thread = null
        handler = null
    }

    // ------------------------------------------------------------------ 帧

    private fun pushFrame(r: ImageReader, uvc: FrameHub.UvcInput?, source: String) {
        val img = try {
            r.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return
        try {
            val w = img.width
            val h = img.height
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixStride = plane.pixelStride
            val out = ByteArray(w * h)
            if (rowStride == w && pixStride == 1) {
                buf.get(out)
            } else {
                val rowBytes = ByteArray(rowStride)
                for (y in 0 until h) {
                    val pos = y * rowStride
                    if (pos + rowStride > buf.limit()) break
                    buf.position(pos)
                    buf.get(rowBytes, 0, rowStride)
                    if (pixStride == 1) {
                        System.arraycopy(rowBytes, 0, out, y * w, w)
                    } else {
                        for (x in 0 until w) out[y * w + x] = rowBytes[x * pixStride]
                    }
                }
            }
            if (uvc != null) uvc.push(out, w, h) { reader === r }
            else FrameHub.push(out, w, h, darkSource = source) { reader === r }
            if (streamingReader !== r && reader === r && device != null) {
                streamingReader = r
                EquipmentUsage.systemCamera(Stage.CONNECTED)
            }
        } catch (_: Throwable) {
        } finally {
            try {
                img.close()
            } catch (_: Throwable) {
            }
        }
    }

    /** 挑一路 640×480 附近的 YUV 尺寸：优先 ≥640×480 的最小，其次最大的小图 */
    private fun pickSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
        if (sizes.isEmpty()) return Size(640, 480)
        val big = sizes.filter { it.width >= 640 && it.height >= 480 }.minByOrNull { it.width * it.height }
        if (big != null) return big
        return sizes.maxByOrNull { it.width * it.height } ?: Size(640, 480)
    }

    private fun note(line: String) {
        lastNote = line
        onState?.invoke(device != null, line)
    }
}

/** 相机信息：外部相机和外接都靠 CameraManager 认，不需要 USB 授权 */
object ExtCam {

    data class Info(
        val id: String,
        val facing: Int,
        val external: Boolean,
        val sizes: List<Size>,
    ) {
        val facingText: String
            get() = when (facing) {
                CameraCharacteristics.LENS_FACING_BACK -> "后置"
                CameraCharacteristics.LENS_FACING_FRONT -> "前置"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "外部（OTG）"
                else -> "未知($facing)"
            }

        val maxText: String
            get() = sizes.maxByOrNull { it.width * it.height }?.let { "${it.width}×${it.height}" } ?: "—"
    }

    fun list(ctx: Context): List<Info> {
        val m = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = try {
            m.cameraIdList
        } catch (t: Throwable) {
            return emptyList()
        } ?: return emptyList()
        return ids.mapNotNull { id ->
            try {
                val c = m.getCameraCharacteristics(id)
                val facing = c.get(CameraCharacteristics.LENS_FACING) ?: -1
                val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList() ?: emptyList()
                Info(id, facing, facing == CameraCharacteristics.LENS_FACING_EXTERNAL, sizes)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun external(ctx: Context): List<Info> = list(ctx).filter { it.external }
}

#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#define TOUPCAM_HRESULT_ERRORCODE_NEEDED
#include "toupcam.h"

namespace {
constexpr const char* kTag = "ToupcamGuideJNI";

// nativeWaitGrey8 的额外返回码（与 ToupTekStream / ToupTekTriggerStream 约定一致）
constexpr jint kResultDisconnected = -4;
constexpr jint kResultTriggerFailed = -5;

struct Session {
    HToupcam handle = nullptr;
    bool mono = true;
    bool supportsTrigger = false;
    int width = 0;
    int height = 0;
    std::atomic<bool> disconnected{false};
    std::atomic<bool> streamError{false};
    std::atomic<bool> triggerMode{false};
    std::atomic<bool> triggerFailed{false};
    std::vector<uint8_t> pixels; // only used by the single pull worker
};

Session* fromPtr(jlong ptr) {
    return reinterpret_cast<Session*>(static_cast<intptr_t>(ptr));
}

void onCameraEvent(unsigned event, void* context) {
    // Stop/Close from an SDK callback can deadlock. Only signal the pull worker here.
    auto* sess = static_cast<Session*>(context);
    if (event == TOUPCAM_EVENT_DISCONNECTED) sess->disconnected = true;
    if (event == TOUPCAM_EVENT_ERROR) sess->streamError = true;
    if (event == TOUPCAM_EVENT_TRIGGERFAIL || event == TOUPCAM_EVENT_TRIGGER_FAIL) {
        sess->triggerFailed = true;
    }
    // TOUPCAM_EVENT_NOFRAMETIMEOUT / NOPACKETTIMEOUT 只说明“这一小段时间没收到包/帧”：
    // 长曝光期间相机本来就不发数据包，靠它判卡死会误报。卡死由取帧侧按曝光时长做超时判定。
}

/**
 * 关闭所有会在取帧过程中自动改亮度/黑电平的 SDK/相机功能。
 * 这些功能与导星/长曝光场景冲突：OB 电平漂移后自动重设基线，画面会隔几秒突然变暗、
 * 对比度变高；自动白平衡/自动曝光也会让帧与帧之间亮度不一致（导星帧要求亮度稳定）。
 * 不支持的选项 put 失败无妨，读取值会写进管线日志。
 */
void disableAutoBrightness(HToupcam h) {
    Toupcam_put_Option(h, TOUPCAM_OPTION_BLACKLEVEL_AUTOADJUST, 0); // OB 自动黑电平调整
    Toupcam_put_Option(h, TOUPCAM_OPTION_ZERO_OFFSET, 0);            // 传感器输出自动归零
    Toupcam_put_Option(h, TOUPCAM_OPTION_AWB_CONTINUOUS, 0);         // 连续自动白平衡
    Toupcam_put_Option(h, TOUPCAM_OPTION_AUTOEXPO_TRIGGER, 0);       // 触发模式下自动曝光
}

void applyLinearPipeline(HToupcam h, Session* sess) {
    // 天文导星要的是线性 8 位亮度：SDK 默认开着 LINEAR=1（线性 tone mapping）与 CURVE=2（对数曲线），
    // 那是给预览软件用的，会把亮星核心压平/扩散：检星时被判饱和，HFD 被撑大后整颗被过滤掉。
    Toupcam_put_Option(h, TOUPCAM_OPTION_LINEAR, 0);
    Toupcam_put_Option(h, TOUPCAM_OPTION_CURVE, 0);
    // 关掉 SDK 自带的帧/包超时事件（长曝光期间没有数据包会被误判成 STALL）
    Toupcam_put_Option(h, TOUPCAM_OPTION_NOFRAME_TIMEOUT, 0);
    Toupcam_put_Option(h, TOUPCAM_OPTION_NOPACKET_TIMEOUT, 0);

    // 固定亮度基线：长曝光时传感器 OB（光学暗区）电平会漂移，若相机/SDK 开着自动调整，
    // 会隔几秒按 OB 电平重设一次黑电平/基线 —— 现场表现就是画面突然整体变暗、背景更黑、
    // 对比度变高（星点还在，不是黑屏/断流）。全部显式关闭，亮度只由曝光时间和增益决定。
    disableAutoBrightness(h);

    int linear = -1, curve = -1, raw = -1, rgb = -1;
    int blauto = -1, zero = -1, awb = -1, bl = -1, isp = -1;
    Toupcam_get_Option(h, TOUPCAM_OPTION_LINEAR, &linear);
    Toupcam_get_Option(h, TOUPCAM_OPTION_CURVE, &curve);
    Toupcam_get_Option(h, TOUPCAM_OPTION_RAW, &raw);
    Toupcam_get_Option(h, TOUPCAM_OPTION_RGB, &rgb);
    Toupcam_get_Option(h, TOUPCAM_OPTION_BLACKLEVEL_AUTOADJUST, &blauto);
    Toupcam_get_Option(h, TOUPCAM_OPTION_ZERO_OFFSET, &zero);
    Toupcam_get_Option(h, TOUPCAM_OPTION_AWB_CONTINUOUS, &awb);
    Toupcam_get_Option(h, TOUPCAM_OPTION_BLACKLEVEL, &bl);
    Toupcam_get_Option(h, TOUPCAM_OPTION_ISP, &isp);
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "pipeline raw=%d rgb=%d linear=%d curve=%d blauto=%d zero=%d awb=%d bl=%d isp=%d triggerSupported=%d",
        raw, rgb, linear, curve, blauto, zero, awb, bl, isp, sess->supportsTrigger ? 1 : 0
    );
}
} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeOpen(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint fd,
    jint vid,
    jint pid
) {
    if (fd < 0) return 0;
    char camId[64];
    std::snprintf(
        camId,
        sizeof(camId),
        "fd-%d-%04hx-%04hx",
        static_cast<int>(fd),
        static_cast<unsigned short>(vid & 0xFFFF),
        static_cast<unsigned short>(pid & 0xFFFF)
    );

    HToupcam h = Toupcam_Open(camId);
    if (!h) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "Toupcam_Open failed for %s", camId);
        return 0;
    }

    auto* sess = new Session();
    sess->handle = h;

    // Disable auto-exposure for astrophotography manual control
    Toupcam_put_AutoExpoEnable(h, 0);
    // Keep the newest frame, including on cameras with on-board DDR.
    Toupcam_put_RealTime(h, 1);
    // 8-bit pipeline for low-latency guiding luminance
    Toupcam_put_Option(h, TOUPCAM_OPTION_RAW, 0);
    Toupcam_put_Option(h, TOUPCAM_OPTION_BITDEPTH, 0);

    const HRESULT monoHr = Toupcam_get_MonoMode(h);
    // Toupcam_get_MonoMode returns S_OK (0) for monochrome cameras and S_FALSE (1) for color cameras
    sess->mono = (monoHr == 0);
    // Option RGB=3 (Grey8) is optimal for mono cameras; RGB=0 (RGB24) converts cleanly via bits=8 for color cameras
    Toupcam_put_Option(h, TOUPCAM_OPTION_RGB, sess->mono ? 3 : 0);

    const ToupcamModelV2* model = Toupcam_query_Model(h);
    sess->supportsTrigger = model && ((model->flag & TOUPCAM_FLAG_TRIGGER_SOFTWARE) != 0);

    applyLinearPipeline(h, sess);

    int w = 0;
    int hPx = 0;
    if (SUCCEEDED(Toupcam_get_Size(h, &w, &hPx))) {
        sess->width = w;
        sess->height = hPx;
    }

    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "Opened ToupTek %s (%dx%d mono=%d)",
        camId,
        sess->width,
        sess->height,
        sess->mono ? 1 : 0
    );
    return static_cast<jlong>(reinterpret_cast<intptr_t>(sess));
}

JNIEXPORT jstring JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeGetModelName(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong ptr
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return env->NewStringUTF("");
    const ToupcamModelV2* model = Toupcam_query_Model(sess->handle);
    if (model && model->name && model->name[0] != '\0') {
        return env->NewStringUTF(model->name);
    }
    return env->NewStringUTF("ToupTek Camera");
}

JNIEXPORT jintArray JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeQueryCaps(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong ptr
) {
    // [width, height, isColor(0/1), pixelSizeNmX, minExpUs, maxExpUs, minGain, maxGain, rawBits, supportsWide]
    jint out[10] = {0, 0, 0, 3750, 1000, 5000000, 100, 1000, 12, 0};
    auto* sess = fromPtr(ptr);
    if (sess && sess->handle) {
        int w = 0, h = 0;
        if (SUCCEEDED(Toupcam_get_Size(sess->handle, &w, &h))) {
            sess->width = w;
            sess->height = h;
            out[0] = w;
            out[1] = h;
        }
        out[2] = sess->mono ? 0 : 1;

        float px = 0.0f, py = 0.0f;
        if (SUCCEEDED(Toupcam_get_PixelSize(sess->handle, 0, &px, &py)) && px > 0.1f) {
            out[3] = static_cast<jint>(px * 1000.0f + 0.5f);
        }

        unsigned minExp = 0, maxExp = 0, defExp = 0;
        if (SUCCEEDED(Toupcam_get_ExpTimeRange(sess->handle, &minExp, &maxExp, &defExp)) && maxExp > 0) {
            out[4] = static_cast<jint>(minExp > 0x7FFFFFFFu ? 0x7FFFFFFF : minExp);
            out[5] = static_cast<jint>(maxExp > 0x7FFFFFFFu ? 0x7FFFFFFF : maxExp);
        }

        unsigned short minG = 0, maxG = 0, defG = 0;
        if (SUCCEEDED(Toupcam_get_ExpoAGainRange(sess->handle, &minG, &maxG, &defG)) && maxG > 0) {
            out[6] = static_cast<jint>(minG);
            out[7] = static_cast<jint>(maxG);
        }

        // 相机识别：型号能力标志里的最大原始位深；单色相机支持 Grey16 宽帧采集（12bit/16bit）
        const ToupcamModelV2* model = Toupcam_query_Model(sess->handle);
        const unsigned long long flag = model ? model->flag : 0ULL;
        int rawBits = 0;
        if (flag & TOUPCAM_FLAG_RAW16) rawBits = 16;
        else if (flag & TOUPCAM_FLAG_RAW14) rawBits = 14;
        else if (flag & TOUPCAM_FLAG_RAW12) rawBits = 12;
        else if (flag & TOUPCAM_FLAG_RAW11) rawBits = 11;
        else if (flag & TOUPCAM_FLAG_RAW10) rawBits = 10;
        else if (flag & TOUPCAM_FLAG_RAW12PACK) rawBits = 12;
        else if (flag & TOUPCAM_FLAG_RAW10PACK) rawBits = 10;
        else if (flag & TOUPCAM_FLAG_RAW14PACK) rawBits = 14;
        const auto maximum = Toupcam_get_MaxBitDepth(sess->handle);
        if (maximum >= 8 && maximum <= 16) rawBits = static_cast<int>(maximum);
        out[8] = rawBits;
        out[9] = (rawBits > 8 || (rawBits == 0 && sess->mono)) ? 1 : 0;
    }

    jintArray arr = env->NewIntArray(10);
    if (arr) {
        env->SetIntArrayRegion(arr, 0, 10, out);
    }
    return arr;
}

/** 输出管线参数（写进 App 日志，方便现场对照） */
JNIEXPORT jstring JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeGetPipelineInfo(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong ptr
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return env->NewStringUTF("");
    auto readOpt = [&](unsigned opt) {
        int v = -1;
        Toupcam_get_Option(sess->handle, opt, &v);
        return v;
    };
    char buf[320];
    std::snprintf(
        buf,
        sizeof(buf),
        "raw=%d rgb=%d bitdepth=%d linear=%d curve=%d trigger=%d binning=%d noframe=%d nopacket=%d blauto=%d zero=%d awb=%d bl=%d supportsTrigger=%d",
        readOpt(TOUPCAM_OPTION_RAW),
        readOpt(TOUPCAM_OPTION_RGB),
        readOpt(TOUPCAM_OPTION_BITDEPTH),
        readOpt(TOUPCAM_OPTION_LINEAR),
        readOpt(TOUPCAM_OPTION_CURVE),
        readOpt(TOUPCAM_OPTION_TRIGGER),
        readOpt(TOUPCAM_OPTION_BINNING),
        readOpt(TOUPCAM_OPTION_NOFRAME_TIMEOUT),
        readOpt(TOUPCAM_OPTION_NOPACKET_TIMEOUT),
        readOpt(TOUPCAM_OPTION_BLACKLEVEL_AUTOADJUST),
        readOpt(TOUPCAM_OPTION_ZERO_OFFSET),
        readOpt(TOUPCAM_OPTION_AWB_CONTINUOUS),
        readOpt(TOUPCAM_OPTION_BLACKLEVEL),
        sess->supportsTrigger ? 1 : 0
    );
    return env->NewStringUTF(buf);
}

/**
 * 切换软件触发 / 连续视频模式（StartPull 之前或运行中都可以切）。
 * 返回 true 仅当 SDK 接受并读回目标值。
 */
JNIEXPORT jboolean JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeSetTriggerMode(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr,
    jboolean on
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return JNI_FALSE;
    const int want = on ? 1 : 0;
    if (want && !sess->supportsTrigger) return JNI_FALSE;
    const HRESULT hr = Toupcam_put_Option(sess->handle, TOUPCAM_OPTION_TRIGGER, want);
    int got = -1;
    const HRESULT hr2 = Toupcam_get_Option(sess->handle, TOUPCAM_OPTION_TRIGGER, &got);
    const bool ok = SUCCEEDED(hr) && SUCCEEDED(hr2) && got == want;
    if (ok) {
        sess->triggerMode = on;
        sess->triggerFailed = false;
    }
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "SetTriggerMode(%d) hr=0x%08X readback=%d ok=%d",
        want, static_cast<unsigned>(hr), got, ok ? 1 : 0
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}

/** 软件触发一帧曝光 */
JNIEXPORT jboolean JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeTrigger(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return JNI_FALSE;
    sess->triggerFailed = false;
    const HRESULT hr = Toupcam_Trigger(sess->handle, 1);
    if (FAILED(hr)) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "Toupcam_Trigger failed hr=0x%08X", static_cast<unsigned>(hr));
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

/** 取消当前触发（重试前清掉可能在途的旧曝光） */
JNIEXPORT void JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeCancelTrigger(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return;
    Toupcam_Trigger(sess->handle, 0);
}

JNIEXPORT jboolean JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeStartPull(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle || sess->disconnected) return JNI_FALSE;
    // 部分相机在 Start 时会重新初始化自动功能：开始拉流前再固定一次亮度基线
    disableAutoBrightness(sess->handle);
    sess->streamError = false;
    sess->triggerFailed = false;
    const HRESULT hr = Toupcam_StartPullModeWithCallback(sess->handle, onCameraEvent, sess);
    return SUCCEEDED(hr) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeDepthInfo(
    JNIEnv* env, jobject, jlong ptr
) {
    auto* s = fromPtr(ptr);
    if (!s || !s->handle) return nullptr;
    auto option = [&](unsigned id) -> jint {
        int v = -1;
        return SUCCEEDED(Toupcam_get_Option(s->handle, id, &v)) ? v : -1;
    };
    unsigned code = 0, bits = 0;
    if (FAILED(Toupcam_get_RawFormat(s->handle, &code, &bits))) bits = 0;
    jint values[] = {option(TOUPCAM_OPTION_PIXEL_FORMAT), static_cast<jint>(bits),
                     option(TOUPCAM_OPTION_ZERO_PADDING), option(TOUPCAM_OPTION_RAW),
                     option(TOUPCAM_OPTION_BITDEPTH)};
    jintArray result = env->NewIntArray(5);
    if (result) env->SetIntArrayRegion(result, 0, 5, values);
    return result;
}

// Colour captures must keep the Bayer mosaic. Only accept unpacked
// one/two-byte samples supported by our existing pull buffers. Never guess the CFA.
JNIEXPORT jstring JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeRawPattern(
    JNIEnv* env, jobject, jlong ptr, jboolean wide
) {
    auto* s = fromPtr(ptr);
    if (!s || !s->handle) return nullptr;
    const auto h = s->handle;
    const int requested = wide ? 1 : 0;
    int raw = 0, depth = -1, format = -1;
    unsigned code = 0, bits = 0;
    Toupcam_put_Option(h, TOUPCAM_OPTION_RAW, 1);
    Toupcam_put_Option(h, TOUPCAM_OPTION_BITDEPTH, requested);
    if (FAILED(Toupcam_get_Option(h, TOUPCAM_OPTION_RAW, &raw)) || raw != 1 ||
        FAILED(Toupcam_get_Option(h, TOUPCAM_OPTION_BITDEPTH, &depth)) || depth != requested ||
        FAILED(Toupcam_get_Option(h, TOUPCAM_OPTION_PIXEL_FORMAT, &format)) ||
        ((format < TOUPCAM_PIXELFORMAT_RAW8 || format > TOUPCAM_PIXELFORMAT_RAW16) && format != TOUPCAM_PIXELFORMAT_RAW11) ||
        (format == TOUPCAM_PIXELFORMAT_RAW8) != !wide ||
        FAILED(Toupcam_get_RawFormat(h, &code, &bits)) || bits > 16) return nullptr;
    char cfa[5] = {};
    for (int i = 0; i < 4; ++i) cfa[i] = static_cast<char>(code >> (8 * i));
    if (s->mono) {
        return std::strcmp("YYYY", cfa) == 0 ? env->NewStringUTF("YYYY") : nullptr;
    }
    for (auto pattern : {"RGGB", "GRBG", "GBRG", "BGGR"}) {
        if (std::strcmp(pattern, cfa) == 0) return env->NewStringUTF(pattern);
    }
    return nullptr;
}

/**
 * 设置采集位深：bits > 8 时切到 16 位 Grey 输出（单色相机 RGB=4 Grey16，BITDEPTH=1），
 * 12bit 传感器在 16 位容器里是左对齐的（raw12 << 4）。必须在 StartPull 之前调用；
 * 读回不一致则还原为 8 位 Grey8 并返回 false。
 */
JNIEXPORT jboolean JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeSetBitDepth(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr,
    jint bits
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return JNI_FALSE;
    const bool wantWide = bits > 8;
    if (wantWide && !sess->mono) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "SetBitDepth(%d): color camera not supported, keep 8-bit", bits);
        return JNI_FALSE;
    }
    Toupcam_put_Option(sess->handle, TOUPCAM_OPTION_RAW, 0);
    const int wantDepth = wantWide ? 1 : 0;
    const int wantRgb = wantWide ? 4 : (sess->mono ? 3 : 0);
    const HRESULT hr1 = Toupcam_put_Option(sess->handle, TOUPCAM_OPTION_BITDEPTH, wantDepth);
    const HRESULT hr2 = Toupcam_put_Option(sess->handle, TOUPCAM_OPTION_RGB, wantRgb);
    int gotDepth = -1, gotRgb = -1;
    Toupcam_get_Option(sess->handle, TOUPCAM_OPTION_BITDEPTH, &gotDepth);
    Toupcam_get_Option(sess->handle, TOUPCAM_OPTION_RGB, &gotRgb);
    const bool ok = SUCCEEDED(hr1) && SUCCEEDED(hr2) && gotDepth == wantDepth && gotRgb == wantRgb;
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "SetBitDepth(%d -> bitdepth=%d rgb=%d) hr=0x%08X/0x%08X readback=%d/%d ok=%d",
        bits, wantDepth, wantRgb, static_cast<unsigned>(hr1), static_cast<unsigned>(hr2),
        gotDepth, gotRgb, ok ? 1 : 0
    );
    if (!ok) {
        // 还原 8 位管线，保证仍能出图
        Toupcam_put_Option(sess->handle, TOUPCAM_OPTION_BITDEPTH, 0);
        Toupcam_put_Option(sess->handle, TOUPCAM_OPTION_RGB, sess->mono ? 3 : 0);
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

/** 16 位 Grey 取一帧（ToupTek Grey16，小端 u16）；outBuf 容量需 ≥ width*height*2，返回字节数 */
JNIEXPORT jint JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeWaitGrey16(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong ptr,
    jint waitMs,
    jbyteArray outBuf,
    jintArray outDim
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle || !outBuf || !outDim) return -1;

    const jsize cap = env->GetArrayLength(outBuf);
    if (sess->disconnected) return kResultDisconnected;
    if (cap <= 0 || sess->width <= 0 || sess->height <= 0 ||
        static_cast<int64_t>(sess->width) * sess->height * 2 > cap) return -2;
    if (sess->pixels.size() != static_cast<size_t>(cap)) sess->pixels.resize(cap);
    ToupcamFrameInfoV4 info{};
    const HRESULT hr = Toupcam_WaitImageV4(
        sess->handle,
        static_cast<unsigned>(waitMs > 0 ? waitMs : 100),
        sess->pixels.data(),
        0,
        16,
        -1,
        &info
    );
    if (sess->disconnected) return kResultDisconnected;
    if (sess->triggerFailed.exchange(false)) return kResultTriggerFailed;
    if (sess->streamError.exchange(false)) return E_FAIL;
    if (hr == E_PENDING || hr == E_TIMEOUT) return 0;
    if (FAILED(hr)) return hr;

    const int fw = static_cast<int>(info.v3.width);
    const int fh = static_cast<int>(info.v3.height);
    if (fw <= 0 || fh <= 0 || static_cast<int64_t>(fw) * fh * 2 > cap) {
        return -3;
    }
    const int bytes = fw * fh * 2;

    env->SetByteArrayRegion(outBuf, 0, bytes, reinterpret_cast<const jbyte*>(sess->pixels.data()));
    jint dims[2] = {fw, fh};
    env->SetIntArrayRegion(outDim, 0, 2, dims);
    return bytes;
}

JNIEXPORT jint JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeWaitGrey8(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong ptr,
    jint waitMs,
    jbyteArray outBuf,
    jintArray outDim
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle || !outBuf || !outDim) return -1;

    const jsize cap = env->GetArrayLength(outBuf);
    if (sess->disconnected) return kResultDisconnected;
    if (cap <= 0 || sess->width <= 0 || sess->height <= 0 ||
        static_cast<int64_t>(sess->width) * sess->height > cap) return -2;
    if (sess->pixels.size() != static_cast<size_t>(cap)) sess->pixels.resize(cap);
    ToupcamFrameInfoV4 info{};
    const HRESULT hr = Toupcam_WaitImageV4(
        sess->handle,
        static_cast<unsigned>(waitMs > 0 ? waitMs : 100),
        sess->pixels.data(),
        0,
        8,
        -1,
        &info
    );
    if (sess->disconnected) return kResultDisconnected;
    if (sess->triggerFailed.exchange(false)) return kResultTriggerFailed;
    if (sess->streamError.exchange(false)) return E_FAIL;
    if (hr == E_PENDING || hr == E_TIMEOUT) return 0;
    if (FAILED(hr)) return hr;

    const int fw = static_cast<int>(info.v3.width);
    const int fh = static_cast<int>(info.v3.height);
    if (fw <= 0 || fh <= 0 || static_cast<int64_t>(fw) * fh > cap) {
        return -3;
    }
    const int bytes = fw * fh;

    env->SetByteArrayRegion(outBuf, 0, bytes, reinterpret_cast<const jbyte*>(sess->pixels.data()));
    jint dims[2] = {fw, fh};
    env->SetIntArrayRegion(outDim, 0, 2, dims);
    return bytes;
}

JNIEXPORT jboolean JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeSetExposureUs(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr,
    jlong exposureUs
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return JNI_FALSE;
    const unsigned clamped = exposureUs < 100 ? 100u : (exposureUs > 300000000L ? 300000000u : static_cast<unsigned>(exposureUs));
    return SUCCEEDED(Toupcam_put_ExpoTime(sess->handle, clamped)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeSetGain(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr,
    jint gain
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return JNI_FALSE;
    const unsigned short g = static_cast<unsigned short>(gain < 0 ? 0 : (gain > 65535 ? 65535 : gain));
    return SUCCEEDED(Toupcam_put_ExpoAGain(sess->handle, g)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeSetBinning(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr,
    jint bin
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle) return JNI_FALSE;
    const int b = (bin >= 2) ? 2 : 1;
    // TOUPCAM_OPTION_BINNING：0x01 = 不合并；纯数字 n = saturating add（亮部会直接顶满 255，
    // 亮星整片饱和、HFD 撑大后被检星过滤）；0x80 | n = average（2×2 均值，保亮度、降噪声）。
    const int value = (b >= 2) ? (0x80 | b) : 1;
    const HRESULT hr = Toupcam_put_Option(sess->handle, TOUPCAM_OPTION_BINNING, value);
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "SetBinning(%d -> option 0x%02X) hr=0x%08X",
        b, value, static_cast<unsigned>(hr)
    );
    return SUCCEEDED(hr) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeStop(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr
) {
    auto* sess = fromPtr(ptr);
    if (sess && sess->handle) {
        Toupcam_Stop(sess->handle);
    }
}

JNIEXPORT void JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeClose(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr
) {
    auto* sess = fromPtr(ptr);
    if (!sess) return;
    if (sess->handle) {
        Toupcam_Stop(sess->handle);
        Toupcam_Close(sess->handle);
        sess->handle = nullptr;
    }
    delete sess;
}

} // extern "C"

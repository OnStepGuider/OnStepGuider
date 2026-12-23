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

struct Session {
    HToupcam handle = nullptr;
    bool mono = true;
    int width = 0;
    int height = 0;
    std::atomic<bool> disconnected{false};
    std::atomic<bool> streamError{false};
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
    // [width, height, isColor(0/1), pixelSizeNmX, minExpUs, maxExpUs, minGain, maxGain]
    jint out[8] = {0, 0, 0, 3750, 1000, 5000000, 100, 1000};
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
    }

    jintArray arr = env->NewIntArray(8);
    if (arr) {
        env->SetIntArrayRegion(arr, 0, 8, out);
    }
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_com_beichen_guider_camera_astro_ToupcamGuideJni_nativeStartPull(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong ptr
) {
    auto* sess = fromPtr(ptr);
    if (!sess || !sess->handle || sess->disconnected) return JNI_FALSE;
    sess->streamError = false;
    const HRESULT hr = Toupcam_StartPullModeWithCallback(sess->handle, onCameraEvent, sess);
    return SUCCEEDED(hr) ? JNI_TRUE : JNI_FALSE;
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
    if (sess->disconnected) return -4;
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
    if (sess->disconnected) return -4;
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
    // TOUPCAM_OPTION_BINNING: 1 = no bin, 2 = 2x2 digital average binning
    return SUCCEEDED(Toupcam_put_Option(sess->handle, TOUPCAM_OPTION_BINNING, b)) ? JNI_TRUE : JNI_FALSE;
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

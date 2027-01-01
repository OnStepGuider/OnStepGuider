package com.beichen.guider.sky

import android.annotation.SuppressLint
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

internal const val SKY_FIX_MAX_AGE_MS = 30_000L

/** 只用单调时钟判断位置新旧，避免用户调整设备时间后误用旧地点。 */
internal data class SkySiteFix(val latitude: Double, val longitude: Double, val elapsedMs: Long) {
    fun usableAt(nowMs: Long, maxAgeMs: Long = SKY_FIX_MAX_AGE_MS): Boolean =
        latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
            elapsedMs > 0 && nowMs - elapsedMs in 0L..maxAgeMs
}

private fun Location.asSiteFix() = SkySiteFix(latitude, longitude, elapsedRealtimeNanos / 1_000_000)

/** 调用方已确认前台定位权限。任一路定位成功、超时或离开星图时注销所有监听。 */
@SuppressLint("MissingPermission")
internal suspend fun LocationManager.currentSkySite(
    maxAgeMs: Long = SKY_FIX_MAX_AGE_MS,
    onCached: (SkySiteFix) -> Unit = {},
): SkySiteFix? {
    val providers = getProviders(true).filter {
        it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER || it == "fused"
    }
    val recent = providers.mapNotNull { provider ->
        runCatching { getLastKnownLocation(provider)?.asSiteFix() }.getOrNull()
    }.filter { it.usableAt(SystemClock.elapsedRealtime(), maxAgeMs) }.maxByOrNull { it.elapsedMs }
    if (providers.isEmpty()) return null
    if (recent != null) {
        if (recent.usableAt(SystemClock.elapsedRealtime())) return recent
        // 仅首页允许先显示稍早的手机定位，同时仍尝试获取实时位置。
        onCached(recent)
    }

    return withTimeoutOrNull(15_000L) {
        callbackFlow {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    val fix = location.asSiteFix()
                    if (fix.usableAt(SystemClock.elapsedRealtime(), maxAgeMs)) trySend(fix)
                }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("API < 30")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }
            // 只有大致位置权限时，某些设备会拒绝 GPS，但网络定位仍然可用。
            var registered = false
            for (provider in providers) {
                runCatching {
                    requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                }.onSuccess { registered = true }
            }
            if (!registered) close()
            awaitClose { runCatching { removeUpdates(listener) } }
        }.firstOrNull()
    }
}

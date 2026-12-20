package com.visionaid.assist.phone.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** 一次定位摘要（仅在紧急求助流程中使用） */
data class LocationSummary(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val provider: String,
    val timeMs: Long,
) {
    fun text(): String = String.format(
        Locale.US,
        "纬度 %.5f，经度 %.5f（精度约 ±%d 米）",
        latitude,
        longitude,
        accuracyMeters.toInt().coerceAtLeast(1),
    )
}

/**
 * 【手机端专属实现】定位提供者：只在紧急求助倒计时结束时被调用一次。
 * 权限未授予时返回 null，不弹窗、不阻塞。
 */
class LocationProvider(context: Context) {

    private val appContext = context.applicationContext

    fun hasPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    /**
     * 获取当前位置摘要：优先用 10 分钟内的最后已知位置；否则请求一次单次定位（最多等 [timeoutMs]）。
     */
    @SuppressLint("MissingPermission")
    suspend fun getCurrentSummary(timeoutMs: Long = 3500L): LocationSummary? {
        if (!hasPermission()) return null
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val last = lastKnown(lm)
        if (last != null && System.currentTimeMillis() - last.time < 10 * 60_000L) return last.toSummary()
        val fresh = withTimeoutOrNull(timeoutMs) { awaitSingleUpdate(lm) }
        return (fresh ?: last)?.toSummary()
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(lm: LocationManager): Location? {
        var best: Location? = null
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            val loc = try {
                lm.getLastKnownLocation(provider)
            } catch (_: Throwable) {
                null
            }
            if (loc != null && (best == null || loc.time > best.time)) best = loc
        }
        return best
    }

    @SuppressLint("MissingPermission")
    private suspend fun awaitSingleUpdate(lm: LocationManager): Location? = suspendCancellableCoroutine { cont ->
        val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (provider == null) {
            if (cont.isActive) cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                runCatching { lm.removeUpdates(this) }
                if (cont.isActive) cont.resume(location)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
        try {
            lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        } catch (_: SecurityException) {
            if (cont.isActive) cont.resume(null)
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

    private fun Location.toSummary(): LocationSummary =
        LocationSummary(latitude, longitude, accuracy, provider ?: "unknown", time)
}
package com.example.a666.audit

import android.content.Context
import android.location.LocationManager

/**
 * 取证水印要的坐标：复用 OA 围栏那套三段回退（GPS → NETWORK → PASSIVE），
 * 只取"最后一次已知点"，不主动开启持续定位（取证只要一个点，不需要耗电追踪）。
 */
object AuditGeo {

    data class Fix(val lat: Double, val lon: Double)

    fun last(ctx: Context): Fix? {
        val lm = runCatching { ctx.getSystemService(LocationManager::class.java) }.getOrNull() ?: return null
        val loc = runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
            ?: runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
            ?: runCatching { lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
            ?: return null
        if (loc.latitude == 0.0 && loc.longitude == 0.0) return null
        return Fix(loc.latitude, loc.longitude)
    }
}

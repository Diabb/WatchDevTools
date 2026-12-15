/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.content.Intent
import android.os.BatteryManager
import java.util.Locale
import kotlin.math.log10
import kotlin.math.sqrt

internal const val LOW_BATTERY_THRESHOLD = 20

internal data class BatterySnapshot(
    val pct: Int,
    val isCharging: Boolean,
    val plugged: Int,
    val health: Int,
    val tempTenths: Int,
    val voltageMv: Int,
) {
    fun hasMajorChangeFrom(other: BatterySnapshot?): Boolean =
        other == null ||
            pct != other.pct ||
            isCharging != other.isCharging ||
            plugged != other.plugged ||
            health != other.health
}

internal fun parseBatterySnapshot(
    level: Int,
    scale: Int,
    status: Int,
    plugged: Int,
    health: Int,
    tempTenths: Int,
    voltageMv: Int,
): BatterySnapshot {
    val safeScale = scale.coerceAtLeast(1)
    val pct = if (level >= 0) (level * 100) / safeScale else -1
    val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL
    return BatterySnapshot(
        pct = pct,
        isCharging = isCharging,
        plugged = plugged,
        health = health,
        tempTenths = tempTenths,
        voltageMv = voltageMv,
    )
}

internal fun extractBatterySnapshot(intent: Intent): BatterySnapshot =
    parseBatterySnapshot(
        level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
        scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100),
        status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1),
        plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
        health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN),
        tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0),
        voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0),
    )

internal fun formatMac(bytes: ByteArray?): String? {
    if (bytes == null || bytes.size != 6) return null
    val formatted = bytes.joinToString(":") { String.format(Locale.US, "%02X", it) }
    return formatted.takeIf { it != "02:00:00:00:00:00" && it != "00:00:00:00:00:00" }
}

internal fun formatUptime(ms: Long): String {
    val totalMin = ms / 60_000
    val days = totalMin / (60 * 24)
    val hours = (totalMin / 60) % 24
    val mins = totalMin % 60
    return buildString {
        if (days > 0) append("${days}d ")
        append("${hours}h ${mins}m")
    }
}

internal fun formatAnimScale(scale: Float): String =
    if (scale == scale.toInt().toFloat()) {
        "${scale.toInt()}x"
    } else {
        String.format(Locale.US, "%.1fx", scale)
    }

internal fun wifiFrequencyToChannel(frequencyMhz: Int): Int? =
    when {
        frequencyMhz == 2484 -> 14
        frequencyMhz in 2412..2472 && (frequencyMhz - 2412) % 5 == 0 -> (frequencyMhz - 2407) / 5
        frequencyMhz in 5180..5885 && (frequencyMhz - 5000) % 5 == 0 -> (frequencyMhz - 5000) / 5
        frequencyMhz == 5935 -> 2
        frequencyMhz in 5955..7115 && (frequencyMhz - 5955) % 5 == 0 -> (frequencyMhz - 5950) / 5
        else -> null
    }

internal fun formatTileHeader(
    appName: String,
    ipv4: String?,
    showIpv4: Boolean,
    isAdbWifiOn: Boolean,
    batteryPct: Int,
): String {
    if (isAdbWifiOn && showIpv4 && ipv4 != null) return ipv4
    return if (batteryPct in 0 until LOW_BATTERY_THRESHOLD) "$appName · $batteryPct%" else appName
}

internal fun formatSensorTypeLabel(stringType: String?, typeId: Int): String {
    val raw = stringType?.takeIf { it.isNotBlank() }
    if (raw != null) {
        val tail = raw.substringAfterLast('.')
        return if (raw.startsWith("android.sensor.")) tail else "oem.$tail"
    }
    return "type_$typeId"
}

internal fun formatSensorDetails(
    name: String,
    vendor: String?,
    powerMa: Float,
    isWakeUp: Boolean,
): String = buildList {
    add(name.trim())
    vendor?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
    if (powerMa > 0f) {
        add(String.format(Locale.US, "%.2g\u00A0mA", powerMa))
    }
    if (isWakeUp) {
        add("wake")
    }
}.joinToString(" · ")

// Uncalibrated SPL reference offset: 0 dBFS ≈ 90 dB on typical watch MEMS mics.
private const val SOUND_DB_REFERENCE_OFFSET = 90.0

/**
 * Estimates ambient sound level (~dB SPL) from a 16-bit PCM mono buffer.
 * Returns 0.0 for silence or empty input.
 */
internal fun computeSoundDbEstimate(samples: ShortArray, count: Int): Double {
    val n = count.coerceAtMost(samples.size)
    if (n <= 0) return 0.0
    var sumSquares = 0.0
    for (i in 0 until n) {
        val s = samples[i].toDouble()
        sumSquares += s * s
    }
    val rms = sqrt(sumSquares / n)
    if (rms < 1.0) return 0.0
    val dbfs = (20.0 * log10(rms / Short.MAX_VALUE.toDouble())).coerceIn(-90.0, 0.0)
    return (dbfs + SOUND_DB_REFERENCE_OFFSET).coerceIn(0.0, 120.0)
}

internal fun formatSoundMeterReading(currentDb: Double, peakDb: Double): String =
    String.format(Locale.US, "~%.0f\u00A0dB (max ~%.0f)", currentDb, peakDb)

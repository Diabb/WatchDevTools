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
        health = intent.getIntExtra(
            BatteryManager.EXTRA_HEALTH,
            BatteryManager.BATTERY_HEALTH_UNKNOWN
        ),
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

// AOSP specifies microamps for BATTERY_PROPERTY_CURRENT_NOW, but some Wear OS HALs
// (including Samsung Exynos watches) report milliamps directly. Watch currents sit
// well below 5000 mA, so >= 5000 reliably distinguishes µA from mA.
internal fun normalizeBatteryCurrentMa(rawCurrent: Int): Int? {
    if (rawCurrent == 0 || rawCurrent == Int.MIN_VALUE) return null
    val abs = if (rawCurrent < 0) -rawCurrent else rawCurrent
    return if (abs >= 5_000) rawCurrent / 1000 else rawCurrent
}

internal fun formatBatteryCurrentMa(currentMa: Int): String =
    if (currentMa > 0) "+$currentMa\u00A0mA" else "$currentMa\u00A0mA"

internal fun formatVulkanVersion(encoded: Int): String? {
    if (encoded <= 0) return null
    val major = (encoded ushr 22) and 0x3FF
    val minor = (encoded ushr 12) and 0x3FF
    return if (major > 0) "$major.$minor" else null
}

internal fun formatKeystoreLabel(version: Int, hasStrongBox: Boolean): String {
    val base = when {
        version >= 100 -> "KeyMint\u00A0${version / 100}.${(version % 100) / 10}"
        version >= 40 -> "KeyMaster\u00A0${version / 10}.${version % 10}"
        else -> "HW"
    }
    return if (hasStrongBox) "$base · StrongBox" else base
}

internal fun formatScreenTimeout(timeoutMs: Int): String {
    if (timeoutMs <= 0) return "0\u00A0s"
    val totalSec = timeoutMs / 1000
    val mins = totalSec / 60
    val secs = totalSec % 60
    return when {
        mins <= 0 -> "${totalSec}\u00A0s"
        secs == 0 -> "${mins}\u00A0min"
        else -> "${mins}m\u00A0${secs}s"
    }
}

private val CARDINAL_DIRECTIONS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

internal fun compassCardinal(azimuthDeg: Float): String {
    val normalized = ((azimuthDeg % 360f) + 360f) % 360f
    val index = ((normalized + 22.5f) / 45f).toInt() % CARDINAL_DIRECTIONS.size
    return CARDINAL_DIRECTIONS[index]
}

internal fun formatBarometerReading(pressureHpa: Float, altitudeMeters: Float): String =
    String.format(Locale.US, "%.1f\u00A0hPa (~%.0f\u00A0m)", pressureHpa, altitudeMeters)

internal fun formatCompassReading(azimuthDeg: Float?, magneticUt: Float?): String? {
    val heading = azimuthDeg?.let {
        val deg = (((it % 360f) + 360f) % 360f).toInt()
        "$deg°\u00A0${compassCardinal(it)}"
    }
    val field = magneticUt?.let { String.format(Locale.US, "%.0f\u00A0µT", it) }
    return when {
        heading != null && field != null -> "$heading · $field"
        heading != null -> heading
        else -> field
    }
}

internal fun gyroMagnitudeDps(xRadPerSec: Float, yRadPerSec: Float, zRadPerSec: Float): Float {
    val radPerSec = sqrt((xRadPerSec * xRadPerSec + yRadPerSec * yRadPerSec + zRadPerSec * zRadPerSec).toDouble())
    return Math.toDegrees(radPerSec).toFloat()
}

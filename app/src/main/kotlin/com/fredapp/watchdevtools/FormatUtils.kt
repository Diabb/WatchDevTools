/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import java.util.Locale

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

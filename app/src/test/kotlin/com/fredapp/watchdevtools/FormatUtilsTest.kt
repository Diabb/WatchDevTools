/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatUtilsTest {

    @Test
    fun formatMac_nullOrWrongLength_returnsNull() {
        assertNull(formatMac(null))
        assertNull(formatMac(byteArrayOf(1, 2, 3)))
        assertNull(formatMac(ByteArray(7)))
    }

    @Test
    fun formatMac_formatsUppercaseHex() {
        val bytes = byteArrayOf(
            0xAA.toByte(), 0x00.toByte(), 0xBB.toByte(),
            0x11.toByte(), 0xCC.toByte(), 0xFF.toByte(),
        )
        assertEquals("AA:00:BB:11:CC:FF", formatMac(bytes))
    }

    @Test
    fun formatMac_placeholderMacs_returnNull() {
        assertNull(formatMac(byteArrayOf(2, 0, 0, 0, 0, 0)))
        assertNull(formatMac(ByteArray(6)))
    }

    @Test
    fun formatUptime_formatsDaysHoursMinutes() {
        assertEquals("0h 5m", formatUptime(5 * 60_000))
        assertEquals("2h 5m", formatUptime((2 * 60 + 5) * 60_000L))
        assertEquals("1d 2h 5m", formatUptime(((24 + 2) * 60 + 5) * 60_000L))
    }

    @Test
    fun formatAnimScale_integerAndFractional() {
        assertEquals("0x", formatAnimScale(0f))
        assertEquals("1x", formatAnimScale(1f))
        assertEquals("0.5x", formatAnimScale(0.5f))
    }
}

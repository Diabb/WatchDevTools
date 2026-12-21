/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun wifiFrequencyToChannel_maps24_5_and6GHzBands() {
        assertEquals(6, wifiFrequencyToChannel(2437))
        assertEquals(14, wifiFrequencyToChannel(2484))
        assertEquals(36, wifiFrequencyToChannel(5180))
        assertEquals(149, wifiFrequencyToChannel(5745))
        assertEquals(2, wifiFrequencyToChannel(5935))
        assertEquals(1, wifiFrequencyToChannel(5955))
        assertNull(wifiFrequencyToChannel(0))
        assertNull(wifiFrequencyToChannel(2413))
    }

    @Test
    fun parseBatterySnapshot_handlesChargingAndInvalidScale() {
        val charging = parseBatterySnapshot(
            level = 42,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_WIRELESS,
            health = BatteryManager.BATTERY_HEALTH_GOOD,
            tempTenths = 315,
            voltageMv = 4120,
        )
        assertEquals(42, charging.pct)
        assertTrue(charging.isCharging)
        assertEquals(BatteryManager.BATTERY_PLUGGED_WIRELESS, charging.plugged)
        assertEquals(BatteryManager.BATTERY_HEALTH_GOOD, charging.health)

        val unknown = parseBatterySnapshot(
            level = -1,
            scale = 0,
            status = BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = 0,
            health = BatteryManager.BATTERY_HEALTH_UNKNOWN,
            tempTenths = 0,
            voltageMv = 0,
        )
        assertEquals(-1, unknown.pct)
        assertFalse(unknown.isCharging)
    }

    @Test
    fun formatTileHeader_prioritizesIpOverLowBattery() {
        assertEquals("DevTools", formatTileHeader("DevTools", "192.168.1.42", true, false, 80))
        assertEquals(
            "DevTools · 15%",
            formatTileHeader("DevTools", "192.168.1.42", true, false, 15)
        )
        assertEquals("192.168.1.42", formatTileHeader("DevTools", "192.168.1.42", true, true, 15))
        assertEquals(
            "DevTools · 19%",
            formatTileHeader("DevTools", "192.168.1.42", false, true, 19)
        )
        assertEquals("192.168.1.42", formatTileHeader("DevTools", "192.168.1.42", true, true, 20))
    }

    @Test
    fun nextAnimationScale_cycles1x_05x_0x() {
        assertEquals(0.5f, nextAnimationScale(1f), 0f)
        assertEquals(0f, nextAnimationScale(0.5f), 0f)
        assertEquals(1f, nextAnimationScale(0f), 0f)
        assertEquals(0.5f, nextAnimationScale(2f), 0f)
    }

    @Test
    fun appTheme_cyclesAndFallsBackToDefault() {
        assertEquals(AppTheme.DEFAULT, AppTheme.fromKey(null))
        assertEquals(AppTheme.DEFAULT, AppTheme.fromKey("unknown"))
        assertEquals(AppTheme.MATRIX, AppTheme.fromKey("matrix"))
        assertEquals(AppTheme.CYBERPUNK, AppTheme.fromKey("cyberpunk"))
        assertEquals(AppTheme.MATRIX, AppTheme.DEFAULT.next())
        assertEquals(AppTheme.CYBERPUNK, AppTheme.MATRIX.next())
        assertEquals(AppTheme.DEFAULT, AppTheme.CYBERPUNK.next())
    }

    @Test
    fun batterySnapshot_distinguishesMajorAndDetailChanges() {
        val base = BatterySnapshot(
            pct = 80,
            isCharging = false,
            plugged = 0,
            health = 2,
            tempTenths = 310,
            voltageMv = 3900
        )
        val jitterOnly = base.copy(tempTenths = 311, voltageMv = 3895)
        val pctChanged = base.copy(pct = 79)
        val chargingChanged = base.copy(isCharging = true, plugged = 2)
        assertEquals(false, jitterOnly.hasMajorChangeFrom(base))
        assertEquals(true, pctChanged.hasMajorChangeFrom(base))
        assertEquals(true, chargingChanged.hasMajorChangeFrom(base))
        assertEquals(true, base.hasMajorChangeFrom(null))
    }

    @Test
    fun soundMeter_computesSilenceMidAndFullScaleDb() {
        assertEquals(0.0, computeSoundDbEstimate(ShortArray(64), 64), 0.001)
        assertEquals(0.0, computeSoundDbEstimate(ShortArray(0), 0), 0.001)
        assertEquals(90.0, computeSoundDbEstimate(ShortArray(64) { Short.MAX_VALUE }, 64), 0.1)
        // ~1/100th full-scale (-40 dBFS) maps to ~50 dB with the 90 dB reference offset.
        val midSample = (Short.MAX_VALUE / 100).toShort()
        assertEquals(50.0, computeSoundDbEstimate(ShortArray(64) { midSample }, 64), 0.5)
        assertEquals("~42\u00A0dB (max ~61)", formatSoundMeterReading(42.3, 60.8))
    }

    @Test
    fun devFlagsSnapshot_needsLockdownAndAnimationsCustom() {
        val clean = DevFlagsSnapshot(
            adbWifi = false,
            adbUsb = false,
            stayAwake = true,
            animScale = 1f,
            animationsMixed = false,
            wifiOn = true,
            bluetoothOn = true,
            hasSecurePerm = true,
            showIpv4 = true,
            theme = AppTheme.DEFAULT,
        )
        assertFalse(clean.animationsCustom)
        assertFalse(clean.needsLockdown)
        assertTrue(clean.copy(adbWifi = true).needsLockdown)
        assertTrue(clean.copy(adbUsb = true).needsLockdown)
        assertTrue(clean.copy(animScale = 0.5f).animationsCustom)
        assertTrue(clean.copy(animScale = 0.5f).needsLockdown)
        assertTrue(clean.copy(animationsMixed = true).animationsCustom)
        assertTrue(clean.copy(animationsMixed = true).needsLockdown)
    }

    @Test
    fun batteryCurrentNormalization_handlesMaAndMicroAmps() {
        assertNull(normalizeBatteryCurrentMa(0))
        assertNull(normalizeBatteryCurrentMa(Int.MIN_VALUE))
        assertEquals(-73, normalizeBatteryCurrentMa(-73))
        assertEquals(-73, normalizeBatteryCurrentMa(-73_000))
        assertEquals(320, normalizeBatteryCurrentMa(320_000))
        assertEquals("+320\u00A0mA", formatBatteryCurrentMa(320))
        assertEquals("-73\u00A0mA", formatBatteryCurrentMa(-73))
    }

    @Test
    fun hardwareFeatureFormatters_decodeVulkanKeystoreAndTimeout() {
        assertEquals("1.3", formatVulkanVersion(4206592))
        assertNull(formatVulkanVersion(0))
        assertEquals("KeyMint\u00A02.0", formatKeystoreLabel(200, hasStrongBox = false))
        assertEquals("KeyMint\u00A03.0 · StrongBox", formatKeystoreLabel(300, hasStrongBox = true))
        assertEquals("KeyMaster\u00A04.1", formatKeystoreLabel(41, hasStrongBox = false))
        assertEquals("15\u00A0s", formatScreenTimeout(15_000))
        assertEquals("2\u00A0min", formatScreenTimeout(120_000))
        assertEquals("1m\u00A030s", formatScreenTimeout(90_000))
    }

    @Test
    fun liveSensorFormatters_formatCompassAndBarometer() {
        assertEquals("N", compassCardinal(0f))
        assertEquals("N", compassCardinal(359f))
        assertEquals("E", compassCardinal(90f))
        assertEquals("SW", compassCardinal(225f))
        assertEquals("N", compassCardinal(-10f))
        assertEquals("214°\u00A0SW · 47\u00A0µT", formatCompassReading(214.4f, 47.2f))
        assertEquals("47\u00A0µT", formatCompassReading(null, 47.2f))
        assertNull(formatCompassReading(null, null))
        assertEquals("1013.3\u00A0hPa (~42\u00A0m)", formatBarometerReading(1013.25f, 42.1f))
        assertEquals(0f, gyroMagnitudeDps(0f, 0f, 0f), 0.001f)
        assertEquals(180f, gyroMagnitudeDps(Math.PI.toFloat(), 0f, 0f), 0.01f)
    }
}

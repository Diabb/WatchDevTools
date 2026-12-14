/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.Settings
import android.widget.Toast

internal const val SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled"
internal const val ADB_WIFI_VERIFY_DELAY_MS = 400L
internal const val PREFS_NAME = "watchdevtools_prefs"
internal const val PREF_SHOW_IPV4 = "show_ipv4"
internal const val STAY_AWAKE_PLUGGED_ALL =
    BatteryManager.BATTERY_PLUGGED_AC or
        BatteryManager.BATTERY_PLUGGED_USB or
        BatteryManager.BATTERY_PLUGGED_WIRELESS

internal const val COLOR_ADB_ON_BG = 0xFFB34700.toInt()
internal const val COLOR_AWAKE_ON_BG = 0xFF1B5E20.toInt()
internal const val COLOR_AWAKE_ON_FG = 0xFFC8E6C9.toInt()

internal val ANIMATION_SCALE_KEYS = listOf(
    Settings.Global.WINDOW_ANIMATION_SCALE,
    Settings.Global.TRANSITION_ANIMATION_SCALE,
    Settings.Global.ANIMATOR_DURATION_SCALE,
)

internal val OBSERVED_GLOBAL_SETTINGS = listOf(
    SETTING_ADB_WIFI_ENABLED,
    Settings.Global.ADB_ENABLED,
    Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
    Settings.Global.WIFI_ON,
    Settings.Global.BLUETOOTH_ON,
    Settings.Global.ANIMATOR_DURATION_SCALE,
)

internal data class DevFlagsSnapshot(
    val adbWifi: Boolean,
    val adbUsb: Boolean,
    val stayAwake: Boolean,
    val animScale: Float,
    val animationsMixed: Boolean,
    val wifiOn: Boolean,
    val bluetoothOn: Boolean,
    val hasSecurePerm: Boolean,
    val showIpv4: Boolean,
) {
    val animationsCustom: Boolean
        get() = animationsMixed || animScale != 1f

    val needsLockdown: Boolean
        get() = adbWifi || adbUsb || animationsCustom
}

internal fun Context.readDevFlagsSnapshot(): DevFlagsSnapshot {
    val animScales = ANIMATION_SCALE_KEYS.map { Settings.Global.getFloat(contentResolver, it, 1f) }
    return DevFlagsSnapshot(
        adbWifi = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 1,
        adbUsb = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1,
        stayAwake = Settings.Global.getInt(contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0) != 0,
        animScale = animScales.first(),
        animationsMixed = animScales.distinct().size > 1,
        wifiOn = Settings.Global.getInt(contentResolver, Settings.Global.WIFI_ON, 0) != 0,
        bluetoothOn = Settings.Global.getInt(contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0,
        hasSecurePerm =
            checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED,
        showIpv4 = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_SHOW_IPV4, true),
    )
}

internal fun Context.toggleShowIpv4(): Boolean {
    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val now = !prefs.getBoolean(PREF_SHOW_IPV4, true)
    prefs.edit().putBoolean(PREF_SHOW_IPV4, now).apply()
    return now
}

internal fun nextAnimationScale(currentScale: Float): Float =
    when {
        currentScale == 0f -> 1f
        currentScale <= 0.5f -> 0f
        else -> 0.5f
    }

internal fun Context.toggleSecureGlobalSetting(
    key: String,
    onValue: Int,
    toastOnRes: Int,
    toastOffRes: Int,
): Boolean {
    val current = Settings.Global.getInt(contentResolver, key, 0)
    val next = if (current != 0) 0 else onValue
    return try {
        Settings.Global.putInt(contentResolver, key, next)
        Toast.makeText(
            this,
            if (next != 0) toastOnRes else toastOffRes,
            Toast.LENGTH_SHORT,
        ).show()
        true
    } catch (_: SecurityException) {
        Toast.makeText(this, R.string.toast_adb_wifi_no_perm, Toast.LENGTH_SHORT).show()
        false
    }
}

internal fun Context.cycleAnimationScales(currentScale: Float): Boolean {
    val nextScale = nextAnimationScale(currentScale)
    val toastRes = when (nextScale) {
        0f -> R.string.toast_animations_off
        0.5f -> R.string.toast_animations_half
        else -> R.string.toast_animations_on
    }
    return try {
        for (key in ANIMATION_SCALE_KEYS) {
            Settings.Global.putFloat(contentResolver, key, nextScale)
        }
        Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
        true
    } catch (_: SecurityException) {
        Toast.makeText(this, R.string.toast_adb_wifi_no_perm, Toast.LENGTH_SHORT).show()
        false
    }
}

internal fun Context.applyLockdown(): Boolean =
    try {
        Settings.Global.putInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0)
        Settings.Global.putInt(contentResolver, Settings.Global.ADB_ENABLED, 0)
        for (key in ANIMATION_SCALE_KEYS) {
            Settings.Global.putFloat(contentResolver, key, 1f)
        }
        Toast.makeText(this, R.string.toast_lockdown_done, Toast.LENGTH_SHORT).show()
        true
    } catch (_: SecurityException) {
        Toast.makeText(this, R.string.toast_adb_wifi_no_perm, Toast.LENGTH_SHORT).show()
        false
    }

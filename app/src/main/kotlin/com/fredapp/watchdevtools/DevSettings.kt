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
// Wear OS disables Wi-Fi via WearWifiMediator (OFF_NO_REQUESTS) when BT proxy is connected;
// setting this Developer Options key to 1 keeps Wi-Fi up for wireless ADB.
internal const val SETTING_CW_DISABLE_WIFI_MEDIATOR = "cw_disable_wifimediator"
internal const val ADB_WIFI_VERIFY_DELAY_MS = 400L
internal const val PREFS_NAME = "watchdevtools_prefs"
internal const val PREF_SHOW_IPV4 = "show_ipv4"
internal const val PREF_APP_THEME = "app_theme"
internal const val PREF_THEMES_UNLOCKED = "themes_unlocked"
internal const val PREF_WIFI_MEDIATOR_OVERRIDDEN = "wifi_mediator_overridden"
internal const val STAY_AWAKE_PLUGGED_ALL =
    BatteryManager.BATTERY_PLUGGED_AC or
            BatteryManager.BATTERY_PLUGGED_USB or
            BatteryManager.BATTERY_PLUGGED_WIRELESS

internal enum class AppTheme(val key: String) {
    DEFAULT("default"),
    MATRIX("matrix"),
    CYBERPUNK("cyberpunk"),
    ;

    fun next(): AppTheme = entries[(ordinal + 1) % entries.size]

    fun palette(): ThemePalette = when (this) {
        DEFAULT -> DEFAULT_PALETTE
        MATRIX -> MATRIX_PALETTE
        CYBERPUNK -> CYBERPUNK_PALETTE
    }

    companion object {
        fun fromKey(key: String?): AppTheme =
            entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

internal data class ThemePalette(
    val headerText: Int,
    val cardSurface: Int,
    val cardStroke: Int,
    val interactiveRowBg: Int,
    val sectionAccent: Int,
    val badgeBg: Int,
    val badgeStroke: Int,
    val labelMuted: Int,
    val valuePrimary: Int,
    val statusPositive: Int,
    val statusWarning: Int,
    val statusDanger: Int,
    val statusInactive: Int,
    val btnPrimaryBg: Int,
    val btnPrimaryFg: Int,
    val btnSecondaryBg: Int,
    val btnSecondaryFg: Int,
    val toggleOffBg: Int,
    val toggleOffStroke: Int,
    val adbOnBg: Int,
    val adbOnFg: Int,
    val awakeOnBg: Int,
    val awakeOnFg: Int,
    val useTerminalTypography: Boolean,
)

private val DEFAULT_PALETTE = ThemePalette(
    headerText = 0xFFFFFFFF.toInt(),
    cardSurface = 0xFF1A1C1E.toInt(),
    cardStroke = 0xFF2C2F33.toInt(),
    interactiveRowBg = 0xFF24272B.toInt(),
    sectionAccent = 0xFFA8C7FA.toInt(),
    badgeBg = 0xFF152536.toInt(),
    badgeStroke = 0xFF335C85.toInt(),
    labelMuted = 0xFF9AA0A6.toInt(),
    valuePrimary = 0xFFF1F3F4.toInt(),
    statusPositive = 0xFF81C784.toInt(),
    statusWarning = 0xFFFFB74D.toInt(),
    statusDanger = 0xFFFF6E6E.toInt(),
    statusInactive = 0xFF8E918F.toInt(),
    btnPrimaryBg = 0xFF004A77.toInt(),
    btnPrimaryFg = 0xFFC2E7FF.toInt(),
    btnSecondaryBg = 0xFF282A2D.toInt(),
    btnSecondaryFg = 0xFFE3E3E3.toInt(),
    toggleOffBg = 0xFF141618.toInt(),
    toggleOffStroke = 0xFF3C4043.toInt(),
    adbOnBg = 0xFFB34700.toInt(),
    adbOnFg = 0xFFFFFFFF.toInt(),
    awakeOnBg = 0xFF1B5E20.toInt(),
    awakeOnFg = 0xFFC8E6C9.toInt(),
    useTerminalTypography = false,
)

// Deep CRT OLED black with phosphor green accents and Red Pill crimson for active ADB warning;
// translucent cardSurface lets the low-FPS Matrix rain subtly scroll behind cards.
private val MATRIX_PALETTE = ThemePalette(
    headerText = 0xFF00FF41.toInt(),
    cardSurface = 0xD6040A05.toInt(),
    cardStroke = 0xFF1A6B32.toInt(),
    interactiveRowBg = 0xE60B1E11.toInt(),
    sectionAccent = 0xFF00E676.toInt(),
    badgeBg = 0xE6041409.toInt(),
    badgeStroke = 0xFF00C853.toInt(),
    labelMuted = 0xFF62C47E.toInt(),
    valuePrimary = 0xFFD7FFE2.toInt(),
    statusPositive = 0xFF00E676.toInt(),
    statusWarning = 0xFFFFFF52.toInt(),
    statusDanger = 0xFFFF5252.toInt(),
    statusInactive = 0xFF6D9678.toInt(),
    btnPrimaryBg = 0xFF006E2E.toInt(),
    btnPrimaryFg = 0xFFE8FFF0.toInt(),
    btnSecondaryBg = 0xFF08160C.toInt(),
    btnSecondaryFg = 0xFFCCF5D8.toInt(),
    toggleOffBg = 0xFF040C06.toInt(),
    toggleOffStroke = 0xFF1A6B32.toInt(),
    adbOnBg = 0xFFB71C1C.toInt(),
    adbOnFg = 0xFFFFFFFF.toInt(),
    awakeOnBg = 0xFF00C853.toInt(),
    awakeOnFg = 0xFF001A08.toInt(),
    useTerminalTypography = true,
)

// Translucent cards let the low-FPS aurora background drift subtly behind them,
// mirroring the Matrix theme approach.
private val CYBERPUNK_PALETTE = ThemePalette(
    headerText = 0xFF00F0FF.toInt(),
    cardSurface = 0xD6120B1E.toInt(),
    cardStroke = 0xFF3F2260.toInt(),
    interactiveRowBg = 0xE61D1330.toInt(),
    sectionAccent = 0xFF00F0FF.toInt(),
    badgeBg = 0xE6140D29.toInt(),
    badgeStroke = 0xFF6E299E.toInt(),
    labelMuted = 0xFFB39DDB.toInt(),
    valuePrimary = 0xFFF5EEFF.toInt(),
    statusPositive = 0xFF00F0FF.toInt(),
    statusWarning = 0xFFFFE600.toInt(),
    statusDanger = 0xFFFF2A85.toInt(),
    statusInactive = 0xFF9E8EB8.toInt(),
    btnPrimaryBg = 0xFF006B94.toInt(),
    btnPrimaryFg = 0xFFE0FAFF.toInt(),
    btnSecondaryBg = 0xFF211636.toInt(),
    btnSecondaryFg = 0xFFEAE0FF.toInt(),
    toggleOffBg = 0xFF0E091A.toInt(),
    toggleOffStroke = 0xFF532B78.toInt(),
    adbOnBg = 0xFFC48A12.toInt(),
    adbOnFg = 0xFF140B24.toInt(),
    awakeOnBg = 0xFF00D2E0.toInt(),
    awakeOnFg = 0xFF041B24.toInt(),
    useTerminalTypography = true,
)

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
    val theme: AppTheme,
    val themesUnlocked: Boolean = false,
) {
    val animationsCustom: Boolean
        get() = animationsMixed || animScale != 1f

    val needsLockdown: Boolean
        get() = adbWifi || adbUsb || animationsCustom
}

internal fun Context.readDevFlagsSnapshot(): DevFlagsSnapshot {
    val animScales = ANIMATION_SCALE_KEYS.map { Settings.Global.getFloat(contentResolver, it, 1f) }
    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val theme = AppTheme.fromKey(prefs.getString(PREF_APP_THEME, null))
    return DevFlagsSnapshot(
        adbWifi = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 1,
        adbUsb = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1,
        stayAwake = Settings.Global.getInt(
            contentResolver,
            Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
            0
        ) != 0,
        animScale = animScales.first(),
        animationsMixed = animScales.distinct().size > 1,
        wifiOn = Settings.Global.getInt(contentResolver, Settings.Global.WIFI_ON, 0) != 0,
        bluetoothOn = Settings.Global.getInt(contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0,
        hasSecurePerm =
            checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED,
        showIpv4 = prefs.getBoolean(PREF_SHOW_IPV4, true),
        theme = theme,
        themesUnlocked = prefs.getBoolean(PREF_THEMES_UNLOCKED, false) || theme != AppTheme.DEFAULT,
    )
}

internal fun Context.unlockThemes() {
    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(PREF_THEMES_UNLOCKED, true)
        .apply()
}

internal fun Context.toggleShowIpv4(): Boolean {
    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val now = !prefs.getBoolean(PREF_SHOW_IPV4, true)
    prefs.edit().putBoolean(PREF_SHOW_IPV4, now).apply()
    return now
}

internal fun Context.cycleAppTheme(): AppTheme {
    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val next = AppTheme.fromKey(prefs.getString(PREF_APP_THEME, null)).next()
    prefs.edit().putString(PREF_APP_THEME, next.key).apply()
    return next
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

internal fun Context.disableWifiMediatorForAdb() {
    val current = Settings.Global.getInt(contentResolver, SETTING_CW_DISABLE_WIFI_MEDIATOR, 0)
    if (current != 0) return
    Settings.Global.putInt(contentResolver, SETTING_CW_DISABLE_WIFI_MEDIATOR, 1)
    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(PREF_WIFI_MEDIATOR_OVERRIDDEN, true)
        .apply()
}

internal fun Context.restoreWifiMediatorIfOverridden() {
    val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    if (!prefs.getBoolean(PREF_WIFI_MEDIATOR_OVERRIDDEN, false)) return
    try {
        Settings.Global.putInt(contentResolver, SETTING_CW_DISABLE_WIFI_MEDIATOR, 0)
        prefs.edit().remove(PREF_WIFI_MEDIATOR_OVERRIDDEN).apply()
    } catch (_: SecurityException) {
        // Keep the override flag so the setting is restored once permission is available again.
    }
}

internal fun Context.applyLockdown(): Boolean =
    try {
        Settings.Global.putInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0)
        Settings.Global.putInt(contentResolver, Settings.Global.ADB_ENABLED, 0)
        restoreWifiMediatorIfOverridden()
        for (key in ANIMATION_SCALE_KEYS) {
            Settings.Global.putFloat(contentResolver, key, 1f)
        }
        Toast.makeText(this, R.string.toast_lockdown_done, Toast.LENGTH_SHORT).show()
        true
    } catch (_: SecurityException) {
        Toast.makeText(this, R.string.toast_adb_wifi_no_perm, Toast.LENGTH_SHORT).show()
        false
    }

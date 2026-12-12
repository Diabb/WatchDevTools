/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.BatteryManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.wear.tiles.TileService

/**
 * No-UI launcher triggered by tile buttons.
 *
 * Handles 1-tap direct toggles for `ADB Wi-Fi` (`adb_wifi_enabled`) and
 * `Stay awake` (`stay_on_while_plugged_in`) when `WRITE_SECURE_SETTINGS` has
 * been granted via ADB; otherwise falls back to opening Developer options.
 *
 * For all other supported settings actions, routes directly to the requested
 * Settings screen and triggers a tile update so cached state stays in sync.
 */
class LaunchDevOptionsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (val requestedAction = intent.getStringExtra(EXTRA_SETTINGS_ACTION)) {
            ACTION_TOGGLE_ADB_WIFI -> toggleSecureGlobalSetting(
                key = SETTING_ADB_WIFI_ENABLED,
                onValue = 1,
                toastOnRes = R.string.toast_adb_wifi_on,
                toastOffRes = R.string.toast_adb_wifi_off,
            )
            ACTION_TOGGLE_STAY_AWAKE -> toggleSecureGlobalSetting(
                key = Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
                onValue = STAY_AWAKE_PLUGGED_ALL,
                toastOnRes = R.string.toast_stay_awake_on,
                toastOffRes = R.string.toast_stay_awake_off,
            )
            else -> openSettingsScreen(supportedSettingsAction(requestedAction))
        }

        TileService.getUpdater(this).requestUpdate(DevOptionsTileService::class.java)
        finish()
    }

    private fun toggleSecureGlobalSetting(
        key: String,
        onValue: Int,
        toastOnRes: Int,
        toastOffRes: Int,
    ) {
        val current = Settings.Global.getInt(contentResolver, key, 0)
        val next = if (current != 0) 0 else onValue
        try {
            Settings.Global.putInt(contentResolver, key, next)
            Toast.makeText(
                this,
                if (next != 0) toastOnRes else toastOffRes,
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.toast_adb_wifi_no_perm, Toast.LENGTH_SHORT).show()
            openSettingsScreen(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }
    }

    private fun openSettingsScreen(action: String) {
        try {
            startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    companion object {
        /** Tile buttons pass the settings action or toggle command via this extra. */
        const val EXTRA_SETTINGS_ACTION = "settings_action"

        /** Custom tile action to toggle Wireless debugging (`adb_wifi_enabled`). */
        const val ACTION_TOGGLE_ADB_WIFI = "toggle_adb_wifi"

        /** Custom tile action to toggle Stay awake while charging (`stay_on_while_plugged_in`). */
        const val ACTION_TOGGLE_STAY_AWAKE = "toggle_stay_awake"

        private const val SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled"
        private const val STAY_AWAKE_PLUGGED_ALL =
            BatteryManager.BATTERY_PLUGGED_AC or
                BatteryManager.BATTERY_PLUGGED_USB or
                BatteryManager.BATTERY_PLUGGED_WIRELESS

        private val SUPPORTED_SETTINGS_ACTIONS = setOf(
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            Settings.ACTION_BLUETOOTH_SETTINGS,
            Settings.ACTION_WIFI_SETTINGS,
        )

        private fun supportedSettingsAction(action: String?): String =
            action
                ?.takeIf { it in SUPPORTED_SETTINGS_ACTIONS }
                ?: Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
    }
}

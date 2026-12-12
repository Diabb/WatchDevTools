/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.wear.tiles.TileService

/**
 * No-UI launcher triggered by tile buttons.
 *
 * When invoked with [ACTION_TOGGLE_ADB_WIFI], toggles `Settings.Global.adb_wifi_enabled`
 * if `WRITE_SECURE_SETTINGS` has been granted via ADB; otherwise falls back to opening
 * Developer options so the user can toggle Wireless debugging manually.
 *
 * For all other supported settings actions, routes directly to the requested Settings screen.
 * Always triggers a tile update so cached tile state stays in sync.
 */
class LaunchDevOptionsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requestedAction = intent.getStringExtra(EXTRA_SETTINGS_ACTION)

        if (requestedAction == ACTION_TOGGLE_ADB_WIFI) {
            toggleAdbWifi()
        } else {
            openSettingsScreen(supportedSettingsAction(requestedAction))
        }

        TileService.getUpdater(this).requestUpdate(DevOptionsTileService::class.java)
        finish()
    }

    private fun toggleAdbWifi() {
        val current = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0)
        val next = if (current == 1) 0 else 1
        try {
            Settings.Global.putInt(contentResolver, SETTING_ADB_WIFI_ENABLED, next)
            val toastRes = if (next == 1) R.string.toast_adb_wifi_on else R.string.toast_adb_wifi_off
            Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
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

        private const val SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled"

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

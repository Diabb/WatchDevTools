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
 * No-UI launcher triggered by tile buttons to open allowlisted system Settings screens.
 *
 * Privileged `Settings.Global` toggles are intentionally handled inside [DevOptionsTileService]
 * (gated by `BIND_TILE_PROVIDER`) rather than in this exported activity.
 */
class LaunchDevOptionsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent.getBooleanExtra(EXTRA_SHOW_NO_PERM_TOAST, false)) {
            Toast.makeText(this, R.string.toast_adb_wifi_no_perm, Toast.LENGTH_SHORT).show()
        }

        val action = supportedSettingsAction(intent.getStringExtra(EXTRA_SETTINGS_ACTION))
        openSettingsScreen(action)
        // Use applicationContext: finish() destroys this Activity before SysUiTileUpdateRequester unbinds.
        TileService.getUpdater(applicationContext).requestUpdate(DevOptionsTileService::class.java)
        finish()
    }

    private fun openSettingsScreen(action: String) {
        try {
            startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    companion object {
        /** Tile buttons pass an allowlisted Settings action via this extra. */
        const val EXTRA_SETTINGS_ACTION = "settings_action"

        /** Shows the `WRITE_SECURE_SETTINGS` grant hint toast before opening Developer options. */
        const val EXTRA_SHOW_NO_PERM_TOAST = "show_no_perm_toast"

        private val SUPPORTED_SETTINGS_ACTIONS = setOf(
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            Settings.ACTION_BLUETOOTH_SETTINGS,
            Settings.ACTION_WIFI_SETTINGS,
        )

        internal fun supportedSettingsAction(action: String?): String =
            action
                ?.takeIf { it in SUPPORTED_SETTINGS_ACTIONS }
                ?: Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
    }
}

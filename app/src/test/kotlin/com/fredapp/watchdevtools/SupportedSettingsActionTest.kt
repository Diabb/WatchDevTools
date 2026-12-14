/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Test

class SupportedSettingsActionTest {

    @Test
    fun allowlistedActions_areKept() {
        assertEquals(
            Settings.ACTION_WIFI_SETTINGS,
            LaunchDevOptionsActivity.supportedSettingsAction(Settings.ACTION_WIFI_SETTINGS),
        )
        assertEquals(
            Settings.ACTION_BLUETOOTH_SETTINGS,
            LaunchDevOptionsActivity.supportedSettingsAction(Settings.ACTION_BLUETOOTH_SETTINGS),
        )
        assertEquals(
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            LaunchDevOptionsActivity.supportedSettingsAction(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        )
    }

    @Test
    fun unknownOrNull_fallsBackToDevOptions() {
        assertEquals(
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            LaunchDevOptionsActivity.supportedSettingsAction("android.settings.SECURITY_SETTINGS"),
        )
        assertEquals(
            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            LaunchDevOptionsActivity.supportedSettingsAction(null),
        )
    }
}

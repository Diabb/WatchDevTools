/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ActionBuilders.launchAction
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.weight
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.layout.androidImageResource
import androidx.wear.protolayout.layout.imageResource
import androidx.wear.protolayout.material3.ButtonColors
import androidx.wear.protolayout.material3.ButtonDefaults.filledButtonColors
import androidx.wear.protolayout.material3.ButtonDefaults.filledTonalButtonColors
import androidx.wear.protolayout.material3.ButtonGroupDefaults.DEFAULT_SPACER_BETWEEN_BUTTON_GROUPS
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.button
import androidx.wear.protolayout.material3.buttonGroup
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textEdgeButton
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tile
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.time.Duration.Companion.minutes

private const val CLICK_ADB_WIFI = "adb_wifi"
private const val CLICK_STAY_AWAKE = "stay_awake"
private const val CLICK_WIFI = "wifi"
private const val CLICK_BLUETOOTH = "bt"
private const val CLICK_DEV_OPTIONS = "dev"
private const val CLICK_INFO = "info"
private const val CLICK_REFRESH = "refresh"

private const val WHITE = 0xFFFFFFFF.toInt()

/**
 * Material 3 Wear OS tile offering 1-tap direct toggles (`ADB Wi-Fi` and `Stay awake`)
 * via [loadAction], quick-access icon buttons for Wi-Fi, Bluetooth, and Developer options,
 * and a bottom edge button to open [DeviceInfoActivity].
 */
class DevOptionsTileService : Material3TileService() {

    override suspend fun MaterialScope.tileResponse(
        requestParams: RequestBuilders.TileRequest
    ): Tile {
        when (requestParams.currentState.lastClickableId) {
            CLICK_ADB_WIFI -> toggleAdbWifi()
            CLICK_STAY_AWAKE -> toggleSecureGlobalSetting(
                key = Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
                onValue = STAY_AWAKE_PLUGGED_ALL,
                toastOnRes = R.string.toast_stay_awake_on,
                toastOffRes = R.string.toast_stay_awake_off,
            )
        }

        val flags = readDevFlagsSnapshot()
        val batteryPct = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.let { extractBatterySnapshot(it).pct }
            ?: -1
        val ipv4 = if (flags.adbWifi && flags.showIpv4) localWifiIpv4() else null
        val headerText = formatTileHeader(
            appName = getString(R.string.app_name),
            ipv4 = ipv4,
            showIpv4 = flags.showIpv4,
            isAdbWifiOn = flags.adbWifi,
            batteryPct = batteryPct,
        )
        val showingIpv4 = ipv4 != null
        val isLowBattery = batteryPct in 0 until LOW_BATTERY_THRESHOLD

        val inactiveColors = filledTonalButtonColors().copy(iconColor = colorScheme.onSurface)
        val adbActiveColors = ButtonColors(
            containerColor = COLOR_ADB_ON_BG.argb,
            iconColor = WHITE.argb,
            labelColor = WHITE.argb,
            secondaryLabelColor = WHITE.argb,
        )
        val awakeActiveColors = ButtonColors(
            containerColor = COLOR_AWAKE_ON_BG.argb,
            iconColor = COLOR_AWAKE_ON_FG.argb,
            labelColor = COLOR_AWAKE_ON_FG.argb,
            secondaryLabelColor = COLOR_AWAKE_ON_FG.argb,
        )

        val layout = primaryLayout(
            titleSlot = {
                text(
                    text = headerText.layoutString,
                    typography = Typography.TITLE_SMALL,
                    color = when {
                        showingIpv4 -> colorScheme.primary
                        isLowBattery -> colorScheme.error
                        flags.adbWifi -> colorScheme.primary
                        else -> colorScheme.onSurfaceVariant
                    },
                )
            },
            mainSlot = {
                LayoutElementBuilders.Column.Builder()
                    .setWidth(expand())
                    .setHeight(expand())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .addContent(
                        button(
                            onClick = toggleOrDevOptionsClickable(CLICK_ADB_WIFI, flags.hasSecurePerm),
                            labelContent = {
                                text(getString(R.string.chip_adb_wifi_title).layoutString)
                            },
                            secondaryLabelContent = {
                                text(
                                    getString(
                                        if (flags.adbWifi) R.string.status_on else R.string.status_off
                                    ).layoutString
                                )
                            },
                            iconContent = {
                                icon(imageResource(androidImageResource(R.drawable.ic_adb)))
                            },
                            width = expand(),
                            height = weight(1f),
                            colors = if (flags.adbWifi) adbActiveColors else inactiveColors,
                        )
                    )
                    .addContent(DEFAULT_SPACER_BETWEEN_BUTTON_GROUPS)
                    .addContent(
                        buttonGroup(width = expand(), height = weight(1f)) {
                            buttonGroupItem {
                                actionIconButton(
                                    onClick = toggleOrDevOptionsClickable(
                                        CLICK_STAY_AWAKE,
                                        flags.hasSecurePerm,
                                    ),
                                    iconRes = R.drawable.ic_awake,
                                    contentDesc = getString(R.string.btn_stay_awake),
                                    colors = if (flags.stayAwake) awakeActiveColors else inactiveColors,
                                )
                            }
                            buttonGroupItem {
                                actionIconButton(
                                    onClick = settingsClickable(
                                        CLICK_WIFI,
                                        Settings.ACTION_WIFI_SETTINGS,
                                    ),
                                    iconRes = R.drawable.ic_wifi,
                                    contentDesc = getString(R.string.btn_wifi),
                                    colors = if (flags.wifiOn) filledButtonColors() else inactiveColors,
                                )
                            }
                            buttonGroupItem {
                                actionIconButton(
                                    onClick = settingsClickable(
                                        CLICK_BLUETOOTH,
                                        Settings.ACTION_BLUETOOTH_SETTINGS,
                                    ),
                                    iconRes = R.drawable.ic_bluetooth,
                                    contentDesc = getString(R.string.btn_bluetooth),
                                    colors = if (flags.bluetoothOn) {
                                        filledButtonColors()
                                    } else {
                                        inactiveColors
                                    },
                                )
                            }
                            buttonGroupItem {
                                actionIconButton(
                                    onClick = settingsClickable(
                                        CLICK_DEV_OPTIONS,
                                        Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                                    ),
                                    iconRes = R.drawable.ic_settings,
                                    contentDesc = getString(R.string.btn_dev_options),
                                    colors = inactiveColors,
                                )
                            }
                        }
                    )
                    .build()
            },
            bottomSlot = {
                textEdgeButton(
                    onClick = clickable(
                        id = CLICK_INFO,
                        action = launchAction(
                            ComponentName(packageName, DeviceInfoActivity::class.java.name),
                            mapOf(
                                DeviceInfoActivity.EXTRA_SCROLL_TO_INFO to
                                    ActionBuilders.AndroidBooleanExtra.Builder()
                                        .setValue(true)
                                        .build(),
                            ),
                        ),
                    ),
                    colors = filledTonalButtonColors(),
                ) {
                    text(getString(R.string.btn_info).layoutString)
                }
            },
            onClick = clickable(id = CLICK_REFRESH, action = loadAction()),
        )

        return tile(
            timeline = Timeline.fromLayoutElement(layout),
            freshness = 1.minutes,
        )
    }

    private fun MaterialScope.actionIconButton(
        onClick: ModifiersBuilders.Clickable,
        @DrawableRes iconRes: Int,
        contentDesc: String,
        colors: ButtonColors,
    ) = iconButton(
        onClick = onClick,
        iconContent = { icon(imageResource(androidImageResource(iconRes))) },
        modifier = LayoutModifier.contentDescription(contentDesc),
        width = expand(),
        height = expand(),
        colors = colors,
    )

    private fun toggleOrDevOptionsClickable(
        clickId: String,
        hasSecurePerm: Boolean,
    ): ModifiersBuilders.Clickable =
        if (hasSecurePerm) {
            clickable(id = clickId, action = loadAction())
        } else {
            settingsClickable(
                clickId = clickId,
                settingsAction = Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                showNoPermToast = true,
            )
        }

    private suspend fun toggleAdbWifi() {
        val current = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0)
        val next = if (current != 0) 0 else 1
        if (next == 1 && Settings.Global.getInt(contentResolver, Settings.Global.WIFI_ON, 0) == 0) {
            Toast.makeText(this, R.string.toast_adb_wifi_needs_wifi, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            Settings.Global.putInt(contentResolver, SETTING_ADB_WIFI_ENABLED, next)
            if (next == 1) {
                // AdbDebuggingManager validates Wi-Fi / trusted AP asynchronously and resets
                // adb_wifi_enabled back to 0 if rejected; wait briefly before rendering the tile.
                suspendCoroutine { cont ->
                    Handler(Looper.getMainLooper()).postDelayed(
                        { cont.resume(Unit) },
                        ADB_WIFI_VERIFY_DELAY_MS,
                    )
                }
                val stayedOn =
                    Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 1
                Toast.makeText(
                    this,
                    if (stayedOn) R.string.toast_adb_wifi_on else R.string.toast_adb_wifi_needs_wifi,
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                Toast.makeText(this, R.string.toast_adb_wifi_off, Toast.LENGTH_SHORT).show()
            }
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.toast_adb_wifi_no_perm, Toast.LENGTH_SHORT).show()
        }
    }

    private fun settingsClickable(
        clickId: String,
        settingsAction: String,
        showNoPermToast: Boolean = false,
    ): ModifiersBuilders.Clickable {
        val extras = buildMap<String, ActionBuilders.AndroidExtra> {
            put(
                LaunchDevOptionsActivity.EXTRA_SETTINGS_ACTION,
                ActionBuilders.AndroidStringExtra.Builder().setValue(settingsAction).build(),
            )
            if (showNoPermToast) {
                put(
                    LaunchDevOptionsActivity.EXTRA_SHOW_NO_PERM_TOAST,
                    ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build(),
                )
            }
        }
        return clickable(
            id = clickId,
            action = launchAction(
                ComponentName(packageName, LaunchDevOptionsActivity::class.java.name),
                extras,
            ),
        )
    }
}

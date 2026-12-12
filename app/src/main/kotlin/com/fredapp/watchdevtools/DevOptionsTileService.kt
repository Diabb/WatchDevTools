/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.provider.Settings
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.ContainerDimension
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.DimensionBuilders.wrap
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.FontStyle
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import java.net.Inet4Address
import java.net.NetworkInterface

// Bump this string whenever the layout schema changes - it forces the Wear OS
// renderer to discard cached visuals and re-fetch from us.
private const val RESOURCES_VERSION = "8"
private const val SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled"

private const val BUTTON_BG_NEUTRAL = 0xFF242629.toInt()
private const val BUTTON_BG_ADB_ON = 0xFFC85A00.toInt()
private const val BUTTON_BG_ACTIVE = 0xFF1F4A8C.toInt()
private const val TITLE_COLOR = 0xFFAAAAAA.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

/**
 * Tile providing a 1-tap Wireless debugging (ADB Wi-Fi) toggle (when
 * `WRITE_SECURE_SETTINGS` is granted via ADB, otherwise falling back to
 * Developer options), plus quick shortcuts to Developer options, Wi-Fi,
 * and Bluetooth settings.
 */
class DevOptionsTileService : TileService() {

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> {
        val resources = ResourceBuilders.Resources.Builder()
            .setVersion(RESOURCES_VERSION)
            .build()

        return CallbackToFutureAdapter.getFuture { completer ->
            completer.set(resources)
            "DevOptionsTileService#onTileResourcesRequest"
        }
    }

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<Tile> {
        val isAdbWifiOn = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 1
        val isWifiOn = Settings.Global.getInt(contentResolver, Settings.Global.WIFI_ON, 0) != 0
        val isBluetoothOn = Settings.Global.getInt(contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0

        val adbLabel = getString(
            if (isAdbWifiOn) R.string.btn_adb_wifi_on else R.string.btn_adb_wifi_off
        )
        val adbBgColor = if (isAdbWifiOn) BUTTON_BG_ADB_ON else BUTTON_BG_NEUTRAL
        val wifiBgColor = if (isWifiOn) BUTTON_BG_ACTIVE else BUTTON_BG_NEUTRAL
        val btBgColor = if (isBluetoothOn) BUTTON_BG_ACTIVE else BUTTON_BG_NEUTRAL
        val titleText = if (isAdbWifiOn) {
            localWifiIpv4() ?: getString(R.string.tile_title)
        } else {
            getString(R.string.tile_title)
        }

        val title = LayoutElementBuilders.Text.Builder()
            .setText(titleText)
            .setFontStyle(
                FontStyle.Builder()
                    .setSize(sp(12f))
                    .setColor(argb(TITLE_COLOR))
                    .build()
            )
            .build()

        val devRow = LayoutElementBuilders.Row.Builder()
            .setWidth(wrap())
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                button(
                    label = getString(R.string.btn_dev_options),
                    settingsAction = Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                    clickId = "dev",
                    width = wrap(),
                    textSizeSp = 14f,
                    horizontalPaddingDp = 12f,
                    verticalPaddingDp = 10f,
                )
            )
            .addContent(horizontalSpacer(6))
            .addContent(
                button(
                    label = getString(R.string.btn_info),
                    settingsAction = null,
                    clickId = "info",
                    targetClassName = "com.fredapp.watchdevtools.DeviceInfoActivity",
                    width = wrap(),
                    textSizeSp = 14f,
                    horizontalPaddingDp = 12f,
                    verticalPaddingDp = 10f,
                )
            )
            .build()

        val secondaryRow = LayoutElementBuilders.Row.Builder()
            .setWidth(wrap())
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                button(
                    label = getString(R.string.btn_wifi),
                    settingsAction = Settings.ACTION_WIFI_SETTINGS,
                    clickId = "wifi",
                    bgColor = wifiBgColor,
                    width = wrap(),
                    textSizeSp = 14f,
                    horizontalPaddingDp = 14f,
                    verticalPaddingDp = 10f,
                )
            )
            .addContent(horizontalSpacer(6))
            .addContent(
                button(
                    label = getString(R.string.btn_bluetooth),
                    settingsAction = Settings.ACTION_BLUETOOTH_SETTINGS,
                    clickId = "bt",
                    bgColor = btBgColor,
                    width = wrap(),
                    textSizeSp = 14f,
                    horizontalPaddingDp = 14f,
                    verticalPaddingDp = 10f,
                )
            )
            .build()

        val column = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setWidth(expand())
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setStart(dp(16f))
                            .setEnd(dp(16f))
                            .build()
                    )
                    .build()
            )
            .addContent(title)
            .addContent(verticalSpacer(6))
            .addContent(
                button(
                    label = adbLabel,
                    settingsAction = LaunchDevOptionsActivity.ACTION_TOGGLE_ADB_WIFI,
                    clickId = "adb_wifi",
                    bgColor = adbBgColor,
                    textSizeSp = 15f,
                    horizontalPaddingDp = 16f,
                    verticalPaddingDp = 10f,
                )
            )
            .addContent(verticalSpacer(6))
            .addContent(devRow)
            .addContent(verticalSpacer(6))
            .addContent(secondaryRow)
            .build()

        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(column)
            .build()

        val tile = Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(
                TimelineBuilders.Timeline.Builder()
                    .addTimelineEntry(
                        TimelineBuilders.TimelineEntry.Builder()
                            .setLayout(
                                LayoutElementBuilders.Layout.Builder()
                                    .setRoot(root)
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .build()

        return CallbackToFutureAdapter.getFuture { completer ->
            completer.set(tile)
            "DevOptionsTileService#onTileRequest"
        }
    }

    /**
     * Build a pill-shaped clickable button that launches [targetClassName]
     * with optional [settingsAction] passed via [LaunchDevOptionsActivity.EXTRA_SETTINGS_ACTION].
     */
    private fun button(
        label: String,
        settingsAction: String?,
        clickId: String,
        targetClassName: String = "com.fredapp.watchdevtools.LaunchDevOptionsActivity",
        bgColor: Int = BUTTON_BG_NEUTRAL,
        width: ContainerDimension = expand(),
        textSizeSp: Float = 18f,
        horizontalPaddingDp: Float = 24f,
        verticalPaddingDp: Float = 12f,
    ): LayoutElementBuilders.LayoutElement {
        val activityBuilder = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName)
            .setClassName(targetClassName)

        if (settingsAction != null) {
            activityBuilder.addKeyToExtraMapping(
                LaunchDevOptionsActivity.EXTRA_SETTINGS_ACTION,
                ActionBuilders.AndroidStringExtra.Builder()
                    .setValue(settingsAction)
                    .build()
            )
        }

        val launchAction = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(activityBuilder.build())
            .build()

        val clickable = ModifiersBuilders.Clickable.Builder()
            .setId(clickId)
            .setOnClick(launchAction)
            .build()

        val text = LayoutElementBuilders.Text.Builder()
            .setText(label)
            .setFontStyle(
                FontStyle.Builder()
                    .setSize(sp(textSizeSp))
                    .setColor(argb(WHITE))
                    .build()
            )
            .build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(width)
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(clickable)
                    .setSemantics(
                        ModifiersBuilders.Semantics.Builder()
                            .setContentDescription(label)
                            .build()
                    )
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(bgColor))
                            .setCorner(
                                ModifiersBuilders.Corner.Builder()
                                    .setRadius(dp(26f))
                                    .build()
                            )
                            .build()
                    )
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setStart(dp(horizontalPaddingDp))
                            .setEnd(dp(horizontalPaddingDp))
                            .setTop(dp(verticalPaddingDp))
                            .setBottom(dp(verticalPaddingDp))
                            .build()
                    )
                    .build()
            )
            .addContent(text)
            .build()
    }

    private fun verticalSpacer(heightDp: Int): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Spacer.Builder()
            .setHeight(dp(heightDp.toFloat()))
            .build()

    private fun horizontalSpacer(widthDp: Int): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Spacer.Builder()
            .setWidth(dp(widthDp.toFloat()))
            .build()

    private fun localWifiIpv4(): String? {
        return try {
            var fallbackSiteLocal: String? = null
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (iface.name.startsWith("wlan")) return ip
                        if (addr.isSiteLocalAddress && fallbackSiteLocal == null) {
                            fallbackSiteLocal = ip
                        }
                    }
                }
            }
            fallbackSiteLocal
        } catch (_: Exception) {
            null
        }
    }
}

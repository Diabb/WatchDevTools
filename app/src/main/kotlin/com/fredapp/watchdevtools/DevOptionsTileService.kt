/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.provider.Settings
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Button
import androidx.wear.protolayout.material.ButtonColors
import androidx.wear.protolayout.material.Chip
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import java.net.Inet4Address
import java.net.NetworkInterface

// Bump this string whenever the layout schema or mapped resources change.
private const val RESOURCES_VERSION = "9"
private const val SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled"

private const val RES_ID_ADB = "ic_adb"
private const val RES_ID_AWAKE = "ic_awake"
private const val RES_ID_WIFI = "ic_wifi"
private const val RES_ID_BLUETOOTH = "ic_bluetooth"
private const val RES_ID_SETTINGS = "ic_settings"

private const val SURFACE_DARK = 0xFF202124.toInt()
private const val SURFACE_TONAL = 0xFF282A2D.toInt()
private const val TEXT_ON_SURFACE = 0xFFE3E3E3.toInt()
private const val TEXT_MUTED = 0xFF9AA0A6.toInt()
private const val ACCENT_BLUE_TEXT = 0xFFA8C7FA.toInt()

private const val ADB_ON_BG = 0xFFB34700.toInt()
private const val AWAKE_ON_BG = 0xFF1B5E20.toInt()
private const val AWAKE_ON_FG = 0xFFC8E6C9.toInt()
private const val RADIO_ON_BG = 0xFF004A77.toInt()
private const val RADIO_ON_FG = 0xFFC2E7FF.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

/**
 * Material Wear OS tile offering 1-tap direct toggles (`ADB Wi-Fi` and `Stay awake`),
 * quick-access circular icon buttons for Wi-Fi, Bluetooth, and Developer options,
 * and a bottom compact chip to open [DeviceInfoActivity].
 */
class DevOptionsTileService : TileService() {

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> {
        val builder = ResourceBuilders.Resources.Builder()
            .setVersion(RESOURCES_VERSION)

        ICON_RESOURCES.forEach { (id, resId) ->
            builder.addIdToImageMapping(
                id,
                ResourceBuilders.ImageResource.Builder()
                    .setAndroidResourceByResId(
                        ResourceBuilders.AndroidImageResourceByResId.Builder()
                            .setResourceId(resId)
                            .build()
                    )
                    .build()
            )
        }

        return CallbackToFutureAdapter.getFuture { completer ->
            completer.set(builder.build())
            "DevOptionsTileService#onTileResourcesRequest"
        }
    }

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<Tile> {
        val deviceConfig = requestParams.deviceConfiguration

        val isAdbWifiOn = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 1
        val isStayAwakeOn =
            Settings.Global.getInt(contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0) != 0
        val isWifiOn = Settings.Global.getInt(contentResolver, Settings.Global.WIFI_ON, 0) != 0
        val isBluetoothOn =
            Settings.Global.getInt(contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0

        val headerText = if (isAdbWifiOn) {
            localWifiIpv4() ?: getString(R.string.app_name)
        } else {
            getString(R.string.app_name)
        }

        val primaryLabel = Text.Builder(this, headerText)
            .setTypography(Typography.TYPOGRAPHY_CAPTION1)
            .setColor(argb(if (isAdbWifiOn) ACCENT_BLUE_TEXT else TEXT_MUTED))
            .build()

        val adbChip = Chip.Builder(
            this,
            activityClickable("adb_wifi", settingsAction = LaunchDevOptionsActivity.ACTION_TOGGLE_ADB_WIFI),
            deviceConfig,
        )
            .setWidth(expand())
            .setIconContent(RES_ID_ADB)
            .setPrimaryLabelContent(getString(R.string.chip_adb_wifi_title))
            .setSecondaryLabelContent(
                getString(if (isAdbWifiOn) R.string.status_on else R.string.status_off)
            )
            .setChipColors(
                ChipColors(
                    argb(if (isAdbWifiOn) ADB_ON_BG else SURFACE_DARK),
                    argb(if (isAdbWifiOn) WHITE else TEXT_ON_SURFACE),
                )
            )
            .build()

        val actionRow = LayoutElementBuilders.Row.Builder()
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                iconButton(
                    clickId = "stay_awake",
                    iconId = RES_ID_AWAKE,
                    contentDesc = getString(R.string.btn_stay_awake),
                    settingsAction = LaunchDevOptionsActivity.ACTION_TOGGLE_STAY_AWAKE,
                    bgColor = if (isStayAwakeOn) AWAKE_ON_BG else SURFACE_DARK,
                    fgColor = if (isStayAwakeOn) AWAKE_ON_FG else TEXT_ON_SURFACE,
                )
            )
            .addContent(horizontalSpacer(6))
            .addContent(
                iconButton(
                    clickId = "wifi",
                    iconId = RES_ID_WIFI,
                    contentDesc = getString(R.string.btn_wifi),
                    settingsAction = Settings.ACTION_WIFI_SETTINGS,
                    bgColor = if (isWifiOn) RADIO_ON_BG else SURFACE_DARK,
                    fgColor = if (isWifiOn) RADIO_ON_FG else TEXT_ON_SURFACE,
                )
            )
            .addContent(horizontalSpacer(6))
            .addContent(
                iconButton(
                    clickId = "bt",
                    iconId = RES_ID_BLUETOOTH,
                    contentDesc = getString(R.string.btn_bluetooth),
                    settingsAction = Settings.ACTION_BLUETOOTH_SETTINGS,
                    bgColor = if (isBluetoothOn) RADIO_ON_BG else SURFACE_DARK,
                    fgColor = if (isBluetoothOn) RADIO_ON_FG else TEXT_ON_SURFACE,
                )
            )
            .addContent(horizontalSpacer(6))
            .addContent(
                iconButton(
                    clickId = "dev",
                    iconId = RES_ID_SETTINGS,
                    contentDesc = getString(R.string.btn_dev_options),
                    settingsAction = Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                    bgColor = SURFACE_DARK,
                    fgColor = TEXT_ON_SURFACE,
                )
            )
            .build()

        val mainContent = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setWidth(expand())
            .addContent(adbChip)
            .addContent(verticalSpacer(8))
            .addContent(actionRow)
            .build()

        val infoChip = CompactChip.Builder(
            this,
            getString(R.string.btn_info),
            activityClickable(
                clickId = "info",
                targetClassName = "com.fredapp.watchdevtools.DeviceInfoActivity",
                settingsAction = null,
            ),
            deviceConfig,
        )
            .setChipColors(ChipColors(argb(SURFACE_TONAL), argb(TEXT_ON_SURFACE)))
            .build()

        val layoutRoot = PrimaryLayout.Builder(deviceConfig)
            .setPrimaryLabelTextContent(primaryLabel)
            .setContent(mainContent)
            .setPrimaryChipContent(infoChip)
            .build()

        val tile = Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(
                TimelineBuilders.Timeline.Builder()
                    .addTimelineEntry(
                        TimelineBuilders.TimelineEntry.Builder()
                            .setLayout(
                                LayoutElementBuilders.Layout.Builder()
                                    .setRoot(layoutRoot)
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

    private fun iconButton(
        clickId: String,
        iconId: String,
        contentDesc: String,
        settingsAction: String,
        bgColor: Int,
        fgColor: Int,
    ): Button =
        Button.Builder(
            this,
            activityClickable(clickId = clickId, settingsAction = settingsAction),
        )
            .setSize(dp(40f))
            .setIconContent(iconId)
            .setContentDescription(contentDesc)
            .setButtonColors(ButtonColors(argb(bgColor), argb(fgColor)))
            .build()

    private fun activityClickable(
        clickId: String,
        settingsAction: String?,
        targetClassName: String = "com.fredapp.watchdevtools.LaunchDevOptionsActivity",
    ): ModifiersBuilders.Clickable {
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

        return ModifiersBuilders.Clickable.Builder()
            .setId(clickId)
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(activityBuilder.build())
                    .build()
            )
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

    companion object {
        private val ICON_RESOURCES = mapOf(
            RES_ID_ADB to R.drawable.ic_adb,
            RES_ID_AWAKE to R.drawable.ic_awake,
            RES_ID_WIFI to R.drawable.ic_wifi,
            RES_ID_BLUETOOTH to R.drawable.ic_bluetooth,
            RES_ID_SETTINGS to R.drawable.ic_settings,
        )
    }
}

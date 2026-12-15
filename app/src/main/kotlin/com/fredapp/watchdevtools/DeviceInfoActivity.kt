/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.wear.tiles.TileService
import java.util.Locale
import kotlin.math.roundToInt

private const val RIPPLE_COLOR = 0x33FFFFFF

/**
 * Main Wear OS app screen combining live 1-tap developer controls (`ADB Wi-Fi`,
 * `Stay awake`, `Animations`, Wi-Fi/Bluetooth/Developer options shortcuts) with scrollable
 * AMOLED technical diagnostic cards (network, ADB flags, battery, memory, system).
 */
class DeviceInfoActivity : Activity() {

    private lateinit var rootFrame: FrameLayout
    private lateinit var scrollView: ScrollView
    private lateinit var headerView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var controlsContainer: LinearLayout
    private lateinit var contentContainer: LinearLayout
    private lateinit var refreshButton: Button
    private lateinit var aboutButton: Button
    private var currentCard: LinearLayout? = null
    private var palette: ThemePalette = AppTheme.DEFAULT.palette()
    private var matrixBgView: MatrixRainBackgroundView? = null
    private var easterEggOverlay: EasterEggOverlayView? = null
    private var easterEggToast: Toast? = null
    private var headerTapCount = 0
    private var lastHeaderTapMs = 0L
    private var lastBatteryRefreshMs = 0L
    private var cachedThermalHeadroom: Float = Float.NaN
    private var lastThermalHeadroomReadMs = 0L
    private val hasMicrophone: Boolean by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
    }
    @Volatile
    private var soundMeterRunning = false
    private var soundMeterThread: Thread? = null
    private var soundMeterValueView: TextView? = null
    private var soundMeterFillView: View? = null
    private var soundMeterFillDrawable: GradientDrawable? = null
    private var currentDbEstimate = 0.0
    private var peakDbEstimate = 0.0
    private var hasSoundSample = false
    private var sensorsExpanded = false
    private val allSensors: List<Sensor> by lazy {
        getSystemService(SensorManager::class.java)
            ?.getSensorList(Sensor.TYPE_ALL)
            ?.sortedWith(
                compareBy<Sensor>(
                    { it.type >= Sensor.TYPE_DEVICE_PRIVATE_BASE },
                    { if (it.type < Sensor.TYPE_DEVICE_PRIVATE_BASE) it.type else Int.MAX_VALUE },
                    { it.name.lowercase(Locale.US) },
                )
            )
            .orEmpty()
    }
    private var scrollToInfoPending = false
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var liveWifiInfo: WifiInfo? = null
    @Volatile
    private var displayedSsid: String? = null
    @Volatile
    private var displayedWifiConnected = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isResumed = false
    private var pendingAdbWifiEnable = false
    private var lockdownArmed = false
    private var settingsObserverRegistered = false

    private val refreshRunnable = Runnable {
        if (!isResumed) return@Runnable
        refresh()
    }

    private val disarmLockdownRunnable = Runnable {
        if (!lockdownArmed) return@Runnable
        lockdownArmed = false
        if (isResumed) refresh()
    }

    private var batteryReceiver: BroadcastReceiver? = null
    private var displayedBattery: BatterySnapshot? = null

    private val verifyAdbWifiRunnable = Runnable {
        if (!pendingAdbWifiEnable) return@Runnable
        pendingAdbWifiEnable = false
        val stayedOn = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 1
        Toast.makeText(
            this,
            if (stayedOn) R.string.toast_adb_wifi_on else R.string.toast_adb_wifi_needs_wifi,
            Toast.LENGTH_SHORT,
        ).show()
        if (isResumed) {
            refresh()
        }
        requestTileUpdate()
    }

    // AdbDebuggingManager updates adb_wifi_enabled asynchronously (e.g. resetting it to 0
    // when Wi-Fi disconnects or rejects an untrusted network), so observe Settings.Global live.
    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (pendingAdbWifiEnable &&
                Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 0
            ) {
                pendingAdbWifiEnable = false
                mainHandler.removeCallbacks(verifyAdbWifiRunnable)
                Toast.makeText(
                    this@DeviceInfoActivity,
                    R.string.toast_adb_wifi_needs_wifi,
                    Toast.LENGTH_SHORT,
                ).show()
            }
            scheduleRefresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scrollToInfoPending = intent.getBooleanExtra(EXTRA_SCROLL_TO_INFO, false)

        scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            isFocusable = true
            isFocusableInTouchMode = true
            isVerticalScrollBarEnabled = true
        }

        val isRound = resources.configuration.isScreenRound
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(
                dp(if (isRound) 18 else 14),
                dp(if (isRound) 28 else 16),
                dp(if (isRound) 18 else 14),
                dp(if (isRound) 48 else 24),
            )
        }

        headerView = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(palette.headerText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(2), 0, dp(2))
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { handleHeaderTap() }
        }
        root.addView(headerView)

        subtitleView = TextView(this).apply {
            setTextColor(palette.sectionAccent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(3), dp(10), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(5)
                bottomMargin = dp(4)
            }
            visibility = View.GONE
        }
        root.addView(subtitleView)

        controlsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        root.addView(controlsContainer)

        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        root.addView(contentContainer)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(if (isRound) 14 else 4),
                dp(6),
                dp(if (isRound) 14 else 4),
                dp(4),
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        refreshButton = actionButton(getString(R.string.info_btn_refresh), palette.btnPrimaryBg, palette.btnPrimaryFg) {
            refresh()
        }
        actions.addView(refreshButton)
        aboutButton = actionButton(getString(R.string.info_btn_about), palette.btnSecondaryBg, palette.btnSecondaryFg) {
            openSettings(Settings.ACTION_DEVICE_INFO_SETTINGS)
        }
        actions.addView(aboutButton)
        root.addView(actions)

        scrollView.addView(root)
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(
                scrollView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        setContentView(rootFrame)
        scrollView.requestFocus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        scrollToInfoPending = intent.getBooleanExtra(EXTRA_SCROLL_TO_INFO, false)
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        refresh()
        registerSettingsObserver()
        registerWifiCallback()
        registerBatteryReceiver()
        if (scrollToInfoPending) {
            scrollToInfoPending = false
            scrollView.post { scrollView.scrollTo(0, contentContainer.top) }
        }
    }

    override fun onPause() {
        super.onPause()
        isResumed = false
        pendingAdbWifiEnable = false
        lockdownArmed = false
        headerTapCount = 0
        easterEggToast?.cancel()
        easterEggToast = null
        clearEasterEggOverlay()
        stopMatrixBackground()
        stopSoundMeter()
        mainHandler.removeCallbacks(verifyAdbWifiRunnable)
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.removeCallbacks(disarmLockdownRunnable)
        unregisterSettingsObserver()
        unregisterBatteryReceiver()
        unregisterWifiCallback()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_LOCATION_PERMISSION -> {
                unregisterWifiCallback()
                registerWifiCallback()
                refresh()
            }
            REQ_AUDIO_PERMISSION -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    startSoundMeter()
                }
                refresh()
            }
        }
    }

    private fun refresh() {
        val savedScrollY = scrollView.scrollY
        controlsContainer.removeAllViews()
        contentContainer.removeAllViews()
        currentCard = null
        soundMeterValueView = null
        soundMeterFillView = null
        soundMeterFillDrawable = null

        val none = getString(R.string.info_none)
        val onText = getString(R.string.status_on)
        val offText = getString(R.string.status_off)
        val flags = readDevFlagsSnapshot()
        palette = flags.theme.palette()
        applyChromeTheme()
        updateMatrixBackground(flags.theme, flags.animScale)
        val animScaleLabel = if (flags.animationsMixed) {
            getString(R.string.info_animations_custom)
        } else {
            formatAnimScale(flags.animScale)
        }

        val cm = getSystemService(ConnectivityManager::class.java)
        val activeNetwork = cm?.activeNetwork
        val caps = cm?.getNetworkCapabilities(activeNetwork)
        val linkProps = cm?.getLinkProperties(activeNetwork)
        val netAddrs = collectNetworkAddresses(linkProps)

        if (flags.adbWifi && flags.showIpv4 && netAddrs.ipv4 != null) {
            subtitleView.text = netAddrs.ipv4
            subtitleView.visibility = View.VISIBLE
        } else {
            subtitleView.visibility = View.GONE
        }

        if (!flags.needsLockdown && lockdownArmed) {
            lockdownArmed = false
            mainHandler.removeCallbacks(disarmLockdownRunnable)
        }

        renderQuickControls(flags, onText, offText, animScaleLabel)
        renderNetworkCard(cm, caps, linkProps, netAddrs, none, onText, offText)
        renderAdbCard(flags, onText, offText)
        renderBatteryCard(none)
        renderMemoryCard()
        renderSystemCard(none, flags.theme)
        renderSoundMeterCard()
        renderSensorsCard(none)

        if (!scrollToInfoPending && savedScrollY > 0) {
            scrollView.post { scrollView.scrollTo(0, savedScrollY) }
        }
    }

    private fun applyChromeTheme() {
        headerView.setTextColor(palette.headerText)
        headerView.typeface = if (palette.useTerminalTypography) {
            Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        } else {
            Typeface.DEFAULT_BOLD
        }
        subtitleView.setTextColor(palette.sectionAccent)
        subtitleView.background = GradientDrawable().apply {
            setColor(palette.badgeBg)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), palette.badgeStroke)
        }
        refreshButton.setTextColor(palette.btnPrimaryFg)
        refreshButton.background = rippleBackground(palette.btnPrimaryBg, cornerRadiusDp = 24)
        aboutButton.setTextColor(palette.btnSecondaryFg)
        aboutButton.background = rippleBackground(palette.btnSecondaryBg, cornerRadiusDp = 24)
    }

    private fun renderQuickControls(
        flags: DevFlagsSnapshot,
        onText: String,
        offText: String,
        animScaleLabel: String,
    ) {
        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
            }
        }
        toggleRow.addView(
            toggleTileButton(
                iconRes = R.drawable.ic_adb,
                label = getString(R.string.chip_adb_wifi_short),
                contentDesc = "${getString(R.string.chip_adb_wifi_title)}, ${if (flags.adbWifi) onText else offText}",
                isActive = flags.adbWifi,
                activeBgColor = palette.adbOnBg,
                activeFgColor = palette.adbOnFg,
                endMarginDp = 6,
            ) {
                toggleAdbWifi()
            }
        )
        toggleRow.addView(
            toggleTileButton(
                iconRes = R.drawable.ic_awake,
                label = getString(R.string.btn_stay_awake_short),
                contentDesc = "${getString(R.string.btn_stay_awake)}, ${if (flags.stayAwake) onText else offText}",
                isActive = flags.stayAwake,
                activeBgColor = palette.awakeOnBg,
                activeFgColor = palette.awakeOnFg,
                endMarginDp = 6,
            ) {
                toggleStayAwake()
            }
        )
        toggleRow.addView(
            toggleTileButton(
                iconRes = R.drawable.ic_animations,
                label = animScaleLabel,
                contentDesc = "${getString(R.string.btn_animations)}, $animScaleLabel",
                isActive = flags.animationsCustom,
                activeBgColor = palette.btnPrimaryBg,
                activeFgColor = palette.btnPrimaryFg,
                endMarginDp = 0,
            ) {
                cycleAnimations(flags.animScale)
            }
        )
        controlsContainer.addView(toggleRow)

        val shortcutRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(6)
            }
        }
        shortcutRow.addView(
            shortcutIconButton(
                iconRes = R.drawable.ic_wifi,
                contentDesc = getString(R.string.btn_wifi),
                fgColor = if (flags.wifiOn) palette.sectionAccent else palette.labelMuted,
                endMarginDp = 6,
            ) { openSettings(Settings.ACTION_WIFI_SETTINGS) }
        )
        shortcutRow.addView(
            shortcutIconButton(
                iconRes = R.drawable.ic_bluetooth,
                contentDesc = getString(R.string.btn_bluetooth),
                fgColor = if (flags.bluetoothOn) palette.sectionAccent else palette.labelMuted,
                endMarginDp = 6,
            ) { openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }
        )
        shortcutRow.addView(
            shortcutIconButton(
                iconRes = R.drawable.ic_settings,
                contentDesc = getString(R.string.btn_dev_options),
                fgColor = palette.btnSecondaryFg,
                endMarginDp = 0,
            ) { openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
        )
        controlsContainer.addView(shortcutRow)
    }

    private fun renderNetworkCard(
        cm: ConnectivityManager?,
        caps: NetworkCapabilities?,
        linkProps: LinkProperties?,
        netAddrs: NetworkAddresses,
        none: String,
        onText: String,
        offText: String,
    ) {
        startCard(getString(R.string.info_section_network))
        val hasVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val transport = when {
            caps == null -> none
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> getString(R.string.btn_wifi)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> getString(R.string.btn_bluetooth)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> getString(R.string.info_transport_cellular)
            hasVpn -> "VPN"
            else -> getString(R.string.info_transport_other)
        }
        val wifiInfo = readWifiInfo(caps)
        val hasWifiMetrics =
            wifiInfo != null && (wifiInfo.frequency > 0 || wifiInfo.linkSpeed > 0 || wifiInfo.rssi in -126..-1)
        val ssid = resolveWifiSsid(caps, wifiInfo)
        displayedSsid = ssid
        val isWifiConnected =
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true || hasWifiMetrics || ssid != null
        displayedWifiConnected = isWifiConnected

        addRow(getString(R.string.info_label_transport), transport)
        if (caps != null) {
            val isCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
            val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val (internetText, internetColor) = when {
                isCaptivePortal -> getString(R.string.info_internet_captive) to palette.statusWarning
                isValidated -> getString(R.string.info_internet_ok) to palette.statusPositive
                else -> getString(R.string.info_internet_no) to palette.statusWarning
            }
            addRow(getString(R.string.info_label_internet), internetText, valueColor = internetColor)
            if (hasVpn && transport != "VPN") {
                addRow("VPN", onText, valueColor = palette.statusPositive)
            }
        }
        if (isWifiConnected) {
            val hasFineLocation =
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val locationEnabled =
                getSystemService(LocationManager::class.java)?.isLocationEnabled != false
            when {
                ssid != null -> addRow("SSID", ssid)
                !hasFineLocation -> addRow("SSID", getString(R.string.info_ssid_grant_location), palette.sectionAccent) {
                    requestLocationPermissionOrOpenAppSettings()
                }
                !locationEnabled -> addRow("SSID", getString(R.string.info_ssid_location_off), palette.sectionAccent) {
                    openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                }
                else -> addRow("SSID", none)
            }
        }
        addRow("IPv4", netAddrs.ipv4 ?: none, monospace = netAddrs.ipv4 != null)
        addRow(
            "IPv6",
            netAddrs.ipv6 ?: none,
            monospace = netAddrs.ipv6 != null,
            compactMono = netAddrs.ipv6 != null,
        )

        val gateway = linkProps?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway != null }
            ?.gateway?.hostAddress
        val dns = linkProps?.dnsServers
            ?.mapNotNull { it.hostAddress?.substringBefore('%') }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
        addRow(getString(R.string.info_label_gateway), gateway ?: none, monospace = gateway != null)
        addRow("DNS", dns ?: none, monospace = dns != null)
        if (linkProps != null) {
            val privateDnsHost = linkProps.privateDnsServerName?.takeIf { it.isNotEmpty() }
            val privateDnsValue = when {
                !linkProps.isPrivateDnsActive -> offText
                privateDnsHost != null -> privateDnsHost
                else -> getString(R.string.info_private_dns_auto)
            }
            addRow(
                getString(R.string.info_label_private_dns),
                privateDnsValue,
                monospace = privateDnsHost != null,
            )
        }
        formatProxy(cm?.defaultProxy)?.let { proxyDisplay ->
            addRow("Proxy", proxyDisplay, monospace = true)
        }

        // Android redacts networkId to -1 without ACCESS_FINE_LOCATION, while still
        // populating non-location metrics (rssi, linkSpeed, frequency).
        if (hasWifiMetrics) {
            if (wifiInfo.rssi in -126..-1) {
                addRow("RSSI", "${wifiInfo.rssi} dBm")
            }
            if (wifiInfo.linkSpeed > 0) {
                addRow(getString(R.string.info_label_link), "${wifiInfo.linkSpeed} Mbps")
            }
            if (wifiInfo.frequency > 0) {
                val band = when {
                    wifiInfo.frequency >= 5925 -> "6 GHz"
                    wifiInfo.frequency >= 4900 -> "5 GHz"
                    else -> "2.4 GHz"
                }
                val channel = wifiFrequencyToChannel(wifiInfo.frequency)
                val bandDetail = if (channel != null) "$band · ch $channel" else band
                addRow(getString(R.string.info_label_band), "${wifiInfo.frequency} MHz ($bandDetail)")
            }
        }
        netAddrs.mac?.let { mac ->
            addRow("MAC", mac, monospace = true)
        }
    }

    private fun renderAdbCard(
        flags: DevFlagsSnapshot,
        onText: String,
        offText: String,
    ) {
        startCard(getString(R.string.info_section_adb))
        addRow(
            getString(R.string.info_label_adb_usb),
            if (flags.adbUsb) onText else offText,
            valueColor = if (flags.adbUsb) palette.statusWarning else palette.statusInactive,
        ) {
            toggleAdbUsb()
        }
        addRow(
            "WRITE_SECURE",
            getString(if (flags.hasSecurePerm) R.string.info_granted else R.string.info_not_granted),
            valueColor = if (flags.hasSecurePerm) palette.statusPositive else palette.statusWarning,
        )
        addRow(
            getString(R.string.info_label_header_ip),
            if (flags.showIpv4) onText else offText,
            valueColor = if (flags.showIpv4) palette.statusPositive else palette.statusInactive,
        ) {
            toggleShowIpv4()
            requestTileUpdate()
            refresh()
        }
        val lockdownValue = when {
            !flags.needsLockdown -> getString(R.string.info_lockdown_safe)
            lockdownArmed -> getString(R.string.info_lockdown_confirm)
            else -> getString(R.string.info_lockdown_action)
        }
        addRow(
            getString(R.string.info_label_lockdown),
            lockdownValue,
            valueColor = if (flags.needsLockdown) palette.statusWarning else palette.statusPositive,
            onClick = if (flags.needsLockdown) ({ handleLockdownTap() }) else null,
        )
    }

    private fun renderBatteryCard(none: String) {
        startCard(getString(R.string.info_section_battery))
        val batIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val battery = batIntent?.let { extractBatterySnapshot(it) }
        displayedBattery = battery
        lastBatteryRefreshMs = SystemClock.elapsedRealtime()
        if (battery == null) return

        val levelColor = when {
            battery.pct in 0..20 -> palette.statusWarning
            battery.isCharging -> palette.statusPositive
            else -> palette.valuePrimary
        }
        addRow(
            getString(R.string.info_label_level),
            if (battery.pct >= 0) "${battery.pct}%" else none,
            valueColor = levelColor,
        )
        val pluggedLabel = if (battery.isCharging) pluggedSourceLabel(battery.plugged) else null
        val statusBase = getString(
            if (battery.isCharging) R.string.info_charging else R.string.info_discharging
        )
        val statusText = if (pluggedLabel != null) "$statusBase ($pluggedLabel)" else statusBase
        addRow(
            getString(R.string.info_label_status),
            statusText,
            valueColor = if (battery.isCharging) palette.statusPositive else palette.valuePrimary,
        )
        batteryHealthLabel(battery.health)?.let { (healthText, isGood) ->
            addRow(
                getString(R.string.info_label_health),
                healthText,
                valueColor = if (isGood) palette.statusPositive else palette.statusWarning,
            )
        }
        addRow(
            getString(R.string.info_label_temp),
            String.format(Locale.US, "%.1f °C", battery.tempTenths / 10f),
        )
        renderThermalRow()
        if (battery.voltageMv > 0) {
            addRow(getString(R.string.info_label_voltage), "${battery.voltageMv} mV")
        }
        val chargeCounterUah = getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            ?: 0
        if (chargeCounterUah >= 1000) {
            addRow(getString(R.string.info_label_charge), "${chargeCounterUah / 1000} mAh")
        }
    }

    private fun renderMemoryCard() {
        startCard(getString(R.string.info_section_memory))
        val am = getSystemService(ActivityManager::class.java)
        if (am != null) {
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val availMb = memInfo.availMem / (1024 * 1024)
            val totalMb = memInfo.totalMem / (1024 * 1024)
            addRow("RAM", "$availMb / $totalMb MB")
        }
        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
        val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
        addRow(getString(R.string.info_label_storage), String.format(Locale.US, "%.1f / %.1f GB", freeGb, totalGb))
    }

    private fun renderSystemCard(none: String, theme: AppTheme) {
        startCard(getString(R.string.info_section_system))
        val dm = resources.displayMetrics
        val shape = getString(
            if (resources.configuration.isScreenRound) R.string.info_screen_round else R.string.info_screen_rect
        )
        addRow(getString(R.string.info_label_model), "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        addRow("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        addRow(getString(R.string.info_label_patch), Build.VERSION.SECURITY_PATCH, monospace = true)
        addRow(getString(R.string.info_label_build), Build.DISPLAY, monospace = true, compactMono = true)
        if (Build.SUPPORTED_ABIS.isNotEmpty()) {
            addRow("ABI", Build.SUPPORTED_ABIS.joinToString(", "), monospace = true, compactMono = true)
        }
        addRow(getString(R.string.info_label_kernel), Os.uname().release, monospace = true, compactMono = true)
        val versionName = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionName
            }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        addRow(getString(R.string.info_label_version), versionName ?: none)
        addRow(
            getString(R.string.info_label_theme),
            themeLabel(theme),
            valueColor = palette.sectionAccent,
        ) {
            cycleAppTheme()
            requestTileUpdate()
            refresh()
        }
        addRow(
            getString(R.string.info_label_display),
            "${dm.widthPixels}×${dm.heightPixels} · ${dm.densityDpi} dpi ($shape)",
        )
        addRow(getString(R.string.info_label_uptime), formatUptime(SystemClock.elapsedRealtime()))
        val bootCount = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        if (bootCount >= 0) {
            addRow(getString(R.string.info_label_boots), bootCount.toString())
        }
    }

    private fun renderThermalRow() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        val status = pm.currentThermalStatus
        val (statusText, statusColor) = when (status) {
            PowerManager.THERMAL_STATUS_NONE ->
                getString(R.string.info_thermal_none) to palette.statusPositive
            PowerManager.THERMAL_STATUS_LIGHT ->
                getString(R.string.info_thermal_light) to palette.statusWarning
            PowerManager.THERMAL_STATUS_MODERATE ->
                getString(R.string.info_thermal_moderate) to palette.statusWarning
            PowerManager.THERMAL_STATUS_SEVERE ->
                getString(R.string.info_thermal_severe) to ALERT_HIGH_COLOR
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN,
            -> getString(R.string.info_thermal_critical) to ALERT_HIGH_COLOR
            else -> return
        }
        // PowerManager.getThermalHeadroom is rate-limited to once per 10 s (faster calls return NaN).
        val now = SystemClock.elapsedRealtime()
        if (now - lastThermalHeadroomReadMs >= THERMAL_HEADROOM_CACHE_MS || lastThermalHeadroomReadMs == 0L) {
            lastThermalHeadroomReadMs = now
            val sampled = pm.getThermalHeadroom(THERMAL_FORECAST_SEC)
            if (!sampled.isNaN() && sampled >= 0f) {
                cachedThermalHeadroom = sampled
            }
        }
        val valueText = if (!cachedThermalHeadroom.isNaN() && cachedThermalHeadroom >= 0f) {
            "$statusText · ${(cachedThermalHeadroom * 100f).roundToInt()}%"
        } else {
            statusText
        }
        addRow(getString(R.string.info_label_thermal), valueText, valueColor = statusColor)
    }

    // On-demand ambient sound level (~dB) using AudioRecord only while explicitly active and resumed.
    private fun renderSoundMeterCard() {
        if (!hasMicrophone) return
        startCard(getString(R.string.info_section_sound_meter))
        addRow(
            getString(R.string.info_label_mic),
            getString(if (soundMeterRunning) R.string.info_sound_stop else R.string.info_sound_start),
            valueColor = if (soundMeterRunning) palette.statusWarning else palette.sectionAccent,
        ) {
            if (soundMeterRunning) {
                stopSoundMeter()
                refresh()
            } else {
                startOrRequestSoundMeter()
            }
        }
        if (soundMeterRunning || hasSoundSample) {
            val initialText = if (hasSoundSample) {
                formatSoundMeterReading(currentDbEstimate, peakDbEstimate)
            } else {
                getString(R.string.info_sound_listening)
            }
            val initialColor = if (hasSoundSample) soundLevelColor(currentDbEstimate) else palette.valuePrimary
            soundMeterValueView = addRow(
                getString(R.string.info_label_level),
                initialText,
                valueColor = initialColor,
                monospace = true,
            )
            val fillDrawable = GradientDrawable().apply {
                setColor(initialColor)
                cornerRadius = dp(3).toFloat()
            }
            val fillView = View(this).apply {
                background = fillDrawable
                pivotX = 0f
                scaleX = if (hasSoundSample) soundLevelFraction(currentDbEstimate) else 0.02f
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            }
            val track = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    setColor(palette.interactiveRowBg)
                    cornerRadius = dp(3).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(6),
                ).apply {
                    topMargin = dp(4)
                    bottomMargin = dp(2)
                }
                addView(fillView)
            }
            soundMeterFillView = fillView
            soundMeterFillDrawable = fillDrawable
            (currentCard ?: contentContainer).addView(track)
        }
    }

    private fun startOrRequestSoundMeter() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startSoundMeter()
            refresh()
            return
        }
        val prefs = getPreferences(MODE_PRIVATE)
        val alreadyRequested = prefs.getBoolean(PREF_AUDIO_REQUESTED, false)
        if (alreadyRequested && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null),
                    )
                )
            } catch (_: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
            return
        }
        prefs.edit().putBoolean(PREF_AUDIO_REQUESTED, true).apply()
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERMISSION)
    }

    @SuppressLint("MissingPermission")
    private fun startSoundMeter() {
        if (soundMeterRunning) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val previousThread = soundMeterThread
        soundMeterRunning = true
        currentDbEstimate = 0.0
        peakDbEstimate = 0.0
        hasSoundSample = false

        val worker = Thread({
            try {
                previousThread?.join(250)
            } catch (_: InterruptedException) {
                return@Thread
            }
            val minBuf = AudioRecord.getMinBufferSize(
                SOUND_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) {
                notifySoundMeterUnavailable()
                return@Thread
            }
            val chunkSamples = SOUND_SAMPLE_RATE_HZ * SOUND_CHUNK_MS / 1000
            val bufferBytes = maxOf(minBuf, chunkSamples * 2)
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SOUND_SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    notifySoundMeterUnavailable()
                    return@Thread
                }
                recorder.startRecording()
                val samples = ShortArray(chunkSamples)
                var smoothedDb = Double.NaN
                var peakDb = 0.0
                var framesRead = 0
                while (soundMeterRunning) {
                    val read = recorder.read(samples, 0, samples.size)
                    if (read <= 0) break
                    val rawDb = computeSoundDbEstimate(samples, read)
                    framesRead++
                    // Skip the initial mic-open transient before tracking peak level.
                    if (framesRead == 1) continue
                    smoothedDb = if (smoothedDb.isNaN()) {
                        rawDb
                    } else {
                        SOUND_SMOOTHING_ALPHA * rawDb + (1.0 - SOUND_SMOOTHING_ALPHA) * smoothedDb
                    }
                    if (smoothedDb > peakDb) peakDb = smoothedDb
                    val uiDb = smoothedDb
                    val uiPeak = peakDb
                    mainHandler.post {
                        if (!soundMeterRunning || !isResumed) return@post
                        currentDbEstimate = uiDb
                        peakDbEstimate = uiPeak
                        hasSoundSample = true
                        updateSoundMeterUi(uiDb, uiPeak)
                    }
                }
            } catch (_: SecurityException) {
                notifySoundMeterUnavailable()
            } catch (_: IllegalStateException) {
                notifySoundMeterUnavailable()
            } finally {
                try {
                    if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                } catch (_: IllegalStateException) {
                    // Recorder may already be stopped by the audio HAL on error.
                }
                recorder?.release()
            }
        }, "wdt-db-meter").apply {
            isDaemon = true
        }
        soundMeterThread = worker
        worker.start()
    }

    private fun stopSoundMeter() {
        soundMeterRunning = false
        soundMeterValueView = null
        soundMeterFillView = null
        soundMeterFillDrawable = null
    }

    private fun notifySoundMeterUnavailable() {
        soundMeterRunning = false
        mainHandler.post {
            if (!isResumed) return@post
            Toast.makeText(this, getString(R.string.toast_sound_mic_busy), Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    private fun updateSoundMeterUi(db: Double, peak: Double) {
        val text = formatSoundMeterReading(db, peak)
        val color = soundLevelColor(db)
        soundMeterValueView?.text = buildRowText(
            label = getString(R.string.info_label_level),
            value = text,
            valueColor = color,
            monospace = true,
            compactMono = false,
            interactive = false,
        )
        soundMeterFillDrawable?.setColor(color)
        soundMeterFillView?.scaleX = soundLevelFraction(db)
    }

    private fun soundLevelColor(db: Double): Int = when {
        db >= 85.0 -> ALERT_HIGH_COLOR
        db >= 70.0 -> palette.statusWarning
        else -> palette.statusPositive
    }

    private fun soundLevelFraction(db: Double): Float =
        (db / 100.0).coerceIn(0.02, 1.0).toFloat()

    // Reads the static hardware sensor table via SensorManager (no active sensor listeners
    // and no runtime permissions required, so zero battery impact).
    private fun renderSensorsCard(none: String) {
        startCard(getString(R.string.info_section_sensors))
        val sensors = allSensors
        if (sensors.isEmpty()) {
            addRow(getString(R.string.info_label_total), none)
            return
        }
        val stdCount = sensors.count { it.type < Sensor.TYPE_DEVICE_PRIVATE_BASE }
        val oemCount = sensors.size - stdCount
        addRow(
            getString(R.string.info_label_total),
            "${sensors.size} ($stdCount std · $oemCount OEM)",
        )
        addRow(
            getString(R.string.info_label_list),
            getString(if (sensorsExpanded) R.string.info_sensors_hide else R.string.info_sensors_show),
            valueColor = palette.sectionAccent,
        ) {
            sensorsExpanded = !sensorsExpanded
            refresh()
        }
        if (sensorsExpanded) {
            for (sensor in sensors) {
                addRow(
                    label = formatSensorTypeLabel(sensor.stringType, sensor.type),
                    value = formatSensorDetails(
                        name = sensor.name,
                        vendor = sensor.vendor,
                        powerMa = sensor.power,
                        isWakeUp = sensor.isWakeUpSensor,
                    ),
                    compactMono = true,
                )
            }
        }
    }

    private fun readWifiInfo(caps: NetworkCapabilities?): WifiInfo? {
        liveWifiInfo?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val info = caps?.transportInfo as? WifiInfo
            if (info != null) return info
        }
        @Suppress("DEPRECATION")
        return applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
    }

    private fun resolveWifiSsid(caps: NetworkCapabilities?, wifiInfo: WifiInfo?): String? {
        extractSsid(liveWifiInfo)?.let { return it }
        extractSsid(wifiInfo)?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            extractSsid(caps?.transportInfo as? WifiInfo)?.let { return it }
        }
        @Suppress("DEPRECATION")
        val legacyInfo = applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
        return extractSsid(legacyInfo)
    }

    private fun extractSsid(info: WifiInfo?): String? {
        val raw = info?.ssid ?: return null
        if (raw.isEmpty() || raw == WifiManager.UNKNOWN_SSID) return null
        return raw.removeSurrounding("\"").takeIf { it.isNotEmpty() }
    }

    private fun registerSettingsObserver() {
        if (settingsObserverRegistered) return
        settingsObserverRegistered = true
        for (key in OBSERVED_GLOBAL_SETTINGS) {
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(key),
                false,
                settingsObserver,
            )
        }
    }

    private fun unregisterSettingsObserver() {
        if (!settingsObserverRegistered) return
        settingsObserverRegistered = false
        contentResolver.unregisterContentObserver(settingsObserver)
    }

    private fun scheduleRefresh() {
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.post(refreshRunnable)
    }

    private fun requestTileUpdate() {
        // Use applicationContext so SysUiTileUpdateRequester doesn't leak or crash if Activity finishes.
        TileService.getUpdater(applicationContext).requestUpdate(DevOptionsTileService::class.java)
    }

    private fun registerWifiCallback() {
        // Android 12+ redacts SSID from getNetworkCapabilities(); FLAG_INCLUDE_LOCATION_INFO
        // on a NetworkCallback is required to receive the unredacted WifiInfo.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || wifiCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onAvailable(network: Network) {
                if (!displayedWifiConnected) {
                    scheduleRefresh()
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val info = networkCapabilities.transportInfo as? WifiInfo ?: return
                liveWifiInfo = info
                if (!displayedWifiConnected || extractSsid(info) != displayedSsid) {
                    scheduleRefresh()
                }
            }

            override fun onLost(network: Network) {
                liveWifiInfo = null
                if (displayedWifiConnected) {
                    scheduleRefresh()
                }
            }
        }
        wifiCallback = callback
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        cm.registerNetworkCallback(request, callback)
    }

    private fun unregisterWifiCallback() {
        val callback = wifiCallback ?: return
        wifiCallback = null
        getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
    }

    private fun pluggedSourceLabel(plugged: Int): String? =
        when {
            (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 ->
                getString(R.string.info_plugged_wireless)
            (plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0 ->
                getString(R.string.info_plugged_usb)
            (plugged and BatteryManager.BATTERY_PLUGGED_AC) != 0 ->
                getString(R.string.info_plugged_ac)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                (plugged and BatteryManager.BATTERY_PLUGGED_DOCK) != 0 ->
                getString(R.string.info_plugged_dock)
            else -> null
        }

    private fun batteryHealthLabel(health: Int): Pair<String, Boolean>? =
        when (health) {
            BatteryManager.BATTERY_HEALTH_GOOD -> getString(R.string.info_health_good) to true
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> getString(R.string.info_health_overheat) to false
            BatteryManager.BATTERY_HEALTH_DEAD -> getString(R.string.info_health_dead) to false
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> getString(R.string.info_health_over_voltage) to false
            BatteryManager.BATTERY_HEALTH_COLD -> getString(R.string.info_health_cold) to false
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> getString(R.string.info_health_failure) to false
            else -> null
        }

    // Battery level/temperature change asynchronously via ACTION_BATTERY_CHANGED;
    // re-render immediately on pct/charging/health changes, but throttle minor mV/0.1°C jitter
    // to at most once every 10 s to save CPU and avoid rebuilding the screen during scrolling.
    private fun registerBatteryReceiver() {
        if (batteryReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val next = extractBatterySnapshot(intent)
                val now = SystemClock.elapsedRealtime()
                val majorChange = next.hasMajorChangeFrom(displayedBattery)
                val detailDue = next != displayedBattery &&
                    now - lastBatteryRefreshMs >= BATTERY_DETAIL_REFRESH_MS
                if (majorChange || detailDue) {
                    scheduleRefresh()
                }
            }
        }
        batteryReceiver = receiver
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
    }

    private fun unregisterBatteryReceiver() {
        val receiver = batteryReceiver ?: return
        batteryReceiver = null
        unregisterReceiver(receiver)
    }

    private fun toggleAdbWifi() {
        mainHandler.removeCallbacks(verifyAdbWifiRunnable)
        pendingAdbWifiEnable = false

        val current = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0)
        val next = if (current != 0) 0 else 1
        if (next == 1 && Settings.Global.getInt(contentResolver, Settings.Global.WIFI_ON, 0) == 0) {
            Toast.makeText(this, R.string.toast_adb_wifi_needs_wifi, Toast.LENGTH_SHORT).show()
            openSettings(Settings.ACTION_WIFI_SETTINGS)
            return
        }
        try {
            Settings.Global.putInt(contentResolver, SETTING_ADB_WIFI_ENABLED, next)
            if (next == 1) {
                pendingAdbWifiEnable = true
                refresh()
                mainHandler.postDelayed(verifyAdbWifiRunnable, ADB_WIFI_VERIFY_DELAY_MS)
            } else {
                Toast.makeText(this, R.string.toast_adb_wifi_off, Toast.LENGTH_SHORT).show()
                requestTileUpdate()
                refresh()
            }
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.toast_adb_wifi_no_perm, Toast.LENGTH_SHORT).show()
            openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }
    }

    private fun toggleAdbUsb() {
        val toggled = toggleSecureGlobalSetting(
            key = Settings.Global.ADB_ENABLED,
            onValue = 1,
            toastOnRes = R.string.toast_adb_usb_on,
            toastOffRes = R.string.toast_adb_usb_off,
        )
        if (toggled) {
            requestTileUpdate()
            refresh()
        } else {
            openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }
    }

    // Require a second tap within 3 s before killing active ADB transports so an accidental
    // scroll-tap cannot sever a debugging session.
    private fun handleLockdownTap() {
        if (!lockdownArmed) {
            lockdownArmed = true
            mainHandler.removeCallbacks(disarmLockdownRunnable)
            mainHandler.postDelayed(disarmLockdownRunnable, LOCKDOWN_ARM_TIMEOUT_MS)
            refresh()
            return
        }
        lockdown()
    }

    private fun lockdown() {
        lockdownArmed = false
        mainHandler.removeCallbacks(disarmLockdownRunnable)
        mainHandler.removeCallbacks(verifyAdbWifiRunnable)
        pendingAdbWifiEnable = false
        if (applyLockdown()) {
            requestTileUpdate()
            refresh()
        } else {
            openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }
    }

    private fun toggleStayAwake() {
        val toggled = toggleSecureGlobalSetting(
            key = Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
            onValue = STAY_AWAKE_PLUGGED_ALL,
            toastOnRes = R.string.toast_stay_awake_on,
            toastOffRes = R.string.toast_stay_awake_off,
        )
        if (toggled) {
            requestTileUpdate()
            refresh()
        } else {
            openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }
    }

    private fun cycleAnimations(currentScale: Float) {
        if (cycleAnimationScales(currentScale)) {
            requestTileUpdate()
            refresh()
        } else {
            openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }
    }

    private fun requestLocationPermissionOrOpenAppSettings() {
        val prefs = getPreferences(MODE_PRIVATE)
        val alreadyRequested = prefs.getBoolean(PREF_LOCATION_REQUESTED, false)
        if (alreadyRequested && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null),
                    )
                )
            } catch (_: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
            return
        }
        prefs.edit().putBoolean(PREF_LOCATION_REQUESTED, true).apply()
        requestPermissions(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
            REQ_LOCATION_PERMISSION,
        )
    }

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun themeLabel(theme: AppTheme): String = getString(
        when (theme) {
            AppTheme.DEFAULT -> R.string.theme_default
            AppTheme.MATRIX -> R.string.theme_matrix
            AppTheme.CYBERPUNK -> R.string.theme_cyberpunk
        }
    )

    // Homage to Android Developer Options' 7-tap Build Number unlock: tapping the header
    // 7 times cycles the theme and plays a brief one-shot visual burst when animations are on.
    private fun handleHeaderTap() {
        val now = SystemClock.elapsedRealtime()
        headerTapCount = if (now - lastHeaderTapMs <= EASTER_EGG_WINDOW_MS) headerTapCount + 1 else 1
        lastHeaderTapMs = now
        val remaining = EASTER_EGG_TAPS - headerTapCount
        when {
            remaining in 1..2 -> {
                headerView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showEasterEggToast(
                    resources.getQuantityString(R.plurals.easter_egg_countdown, remaining, remaining),
                )
            }
            remaining <= 0 -> {
                headerTapCount = 0
                headerView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val nextTheme = cycleAppTheme()
                requestTileUpdate()
                refresh()
                val msgRes = when (nextTheme) {
                    AppTheme.MATRIX -> R.string.easter_egg_matrix
                    AppTheme.CYBERPUNK -> R.string.easter_egg_cyberpunk
                    AppTheme.DEFAULT -> R.string.easter_egg_default
                }
                showEasterEggToast(getString(msgRes))
                val animScale = Settings.Global.getFloat(
                    contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
                if (animScale > 0f && nextTheme != AppTheme.DEFAULT) {
                    showEasterEggOverlay(nextTheme)
                }
            }
        }
    }

    private fun showEasterEggToast(message: String) {
        easterEggToast?.cancel()
        easterEggToast = Toast.makeText(this, message, Toast.LENGTH_SHORT).also { it.show() }
    }

    private fun showEasterEggOverlay(theme: AppTheme) {
        clearEasterEggOverlay()
        val overlay = EasterEggOverlayView(this, theme) { clearEasterEggOverlay() }
        easterEggOverlay = overlay
        rootFrame.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    private fun clearEasterEggOverlay() {
        val current = easterEggOverlay ?: return
        easterEggOverlay = null
        current.stop()
        rootFrame.removeView(current)
    }

    private fun updateMatrixBackground(theme: AppTheme, animScale: Float) {
        if (theme == AppTheme.MATRIX && isResumed && animScale > 0f) {
            if (matrixBgView == null) {
                val bg = MatrixRainBackgroundView(this)
                matrixBgView = bg
                rootFrame.addView(
                    bg,
                    0,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
            matrixBgView?.start()
        } else {
            stopMatrixBackground()
        }
    }

    private fun stopMatrixBackground() {
        val current = matrixBgView ?: return
        matrixBgView = null
        current.stop()
        rootFrame.removeView(current)
    }

    private fun startCard(title: String) {
        val cardBg = GradientDrawable().apply {
            setColor(palette.cardSurface)
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), palette.cardStroke)
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }
        val header = TextView(this).apply {
            text = title.uppercase(Locale.getDefault())
            setTextColor(palette.sectionAccent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.08f
            typeface = if (palette.useTerminalTypography) {
                Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            } else {
                Typeface.DEFAULT_BOLD
            }
            setPadding(dp(2), 0, 0, dp(4))
        }
        card.addView(header)
        contentContainer.addView(card)
        currentCard = card
    }

    private fun buildRowText(
        label: String,
        value: String,
        valueColor: Int,
        monospace: Boolean,
        compactMono: Boolean,
        interactive: Boolean,
    ): SpannableStringBuilder {
        val labelPart = "$label: "
        val displayValue = if (interactive) "$value ›" else value
        return SpannableStringBuilder(labelPart + displayValue).apply {
            setSpan(
                ForegroundColorSpan(palette.labelMuted),
                0,
                labelPart.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            setSpan(
                RelativeSizeSpan(0.92f),
                0,
                labelPart.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            setSpan(
                ForegroundColorSpan(valueColor),
                labelPart.length,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            setSpan(
                StyleSpan(Typeface.BOLD),
                labelPart.length,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            if (monospace || palette.useTerminalTypography) {
                setSpan(
                    TypefaceSpan("monospace"),
                    labelPart.length,
                    length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
            if (compactMono) {
                setSpan(
                    RelativeSizeSpan(0.88f),
                    labelPart.length,
                    length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
    }

    private fun addRow(
        label: String,
        value: String,
        valueColor: Int = palette.valuePrimary,
        monospace: Boolean = false,
        compactMono: Boolean = false,
        onClick: (() -> Unit)? = null,
    ): TextView {
        val styled = buildRowText(
            label = label,
            value = value,
            valueColor = valueColor,
            monospace = monospace,
            compactMono = compactMono,
            interactive = onClick != null,
        )
        val tv = TextView(this).apply {
            text = styled
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            if (onClick != null) {
                background = rippleBackground(palette.interactiveRowBg, cornerRadiusDp = 10)
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(32)
                setPadding(dp(8), dp(5), dp(8), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(3)
                    bottomMargin = dp(2)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onClick()
                }
            } else {
                setPadding(dp(2), dp(3), dp(2), dp(3))
                isLongClickable = true
                setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(label, value))
                    Toast.makeText(
                        this@DeviceInfoActivity,
                        getString(R.string.toast_copied, label),
                        Toast.LENGTH_SHORT,
                    ).show()
                    true
                }
            }
        }
        (currentCard ?: contentContainer).addView(tv)
        return tv
    }

    private fun toggleTileButton(
        @DrawableRes iconRes: Int,
        label: String,
        contentDesc: String,
        isActive: Boolean,
        activeBgColor: Int,
        activeFgColor: Int,
        endMarginDp: Int,
        onClick: () -> Unit,
    ): LinearLayout {
        val bgColor = if (isActive) activeBgColor else palette.toggleOffBg
        val fgColor = if (isActive) activeFgColor else palette.btnSecondaryFg
        val strokeColor = if (isActive) null else palette.toggleOffStroke
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rippleBackground(bgColor, cornerRadiusDp = 18, strokeColor = strokeColor)
            setPadding(dp(2), dp(8), dp(2), dp(8))
            minimumHeight = dp(52)
            isClickable = true
            isFocusable = true
            contentDescription = contentDesc
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1f,
            ).apply {
                marginEnd = dp(endMarginDp)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }
        tile.addView(
            ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(fgColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            }
        )
        tile.addView(
            TextView(this).apply {
                text = label
                setTextColor(fgColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(2)
                }
            }
        )
        return tile
    }

    private fun actionButton(
        label: String,
        bgColor: Int,
        fgColor: Int,
        onClick: () -> Unit,
    ): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.CENTER
            setTextColor(fgColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            background = rippleBackground(bgColor, cornerRadiusDp = 24)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    private fun shortcutIconButton(
        @DrawableRes iconRes: Int,
        contentDesc: String,
        fgColor: Int,
        endMarginDp: Int,
        onClick: () -> Unit,
    ): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(fgColor)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = contentDesc
            background = rippleBackground(palette.btnSecondaryBg, cornerRadiusDp = 18)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginEnd = dp(endMarginDp)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    private fun rippleBackground(
        bgColor: Int,
        cornerRadiusDp: Int,
        strokeColor: Int? = null,
    ): RippleDrawable {
        val radius = dp(cornerRadiusDp).toFloat()
        val content = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = radius
            if (strokeColor != null) {
                setStroke(dp(1), strokeColor)
            }
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radius
        }
        return RippleDrawable(ColorStateList.valueOf(RIPPLE_COLOR), content, mask)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    // Subtle low-FPS (~12.5 fps) Matrix rain drawn behind translucent cards only while the
    // Matrix theme is active, the Activity is resumed, and system animations are enabled.
    private class MatrixRainBackgroundView(context: Context) : View(context) {
        private val startMs = SystemClock.uptimeMillis()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                11f,
                resources.displayMetrics,
            )
        }
        private var running = false
        private val frameTick = Runnable {
            if (running) invalidate()
        }

        fun start() {
            if (running) return
            running = true
            invalidate()
        }

        fun stop() {
            running = false
            removeCallbacks(frameTick)
        }

        override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            if (!running) return
            val elapsed = SystemClock.uptimeMillis() - startMs
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val cols = 11
            val colW = w / cols
            val step = paint.textSize * 1.25f
            val cycleH = h + step * 6
            val tick = (elapsed / 120L).toInt()
            for (c in 0 until cols) {
                val speed = 0.085f + (c * 29 % 7) * 0.015f
                val headY = ((elapsed * speed + c * 91f) % cycleH) - step * 2
                for (t in 0..4) {
                    val y = headY - t * step
                    if (y < -step || y > h + step) continue
                    val glyphIdx = (tick + c * 5 + t * 11) and 0x1F
                    val ch = MATRIX_GLYPH_STRINGS[glyphIdx % MATRIX_GLYPH_STRINGS.size]
                    paint.color = if (t == 0) 0xFF98FFAD.toInt() else 0xFF00E676.toInt()
                    paint.alpha = if (t == 0) 118 else (84 - t * 16).coerceAtLeast(18)
                    canvas.drawText(ch, c * colW + colW * 0.25f, y, paint)
                }
            }
            postDelayed(frameTick, MATRIX_BG_FRAME_MS)
        }
    }

    // One-shot non-interactive Canvas burst (1.4 s) allocated only on 7-tap Easter egg unlock
    // and detached immediately on finish so idle CPU/RAM cost stays zero.
    private class EasterEggOverlayView(
        context: Context,
        private val theme: AppTheme,
        private val onFinished: () -> Unit,
    ) : View(context) {
        private val startMs = SystemClock.uptimeMillis()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                13f,
                resources.displayMetrics,
            )
        }
        private var stopped = false

        fun stop() {
            stopped = true
        }

        override fun onDraw(canvas: Canvas) {
            if (stopped) return
            val elapsed = SystemClock.uptimeMillis() - startMs
            if (elapsed >= EASTER_EGG_DURATION_MS) {
                stopped = true
                post(onFinished)
                return
            }
            val progress = elapsed.toFloat() / EASTER_EGG_DURATION_MS
            val alphaScale = if (progress > 0.7f) (1f - progress) / 0.3f else 1f
            val w = width.toFloat()
            val h = height.toFloat()

            if (theme == AppTheme.MATRIX) {
                val cols = 14
                val colW = w / cols
                val step = paint.textSize * 1.15f
                for (c in 0 until cols) {
                    val speed = 0.7f + (c * 37 % 10) * 0.08f
                    val headY = ((elapsed * 0.42f * speed + c * 67f) % (h + step * 6)) - step * 2
                    for (t in 0..5) {
                        val y = headY - t * step
                        if (y < -step || y > h + step) continue
                        val glyphIdx = ((elapsed / 70L).toInt() + c * 7 + t * 13) and 0x1F
                        val ch = MATRIX_GLYPH_STRINGS[glyphIdx % MATRIX_GLYPH_STRINGS.size]
                        paint.color = if (t == 0) 0xFFD7FFE2.toInt() else 0xFF00E676.toInt()
                        paint.alpha = (((1f - t / 6f) * 210f) * alphaScale).toInt().coerceIn(0, 255)
                        canvas.drawText(ch, c * colW + colW * 0.2f, y, paint)
                    }
                }
            } else {
                val tick = (elapsed / 60L).toInt()
                val colors = intArrayOf(0xFF00F0FF.toInt(), 0xFFFF2A85.toInt(), 0xFFFFE600.toInt())
                for (i in 0 until 8) {
                    val seed = tick * 31 + i * 17
                    val y = ((seed * 53) % height.coerceAtLeast(1)).toFloat()
                    val barH = (4 + (seed % 10)).toFloat()
                    val x = ((seed * 29) % (width / 2).coerceAtLeast(1)).toFloat()
                    val barW = w * (0.35f + (seed % 5) * 0.12f)
                    paint.color = colors[i % colors.size]
                    paint.alpha = (165f * alphaScale).toInt().coerceIn(0, 255)
                    canvas.drawRect(x, y, (x + barW).coerceAtMost(w), y + barH, paint)
                }
            }
            postInvalidateOnAnimation()
        }
    }

    companion object {
        /** When true, scrolls straight to the diagnostics cards on launch (used by the tile Info button). */
        const val EXTRA_SCROLL_TO_INFO = "scroll_to_info"
        private const val REQ_LOCATION_PERMISSION = 1001
        private const val REQ_AUDIO_PERMISSION = 1002
        private const val PREF_LOCATION_REQUESTED = "location_perm_requested"
        private const val PREF_AUDIO_REQUESTED = "audio_perm_requested"
        private const val LOCKDOWN_ARM_TIMEOUT_MS = 3_000L
        private const val BATTERY_DETAIL_REFRESH_MS = 10_000L
        private const val THERMAL_HEADROOM_CACHE_MS = 10_000L
        private const val THERMAL_FORECAST_SEC = 10
        private const val SOUND_SAMPLE_RATE_HZ = 16_000
        private const val SOUND_CHUNK_MS = 150
        private const val SOUND_SMOOTHING_ALPHA = 0.35
        private const val ALERT_HIGH_COLOR = 0xFFFF6E6E.toInt()
        private const val MATRIX_BG_FRAME_MS = 80L
        private const val EASTER_EGG_TAPS = 7
        private const val EASTER_EGG_WINDOW_MS = 2_500L
        private const val EASTER_EGG_DURATION_MS = 1_400L
        private const val MATRIX_GLYPHS = "01アイウエオカキクケコサシスセソ7A9F"
        private val MATRIX_GLYPH_STRINGS = Array(MATRIX_GLYPHS.length) { MATRIX_GLYPHS[it].toString() }
    }
}

/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.Manifest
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
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.nfc.NfcManager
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
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.wear.tiles.TileService
import java.util.Locale
import kotlin.math.roundToInt

private const val RIPPLE_COLOR = 0x33FFFFFF

/**
 * Main Wear OS app screen combining live 1-tap developer controls (`ADB Wi-Fi`,
 * `Stay awake`, `Animations`, Wi-Fi/Bluetooth/Developer options shortcuts) with scrollable
 * AMOLED technical diagnostic cards (network, ADB flags, battery, system, sensors, app).
 */
class DeviceInfoActivity : Activity() {

    private lateinit var rootFrame: FrameLayout
    private lateinit var scrollView: ScrollView
    private lateinit var headerView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var controlsContainer: LinearLayout
    private lateinit var contentContainer: LinearLayout
    private lateinit var aboutButton: Button
    private var currentCard: LinearLayout? = null
    private var palette: ThemePalette = AppTheme.DEFAULT.palette()
    private var matrixBgView: MatrixRainBackgroundView? = null
    private var crtOverlayView: View? = null
    private var auroraBgView: CyberpunkAuroraBackgroundView? = null
    private var entrancePlayed = false
    private var entranceEndMs = 0L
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
    private val hardwareFeatures: HardwareFeatureSummary by lazy { readHardwareFeatureSummary() }
    private val soundMeter: SoundMeter by lazy {
        SoundMeter(
            mainHandler = mainHandler,
            onSample = { db, peak ->
                if (isResumed) updateSoundMeterUi(db, peak)
            },
            onUnavailable = {
                syncKeepScreenOn()
                if (!isResumed) return@SoundMeter
                Toast.makeText(this, getString(R.string.toast_sound_mic_busy), Toast.LENGTH_SHORT)
                    .show()
                refresh()
            },
        )
    }
    private var soundMeterValueView: TextView? = null
    private var soundMeterFillView: View? = null
    private var soundMeterFillDrawable: GradientDrawable? = null
    private val liveSensors: LiveSensorsMonitor by lazy {
        LiveSensorsMonitor(
            sensorManager = getSystemService(SensorManager::class.java),
            mainHandler = mainHandler,
            onUpdate = { snapshot ->
                if (isResumed) updateLiveSensorsUi(snapshot)
            },
        )
    }
    private var liveBaroView: TextView? = null
    private var liveLightView: TextView? = null
    private var liveCompassView: TextView? = null
    private var liveWristView: TextView? = null
    private var liveAccelView: TextView? = null
    private var liveGyroView: TextView? = null
    private var systemDetailsExpanded = false
    private var scrollToInfoPending = false
    private var headerIpv4: String? = null
    private var pendingScrollRestoreListener: ViewTreeObserver.OnPreDrawListener? = null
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
        if (!stayedOn) {
            restoreWifiMediatorIfOverridden()
        }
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
            val adbWifiOn = Settings.Global.getInt(contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 1
            if (!adbWifiOn) {
                if (pendingAdbWifiEnable) {
                    pendingAdbWifiEnable = false
                    mainHandler.removeCallbacks(verifyAdbWifiRunnable)
                    Toast.makeText(
                        this@DeviceInfoActivity,
                        R.string.toast_adb_wifi_needs_wifi,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                restoreWifiMediatorIfOverridden()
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
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(18))
        }

        val isRound = resources.configuration.isScreenRound
        val screenWidthPx = resources.displayMetrics.widthPixels
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            if (isRound) {
                val horizPx = (screenWidthPx * 0.10f).roundToInt()
                setPadding(
                    horizPx,
                    (screenWidthPx * 0.14f).roundToInt(),
                    horizPx,
                    (screenWidthPx * 0.22f).roundToInt(),
                )
            } else {
                setPadding(dp(14), dp(16), dp(14), dp(24))
            }
        }

        headerView = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(palette.headerText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(2), 0, dp(2))
            isClickable = true
            isAccessibilityHeading = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { handleEasterEggTap() }
        }
        root.addView(headerView)

        subtitleView = TextView(this).apply {
            setTextColor(palette.sectionAccent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(10), dp(4))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(5)
                bottomMargin = dp(4)
            }
            visibility = View.GONE
            setOnClickListener {
                val ip = headerIpv4 ?: return@setOnClickListener
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                copyToClipboard("IPv4", ip)
            }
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
            orientation = LinearLayout.HORIZONTAL
            setPadding(
                dp(if (isRound) 4 else 0),
                dp(6),
                dp(if (isRound) 4 else 0),
                dp(4),
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        aboutButton = actionButton(
            label = getString(R.string.info_btn_about),
            bgColor = palette.btnSecondaryBg,
            fgColor = palette.btnSecondaryFg,
        ) {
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

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_SCROLL &&
            ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
        ) {
            // Positive AXIS_SCROLL means scroll up; negate for vertical scrollBy().
            val delta =
                (-ev.getAxisValue(MotionEvent.AXIS_SCROLL) * ViewConfiguration.get(this).scaledVerticalScrollFactor).roundToInt()
            scrollView.scrollBy(0, delta)
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun onPause() {
        super.onPause()
        isResumed = false
        entranceEndMs = 0L
        clearPendingScrollRestore()
        pendingAdbWifiEnable = false
        lockdownArmed = false
        headerTapCount = 0
        easterEggToast?.cancel()
        easterEggToast = null
        clearEasterEggOverlay()
        stopThemeBackground()
        stopSoundMeter()
        stopLiveSensors()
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
                    soundMeter.start()
                    syncKeepScreenOn()
                }
                refresh()
            }
        }
    }

    private fun refresh() {
        entranceEndMs = 0L
        val savedScrollY = scrollView.scrollY
        controlsContainer.removeAllViews()
        contentContainer.removeAllViews()
        currentCard = null
        soundMeterValueView = null
        soundMeterFillView = null
        soundMeterFillDrawable = null
        clearLiveSensorViews()

        val none = getString(R.string.info_none)
        val onText = getString(R.string.status_on)
        val offText = getString(R.string.status_off)
        val flags = readDevFlagsSnapshot()
        if (!flags.adbWifi && !pendingAdbWifiEnable) {
            restoreWifiMediatorIfOverridden()
        }
        val isPowerSaveMode = getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        palette = flags.theme.palette()
        applyChromeTheme()
        updateThemeBackground(flags.theme, flags.animScale, isPowerSaveMode)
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
            headerIpv4 = netAddrs.ipv4
            subtitleView.text = netAddrs.ipv4
            subtitleView.contentDescription = "IPv4 ${netAddrs.ipv4}"
            subtitleView.visibility = View.VISIBLE
        } else {
            headerIpv4 = null
            subtitleView.visibility = View.GONE
        }

        if (!flags.needsLockdown && lockdownArmed) {
            lockdownArmed = false
            mainHandler.removeCallbacks(disarmLockdownRunnable)
        }

        renderQuickControls(flags, onText, offText, animScaleLabel)
        renderNetworkCard(cm, caps, linkProps, netAddrs, none, onText, offText)
        renderSensorsCard()
        renderBatteryCard(none, onText)
        renderSystemCard(onText, offText)
        renderAppCard(flags, none, onText, offText)

        // Staggered card entrance on cold open for the non-Matrix themes (Matrix already
        // has its rain); skipped when system animations are disabled or power saver is on.
        if (!entrancePlayed &&
            flags.theme != AppTheme.MATRIX &&
            flags.animScale > 0f &&
            !isPowerSaveMode &&
            contentContainer.childCount > 0
        ) {
            entrancePlayed = true
            val count = contentContainer.childCount
            entranceEndMs = SystemClock.elapsedRealtime() + (count - 1) * 40L + 220L
            for (i in 0 until count) {
                val child = contentContainer.getChildAt(i)
                child.alpha = 0f
                child.translationY = dp(10).toFloat()
                child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(i * 40L)
                    .setDuration(220L)
                    .start()
            }
        }

        clearPendingScrollRestore()
        if (!scrollToInfoPending && savedScrollY > 0) {
            val observer = scrollView.viewTreeObserver
            val listener = object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    clearPendingScrollRestore()
                    scrollView.scrollTo(0, savedScrollY)
                    return true
                }
            }
            pendingScrollRestoreListener = listener
            observer.addOnPreDrawListener(listener)
        }
        if (currentFocus == null) {
            scrollView.requestFocus()
        }
    }

    private fun clearPendingScrollRestore() {
        val listener = pendingScrollRestoreListener ?: return
        pendingScrollRestoreListener = null
        val observer = scrollView.viewTreeObserver
        if (observer.isAlive) {
            observer.removeOnPreDrawListener(listener)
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
        subtitleView.background = rippleBackground(
            palette.badgeBg,
            cornerRadiusDp = 12,
            strokeColor = palette.badgeStroke,
        )
        aboutButton.setTextColor(palette.btnSecondaryFg)
        aboutButton.background = rippleBackground(palette.btnSecondaryBg, cornerRadiusDp = 20)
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
                label = if (pendingAdbWifiEnable) "…" else getString(R.string.chip_adb_wifi_short),
                contentDesc = "${getString(R.string.chip_adb_wifi_title)}, ${if (flags.adbWifi) onText else offText}",
                isActive = flags.adbWifi,
                activeBgColor = palette.adbOnBg,
                activeFgColor = palette.adbOnFg,
                endMarginDp = 6,
            ) {
                toggleAdbWifi()
            }.apply {
                if (pendingAdbWifiEnable) alpha = 0.7f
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
                contentDesc = "${getString(R.string.btn_wifi)}, ${if (flags.wifiOn) onText else offText}",
                isActive = flags.wifiOn,
                endMarginDp = 6,
            ) { openSettings(Settings.ACTION_WIFI_SETTINGS) }
        )
        shortcutRow.addView(
            shortcutIconButton(
                iconRes = R.drawable.ic_bluetooth,
                contentDesc = "${getString(R.string.btn_bluetooth)}, ${if (flags.bluetoothOn) onText else offText}",
                isActive = flags.bluetoothOn,
                endMarginDp = 6,
            ) { openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }
        )
        shortcutRow.addView(
            shortcutIconButton(
                iconRes = R.drawable.ic_settings,
                contentDesc = getString(R.string.btn_dev_options),
                endMarginDp = 0,
            ) { openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
        )
        controlsContainer.addView(shortcutRow)

        if (flags.needsLockdown) {
            val lockdownLabel = if (lockdownArmed) {
                getString(R.string.info_lockdown_confirm)
            } else {
                "${getString(R.string.info_label_lockdown)} · ${getString(R.string.info_lockdown_action)}"
            }
            val lockdownButton = actionButton(
                label = lockdownLabel,
                bgColor = palette.adbOnBg,
                fgColor = palette.adbOnFg,
            ) { handleLockdownTap() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(6)
                }
            }
            controlsContainer.addView(lockdownButton)
        }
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
        if (caps != null && hasVpn && transport != "VPN") {
            addRow("VPN", onText, valueColor = palette.statusPositive)
        }
        if (isWifiConnected) {
            val hasFineLocation =
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val locationEnabled =
                getSystemService(LocationManager::class.java)?.isLocationEnabled != false
            when {
                ssid != null -> addRow("SSID", ssid)
                !hasFineLocation -> addRow(
                    "SSID",
                    getString(R.string.info_ssid_grant_location),
                    palette.sectionAccent
                ) {
                    requestLocationPermissionOrOpenAppSettings()
                }

                !locationEnabled -> addRow(
                    "SSID",
                    getString(R.string.info_ssid_location_off),
                    palette.sectionAccent
                ) {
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
            multilineValue = netAddrs.ipv6 != null,
        )

        val gateway = linkProps?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway != null }
            ?.gateway?.hostAddress
        val dns = linkProps?.dnsServers
            ?.mapNotNull { it.hostAddress?.substringBefore('%') }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
        addRow(getString(R.string.info_label_gateway), gateway ?: none, monospace = gateway != null)
        addRow("DNS", dns ?: none, monospace = dns != null, multilineValue = dns != null)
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
                val rssiColor = when {
                    wifiInfo.rssi >= -60 -> palette.statusPositive
                    wifiInfo.rssi >= -75 -> palette.statusWarning
                    else -> palette.statusDanger
                }
                addRow("RSSI", "${wifiInfo.rssi}\u00A0dBm", valueColor = rssiColor)
            }
            if (wifiInfo.linkSpeed > 0) {
                addRow(getString(R.string.info_label_link), "${wifiInfo.linkSpeed}\u00A0Mbps")
            }
            if (wifiInfo.frequency > 0) {
                val band = when {
                    wifiInfo.frequency >= 5925 -> "6\u00A0GHz"
                    wifiInfo.frequency >= 4900 -> "5\u00A0GHz"
                    else -> "2.4\u00A0GHz"
                }
                val channel = wifiFrequencyToChannel(wifiInfo.frequency)
                val bandDetail = if (channel != null) "$band · ch\u00A0$channel" else band
                addRow(
                    getString(R.string.info_label_band),
                    "${wifiInfo.frequency}\u00A0MHz ($bandDetail)"
                )
            }
        }
    }

    private fun renderBatteryCard(none: String, onText: String) {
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
        if (getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) {
            addRow(
                getString(R.string.info_label_power_save),
                onText,
                valueColor = palette.statusWarning,
            )
        }
        batteryHealthLabel(battery.health)?.let { (healthText, isGood) ->
            addRow(
                getString(R.string.info_label_health),
                healthText,
                valueColor = if (isGood) palette.statusPositive else palette.statusWarning,
            )
        }
        addRow(
            getString(R.string.info_label_temp),
            String.format(Locale.US, "%.1f\u00A0°C", battery.tempTenths / 10f),
        )
        renderThermalRow()
        if (battery.voltageMv > 0) {
            addRow(getString(R.string.info_label_voltage), "${battery.voltageMv}\u00A0mV")
        }
        val bm = getSystemService(BatteryManager::class.java)
        val currentMa = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            ?.let { normalizeBatteryCurrentMa(it) }
        if (currentMa != null) {
            val currentColor = when {
                currentMa > 0 -> palette.statusPositive
                currentMa <= -300 -> palette.statusWarning
                else -> palette.valuePrimary
            }
            addRow(
                getString(R.string.info_label_current),
                formatBatteryCurrentMa(currentMa),
                valueColor = currentColor,
                monospace = true,
            )
        }
        val chargeCounterUah =
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0
        if (chargeCounterUah >= 1000) {
            addRow(getString(R.string.info_label_charge), "${chargeCounterUah / 1000}\u00A0mAh")
        }
    }

    private fun renderSystemCard(onText: String, offText: String) {
        startCard(getString(R.string.info_section_system))
        val am = getSystemService(ActivityManager::class.java)
        if (am != null) {
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val availMb = memInfo.availMem / (1024 * 1024)
            val totalMb = memInfo.totalMem / (1024 * 1024)
            addRow("RAM", "$availMb / $totalMb\u00A0MB")
        }
        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
        val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
        addRow(
            getString(R.string.info_label_storage),
            String.format(Locale.US, "%.1f / %.1f\u00A0GB", freeGb, totalGb),
        )
        addRow(
            getString(R.string.info_label_model),
            "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})"
        )
        addRow("Android", "${Build.VERSION.RELEASE} (API\u00A0${Build.VERSION.SDK_INT})")
        addRow(getString(R.string.info_label_patch), Build.VERSION.SECURITY_PATCH, monospace = true)
        addRow(getString(R.string.info_label_uptime), formatUptime(SystemClock.elapsedRealtime()))
        addRow(
            getString(R.string.info_label_details),
            getString(if (systemDetailsExpanded) R.string.info_details_hide else R.string.info_details_show),
            valueColor = palette.sectionAccent,
        ) {
            systemDetailsExpanded = !systemDetailsExpanded
            refresh()
        }
        if (systemDetailsExpanded) {
            val dm = resources.displayMetrics
            val shape = getString(
                if (resources.configuration.isScreenRound) R.string.info_screen_round else R.string.info_screen_rect
            )
            val cores = Runtime.getRuntime().availableProcessors()
            val socName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                Build.SOC_MODEL.isNotBlank() &&
                Build.SOC_MODEL != Build.UNKNOWN
            ) {
                listOf(Build.SOC_MANUFACTURER, Build.SOC_MODEL)
                    .filter { it.isNotBlank() && it != Build.UNKNOWN }
                    .joinToString(" ")
            } else {
                Build.HARDWARE
            }
            addRow(
                getString(R.string.info_label_soc),
                "$socName · ${
                    resources.getQuantityString(
                        R.plurals.info_cores_count,
                        cores,
                        cores
                    )
                }",
            )
            val gpuParts = buildList {
                am?.deviceConfigurationInfo?.glEsVersion?.takeIf { it.isNotBlank() }?.let {
                    add("GLES\u00A0$it")
                }
                hardwareFeatures.vulkanVersion?.let { add("Vulkan\u00A0$it") }
            }
            if (gpuParts.isNotEmpty()) {
                addRow(getString(R.string.info_label_gpu), gpuParts.joinToString(" · "))
            }
            addRow(
                getString(R.string.info_label_build),
                Build.DISPLAY,
                monospace = true,
                compactMono = true,
                multilineValue = true,
            )
            if (Build.SUPPORTED_ABIS.isNotEmpty()) {
                addRow(
                    "ABI",
                    Build.SUPPORTED_ABIS.joinToString(", "),
                    monospace = true,
                    compactMono = true,
                    multilineValue = true,
                )
            }
            addRow(
                getString(R.string.info_label_kernel),
                Os.uname().release,
                monospace = true,
                compactMono = true,
                multilineValue = true,
            )
            val refreshHz = display?.refreshRate?.roundToInt()?.takeIf { it > 0 }
            val displaySummary = buildString {
                append("${dm.widthPixels}×${dm.heightPixels} · ${dm.densityDpi}\u00A0dpi")
                if (refreshHz != null) append(" · $refreshHz\u00A0Hz")
                append(" ($shape)")
            }
            addRow(getString(R.string.info_label_display), displaySummary)
            val timeoutMs =
                Settings.System.getInt(contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, -1)
            val fontScaleText = formatAnimScale(resources.configuration.fontScale)
            val fontTimeout = if (timeoutMs > 0) {
                "$fontScaleText · ${formatScreenTimeout(timeoutMs)}"
            } else {
                fontScaleText
            }
            addRow(getString(R.string.info_label_font_timeout), fontTimeout)
            if (hardwareFeatures.hasNfc) {
                val nfcEnabled =
                    getSystemService(NfcManager::class.java)?.defaultAdapter?.isEnabled == true
                addRow(
                    getString(R.string.info_label_nfc),
                    if (nfcEnabled) onText else offText,
                    valueColor = if (nfcEnabled) palette.statusPositive else palette.statusInactive,
                ) {
                    openSettings(Settings.ACTION_NFC_SETTINGS)
                }
            }
            hardwareFeatures.keystoreLabel?.let { ks ->
                addRow(getString(R.string.info_label_keystore), ks)
            }
            val bootCount = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
            if (bootCount >= 0) {
                addRow(getString(R.string.info_label_boots), bootCount.toString())
            }
        }
    }

    private fun renderAppCard(
        flags: DevFlagsSnapshot,
        none: String,
        onText: String,
        offText: String,
    ) {
        startCard(getString(R.string.info_section_app))
        addRow(
            "WRITE_SECURE",
            getString(if (flags.hasSecurePerm) R.string.info_granted else R.string.info_not_granted),
            valueColor = if (flags.hasSecurePerm) palette.statusPositive else palette.statusWarning,
            onClick = if (!flags.hasSecurePerm) ({
                copyToClipboard(
                    label = "WRITE_SECURE",
                    value = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS",
                    toastText = getString(R.string.toast_grant_cmd_copied),
                )
            }) else null,
        )
        if (flags.adbUsb) {
            addRow(
                getString(R.string.info_label_adb_usb),
                onText,
                valueColor = palette.statusWarning,
            )
        }
        if (flags.themesUnlocked) {
            addRow(
                getString(R.string.info_label_theme),
                themeLabel(flags.theme),
                valueColor = palette.sectionAccent,
            ) {
                cycleAppTheme()
                requestTileUpdate()
                refresh()
            }
        }
        addRow(
            getString(R.string.info_label_header_ip),
            if (flags.showIpv4) onText else offText,
            valueColor = if (flags.showIpv4) palette.statusPositive else palette.statusInactive,
        ) {
            toggleShowIpv4()
            requestTileUpdate()
            refresh()
        }
        val versionName = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0)
                ).versionName
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionName
            }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        addRow(getString(R.string.info_label_version), versionName ?: none).apply {
            setOnClickListener { handleEasterEggTap() }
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
                getString(R.string.info_thermal_severe) to palette.statusDanger

            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN,
                -> getString(R.string.info_thermal_critical) to palette.statusDanger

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

    private fun renderSoundMeterRows() {
        if (!hasMicrophone) return
        val running = soundMeter.isRunning
        addRow(
            getString(R.string.info_label_mic),
            getString(if (running) R.string.info_sound_stop else R.string.info_sound_start),
            valueColor = if (running) palette.statusWarning else palette.sectionAccent,
        ) {
            if (soundMeter.isRunning) {
                stopSoundMeter()
                refresh()
            } else {
                startOrRequestSoundMeter()
            }
        }
        if (running || soundMeter.hasSample) {
            val hasSample = soundMeter.hasSample
            val initialText = if (hasSample) {
                formatSoundMeterReading(soundMeter.lastDb, soundMeter.peakDb)
            } else {
                getString(R.string.info_sound_listening)
            }
            val initialColor =
                if (hasSample) soundLevelColor(soundMeter.lastDb) else palette.valuePrimary
            soundMeterValueView = addRow(
                getString(R.string.info_label_level),
                initialText,
                valueColor = initialColor,
                monospace = true,
                onClick = if (running) ({
                    soundMeter.resetPeak()
                    if (soundMeter.hasSample) {
                        updateSoundMeterUi(soundMeter.lastDb, soundMeter.peakDb)
                    }
                    Toast.makeText(this, R.string.toast_sound_peak_reset, Toast.LENGTH_SHORT).show()
                }) else null,
            )
            val fillDrawable = GradientDrawable().apply {
                setColor(initialColor)
                cornerRadius = dp(3).toFloat()
            }
            val fillView = View(this).apply {
                background = fillDrawable
                pivotX = 0f
                scaleX = if (hasSample) soundLevelFraction(soundMeter.lastDb) else 0.02f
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
                    bottomMargin = dp(4)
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
            soundMeter.start()
            syncKeepScreenOn()
            refresh()
            return
        }
        requestPermissionOrOpenAppSettings(
            permissions = arrayOf(Manifest.permission.RECORD_AUDIO),
            primaryPermission = Manifest.permission.RECORD_AUDIO,
            prefKey = PREF_AUDIO_REQUESTED,
            requestCode = REQ_AUDIO_PERMISSION,
        )
    }

    private fun stopSoundMeter() {
        soundMeter.stop()
        soundMeterValueView = null
        soundMeterFillView = null
        soundMeterFillDrawable = null
        syncKeepScreenOn()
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
            interactive = soundMeter.isRunning,
        )
        soundMeterFillDrawable?.setColor(color)
        soundMeterFillView?.scaleX = soundLevelFraction(db)
    }

    private fun soundLevelColor(db: Double): Int = when {
        db >= 85.0 -> palette.statusDanger
        db >= 70.0 -> palette.statusWarning
        else -> palette.statusPositive
    }

    private fun soundLevelFraction(db: Double): Float =
        (db / 100.0).coerceIn(0.02, 1.0).toFloat()

    // On-demand mic dB meter and permission-free live sensors; all listeners stop in onPause().
    private fun renderSensorsCard() {
        startCard(getString(R.string.info_section_sensors))
        renderSoundMeterRows()
        renderLiveSensorsRows()
    }

    private fun renderLiveSensorsRows() {
        if (!liveSensors.isAvailable) return
        val running = liveSensors.isRunning
        addRow(
            getString(R.string.info_label_live_sensors),
            getString(if (running) R.string.info_live_stop else R.string.info_live_start),
            valueColor = if (running) palette.statusWarning else palette.sectionAccent,
        ) {
            if (liveSensors.isRunning) {
                stopLiveSensors()
            } else {
                liveSensors.start()
                syncKeepScreenOn()
            }
            refresh()
        }
        if (!running) return

        val sm = getSystemService(SensorManager::class.java) ?: return
        val waiting = getString(R.string.info_live_waiting)
        if (sm.getDefaultSensor(Sensor.TYPE_PRESSURE) != null) {
            liveBaroView =
                addRow(getString(R.string.info_label_barometer), waiting, monospace = true)
        }
        if (sm.getDefaultSensor(Sensor.TYPE_LIGHT) != null) {
            liveLightView = addRow(getString(R.string.info_label_light), waiting, monospace = true)
        }
        if (sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null ||
            sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null
        ) {
            liveCompassView = addRow(
                getString(R.string.info_label_compass),
                waiting,
                monospace = true,
                multilineValue = true,
            )
        }
        if (sm.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT) != null) {
            liveWristView = addRow(getString(R.string.info_label_wrist), waiting)
        }
        if (sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null) {
            liveAccelView = addRow(getString(R.string.info_label_accel), waiting, monospace = true)
        }
        if (sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null) {
            liveGyroView = addRow(getString(R.string.info_label_gyro), waiting, monospace = true)
        }
        if (liveSensors.snapshot.hasAnyValue) {
            updateLiveSensorsUi(liveSensors.snapshot)
        }
    }

    private fun stopLiveSensors() {
        liveSensors.stop()
        clearLiveSensorViews()
        syncKeepScreenOn()
    }

    private fun syncKeepScreenOn() {
        // Keep the display awake only during active live measurements so the watch timeout
        // does not interrupt them, with zero battery impact while idle.
        if (soundMeter.isRunning || liveSensors.isRunning) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun clearLiveSensorViews() {
        liveBaroView = null
        liveLightView = null
        liveCompassView = null
        liveWristView = null
        liveAccelView = null
        liveGyroView = null
    }

    private fun updateLiveRow(
        view: TextView?,
        @StringRes labelRes: Int,
        value: String,
        valueColor: Int = palette.valuePrimary,
        monospace: Boolean = true,
        multilineValue: Boolean = false,
    ) {
        view?.text = buildRowText(
            label = getString(labelRes),
            value = value,
            valueColor = valueColor,
            monospace = monospace,
            compactMono = false,
            interactive = false,
            multilineValue = multilineValue,
        )
    }

    private fun updateLiveSensorsUi(snapshot: LiveSensorSnapshot) {
        val waiting = getString(R.string.info_live_waiting)
        updateLiveRow(
            liveBaroView,
            R.string.info_label_barometer,
            if (snapshot.pressureHpa != null && snapshot.altitudeMeters != null) {
                formatBarometerReading(snapshot.pressureHpa, snapshot.altitudeMeters)
            } else {
                waiting
            },
        )
        updateLiveRow(
            liveLightView,
            R.string.info_label_light,
            snapshot.lightLux?.let { String.format(Locale.US, "%.0f\u00A0lux", it) } ?: waiting,
        )
        updateLiveRow(
            liveCompassView,
            R.string.info_label_compass,
            formatCompassReading(snapshot.azimuthDeg, snapshot.magneticUt) ?: waiting,
            multilineValue = true,
        )
        val (wristText, wristColor) = when (snapshot.onWrist) {
            true -> getString(R.string.info_wrist_on) to palette.statusPositive
            false -> getString(R.string.info_wrist_off) to palette.statusWarning
            null -> waiting to palette.valuePrimary
        }
        updateLiveRow(
            liveWristView,
            R.string.info_label_wrist,
            wristText,
            valueColor = wristColor,
            monospace = false,
        )
        updateLiveRow(
            liveAccelView,
            R.string.info_label_accel,
            snapshot.accelG?.let { String.format(Locale.US, "%.2f\u00A0g", it) } ?: waiting,
        )
        updateLiveRow(
            liveGyroView,
            R.string.info_label_gyro,
            snapshot.gyroDps?.let { String.format(Locale.US, "%.1f\u00A0°/s", it) } ?: waiting,
        )
    }

    private fun readHardwareFeatureSummary(): HardwareFeatureSummary {
        var vulkanVersion: String? = null
        var keystoreVersion: Int? = null
        var hasStrongBox = false
        var hasNfc = false
        for (feature in packageManager.systemAvailableFeatures) {
            when (feature.name) {
                PackageManager.FEATURE_NFC -> hasNfc = true

                PackageManager.FEATURE_VULKAN_HARDWARE_VERSION ->
                    vulkanVersion = formatVulkanVersion(feature.version)

                PackageManager.FEATURE_HARDWARE_KEYSTORE ->
                    keystoreVersion = feature.version

                PackageManager.FEATURE_STRONGBOX_KEYSTORE ->
                    hasStrongBox = true
            }
        }
        val keystoreLabel = keystoreVersion?.let { formatKeystoreLabel(it, hasStrongBox) }
            ?: if (hasStrongBox) "StrongBox" else null
        return HardwareFeatureSummary(
            hasNfc = hasNfc,
            vulkanVersion = vulkanVersion,
            keystoreLabel = keystoreLabel,
        )
    }

    private data class HardwareFeatureSummary(
        val hasNfc: Boolean,
        val vulkanVersion: String?,
        val keystoreLabel: String?,
    )

    private fun readWifiInfo(caps: NetworkCapabilities?): WifiInfo? {
        val isWifiTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (isWifiTransport) {
            liveWifiInfo?.let { return it }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val info = caps?.transportInfo as? WifiInfo
            if (info != null) return info
        }
        if (!isWifiTransport && caps != null) return null
        @Suppress("DEPRECATION")
        return applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
    }

    private fun resolveWifiSsid(caps: NetworkCapabilities?, wifiInfo: WifiInfo?): String? {
        extractSsid(wifiInfo)?.let { return it }
        if (caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        @Suppress("DEPRECATION")
        val legacyInfo =
            applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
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
        val remaining = entranceEndMs - SystemClock.elapsedRealtime()
        if (remaining > 0L) {
            mainHandler.postDelayed(refreshRunnable, remaining)
        } else {
            mainHandler.post(refreshRunnable)
        }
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

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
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
        liveWifiInfo = null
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
                val detailDue = !soundMeter.isRunning &&
                        !liveSensors.isRunning &&
                        next != displayedBattery &&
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
        if (next == 1 && !hasConnectedWifiTransport()) {
            Toast.makeText(this, R.string.toast_adb_wifi_needs_wifi, Toast.LENGTH_SHORT).show()
            openSettings(Settings.ACTION_WIFI_SETTINGS)
            return
        }
        try {
            if (next == 1) {
                disableWifiMediatorForAdb()
            } else {
                restoreWifiMediatorIfOverridden()
            }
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
        requestPermissionOrOpenAppSettings(
            permissions = arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
            primaryPermission = Manifest.permission.ACCESS_FINE_LOCATION,
            prefKey = PREF_LOCATION_REQUESTED,
            requestCode = REQ_LOCATION_PERMISSION,
        )
    }

    private fun requestPermissionOrOpenAppSettings(
        permissions: Array<String>,
        primaryPermission: String,
        prefKey: String,
        requestCode: Int,
    ) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val alreadyRequested = prefs.getBoolean(prefKey, false)
        if (alreadyRequested && !shouldShowRequestPermissionRationale(primaryPermission)) {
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
        prefs.edit().putBoolean(prefKey, true).apply()
        requestPermissions(permissions, requestCode)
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

    // The header and Version row intentionally stay clickable for accessibility services:
    // TalkBack users must be able to trigger the 7-tap theme unlock too. The "secret"
    // lives in the README (undocumented), not in hidden accessibility actions.

    // Homage to Android Developer Options' 7-tap Build Number unlock: tapping the header
    // or Version row 7 times unlocks the Theme row, cycles the theme, and plays a brief burst.
    private fun handleEasterEggTap() {
        val now = SystemClock.elapsedRealtime()
        headerTapCount =
            if (now - lastHeaderTapMs <= EASTER_EGG_WINDOW_MS) headerTapCount + 1 else 1
        lastHeaderTapMs = now
        val remaining = EASTER_EGG_TAPS - headerTapCount
        when {
            remaining in 1..3 -> {
                headerView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                showEasterEggToast(
                    resources.getQuantityString(
                        R.plurals.easter_egg_countdown,
                        remaining,
                        remaining,
                    ),
                )
            }

            remaining <= 0 -> {
                headerTapCount = 0
                headerView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                unlockThemes()
                val nextTheme = cycleAppTheme()
                requestTileUpdate()
                refresh()
                val message = getString(
                    when (nextTheme) {
                        AppTheme.MATRIX -> R.string.easter_egg_matrix
                        AppTheme.CYBERPUNK -> R.string.easter_egg_cyberpunk
                        AppTheme.DEFAULT -> R.string.easter_egg_default
                    },
                )
                val animScale = Settings.Global.getFloat(
                    contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
                val isPowerSaveMode =
                    getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
                val isTouchExploration =
                    getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
                // Canvas overlay has IMPORTANT_FOR_ACCESSIBILITY_NO; route TalkBack users to
                // the Toast path so the 7th tap announces the unlock quote instead of going silent.
                if (animScale > 0f && !isPowerSaveMode && !isTouchExploration) {
                    showEasterEggOverlay(nextTheme, message)
                } else {
                    showEasterEggToast(message)
                }
            }
        }
    }

    private fun showEasterEggToast(message: String) {
        easterEggToast?.cancel()
        easterEggToast = Toast.makeText(this, message, Toast.LENGTH_SHORT).also { it.show() }
    }

    private fun showEasterEggOverlay(theme: AppTheme, message: String) {
        clearEasterEggOverlay()
        val overlay = EasterEggOverlayView(this, theme, message) { clearEasterEggOverlay() }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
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

    private fun updateThemeBackground(
        theme: AppTheme,
        animScale: Float,
        isPowerSaveMode: Boolean,
    ) {
        val animateBg = isResumed && animScale > 0f && !isPowerSaveMode
        if (theme == AppTheme.MATRIX && isResumed) {
            stopAuroraBackground()
            if (animateBg) {
                if (matrixBgView == null) {
                    val bg = MatrixRainBackgroundView(this).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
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
                stopMatrixRainOnly()
            }
            // Static CRT overlay stays enabled even when animations are off or power saver is on.
            if (crtOverlayView == null) {
                crtOverlayView = View(this).apply {
                    background = CrtOverlayDrawable()
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                rootFrame.addView(
                    crtOverlayView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        } else if (theme == AppTheme.CYBERPUNK && animateBg) {
            stopMatrixBackground()
            if (auroraBgView == null) {
                val bg = CyberpunkAuroraBackgroundView(this).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                auroraBgView = bg
                rootFrame.addView(
                    bg,
                    0,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
            auroraBgView?.start()
        } else {
            stopThemeBackground()
        }
    }

    private fun stopThemeBackground() {
        stopMatrixBackground()
        stopAuroraBackground()
    }

    private fun stopAuroraBackground() {
        auroraBgView?.let {
            auroraBgView = null
            it.stop()
            rootFrame.removeView(it)
        }
    }

    private fun stopMatrixRainOnly() {
        matrixBgView?.let {
            matrixBgView = null
            it.stop()
            rootFrame.removeView(it)
        }
    }

    private fun stopMatrixBackground() {
        stopMatrixRainOnly()
        crtOverlayView?.let {
            crtOverlayView = null
            rootFrame.removeView(it)
        }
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

    private fun copyToClipboard(
        label: String,
        value: String,
        toastText: String = getString(R.string.toast_copied, label),
    ) {
        getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, toastText, Toast.LENGTH_SHORT).show()
    }

    private fun buildRowText(
        label: String,
        value: String,
        valueColor: Int,
        monospace: Boolean,
        compactMono: Boolean,
        interactive: Boolean,
        multilineValue: Boolean = false,
    ): SpannableStringBuilder {
        val labelPart = if (multilineValue) "$label\n" else "$label: "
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
        multilineValue: Boolean = false,
        onClick: (() -> Unit)? = null,
    ): TextView {
        val styled = buildRowText(
            label = label,
            value = value,
            valueColor = valueColor,
            monospace = monospace,
            compactMono = compactMono,
            interactive = onClick != null,
            multilineValue = multilineValue,
        )
        val tv = TextView(this).apply {
            text = styled
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            if (onClick != null) {
                background = rippleBackground(palette.interactiveRowBg, cornerRadiusDp = 10)
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(42)
                setPadding(dp(8), dp(8), dp(8), dp(8))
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
                    copyToClipboard(label, value)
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
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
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
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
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
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(40)
            minimumHeight = dp(40)
            setTextColor(fgColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = rippleBackground(bgColor, cornerRadiusDp = 20)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    private fun shortcutIconButton(
        @DrawableRes iconRes: Int,
        contentDesc: String,
        isActive: Boolean? = null,
        endMarginDp: Int,
        onClick: () -> Unit,
    ): ImageButton {
        val (bgColor, fgColor, strokeColor) = when (isActive) {
            true -> Triple(palette.btnPrimaryBg, palette.btnPrimaryFg, null)
            false -> Triple(palette.toggleOffBg, palette.statusInactive, palette.toggleOffStroke)
            null -> Triple(palette.btnSecondaryBg, palette.btnSecondaryFg, null)
        }
        return ImageButton(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(fgColor)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = contentDesc
            background = rippleBackground(bgColor, cornerRadiusDp = 18, strokeColor = strokeColor)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginEnd = dp(endMarginDp)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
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
        private const val EASTER_EGG_TAPS = 7
        private const val EASTER_EGG_WINDOW_MS = 2_500L
    }
}

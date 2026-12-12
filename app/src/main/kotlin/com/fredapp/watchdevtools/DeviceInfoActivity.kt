/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.Locale

/**
 * Lightweight, AMOLED-themed technical info screen displaying live network
 * details (IPv4, IPv6, gateway, DNS, Wi-Fi link/RSSI, MAC status), ADB flags,
 * battery telemetry, system build info, and RAM/storage usage.
 */
class DeviceInfoActivity : Activity() {

    private lateinit var contentContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            isVerticalScrollBarEnabled = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        val header = TextView(this).apply {
            text = getString(R.string.info_title)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(header)

        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(contentContainer)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(8))
        }
        actions.addView(actionButton(getString(R.string.info_btn_refresh)) { refresh() })
        actions.addView(actionButton(getString(R.string.info_btn_about)) { openSystemAbout() })
        root.addView(actions)

        scrollView.addView(root)
        setContentView(scrollView)
        scrollView.requestFocus()

        refresh()
    }

    private fun refresh() {
        contentContainer.removeAllViews()

        val none = getString(R.string.info_none)
        val cm = getSystemService(ConnectivityManager::class.java)
        val activeNetwork = cm?.activeNetwork
        val caps = cm?.getNetworkCapabilities(activeNetwork)
        val linkProps = cm?.getLinkProperties(activeNetwork)

        // Network section
        addSection(getString(R.string.info_section_network))
        val transport = when {
            caps == null -> none
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            else -> "Other"
        }
        addRow("Transport", transport)

        val netAddrs = collectNetworkAddresses()
        addRow("IPv4", netAddrs.ipv4 ?: none)
        addRow("IPv6", netAddrs.ipv6 ?: none)

        val gateway = linkProps?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway != null }
            ?.gateway?.hostAddress
            ?: none
        val dns = linkProps?.dnsServers
            ?.mapNotNull { it.hostAddress?.substringBefore('%') }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
            ?: none
        addRow("Gateway", gateway)
        addRow("DNS", dns)

        val wifiInfo = readWifiInfo(caps)
        if (wifiInfo != null && wifiInfo.networkId != -1) {
            val band = when {
                wifiInfo.frequency >= 5925 -> "6 GHz"
                wifiInfo.frequency >= 4900 -> "5 GHz"
                wifiInfo.frequency > 0 -> "2.4 GHz"
                else -> ""
            }
            val freqText = if (wifiInfo.frequency > 0) "${wifiInfo.frequency} MHz ($band)" else none
            addRow("RSSI", "${wifiInfo.rssi} dBm")
            if (wifiInfo.linkSpeed > 0) {
                addRow("Link", "${wifiInfo.linkSpeed} Mbps")
            }
            addRow("Band", freqText)
        }
        addRow("MAC", netAddrs.mac ?: getString(R.string.info_mac_hidden))

        // ADB section
        addSection(getString(R.string.info_section_adb))
        val adbWifi = Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1
        val adbUsb = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        val hasSecurePerm =
            checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        addRow("ADB Wi-Fi", if (adbWifi) "ON" else "OFF")
        addRow("ADB", if (adbUsb) "ON" else "OFF")
        addRow(
            "WRITE_SECURE",
            getString(if (hasSecurePerm) R.string.info_granted else R.string.info_not_granted)
        )

        // Battery section
        addSection(getString(R.string.info_section_battery))
        val batIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (batIntent != null) {
            val level = batIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val pct = if (level >= 0) (level * 100) / scale else -1
            val tempC = batIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
            val voltageMv = batIntent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
            val status = batIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            addRow("Level", if (pct >= 0) "$pct%" else none)
            addRow(
                "Status",
                getString(if (isCharging) R.string.info_charging else R.string.info_discharging)
            )
            addRow("Temp", String.format(Locale.US, "%.1f °C", tempC))
            if (voltageMv > 0) {
                addRow("Voltage", "$voltageMv mV")
            }
        }

        // Memory & Storage section
        addSection(getString(R.string.info_section_memory))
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
        addRow("Storage", String.format(Locale.US, "%.1f / %.1f GB", freeGb, totalGb))

        // System section
        addSection(getString(R.string.info_section_system))
        addRow("Model", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        addRow("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        addRow("Patch", Build.VERSION.SECURITY_PATCH)
        addRow("Build", Build.DISPLAY)
        addRow("Uptime", formatUptime(SystemClock.elapsedRealtime()))
    }

    private fun readWifiInfo(caps: NetworkCapabilities?): WifiInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val info = caps?.transportInfo as? WifiInfo
            if (info != null) return info
        }
        @Suppress("DEPRECATION")
        return applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
    }

    private data class NetworkAddresses(
        val ipv4: String?,
        val ipv6: String?,
        val mac: String?,
    )

    private fun collectNetworkAddresses(): NetworkAddresses {
        var wlanIpv4: String? = null
        var fallbackIpv4: String? = null
        var wlanIpv6: String? = null
        var fallbackIpv6: String? = null
        var mac: String? = null

        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback) continue
                val isWlan = iface.name.startsWith("wlan")

                if (isWlan && mac == null) {
                    mac = formatMac(iface.hardwareAddress)
                }

                if (!iface.isUp) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr.isLoopbackAddress) continue
                    val raw = addr.hostAddress ?: continue
                    when (addr) {
                        is Inet4Address -> {
                            if (isWlan && wlanIpv4 == null) wlanIpv4 = raw
                            else if (addr.isSiteLocalAddress && fallbackIpv4 == null) fallbackIpv4 = raw
                        }
                        is Inet6Address -> {
                            val clean = raw.substringBefore('%')
                            if (isWlan && wlanIpv6 == null) wlanIpv6 = clean
                            else if (fallbackIpv6 == null) fallbackIpv6 = clean
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore interface enumeration errors
        }

        return NetworkAddresses(
            ipv4 = wlanIpv4 ?: fallbackIpv4,
            ipv6 = wlanIpv6 ?: fallbackIpv6,
            mac = mac,
        )
    }

    private fun formatMac(bytes: ByteArray?): String? {
        if (bytes == null || bytes.size != 6) return null
        val formatted = bytes.joinToString(":") { String.format(Locale.US, "%02X", it) }
        return formatted.takeIf { it != "02:00:00:00:00:00" && it != "00:00:00:00:00:00" }
    }

    private fun formatUptime(ms: Long): String {
        val totalMin = ms / 60_000
        val days = totalMin / (60 * 24)
        val hours = (totalMin / 60) % 24
        val mins = totalMin % 60
        return buildString {
            if (days > 0) append("${days}d ")
            append("${hours}h ${mins}m")
        }
    }

    private fun openSystemAbout() {
        try {
            startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun addSection(title: String) {
        val tv = TextView(this).apply {
            text = title.uppercase(Locale.getDefault())
            setTextColor(0xFF6FA8DC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(10), 0, dp(4))
        }
        contentContainer.addView(tv)
    }

    private fun addRow(label: String, value: String) {
        val tv = TextView(this).apply {
            text = "$label: $value"
            setTextColor(0xFFE0E0E0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(2))
        }
        contentContainer.addView(tv)
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button {
        val bg = GradientDrawable().apply {
            setColor(0xFF242629.toInt())
            cornerRadius = dp(22).toFloat()
        }
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = bg
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}

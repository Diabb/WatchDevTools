/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.ProxyInfo
import android.net.Uri
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface

internal data class NetworkAddresses(
    val ipv4: String?,
    val ipv6: String?,
)

internal fun collectNetworkAddresses(linkProps: LinkProperties?): NetworkAddresses {
    var linkIpv4: String? = null
    var linkGlobalIpv6: String? = null
    var linkLocalIpv6: String? = null
    // LinkProperties exposes the active interface addresses under ACCESS_NETWORK_STATE.
    linkProps?.linkAddresses?.forEach { linkAddr ->
        val addr = linkAddr.address
        if (addr.isLoopbackAddress) return@forEach
        val raw = addr.hostAddress ?: return@forEach
        when (addr) {
            is Inet4Address -> if (linkIpv4 == null) linkIpv4 = raw
            is Inet6Address -> {
                val clean = raw.substringBefore('%')
                if (!addr.isLinkLocalAddress) {
                    if (linkGlobalIpv6 == null) linkGlobalIpv6 = clean
                } else if (linkLocalIpv6 == null) {
                    linkLocalIpv6 = clean
                }
            }
        }
    }

    val linkIpv6 = linkGlobalIpv6 ?: linkLocalIpv6
    // Skip NetworkInterface enumeration when LinkProperties already gave both addresses.
    if (linkIpv4 != null && linkIpv6 != null) {
        return NetworkAddresses(ipv4 = linkIpv4, ipv6 = linkIpv6)
    }

    var wlanIpv4: String? = null
    var fallbackIpv4: String? = null
    var wlanIpv6: String? = null
    var fallbackIpv6: String? = null

    try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        while (interfaces != null && interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (iface.isLoopback) continue
            val isWlan = iface.name.startsWith("wlan")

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
        ipv4 = linkIpv4 ?: wlanIpv4 ?: fallbackIpv4,
        ipv6 = linkGlobalIpv6 ?: linkLocalIpv6 ?: wlanIpv6 ?: fallbackIpv6,
    )
}

@Suppress("DEPRECATION")
internal fun Context.hasConnectedWifiTransport(): Boolean {
    val cm = getSystemService(ConnectivityManager::class.java) ?: return false
    val active = cm.activeNetwork
    if (cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
        return true
    }
    // An unvalidated local-only AP can stay off activeNetwork when BT proxy is default,
    // even though wireless ADB works over it.
    return cm.allNetworks.any { network ->
        network != active &&
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }
}

internal fun Context.localWifiIpv4(): String? {
    val cm = getSystemService(ConnectivityManager::class.java)
    val activeNetwork = cm?.activeNetwork
    val wifiLinkProps =
        if (cm?.getNetworkCapabilities(activeNetwork)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        ) {
            cm.getLinkProperties(activeNetwork)
        } else {
            null
        }
    return collectNetworkAddresses(wifiLinkProps).ipv4
}

internal fun formatProxy(proxy: ProxyInfo?): String? =
    when {
        proxy == null -> null
        proxy.pacFileUrl != Uri.EMPTY -> proxy.pacFileUrl.toString()
        !proxy.host.isNullOrEmpty() ->
            if (proxy.port > 0) "${proxy.host}:${proxy.port}" else proxy.host

        else -> null
    }

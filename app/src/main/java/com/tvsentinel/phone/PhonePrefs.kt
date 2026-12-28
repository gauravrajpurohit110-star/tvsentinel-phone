package com.tvsentinel.phone

import android.content.Context
import java.net.URLEncoder

class PhonePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("tvsentinel_phone", Context.MODE_PRIVATE)

    var tvHost: String
        get() = prefs.getString("tv_host", "") ?: ""
        set(value) = prefs.edit().putString("tv_host", value.trim()).apply()

    var tvDnsName: String
        get() = prefs.getString("tv_dns_name", "") ?: ""
        set(value) = prefs.edit().putString("tv_dns_name", value.trim()).apply()

    var tvName: String
        get() = prefs.getString("tv_name", "") ?: ""
        set(value) = prefs.edit().putString("tv_name", value.trim()).apply()

    var tvPort: Int
        get() = prefs.getInt("tv_port", 8765)
        set(value) = prefs.edit().putInt("tv_port", value).apply()

    var pin: String
        get() = prefs.getString("tv_pin", "") ?: ""
        set(value) = prefs.edit().putString("tv_pin", value.trim()).apply()

    /** Long-lived random token received from the TV pairing QR for permanent reconnect. */
    var pairToken: String
        get() = prefs.getString("tv_pair_token", "") ?: ""
        set(value) = prefs.edit().putString("tv_pair_token", value.trim()).apply()

    var paired: Boolean
        get() = prefs.getBoolean("tv_paired", false)
        set(value) = prefs.edit().putBoolean("tv_paired", value).apply()

    fun activeToken(): String = pairToken.ifBlank { pin }

    fun savePairing(
        ip: String,
        dnsName: String,
        port: Int,
        token: String,
        pinCode: String,
        name: String
    ) {
        prefs.edit()
            .putString("tv_host", ip.trim())
            .putString("tv_dns_name", dnsName.trim())
            .putInt("tv_port", if (port > 0) port else 8765)
            .putString("tv_pair_token", token.trim())
            .putString("tv_pin", pinCode.trim())
            .putString("tv_name", name.trim())
            .putBoolean("tv_paired", true)
            .apply()
    }

    fun clearPairing() {
        prefs.edit()
            .remove("tv_host")
            .remove("tv_dns_name")
            .remove("tv_name")
            .remove("tv_pin")
            .remove("tv_pair_token")
            .putBoolean("tv_paired", false)
            .apply()
    }

    /** Returns Tailscale IP first, then MagicDNS hostname fallback so connection survives IP changes. */
    fun candidateBaseUrls(): List<String> {
        val list = LinkedHashSet<String>()
        formatBaseUrl(tvHost)?.let { list.add(it) }
        formatBaseUrl(tvDnsName)?.let { list.add(it) }
        return list.toList()
    }

    fun baseHttpUrl(): String = candidateBaseUrls().firstOrNull() ?: ""

    fun baseWsUrl(baseUrl: String = baseHttpUrl()): String {
        if (baseUrl.isBlank()) return ""
        val encoded = URLEncoder.encode(activeToken(), "UTF-8")
        return baseUrl.replaceFirst("http://", "ws://") + "/ws?token=$encoded"
    }

    private fun formatBaseUrl(raw: String): String? {
        val host = raw.removePrefix("http://").removePrefix("https://").trimEnd('/').trim()
        if (host.isBlank()) return null
        return if (host.contains(':') && !host.startsWith("[")) {
            "http://$host"
        } else {
            "http://$host:$tvPort"
        }
    }
}

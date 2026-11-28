package com.githin.nikontransfer.probe

import android.content.Context
import com.githin.nikontransfer.connectivity.WifiSecurity
import com.githin.nikontransfer.ptpip.ip.Guid

enum class ProbeMode { JOIN_CAMERA_WIFI, USE_CURRENT_WIFI }

data class ProbeSettings(
    val mode: ProbeMode = ProbeMode.JOIN_CAMERA_WIFI,
    val ssid: String = "",
    val password: String = "",
    val security: WifiSecurity = WifiSecurity.WPA2,
    /** Blank = detect from the Wi-Fi network (DHCP server / gateway), falling back to 192.168.1.1. */
    val cameraIp: String = "",
    val initTimeoutSeconds: Int = 60,
)

/**
 * Probe settings and the app's PTP/IP client GUID. SharedPreferences for now; this moves to
 * DataStore with camera profiles in Milestone 3.
 */
class ProbePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("probe", Context.MODE_PRIVATE)

    fun load() = ProbeSettings(
        mode = runCatching { ProbeMode.valueOf(prefs.getString("mode", null)!!) }.getOrDefault(ProbeMode.JOIN_CAMERA_WIFI),
        ssid = prefs.getString("ssid", "")!!,
        password = prefs.getString("password", "")!!,
        security = runCatching { WifiSecurity.valueOf(prefs.getString("security", null)!!) }.getOrDefault(WifiSecurity.WPA2),
        cameraIp = prefs.getString("cameraIp", "")!!,
        initTimeoutSeconds = prefs.getInt("initTimeout", 60),
    )

    fun save(s: ProbeSettings) {
        prefs.edit()
            .putString("mode", s.mode.name)
            .putString("ssid", s.ssid)
            .putString("password", s.password)
            .putString("security", s.security.name)
            .putString("cameraIp", s.cameraIp)
            .putInt("initTimeout", s.initTimeoutSeconds)
            .apply()
    }

    /** Generated once per install and reused: Nikon cameras recognize clients by GUID. */
    fun clientGuid(): Guid {
        prefs.getString("guid", null)?.let { runCatching { return Guid.parse(it) } }
        val g = Guid.random()
        prefs.edit().putString("guid", g.toString()).apply()
        return g
    }
}

package com.niro.tool.builtin

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import java.util.Locale
import java.util.TimeZone

/**
 * The read-only device subset: battery, connectivity, free storage, locale, timezone, Android version.
 *
 * Deliberately absent: device id, serial, advertising id, account, phone number, SIM state, precise
 * location, installed app list. A model that needs the weather does not need to identify the phone,
 * and anything that would is out of scope by design rather than by accident.
 */
data class DeviceFacts(
    val androidRelease: String? = null,
    val sdkInt: Int? = null,
    val locale: String? = null,
    val timeZone: String? = null,
    val batteryPercent: Int? = null,
    val charging: Boolean? = null,
    val connectivity: String? = null,
    val freeStorageBytes: Long? = null,
    val totalStorageBytes: Long? = null,
    val unavailableReason: String? = null,
)

fun interface DeviceInfoSource {
    fun read(): DeviceFacts
}

/** Hosts that never wire the Android source (JVM tests, previews) get a clear refusal. */
object UnavailableDeviceInfoSource : DeviceInfoSource {
    override fun read(): DeviceFacts = DeviceFacts(unavailableReason = "no Android context was supplied")
}

class AndroidDeviceInfoSource(private val context: Context) : DeviceInfoSource {

    override fun read(): DeviceFacts {
        val battery = runCatching {
            context.getSystemService(BatteryManager::class.java)?.let { manager ->
                manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) to
                    (manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS) == BatteryManager.BATTERY_STATUS_CHARGING)
            }
        }.getOrNull()
        val storage = runCatching { StatFs(context.filesDir.path) }.getOrNull()
        return DeviceFacts(
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            locale = runCatching { Locale.getDefault().toLanguageTag() }.getOrNull(),
            timeZone = TimeZone.getDefault().id,
            batteryPercent = battery?.first?.takeIf { it in 0..100 },
            charging = battery?.second,
            connectivity = connectivity(),
            freeStorageBytes = storage?.availableBytes,
            totalStorageBytes = storage?.totalBytes,
        )
    }

    private fun connectivity(): String {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        val network = manager.activeNetwork ?: return "offline"
        val capabilities = manager.getNetworkCapabilities(network) ?: return "unknown"
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        }
    }
}

/** Reports [DeviceFacts] as plain lines. No identifier is read, so none can leak into the output. */
class DeviceInfoTool(private val source: DeviceInfoSource = UnavailableDeviceInfoSource) : ToolProvider {

    override val name: String = "device_info"
    override val effect: ToolEffect = ToolEffect.READ_ONLY

    override val description: String =
        "Report safe device context: battery, connectivity, free storage, locale, timezone and " +
            "Android version. No identifiers and no location."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{},"required":[]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val facts = source.read()
        facts.unavailableReason?.let { return ToolResult.Failure("device_info is unavailable: $it") }
        val lines = buildList {
            facts.androidRelease?.let { add("android: $it (sdk ${facts.sdkInt ?: "?"})") }
            facts.locale?.let { add("locale: $it") }
            facts.timeZone?.let { add("timezone: $it") }
            facts.batteryPercent?.let { percent ->
                val suffix = when (facts.charging) {
                    true -> ", charging"
                    false -> ", not charging"
                    null -> ""
                }
                add("battery: $percent%$suffix")
            }
            facts.connectivity?.let { add("connectivity: $it") }
            if (facts.freeStorageBytes != null) {
                add("storage: ${formatBytes(facts.freeStorageBytes)} free of ${formatBytes(facts.totalStorageBytes)}")
            }
        }
        if (lines.isEmpty()) return ToolResult.Failure("device_info returned no facts on this host")
        return ToolResult.Success(lines.joinToString("\n"))
    }

    private fun formatBytes(bytes: Long?): String {
        if (bytes == null) return "?"
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return String.format(Locale.US, "%.1f %s", value, units[unit])
    }
}

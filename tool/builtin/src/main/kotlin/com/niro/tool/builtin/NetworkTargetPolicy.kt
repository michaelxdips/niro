package com.niro.tool.builtin

import java.net.InetAddress
import java.net.URI

/** Result of deciding whether a URL may be fetched. */
sealed interface TargetCheck {
    data class Allowed(val host: String, val addresses: List<InetAddress>) : TargetCheck
    data class Refused(val reason: String) : TargetCheck
}

/**
 * The one decision that makes `web_fetch` safe to hand a model.
 *
 * Two properties matter. First, only http and https are allowed, so `file:` and `ftp:` cannot be used
 * to read the device. Second, the hostname is resolved *here*, every resulting address is checked,
 * and the caller must connect to those exact addresses. Checking a name and then letting the HTTP
 * client resolve it again is the DNS-rebinding hole: the second answer can point at 127.0.0.1.
 */
fun interface TargetPolicy {
    fun check(rawUrl: String): TargetCheck
}

class DnsTargetPolicy(
    private val resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : TargetPolicy {

    override fun check(rawUrl: String): TargetCheck {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrElse {
            return TargetCheck.Refused("not a valid URL: $rawUrl")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return TargetCheck.Refused("only http and https are allowed, got: ${uri.scheme ?: "none"}")
        }
        val host = uri.host
        if (host.isNullOrBlank()) return TargetCheck.Refused("URL has no host: $rawUrl")

        val addresses = runCatching { resolver(host) }.getOrElse {
            return TargetCheck.Refused("could not resolve $host: ${it.message ?: it::class.simpleName}")
        }
        if (addresses.isEmpty()) return TargetCheck.Refused("$host resolved to no address")
        val blocked = addresses.firstOrNull { isPrivateOrReserved(it) }
        if (blocked != null) {
            return TargetCheck.Refused(
                "$host resolves to ${blocked.hostAddress}, which is private, loopback or reserved",
            )
        }
        return TargetCheck.Allowed(host, addresses)
    }
}

/**
 * True for every range a device can reach that the public internet cannot: loopback, link-local,
 * RFC1918, CGNAT, and the IPv6 unique-local block. Cloud metadata endpoints live at 169.254.169.254,
 * which the link-local rule already covers.
 */
fun isPrivateOrReserved(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress) return true
    if (address.isLinkLocalAddress || address.isSiteLocalAddress) return true
    if (address.isMulticastAddress) return true

    val bytes = address.address
    if (bytes.size == 4) {
        val a = bytes[0].toInt() and 0xFF
        val b = bytes[1].toInt() and 0xFF
        val c = bytes[2].toInt() and 0xFF
        return when {
            a == 0 -> true                    // 0.0.0.0/8
            a == 100 && b in 64..127 -> true  // 100.64.0.0/10 CGNAT
            a == 192 && b == 0 && c == 0 -> true   // 192.0.0.0/24
            a == 198 && b in 18..19 -> true   // 198.18.0.0/15 benchmarking
            a >= 240 -> true                  // 240.0.0.0/4 reserved, 255.255.255.255 broadcast
            else -> false
        }
    }
    if (bytes.size == 16) {
        val first = bytes[0].toInt() and 0xFF
        // fc00::/7 unique local
        if (first and 0xFE == 0xFC) return true
        // ::ffff:a.b.c.d mapped IPv4 - recheck as IPv4 so the v4 rules still apply
        val mapped = (0 until 10).all { bytes[it] == 0.toByte() } &&
            bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
        if (mapped) {
            return isPrivateOrReserved(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
        }
    }
    return false
}

/** Lets a test or an explicit loopback fixture opt out of the guard; never the default. */
object AllowAllTargets : TargetPolicy {
    override fun check(rawUrl: String): TargetCheck = TargetCheck.Allowed(URI(rawUrl).host ?: "", emptyList())
}

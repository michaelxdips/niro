package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fetches a URL as text.
 *
 * Redirects are not followed: a 302 to `http://169.254.169.254/` would otherwise bypass the target
 * policy entirely, because only the first hop was checked. The model is given the new URL and may
 * fetch it again, which sends that host back through [TargetPolicy].
 */
class WebFetchTool(
    private val policy: TargetPolicy,
    private val limits: OutputLimits = OutputLimits(),
    private val clientFactory: (List<InetAddress>) -> OkHttpClient = ::defaultClient,
) : ToolProvider {

    override val name: String = "web_fetch"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String = "Fetch a http/https URL and return its body as text."
    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "url":{"type":"string","description":"Absolute http or https URL."},
          "maxBytes":{"type":"integer","description":"Upper bound on returned bytes. Default 50000."}
        },"required":["url"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val url = args.text("url") ?: return ToolResult.Failure("missing required argument: url")

        val check = policy.check(url)
        if (check is TargetCheck.Refused) return ToolResult.Failure(check.reason)
        val allowed = check as TargetCheck.Allowed

        val cap = (args.int("maxBytes") ?: limits.maxBytes).coerceIn(1_024, limits.maxBytes)
        val client = clientFactory(allowed.addresses)

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).header("User-Agent", "Niro/1").build()
                client.newCall(request).execute().use { response ->
                    if (response.isRedirect) {
                        val location = response.header("Location").orEmpty()
                        return@use ToolResult.Failure(
                            "redirected to $location; call web_fetch again with that URL",
                        )
                    }
                    if (!response.isSuccessful) {
                        return@use ToolResult.Failure("HTTP ${response.code} for $url")
                    }
                    val body = response.body ?: return@use ToolResult.Failure("empty response for $url")
                    val stream = body.byteStream()
                    val buffer = ByteArray(cap + 1)
                    var read = 0
                    while (read < buffer.size) {
                        val n = stream.read(buffer, read, buffer.size - read)
                        if (n <= 0) break
                        read += n
                    }
                    val truncated = read > cap
                    val text = String(buffer, 0, minOf(read, cap), Charsets.UTF_8)
                    val type = body.contentType()?.toString() ?: "unknown"
                    val header = "content-type: $type\nstatus: ${response.code}\n\n"
                    ToolResult.Success(clampUtf8(header + text, limits.maxBytes + header.length))
                }
            } catch (e: Exception) {
                ToolResult.Failure("fetch failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    companion object {
        /**
         * Pins DNS to the addresses the policy already approved. Without this, OkHttp would resolve
         * the hostname a second time and a rebinding answer could reach a private address.
         */
        fun defaultClient(addresses: List<InetAddress>): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
            if (addresses.isNotEmpty()) {
                builder.dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> = addresses
                })
            }
            return builder.build()
        }
    }
}

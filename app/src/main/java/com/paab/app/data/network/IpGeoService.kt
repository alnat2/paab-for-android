package com.paab.app.data.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class IpGeoEndpoint(
    val url: String,
    val accept: String = "application/json",
    val parse: (String) -> Pair<String, String>?
)

internal val defaultIpGeoEndpoints: List<IpGeoEndpoint> = listOf(
    IpGeoEndpoint(
        url = "https://www.cloudflare.com/cdn-cgi/trace",
        accept = "text/plain",
        parse = ::parseCloudflareTrace
    ),
    IpGeoEndpoint(
        url = "https://ipwho.is/",
        parse = ::parseIpWhoIsJson
    ),
    IpGeoEndpoint(
        url = "https://ifconfig.co/json",
        parse = ::parseIfConfigJson
    ),
    IpGeoEndpoint(
        url = "https://api.ipify.org?format=json",
        parse = ::parseIpGeoJson
    )
)

@Singleton
open class IpGeoService @Inject constructor(
    private val proxyHttpClientFactory: ProxyHttpClientFactory
) {
    open suspend fun fetchCurrentIpGeo(client: OkHttpClient? = null): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val baseClient = client ?: proxyHttpClientFactory.createClient()
        val httpClient = baseClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()

        executeIpGeoLookup(httpClient)
    }
}

internal suspend fun executeIpGeoLookup(
    client: OkHttpClient,
    endpoints: List<IpGeoEndpoint> = defaultIpGeoEndpoints
): Result<Pair<String, String>> {
    var lastError: Throwable? = null
    for (endpoint in endpoints) {
        currentCoroutineContext().ensureActive()
        try {
            val request = Request.Builder()
                .url(endpoint.url)
                .header("Accept", endpoint.accept)
                .header("User-Agent", NetworkModule.USER_AGENT)
                .build()
            val parsed = executeRequestCancellable(client, request, endpoint)
            return Result.success(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = e
        }
    }
    return Result.failure(lastError ?: IllegalStateException("No IP/Geo endpoints configured"))
}

private suspend fun executeRequestCancellable(
    client: OkHttpClient,
    request: Request,
    endpoint: IpGeoEndpoint
): Pair<String, String> = suspendCancellableCoroutine { continuation ->
    val call = client.newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
                continuation.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: Response) {
            response.use {
                val parsed = try {
                    if (!it.isSuccessful) error("HTTP ${it.code} from ${endpoint.url}")
                    val body = it.body?.string().orEmpty()
                    endpoint.parse(body) ?: error("Failed to parse IP/Geo from ${endpoint.url}")
                } catch (e: Exception) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                    return
                }
                if (continuation.isActive) {
                    continuation.resume(parsed)
                }
            }
        }
    })
}

internal fun parseCloudflareTrace(body: String): Pair<String, String>? {
    var ip = ""
    var loc = ""
    for (rawLine in body.lineSequence()) {
        val line = rawLine.trim()
        when {
            line.startsWith("ip=") -> ip = line.removePrefix("ip=").trim()
            line.startsWith("loc=") -> loc = line.removePrefix("loc=").trim()
        }
    }
    if (ip.isBlank()) return null
    return ip to loc.ifBlank { "Unknown" }
}

internal fun parseIpWhoIsJson(jsonString: String): Pair<String, String>? {
    val obj = parseTopLevelJsonObject(jsonString) ?: return null
    if (obj.booleanField("success") != true) return null
    val ip = obj.stringField("ip") ?: return null
    val geo = obj.stringField("country_code")
        ?: obj.stringField("country")
        ?: "Unknown"
    return ip to geo
}

internal fun parseIfConfigJson(jsonString: String): Pair<String, String>? {
    val obj = parseTopLevelJsonObject(jsonString) ?: return null
    val ip = obj.stringField("ip") ?: return null
    val geo = obj.stringField("country_iso")
        ?: obj.stringField("country")
        ?: "Unknown"
    return ip to geo
}

internal fun parseIpGeoJson(jsonString: String): Pair<String, String>? {
    val obj = parseTopLevelJsonObject(jsonString) ?: return null
    val ip = obj.stringField("query")
        ?: obj.stringField("ip")
        ?: return null
    val geo = obj.stringField("countryCode")
        ?: obj.stringField("country_code")
        ?: obj.stringField("country")
        ?: "Unknown"
    return ip to geo
}

private fun Map<String, Any?>.stringField(key: String): String? {
    return (this[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun Map<String, Any?>.booleanField(key: String): Boolean? {
    return this[key] as? Boolean
}

internal fun parseTopLevelJsonObject(json: String): Map<String, Any?>? {
    return TopLevelJsonParser(json).parseObject()
}

private class TopLevelJsonParser(private val input: String) {
    private var index = 0

    companion object {
        private const val MAX_CONTAINER_DEPTH = 64
    }

    fun parseObject(): Map<String, Any?>? {
        skipWhitespace()
        if (peek() != '{') return null
        index++
        skipWhitespace()

        val result = linkedMapOf<String, Any?>()
        if (peek() == '}') {
            index++
            skipWhitespace()
            return if (index == input.length) result else null
        }

        while (index < input.length) {
            skipWhitespace()
            val key = readString() ?: return null
            skipWhitespace()
            if (peek() != ':') return null
            index++
            skipWhitespace()

            when (peek()) {
                '"' -> {
                    val value = readString() ?: return null
                    result[key] = value
                }
                't' -> {
                    if (!consumeLiteral("true")) return null
                    result[key] = true
                }
                'f' -> {
                    if (!consumeLiteral("false")) return null
                    result[key] = false
                }
                'n' -> {
                    if (!consumeLiteral("null")) return null
                    result.remove(key)
                }
                '{', '[', '-', in '0'..'9' -> {
                    if (!skipValue()) return null
                    result.remove(key)
                }
                else -> return null
            }

            skipWhitespace()
            when (peek()) {
                ',' -> index++
                '}' -> {
                    index++
                    skipWhitespace()
                    return if (index == input.length) result else null
                }
                else -> return null
            }
        }
        return null
    }

    private fun readString(): String? {
        if (peek() != '"') return null
        index++
        val sb = StringBuilder()
        while (index < input.length) {
            val ch = input[index++]
            when {
                ch == '"' -> return sb.toString()
                ch == '\\' -> {
                    if (index >= input.length) return null
                    when (val esc = input[index++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (index + 4 > input.length) return null
                            var code = 0
                            for (offset in 0 until 4) {
                                val digit = hexDigitValue(input[index + offset]) ?: return null
                                code = (code shl 4) or digit
                            }
                            sb.append(code.toChar())
                            index += 4
                        }
                        else -> return null
                    }
                }
                ch.code < 0x20 -> return null
                else -> sb.append(ch)
            }
        }
        return null
    }

    private fun skipValue(depth: Int = 0): Boolean {
        skipWhitespace()
        return when (peek()) {
            '"' -> readString() != null
            '{' -> skipContainer('{', '}', depth)
            '[' -> skipContainer('[', ']', depth)
            't' -> consumeLiteral("true")
            'f' -> consumeLiteral("false")
            'n' -> consumeLiteral("null")
            '-', in '0'..'9' -> skipNumber()
            else -> false
        }
    }

    private fun skipContainer(open: Char, close: Char, depth: Int): Boolean {
        if (depth >= MAX_CONTAINER_DEPTH) return false
        if (peek() != open) return false
        index++
        skipWhitespace()
        if (peek() == close) {
            index++
            return true
        }
        while (index < input.length) {
            skipWhitespace()
            if (open == '{') {
                if (readString() == null) return false
                skipWhitespace()
                if (peek() != ':') return false
                index++
            }
            if (!skipValue(depth + 1)) return false
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                close -> {
                    index++
                    return true
                }
                else -> return false
            }
        }
        return false
    }

    private fun hexDigitValue(ch: Char): Int? = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> null
    }

    private fun skipNumber(): Boolean {
        if (peek() == '-') index++
        val start = index
        when (peek()) {
            '0' -> index++
            in '1'..'9' -> while (peek() in '0'..'9') index++
            else -> return false
        }
        if (peek() == '.') {
            index++
            if (peek() !in '0'..'9') return false
            while (peek() in '0'..'9') index++
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            if (peek() !in '0'..'9') return false
            while (peek() in '0'..'9') index++
        }
        return index > start
    }

    private fun consumeLiteral(literal: String): Boolean {
        if (!input.startsWith(literal, index)) return false
        val end = index + literal.length
        if (end < input.length && input[end] !in charArrayOf(' ', '\t', '\r', '\n', ',', '}', ']')) {
            return false
        }
        index = end
        return true
    }

    private fun skipWhitespace() {
        while (index < input.length && input[index] in charArrayOf(' ', '\t', '\r', '\n')) {
            index++
        }
    }

    private fun peek(): Char? = input.getOrNull(index)
}

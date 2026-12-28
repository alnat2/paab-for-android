package com.paab.app.data.network

import com.paab.app.data.local.preferences.AppSettings
import com.paab.app.data.local.preferences.AppSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.net.Authenticator
import java.net.InetAddress
import java.net.PasswordAuthentication
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Credentials

@Singleton
class ProxyHttpClientFactory @Inject constructor() {

    private val dynamicProxySelector = DynamicProxySelector()
    private val currentSettings = AtomicReference<AppSettings>(AppSettings())

    init {
        installAsDefaultAuthenticator()
    }

    internal fun installAsDefaultAuthenticator() {
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                return resolveSocksProxyAuthentication(
                    settings = currentSettings.get(),
                    requestorType = requestorType,
                    requestingProtocol = requestingProtocol,
                    requestingHost = requestingHost,
                    requestingSite = requestingSite,
                    requestingPort = requestingPort
                )
            }
        })
    }

    private val dynamicClient: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(dynamicProxySelector)
        .proxyAuthenticator { _, response ->
            val s = currentSettings.get()
            if (s != null && s.isProxyEnabled) {
                val active = s.activeProxyServer
                val user = active?.username ?: s.proxyUsername
                val pass = active?.password ?: s.proxyPassword
                if (user.isNotBlank()) {
                    val credential = Credentials.basic(user, pass)
                    response.request.newBuilder()
                        .header("Proxy-Authorization", credential)
                        .build()
                } else null
            } else null
        }
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun configure(dataStore: AppSettingsStore, scope: CoroutineScope) {
        scope.launch {
            dataStore.settingsFlow
                .map {
                    val active = it.activeProxyServer
                    listOf(
                        it.isProxyEnabled,
                        it.proxyType,
                        active?.host ?: it.proxyHost,
                        active?.port ?: it.proxyPort,
                        active?.username ?: it.proxyUsername,
                        active?.password ?: it.proxyPassword
                    ) to it
                }
                .distinctUntilChanged { old, new -> old.first == new.first }
                .collect { (_, settings) ->
                    updateProxy(settings)
                }
        }
    }

    fun updateProxy(settings: AppSettings) {
        currentSettings.set(settings)
        dynamicProxySelector.updateProxy(settings)
    }

    fun getProxySelector(): DynamicProxySelector = dynamicProxySelector

    fun setProxyConnectFailedListener(listener: ((java.net.Proxy, java.io.IOException?) -> Unit)?) {
        dynamicProxySelector.onProxyConnectFailed = listener
    }

    fun createClient(settings: AppSettings? = null): OkHttpClient {
        if (settings != null) {
            updateProxy(settings)
        }
        return dynamicClient
    }

    companion object {
        private data class EndpointKey(val host: String, val port: Int)
        private class ScopedSocksCredential(
            val token: Any,
            val username: String,
            val password: String
        )

        private class EndpointMutexEntry(
            val mutex: Mutex = Mutex(),
            var activeUsers: Int = 0
        )

        private val scopedProbeLock = Any()
        private val scopedProbeCredentials = mutableMapOf<EndpointKey, MutableList<ScopedSocksCredential>>()
        private val scopedProbeMutexes = mutableMapOf<EndpointKey, EndpointMutexEntry>()

        internal fun registerScopedSocksProxyCredentials(
            host: String,
            port: Int,
            username: String,
            password: String
        ): AutoCloseable {
            val normalizedHost = normalizeHostForComparison(host).lowercase(Locale.ROOT)
            if (normalizedHost.isBlank() || port !in 1..65535) {
                return AutoCloseable {}
            }
            val key = EndpointKey(normalizedHost, port)
            val entry = ScopedSocksCredential(
                token = Any(),
                username = username.trim(),
                password = password
            )
            synchronized(scopedProbeLock) {
                scopedProbeCredentials.getOrPut(key) { mutableListOf() }.add(entry)
            }
            return AutoCloseable {
                synchronized(scopedProbeLock) {
                    val entries = scopedProbeCredentials[key] ?: return@synchronized
                    entries.removeAll { it.token === entry.token }
                    if (entries.isEmpty()) {
                        scopedProbeCredentials.remove(key)
                    }
                }
            }
        }

        internal suspend fun <T> withScopedSocksProxyCredentials(
            host: String,
            port: Int,
            username: String,
            password: String,
            block: suspend () -> T
        ): T {
            val normalizedHost = normalizeHostForComparison(host).lowercase(Locale.ROOT)
            if (normalizedHost.isBlank() || port !in 1..65535) {
                return block()
            }
            val key = EndpointKey(normalizedHost, port)
            // Serialize overlapping probes targeting the exact same (host, port) so concurrent
            // checkProxy() calls cannot leak credentials into each other.
            val mutexEntry = synchronized(scopedProbeLock) {
                scopedProbeMutexes.getOrPut(key) { EndpointMutexEntry() }.also { it.activeUsers++ }
            }
            return try {
                mutexEntry.mutex.withLock {
                    val registration = registerScopedSocksProxyCredentials(host, port, username, password)
                    try {
                        block()
                    } finally {
                        registration.close()
                    }
                }
            } finally {
                synchronized(scopedProbeLock) {
                    mutexEntry.activeUsers--
                    if (mutexEntry.activeUsers == 0) {
                        scopedProbeMutexes.remove(key, mutexEntry)
                    }
                }
            }
        }

        internal fun resolveSocksProxyAuthentication(
            settings: AppSettings?,
            requestorType: Authenticator.RequestorType?,
            requestingProtocol: String?,
            requestingHost: String?,
            requestingSite: InetAddress?,
            requestingPort: Int
        ): PasswordAuthentication? {
            // Note: Android's SocksSocketImpl calls the 6-arg requestPasswordAuthentication overload,
            // which sets requestorType = RequestorType.SERVER (not PROXY), with requestingProtocol = "SOCKS5".
            // Scoping strictly by SOCKS protocol + host/port protects unrelated HTTP 401/407 challenges.
            if (requestorType != Authenticator.RequestorType.PROXY &&
                requestorType != Authenticator.RequestorType.SERVER
            ) return null

            val protocol = requestingProtocol?.trim()?.uppercase(Locale.ROOT)
            if (protocol != "SOCKS" && protocol != "SOCKS5") return null
            if (requestingPort !in 1..65535) return null

            // Check only non-blocking address fields to avoid reverse DNS lookups inside Authenticator.
            val reqHost = normalizeHostForComparison(requestingHost)
            val reqSiteAddress = normalizeHostForComparison(requestingSite?.hostAddress)

            // Prefer scoped per-probe credentials (e.g. ProxyHealthService.checkProxy) so inactive
            // SOCKS5 servers can authenticate with their own creds and blank-auth probes on the active
            // endpoint never inherit the active server's credentials.
            val scopedMatch = synchronized(scopedProbeLock) {
                lookupScopedEntry(reqHost, requestingPort)
                    ?: lookupScopedEntry(reqSiteAddress, requestingPort)
            }
            if (scopedMatch != null) {
                return if (scopedMatch.username.isNotBlank()) {
                    PasswordAuthentication(scopedMatch.username, scopedMatch.password.toCharArray())
                } else {
                    null
                }
            }

            if (settings == null || !settings.isProxyEnabled) return null
            val configuredType = settings.proxyType.trim().uppercase(Locale.ROOT)
            if (configuredType != "SOCKS" && configuredType != "SOCKS5") return null

            val active = settings.activeProxyServer
            val configuredHost = normalizeHostForComparison(active?.host ?: settings.proxyHost)
            val configuredPort = active?.port ?: settings.proxyPort
            val user = (active?.username ?: settings.proxyUsername).trim()
            val pass = active?.password ?: settings.proxyPassword
            if (configuredHost.isBlank() || configuredPort !in 1..65535 || user.isBlank()) return null
            if (requestingPort != configuredPort) return null

            val hostMatches =
                reqHost.equals(configuredHost, ignoreCase = true) ||
                    reqSiteAddress.equals(configuredHost, ignoreCase = true)
            if (!hostMatches) return null

            return PasswordAuthentication(user, pass.toCharArray())
        }

        private fun lookupScopedEntry(normalizedHost: String, port: Int): ScopedSocksCredential? {
            if (normalizedHost.isBlank()) return null
            return scopedProbeCredentials[EndpointKey(normalizedHost.lowercase(Locale.ROOT), port)]?.lastOrNull()
        }

        private fun normalizeHostForComparison(host: String?): String =
            host?.trim()?.removePrefix("[")?.removeSuffix("]") ?: ""

        fun createDirectOkHttpClient(): OkHttpClient {
            return createOkHttpClient(proxyEnabled = false)
        }

        fun createOkHttpClient(
            proxyEnabled: Boolean,
            proxyHost: String = "",
            proxyPort: Int = 1080,
            proxyType: String = "SOCKS5",
            proxyUsername: String = "",
            proxyPassword: String = ""
        ): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)

            if (proxyEnabled) {
                val proxy = DynamicProxySelector.resolveProxy(
                    AppSettings(
                        isProxyEnabled = true,
                        proxyHost = proxyHost,
                        proxyPort = proxyPort,
                        proxyType = proxyType,
                        proxyUsername = proxyUsername,
                        proxyPassword = proxyPassword
                    )
                )
                builder.proxy(proxy)
                if (proxyUsername.isNotBlank()) {
                    builder.proxyAuthenticator { _, response ->
                        val credential = Credentials.basic(proxyUsername, proxyPassword)
                        response.request.newBuilder()
                            .header("Proxy-Authorization", credential)
                            .build()
                    }
                }
            }

            return builder.build()
        }
    }
}

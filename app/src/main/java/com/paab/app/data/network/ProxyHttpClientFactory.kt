package com.paab.app.data.network

import com.paab.app.data.local.preferences.AppSettings
import com.paab.app.data.local.preferences.AppSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
        internal fun resolveSocksProxyAuthentication(
            settings: AppSettings?,
            requestorType: Authenticator.RequestorType?,
            requestingProtocol: String?,
            requestingHost: String?,
            requestingSite: InetAddress?,
            requestingPort: Int
        ): PasswordAuthentication? {
            if (settings == null || !settings.isProxyEnabled) return null
            val configuredType = settings.proxyType.trim().uppercase(Locale.ROOT)
            if (configuredType != "SOCKS" && configuredType != "SOCKS5") return null

            // Note: Android's SocksSocketImpl calls the 6-arg requestPasswordAuthentication overload,
            // which sets requestorType = RequestorType.SERVER (not PROXY), with requestingProtocol = "SOCKS5".
            // Scoping strictly by SOCKS protocol + active proxy host/port protects unrelated HTTP 401/407 challenges.
            if (requestorType != Authenticator.RequestorType.PROXY &&
                requestorType != Authenticator.RequestorType.SERVER
            ) return null

            val protocol = requestingProtocol?.trim()?.uppercase(Locale.ROOT)
            if (protocol != "SOCKS" && protocol != "SOCKS5") return null

            val active = settings.activeProxyServer
            val configuredHost = normalizeHostForComparison(active?.host ?: settings.proxyHost)
            val configuredPort = active?.port ?: settings.proxyPort
            val user = active?.username ?: settings.proxyUsername
            val pass = active?.password ?: settings.proxyPassword
            if (configuredHost.isBlank() || configuredPort !in 1..65535 || user.isBlank()) return null
            if (requestingPort != configuredPort) return null

            // Check only non-blocking address fields to avoid reverse DNS lookups inside Authenticator.
            val reqHost = normalizeHostForComparison(requestingHost)
            val reqSiteAddress = normalizeHostForComparison(requestingSite?.hostAddress)
            val hostMatches =
                reqHost.equals(configuredHost, ignoreCase = true) ||
                    reqSiteAddress.equals(configuredHost, ignoreCase = true)
            if (!hostMatches) return null

            return PasswordAuthentication(user, pass.toCharArray())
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

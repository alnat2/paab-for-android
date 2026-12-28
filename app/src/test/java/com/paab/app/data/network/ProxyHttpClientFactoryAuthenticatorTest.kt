package com.paab.app.data.network

import com.paab.app.data.local.preferences.AppSettings
import com.paab.app.data.local.preferences.ProxyServerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Authenticator
import java.net.InetAddress

class ProxyHttpClientFactoryAuthenticatorTest {

    private val socksSettings = AppSettings(
        isProxyEnabled = true,
        proxyType = "SOCKS5",
        proxyHost = "127.0.0.1",
        proxyPort = 1080,
        proxyUsername = "user",
        proxyPassword = "secret"
    )

    @Test
    fun matchesConfiguredSocks5Proxy_byHostAndBySiteAddress() {
        val byHost = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
            settings = socksSettings,
            requestorType = Authenticator.RequestorType.PROXY,
            requestingProtocol = "SOCKS5",
            requestingHost = "127.0.0.1",
            requestingSite = null,
            requestingPort = 1080
        )
        assertNotNull(byHost)
        assertEquals("user", byHost?.userName)
        assertEquals("secret", String(byHost!!.password))

        val bySite = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
            settings = socksSettings,
            requestorType = Authenticator.RequestorType.PROXY,
            requestingProtocol = "SOCKS",
            requestingHost = null,
            requestingSite = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
            requestingPort = 1080
        )
        assertNotNull(bySite)
        assertEquals("user", bySite?.userName)

        // Android's SocksSocketImpl invokes the 6-arg Authenticator overload, passing RequestorType.SERVER.
        val androidStyle = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
            settings = socksSettings,
            requestorType = Authenticator.RequestorType.SERVER,
            requestingProtocol = "SOCKS5",
            requestingHost = "127.0.0.1",
            requestingSite = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
            requestingPort = 1080
        )
        assertNotNull(androidStyle)
        assertEquals("user", androidStyle?.userName)
        assertEquals("secret", String(androidStyle!!.password))
    }

    @Test
    fun rejectsUnrelatedChallenges() {
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(isProxyEnabled = false),
                requestorType = Authenticator.RequestorType.PROXY,
                requestingProtocol = "SOCKS5",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 1080
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(proxyType = "HTTP"),
                requestorType = Authenticator.RequestorType.PROXY,
                requestingProtocol = "SOCKS5",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 1080
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings,
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "http",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 1080
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings,
                requestorType = null,
                requestingProtocol = "SOCKS5",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 1080
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings,
                requestorType = Authenticator.RequestorType.PROXY,
                requestingProtocol = "http",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 1080
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings,
                requestorType = Authenticator.RequestorType.PROXY,
                requestingProtocol = "SOCKS5",
                requestingHost = "10.0.0.2",
                requestingSite = null,
                requestingPort = 1080
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings,
                requestorType = Authenticator.RequestorType.PROXY,
                requestingProtocol = "SOCKS5",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 9090
            )
        )
    }

    @Test
    fun usesActiveProxyServerCredentialsAndEndpoint() {
        val settings = AppSettings(
            isProxyEnabled = true,
            proxyType = "SOCKS5",
            proxyHost = "legacy.example",
            proxyPort = 1080,
            proxyUsername = "legacy-user",
            proxyPassword = "legacy-pass",
            selectedProxyServerId = "active-id",
            proxyServers = listOf(
                ProxyServerConfig(
                    id = "active-id",
                    name = "Active",
                    host = "Active.Proxy.Example",
                    port = 2080,
                    username = "active-user",
                    password = "active-pass"
                )
            )
        )

        val legacyDenied = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
            settings = settings,
            requestorType = Authenticator.RequestorType.PROXY,
            requestingProtocol = "SOCKS5",
            requestingHost = "legacy.example",
            requestingSite = null,
            requestingPort = 1080
        )
        assertNull(legacyDenied)

        val activeAllowed = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
            settings = settings,
            requestorType = Authenticator.RequestorType.PROXY,
            requestingProtocol = "SOCKS5",
            requestingHost = "active.proxy.example",
            requestingSite = null,
            requestingPort = 2080
        )
        assertNotNull(activeAllowed)
        assertEquals("active-user", activeAllowed?.userName)
        assertEquals("active-pass", String(activeAllowed!!.password))
    }

    @Test
    fun matchesBracketedIpv6AndRejectsInvalidConfigOrBlankActiveUsername() {
        val ipv6Settings = socksSettings.copy(proxyHost = "[::1]")
        val matched = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
            settings = ipv6Settings,
            requestorType = Authenticator.RequestorType.SERVER,
            requestingProtocol = "SOCKS5",
            requestingHost = "::1",
            requestingSite = null,
            requestingPort = 1080
        )
        assertNotNull(matched)

        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(proxyHost = "   "),
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "SOCKS5",
                requestingHost = "",
                requestingSite = null,
                requestingPort = 1080
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(proxyPort = 0),
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "SOCKS5",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 0
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(proxyPort = 65536),
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "SOCKS5",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 65536
            )
        )
        val blankActiveUser = socksSettings.copy(
            selectedProxyServerId = "no-auth",
            proxyServers = listOf(
                ProxyServerConfig(
                    id = "no-auth",
                    name = "No Auth",
                    host = "127.0.0.1",
                    port = 1080,
                    username = "",
                    password = ""
                )
            )
        )
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = blankActiveUser,
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "SOCKS5",
                requestingHost = "127.0.0.1",
                requestingSite = null,
                requestingPort = 1080
            )
        )
    }
}

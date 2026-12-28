package com.paab.app.data.network

import com.paab.app.data.local.preferences.AppSettings
import com.paab.app.data.local.preferences.ProxyServerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Authenticator
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun scopedProbeCredentials_precedenceIsolationCleanupAndHttpRejection() {
        val reg1 = ProxyHttpClientFactory.registerScopedSocksProxyCredentials(
            host = "Probe.Example.COM",
            port = 1085,
            username = "  probe-1  ",
            password = "pw1"
        )
        val reg2 = ProxyHttpClientFactory.registerScopedSocksProxyCredentials(
            host = "probe.example.com",
            port = 1085,
            username = "probe-2",
            password = "pw2"
        )
        try {
            // Unrelated HTTP protocol challenge must still be rejected while probe is active.
            assertNull(
                ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                    settings = socksSettings,
                    requestorType = Authenticator.RequestorType.SERVER,
                    requestingProtocol = "http",
                    requestingHost = "probe.example.com",
                    requestingSite = null,
                    requestingPort = 1085
                )
            )
            // Most recently registered probe wins on same endpoint.
            val match2 = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(isProxyEnabled = false),
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "SOCKS5",
                requestingHost = "probe.example.com",
                requestingSite = null,
                requestingPort = 1085
            )
            assertEquals("probe-2", match2?.userName)

            // Closing reg2 falls back cleanly to reg1.
            reg2.close()
            val match1 = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(isProxyEnabled = false),
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "SOCKS5",
                requestingHost = "probe.example.com",
                requestingSite = null,
                requestingPort = 1085
            )
            assertEquals("probe-1", match1?.userName)
            assertEquals("pw1", String(match1!!.password))
        } finally {
            reg2.close()
            reg1.close()
        }

        // After all registrations close, probe endpoint returns null.
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(isProxyEnabled = false),
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "SOCKS5",
                requestingHost = "probe.example.com",
                requestingSite = null,
                requestingPort = 1085
            )
        )
    }

    @Test
    fun scopedProbeCredentials_edgeCasesAndSerialization() = runBlocking {
        // Invalid host/port registration is a safe no-op.
        val noop = ProxyHttpClientFactory.registerScopedSocksProxyCredentials("   ", 1080, "u", "p")
        noop.close()

        // Blank-username scoped entry masks active credentials on the same endpoint.
        val blankMask = ProxyHttpClientFactory.registerScopedSocksProxyCredentials("127.0.0.1", 1080, "   ", "")
        try {
            assertNull(
                ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                    settings = socksSettings,
                    requestorType = Authenticator.RequestorType.SERVER,
                    requestingProtocol = "SOCKS5",
                    requestingHost = "127.0.0.1",
                    requestingSite = null,
                    requestingPort = 1080
                )
            )
        } finally {
            blankMask.close()
        }

        // Out-of-order close and double-close idempotency.
        val reg1 = ProxyHttpClientFactory.registerScopedSocksProxyCredentials("10.0.0.9", 1089, "u1", "p1")
        val reg2 = ProxyHttpClientFactory.registerScopedSocksProxyCredentials("10.0.0.9", 1089, "u2", "p2")
        reg1.close()
        reg1.close()
        val bySiteOnly = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
            settings = socksSettings.copy(isProxyEnabled = false),
            requestorType = Authenticator.RequestorType.SERVER,
            requestingProtocol = "SOCKS5",
            requestingHost = null,
            requestingSite = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 9)),
            requestingPort = 1089
        )
        assertEquals("u2", bySiteOnly?.userName)
        reg2.close()

        // Cleanup runs on thrown CancellationException.
        try {
            ProxyHttpClientFactory.withScopedSocksProxyCredentials("10.0.0.9", 1090, "cancel-u", "p") {
                throw CancellationException("simulated cancel")
            }
        } catch (_: CancellationException) {
            // Expected
        }
        assertNull(
            ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                settings = socksSettings.copy(isProxyEnabled = false),
                requestorType = Authenticator.RequestorType.SERVER,
                requestingProtocol = "SOCKS5",
                requestingHost = "10.0.0.9",
                requestingSite = null,
                requestingPort = 1090
            )
        )

        // Concurrent probes on the exact same (host, port) are serialized so credentials never collide.
        val probe1Started = CompletableDeferred<Unit>()
        val releaseProbe1 = CompletableDeferred<Unit>()
        val overlapCount = AtomicInteger(0)
        val maxOverlap = AtomicInteger(0)

        val job1 = async {
            ProxyHttpClientFactory.withScopedSocksProxyCredentials("10.0.0.9", 1091, "uA", "pA") {
                val cur = overlapCount.incrementAndGet()
                maxOverlap.accumulateAndGet(cur, ::maxOf)
                probe1Started.complete(Unit)
                releaseProbe1.await()
                val creds = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                    settings = socksSettings.copy(isProxyEnabled = false),
                    requestorType = Authenticator.RequestorType.SERVER,
                    requestingProtocol = "SOCKS5",
                    requestingHost = "10.0.0.9",
                    requestingSite = null,
                    requestingPort = 1091
                )
                assertEquals("uA", creds?.userName)
                overlapCount.decrementAndGet()
            }
        }
        probe1Started.await()
        val job2 = async {
            ProxyHttpClientFactory.withScopedSocksProxyCredentials("10.0.0.9", 1091, "uB", "pB") {
                val cur = overlapCount.incrementAndGet()
                maxOverlap.accumulateAndGet(cur, ::maxOf)
                val creds = ProxyHttpClientFactory.resolveSocksProxyAuthentication(
                    settings = socksSettings.copy(isProxyEnabled = false),
                    requestorType = Authenticator.RequestorType.SERVER,
                    requestingProtocol = "SOCKS5",
                    requestingHost = "10.0.0.9",
                    requestingSite = null,
                    requestingPort = 1091
                )
                assertEquals("uB", creds?.userName)
                overlapCount.decrementAndGet()
            }
        }
        delay(50)
        releaseProbe1.complete(Unit)
        job1.await()
        job2.await()
        assertTrue("Expected serialized execution (maxOverlap=1), got ${maxOverlap.get()}", maxOverlap.get() == 1)
    }
}

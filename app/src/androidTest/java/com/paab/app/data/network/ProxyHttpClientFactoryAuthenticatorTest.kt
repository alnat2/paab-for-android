package com.paab.app.data.network

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paab.app.data.local.preferences.AppSettings
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ProxyHttpClientFactoryAuthenticatorTest {

    private val factory = ProxyHttpClientFactory()

    @After
    fun tearDown() {
        factory.updateProxy(AppSettings(isProxyEnabled = false))
    }

    @Test
    fun unrelatedHttp401Challenge_doesNotReceiveProxyCredentials() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .addHeader("WWW-Authenticate", "Basic realm=\"unrelated\"")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .addHeader("WWW-Authenticate", "Basic realm=\"unrelated\"")
            )
            factory.updateProxy(
                AppSettings(
                    isProxyEnabled = true,
                    proxyType = "SOCKS5",
                    proxyHost = "127.0.0.1",
                    proxyPort = 1080,
                    proxyUsername = "proxy-user",
                    proxyPassword = "proxy-password"
                )
            )

            val connection = URL(server.url("/private").toString()).openConnection() as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            try {
                assertEquals(401, connection.responseCode)
            } finally {
                connection.disconnect()
            }

            val firstRequest = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull(firstRequest)
            assertNull(
                "Proxy credentials must not be sent to an unrelated HTTP 401 challenge",
                firstRequest?.getHeader("Authorization")
            )
            // HttpURLConnection must not retry with proxy credentials after receiving 401.
            assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun unrelatedProxyChallenge_doesNotReceiveProxyCredentials() {
        factory.updateProxy(
            AppSettings(
                isProxyEnabled = true,
                proxyType = "SOCKS5",
                proxyHost = "127.0.0.1",
                proxyPort = 1080,
                proxyUsername = "proxy-user",
                proxyPassword = "proxy-password"
            )
        )

        val wrongHost = Authenticator.requestPasswordAuthentication(
            "127.0.0.2",
            InetAddress.getByName("127.0.0.2"),
            1080,
            "SOCKS5",
            "",
            "",
            null,
            Authenticator.RequestorType.PROXY
        )
        val wrongPort = Authenticator.requestPasswordAuthentication(
            "127.0.0.1",
            InetAddress.getByName("127.0.0.1"),
            1081,
            "SOCKS5",
            "",
            "",
            null,
            Authenticator.RequestorType.PROXY
        )
        val wrongProtocol = Authenticator.requestPasswordAuthentication(
            "127.0.0.1",
            InetAddress.getByName("127.0.0.1"),
            1080,
            "http",
            "",
            "",
            null,
            Authenticator.RequestorType.PROXY
        )

        assertNull(wrongHost)
        assertNull(wrongPort)
        assertNull(wrongProtocol)
    }

    @Test
    fun configuredSocks5Proxy_receivesCredentialsOnRealAndroidSocksHandshake() {
        verifySocks5Handshake(configuredHost = "127.0.0.1")
    }

    @Test
    fun configuredSocks5ProxyByHostname_receivesCredentialsOnRealAndroidSocksHandshake() {
        verifySocks5Handshake(configuredHost = "localhost")
    }

    private fun verifySocks5Handshake(configuredHost: String) {
        val socksServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        socksServer.soTimeout = 5000
        val socksPort = socksServer.localPort
        val receivedCredentials = AtomicReference<String?>(null)
        val observedChallenge = AtomicReference<String?>(null)
        val authCompleted = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()

        try {
            executor.execute {
                try {
                    socksServer.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = DataInputStream(socket.getInputStream())
                        val output = DataOutputStream(socket.getOutputStream())

                        // Greeting: VER=5, NMETHODS, METHODS...
                        val ver = input.readUnsignedByte()
                        val nMethods = input.readUnsignedByte()
                        val methods = ByteArray(nMethods)
                        input.readFully(methods)
                        if (ver != 5 || !methods.contains(2.toByte())) {
                            observedChallenge.set("Unexpected greeting ver=$ver methods=${methods.toList()}")
                            return@use
                        }
                        // Require username/password auth (RFC 1929)
                        output.write(byteArrayOf(0x05, 0x02))
                        output.flush()

                        // Auth subnegotiation: VER=1, ULEN, UNAME, PLEN, PASSWD
                        val authVer = input.readUnsignedByte()
                        val uLen = input.readUnsignedByte()
                        val uBytes = ByteArray(uLen)
                        input.readFully(uBytes)
                        val pLen = input.readUnsignedByte()
                        val pBytes = ByteArray(pLen)
                        input.readFully(pBytes)
                        if (authVer == 1) {
                            receivedCredentials.set("${String(uBytes, Charsets.UTF_8)}:${String(pBytes, Charsets.UTF_8)}")
                        }
                        // Auth success
                        output.write(byteArrayOf(0x01, 0x00))
                        output.flush()

                        // Read CONNECT request header and reply "connection refused" (0x05) so test finishes cleanly.
                        val reqVer = input.readUnsignedByte()
                        input.readUnsignedByte() // CMD
                        input.readUnsignedByte() // RSV
                        when (input.readUnsignedByte()) { // ATYP
                            1 -> input.readFully(ByteArray(4))
                            3 -> input.readFully(ByteArray(input.readUnsignedByte()))
                            4 -> input.readFully(ByteArray(16))
                        }
                        input.readFully(ByteArray(2)) // PORT
                        if (reqVer == 5) {
                            output.write(byteArrayOf(0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                            output.flush()
                        }
                    }
                } catch (e: Exception) {
                    observedChallenge.set(e.toString())
                } finally {
                    authCompleted.countDown()
                }
            }

            factory.updateProxy(
                AppSettings(
                    isProxyEnabled = true,
                    proxyType = "SOCKS5",
                    proxyHost = configuredHost,
                    proxyPort = socksPort,
                    proxyUsername = "socks-user",
                    proxyPassword = "socks-secret"
                )
            )
            val client = factory.createClient()
            val request = Request.Builder().url("http://example.invalid/feed.xml").build()
            runCatching { client.newCall(request).execute().close() }

            assertTrue("SOCKS5 handshake did not complete for $configuredHost: ${observedChallenge.get()}", authCompleted.await(5, TimeUnit.SECONDS))
            assertEquals(
                "Expected Android SocksSocketImpl to receive configured SOCKS5 credentials for $configuredHost (detail=${observedChallenge.get()})",
                "socks-user:socks-secret",
                receivedCredentials.get()
            )
        } finally {
            socksServer.close()
            executor.shutdownNow()
        }
    }
}

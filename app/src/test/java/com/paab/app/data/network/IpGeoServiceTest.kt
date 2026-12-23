package com.paab.app.data.network

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class IpGeoServiceTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun parseIpGeoJson_parsesIpApiFormatCorrectly() {
        val json = """{"query":"43.32.112.45","countryCode":"UK","status":"success"}"""
        val result = parseIpGeoJson(json)
        assertNotNull(result)
        assertEquals("43.32.112.45", result?.first)
        assertEquals("UK", result?.second)
    }

    @Test
    fun parseIpGeoJson_parsesCountryIsFormatCorrectly() {
        val json = """{"ip":"8.8.8.8","country":"US"}"""
        val result = parseIpGeoJson(json)
        assertNotNull(result)
        assertEquals("8.8.8.8", result?.first)
        assertEquals("US", result?.second)
    }

    @Test
    fun parseIpGeoJson_parsesCountryCodeFormatCorrectly() {
        val json = """{"ip":"8.8.8.8","country_code":"DE"}"""
        val result = parseIpGeoJson(json)
        assertNotNull(result)
        assertEquals("8.8.8.8", result?.first)
        assertEquals("DE", result?.second)
    }

    @Test
    fun parseIpGeoJson_parsesIpifyFormatWithDefaultUnknownGeo() {
        val json = """{"ip":"1.2.3.4"}"""
        val result = parseIpGeoJson(json)
        assertNotNull(result)
        assertEquals("1.2.3.4", result?.first)
        assertEquals("Unknown", result?.second)
    }

    @Test
    fun parseIpGeoJson_parsesIpInfoFormatCorrectly() {
        val json = """{"ip":"161.0.17.196","country":"US","city":"New York"}"""
        val result = parseIpGeoJson(json)
        assertNotNull(result)
        assertEquals("161.0.17.196", result?.first)
        assertEquals("US", result?.second)
    }

    @Test
    fun parseIpGeoJson_returnsNullForInvalidJson() {
        val json = """{"error":"not found"}"""
        val result = parseIpGeoJson(json)
        assertNull(result)
    }

    @Test
    fun parseIpGeoJson_returnsNullForBlankIp() {
        val json = """{"ip":"   "}"""
        assertNull(parseIpGeoJson(json))
    }

    @Test
    fun parseCloudflareTrace_parsesIpAndLoc() {
        val trace = """
            fl=123f45
            h=www.cloudflare.com
            ip=84.32.190.246
            ts=1700000000.000
            loc=LT
            tls=TLSv1.3
        """.trimIndent()
        val result = parseCloudflareTrace(trace)
        assertEquals("84.32.190.246" to "LT", result)
    }

    @Test
    fun parseCloudflareTrace_defaultsMissingLocToUnknown() {
        val trace = "fl=1\nip=84.32.190.246\nloc=\n"
        assertEquals("84.32.190.246" to "Unknown", parseCloudflareTrace(trace))
    }

    @Test
    fun parseCloudflareTrace_returnsNullWhenIpMissingOrBlank() {
        assertNull(parseCloudflareTrace("fl=1\nloc=DE\n"))
        assertNull(parseCloudflareTrace("fl=1\nip=   \nloc=DE\n"))
    }

    @Test
    fun parseIpWhoIsJson_parsesSuccessWithCountryCode() {
        val json = """{"ip":"8.8.4.4","success":true,"country":"United States","country_code":"US"}"""
        assertEquals("8.8.4.4" to "US", parseIpWhoIsJson(json))
    }

    @Test
    fun parseIpWhoIsJson_fallsBackToCountryWhenCountryCodeMissingOrBlank() {
        val json = """{"ip":"8.8.4.4","success":true,"country":"Lithuania","country_code":""}"""
        assertEquals("8.8.4.4" to "Lithuania", parseIpWhoIsJson(json))
    }

    @Test
    fun parseIpWhoIsJson_returnsNullWhenSuccessFalseOrMissing() {
        assertNull(parseIpWhoIsJson("""{"ip":"8.8.4.4","success":false,"message":"rate limit"}"""))
        assertNull(parseIpWhoIsJson("""{"ip":"8.8.4.4","country_code":"US"}"""))
        assertNull(parseIpWhoIsJson("""{"ip":"8.8.4.4","success":"true","country_code":"US"}"""))
    }

    @Test
    fun parseIfConfigJson_prefersCountryIsoAndFallsBackToCountry() {
        val withIso = """{"ip":"84.32.190.246","country":"Lithuania","country_iso":"LT"}"""
        assertEquals("84.32.190.246" to "LT", parseIfConfigJson(withIso))

        val withoutIso = """{"ip":"84.32.190.246","country":"Lithuania"}"""
        assertEquals("84.32.190.246" to "Lithuania", parseIfConfigJson(withoutIso))

        val ipOnly = """{"ip":"84.32.190.246"}"""
        assertEquals("84.32.190.246" to "Unknown", parseIfConfigJson(ipOnly))

        assertNull(parseIfConfigJson("""{"country":"Lithuania"}"""))
    }

    @Test
    fun parseIpWhoIsJson_defaultsToUnknownWhenCountryFieldsMissingOrBlank() {
        val json = """{"ip":"8.8.4.4","success":true,"country":"  ","country_code":""}"""
        assertEquals("8.8.4.4" to "Unknown", parseIpWhoIsJson(json))
    }

    @Test
    fun parseTopLevelJsonParsers_ignoreNestedKeysAndFakeEscapedFields() {
        val nestedSuccessFalse = """{"success":false,"error":{"success":true,"ip":"1.2.3.4","country_code":"US"}}"""
        assertNull(parseIpWhoIsJson(nestedSuccessFalse))

        val nestedIpOnly = """{"meta":{"ip":"1.2.3.4","country_iso":"DE","country":"Germany"},"ok":true}"""
        assertNull(parseIfConfigJson(nestedIpOnly))
        assertNull(parseIpGeoJson(nestedIpOnly))

        val nestedArrayIp = """{"items":[{"ip":"1.2.3.4","country":"US"}]}"""
        assertNull(parseIpGeoJson(nestedArrayIp))

        val fakeEscaped = """{"message":"\"success\":true,\"ip\":\"1.2.3.4\",\"country_code\":\"US\"","success":false}"""
        assertNull(parseIpWhoIsJson(fakeEscaped))
        assertNull(parseIfConfigJson(fakeEscaped))
        assertNull(parseIpGeoJson(fakeEscaped))

        val nestedBeforeTopLevel = """{"meta":{"ip":"9.9.9.9","country_code":"ZZ"},"success":true,"ip":"8.8.4.4","country_code":"AU"}"""
        assertEquals("8.8.4.4" to "AU", parseIpWhoIsJson(nestedBeforeTopLevel))
        assertEquals("8.8.4.4" to "AU", parseIpGeoJson(nestedBeforeTopLevel))

        val nestedGeoDoesNotLeak = """{"meta":{"country_code":"ZZ","country_iso":"ZZ"},"ip":"8.8.4.4"}"""
        assertEquals("8.8.4.4" to "Unknown", parseIfConfigJson(nestedGeoDoesNotLeak))
        assertEquals("8.8.4.4" to "Unknown", parseIpGeoJson(nestedGeoDoesNotLeak))
    }

    @Test
    fun parseTopLevelJsonParsers_decodeEscapedStringsAndRejectMalformedJson() {
        val escapedCountry = """{"ip":"84.32.190.246","success":true,"country":"C\u00f4te d\u0027Ivoire","note":"a\"b\\c"}"""
        assertEquals("84.32.190.246" to "Côte d'Ivoire", parseIpWhoIsJson(escapedCountry))

        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4""""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4"} trailing"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","bad":trueish}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","ip":{"nested":true}}"""))
        assertNull(parseIpGeoJson("""["1.2.3.4"]"""))
        assertNull(parseIpGeoJson(""))
        assertEquals("1.2.3.4" to "Unknown", parseIpGeoJson("""{"ip":"1.2.3.4","country":""}"""))

        // Invalid unicode/character escapes and unescaped control characters
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","note":"\u+041"}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","note":"\u-001"}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","note":"\u123g"}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","note":"\u12"}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","note":"\x20"}"""))
        assertNull(parseIpGeoJson("{\"ip\":\"1.2\n3.4\"}"))

        // Number validation
        assertEquals("1.2.3.4" to "Unknown", parseIpGeoJson("""{"ip":"1.2.3.4","n":-1.5e-2}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","n":01}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","n":1.}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","n":1e}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","n":1e+}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.2.3.4","n":-}"""))

        // Duplicate-key overwrite semantics for string/boolean/null
        assertEquals("2.2.2.2" to "US", parseIpGeoJson("""{"ip":"1.1.1.1","ip":"2.2.2.2","country":"US"}"""))
        assertNull(parseIpGeoJson("""{"ip":"1.1.1.1","ip":null}"""))
        assertNull(parseIpWhoIsJson("""{"success":true,"success":false,"ip":"1.1.1.1"}"""))

        // Deep nesting must fail gracefully without StackOverflowError
        val deepNested = """{"a":""" + "[".repeat(2000) + "]".repeat(2000) + """}"""
        assertNull(parseIpGeoJson(deepNested))
    }

    @Test
    fun defaultIpGeoEndpoints_usesExpectedOrderAndAcceptHeaders() {
        assertEquals(
            listOf(
                "https://www.cloudflare.com/cdn-cgi/trace",
                "https://ipwho.is/",
                "https://ifconfig.co/json",
                "https://api.ipify.org?format=json"
            ),
            defaultIpGeoEndpoints.map { it.url }
        )
        assertEquals(
            listOf("text/plain", "application/json", "application/json", "application/json"),
            defaultIpGeoEndpoints.map { it.accept }
        )
    }

    @Test
    fun executeIpGeoLookup_fallsBackAcrossDefaultEndpointsInOrderToIpify() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("unavailable"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"success":false,"message":"limit"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"not_ip":"invalid"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ip":"84.32.190.246"}"""))

        val endpoints = defaultIpGeoEndpoints.mapIndexed { index, endpoint ->
            endpoint.copy(url = server.url("/ep-$index").toString())
        }

        val result = executeIpGeoLookup(OkHttpClient(), endpoints)
        assertTrue(result.isSuccess)
        assertEquals("84.32.190.246" to "Unknown", result.getOrNull())

        val requests = (0 until 4).map { server.takeRequest() }
        assertEquals(listOf("/ep-0", "/ep-1", "/ep-2", "/ep-3"), requests.map { it.path })
        assertEquals(
            listOf("text/plain", "application/json", "application/json", "application/json"),
            requests.map { it.getHeader("Accept") }
        )
        assertTrue(requests.all { it.getHeader("User-Agent") == NetworkModule.USER_AGENT })
    }

    @Test
    fun executeIpGeoLookup_returnsFailureWhenAllEndpointsFailOrEmpty() = runBlocking {
        val emptyResult = executeIpGeoLookup(OkHttpClient(), emptyList())
        assertTrue(emptyResult.isFailure)

        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))

        val endpoints = listOf(
            defaultIpGeoEndpoints[0].copy(url = server.url("/ep-0").toString()),
            defaultIpGeoEndpoints[1].copy(url = server.url("/ep-1").toString())
        )
        val failResult = executeIpGeoLookup(OkHttpClient(), endpoints)
        assertTrue(failResult.isFailure)
    }

    @Test
    fun executeIpGeoLookup_stopsAtFirstSuccessfulEndpointAndSetsHeaders() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("fl=1\nip=84.32.190.246\nloc=LT\n"))

        val endpoints = defaultIpGeoEndpoints.mapIndexed { index, endpoint ->
            endpoint.copy(url = server.url("/ep-$index").toString())
        }

        val result = executeIpGeoLookup(OkHttpClient(), endpoints)
        assertEquals("84.32.190.246" to "LT", result.getOrNull())
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("text/plain", request.getHeader("Accept"))
        assertEquals(NetworkModule.USER_AGENT, request.getHeader("User-Agent"))
    }

    @Test
    fun executeIpGeoLookup_cancelsInFlightCallAndSkipsSubsequentEndpoints() = runBlocking {
        server.enqueue(
            MockResponse()
                .setBodyDelay(5, TimeUnit.SECONDS)
                .setResponseCode(200)
                .setBody("fl=1\nip=84.32.190.246\nloc=LT\n")
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ip":"1.2.3.4"}"""))

        val endpoints = listOf(
            defaultIpGeoEndpoints[0].copy(url = server.url("/slow").toString()),
            defaultIpGeoEndpoints[3].copy(url = server.url("/fallback").toString())
        )

        val startNanos = System.nanoTime()
        val job = launch {
            executeIpGeoLookup(OkHttpClient(), endpoints)
        }
        delay(100)
        job.cancel()
        job.join()
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertTrue("Expected fast cancellation (<1500ms), took ${elapsedMs}ms", elapsedMs < 1500)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun executeIpGeoLookup_parsesDefaultEndpointsEndToEnd() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ip":"1.1.1.1","success":true,"country_code":"AU"}"""))

        val endpoints = defaultIpGeoEndpoints.mapIndexed { index, endpoint ->
            endpoint.copy(url = server.url("/ep-$index").toString())
        }
        val result = executeIpGeoLookup(OkHttpClient(), endpoints)
        assertEquals("1.1.1.1" to "AU", result.getOrNull())
        assertEquals(2, server.requestCount)
    }
}

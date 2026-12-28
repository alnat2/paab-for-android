package com.paab.app.data.repository

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paab.app.data.local.PaabDatabase
import com.paab.app.data.local.entity.PodcastEntity
import com.paab.app.data.local.preferences.AppSettings
import com.paab.app.data.local.preferences.FakeAppSettingsStore
import com.paab.app.data.network.ProxyHttpClientFactory
import com.paab.app.playback.PlaybackQueueInvalidator
import com.paab.app.playback.SmartListeningManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class PodcastRepositoryCancellationTest {

    private lateinit var db: PaabDatabase
    private lateinit var server: MockWebServer
    private lateinit var directory: File
    private lateinit var settings: RecordingSettingsStore
    private lateinit var clientFactory: ProxyHttpClientFactory
    private lateinit var repository: PodcastRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        directory = File(context.cacheDir, "repo-cancel-${System.nanoTime()}").apply { mkdirs() }
        db = Room.inMemoryDatabaseBuilder(context, PaabDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer().apply { start() }
        settings = RecordingSettingsStore()
        clientFactory = ProxyHttpClientFactory().apply {
            updateProxy(AppSettings(isProxyEnabled = false))
        }
        val wrappedContext = object : ContextWrapper(context) {
            override fun getFilesDir(): File = directory
        }
        val manager = SmartListeningManager(
            wrappedContext,
            db.playlistDao(),
            db.episodeDao(),
            clientFactory
        )
        repository = PodcastRepository(
            podcastDao = db.podcastDao(),
            episodeDao = db.episodeDao(),
            appSettingsDataStore = settings,
            proxyHttpClientFactory = clientFactory,
            smartListeningManager = manager,
            queueInvalidator = PlaybackQueueInvalidator()
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
        directory.deleteRecursively()
    }

    @Test
    fun addPodcastByFeedUrl_cancelledDuringRetryDelay_propagatesCancellation() = runBlocking {
        val firstAttempt = CountDownLatch(1)
        val requests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                firstAttempt.countDown()
                return MockResponse().setResponseCode(500).setBody("temporary error")
            }
        }

        val outcome = AtomicReference<Any?>()
        val job = launch(Dispatchers.IO) {
            try {
                outcome.set(repository.addPodcastByFeedUrl(server.url("/add.xml").toString()))
            } catch (t: Throwable) {
                outcome.set(t)
            }
        }

        assertTrue("Expected initial feed request", firstAttempt.await(5, TimeUnit.SECONDS))
        delay(100)
        withTimeout(3000) { job.cancelAndJoin() }

        assertCancelledOutcome(outcome.get())
        assertEquals(1, requests.get())
        assertTrue(db.podcastDao().getAllPodcasts().isEmpty())
    }

    @Test
    fun refreshPodcast_cancelledDuringRetryDelay_propagatesCancellation() = runBlocking {
        val initialLastRefreshedAt = 1234L
        val podcastId = db.podcastDao().insert(
            PodcastEntity(
                feedUrl = server.url("/refresh.xml").toString(),
                title = "Refresh target",
                description = "Desc",
                lastRefreshedAt = initialLastRefreshedAt
            )
        )
        val firstAttempt = CountDownLatch(1)
        val requests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                firstAttempt.countDown()
                return MockResponse().setResponseCode(500).setBody("temporary error")
            }
        }

        val outcome = AtomicReference<Any?>()
        val job = launch(Dispatchers.IO) {
            try {
                outcome.set(repository.refreshPodcast(podcastId))
            } catch (t: Throwable) {
                outcome.set(t)
            }
        }

        assertTrue("Expected initial refresh request", firstAttempt.await(5, TimeUnit.SECONDS))
        delay(100)
        withTimeout(3000) { job.cancelAndJoin() }

        assertCancelledOutcome(outcome.get())
        assertEquals(1, requests.get())
        assertEquals(initialLastRefreshedAt, db.podcastDao().getPodcastById(podcastId)?.lastRefreshedAt)
    }

    @Test
    fun importOpml_cancelledInsideFeedFetch_propagatesCancellationAndSkipsNextFeed() = runBlocking {
        val firstAttempt = CountDownLatch(1)
        val feed1Requests = AtomicInteger(0)
        val feed2Requests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl?.encodedPath) {
                    "/feed1.xml" -> {
                        feed1Requests.incrementAndGet()
                        firstAttempt.countDown()
                        MockResponse().setResponseCode(500).setBody("temporary error")
                    }
                    "/feed2.xml" -> {
                        feed2Requests.incrementAndGet()
                        rssResponse("Feed 2", "ep-2")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val opml = opmlFor(
            server.url("/feed1.xml").toString(),
            server.url("/feed2.xml").toString()
        )
        val outcome = AtomicReference<Any?>()
        val job = launch(Dispatchers.IO) {
            try {
                outcome.set(repository.importOpml(opml.byteInputStream(Charsets.UTF_8)))
            } catch (t: Throwable) {
                outcome.set(t)
            }
        }

        assertTrue("Expected first feed request", firstAttempt.await(5, TimeUnit.SECONDS))
        delay(100)
        withTimeout(3000) { job.cancelAndJoin() }

        assertCancelledOutcome(outcome.get())
        assertEquals(1, feed1Requests.get())
        assertEquals(0, feed2Requests.get())
    }

    @Test
    fun importOpml_cancelledDuringInterFeedDelay_propagatesCancellationAndSkipsNextFeed() = runBlocking {
        // Widen the inter-feed delay for deterministic cancellation timing under emulator/CI load.
        repository.opmlInterFeedDelayMs = 2_000L
        val feed2Requests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl?.encodedPath) {
                    "/feed1.xml" -> rssResponse("Feed 1", "ep-1")
                    "/feed2.xml" -> {
                        feed2Requests.incrementAndGet()
                        rssResponse("Feed 2", "ep-2")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val opml = opmlFor(
            server.url("/feed1.xml").toString(),
            server.url("/feed2.xml").toString()
        )
        val outcome = AtomicReference<Any?>()
        val job = launch(Dispatchers.IO) {
            try {
                outcome.set(repository.importOpml(opml.byteInputStream(Charsets.UTF_8)))
            } catch (t: Throwable) {
                outcome.set(t)
            }
        }

        withTimeout(5000) {
            db.episodeDao().getAllEpisodesWithPodcastFlow().first { it.isNotEmpty() }
        }
        // Must cancel promptly before the 2000ms inter-feed delay expires.
        withTimeout(1500) { job.cancelAndJoin() }

        assertCancelledOutcome(outcome.get())
        assertEquals(0, feed2Requests.get())
        assertEquals(1, db.podcastDao().getAllPodcasts().size)
    }

    @Test
    fun refreshAllPodcasts_cancelledBeforeRecoveryRetry_propagatesCancellationWithoutTimestampWrite() = runBlocking {
        db.podcastDao().insert(
            PodcastEntity(feedUrl = server.url("/p1.xml").toString(), title = "P1", description = "")
        )
        db.podcastDao().insert(
            PodcastEntity(feedUrl = server.url("/p2.xml").toString(), title = "P2", description = "")
        )
        val p1Requested = CountDownLatch(1)
        val p2FirstAttempt = CountDownLatch(1)
        val p2Attempts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl?.encodedPath) {
                    "/p1.xml" -> {
                        p1Requested.countDown()
                        rssResponse("P1 updated", "p1-ep")
                    }
                    "/p2.xml" -> {
                        if (p2Attempts.incrementAndGet() == 1) {
                            p2FirstAttempt.countDown()
                            MockResponse().setResponseCode(500).setBody("temporary error")
                        } else {
                            // Succeeds on retry so without cancellation refreshAllPodcasts writes lastRefreshTime.
                            rssResponse("P2 recovered", "p2-ep")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val outcome = AtomicReference<Any?>()
        val job = launch(Dispatchers.IO) {
            try {
                outcome.set(repository.refreshAllPodcasts())
            } catch (t: Throwable) {
                outcome.set(t)
            }
        }

        assertTrue("Expected /p1.xml request", p1Requested.await(5, TimeUnit.SECONDS))
        assertTrue("Expected /p2.xml initial 500 request", p2FirstAttempt.await(5, TimeUnit.SECONDS))
        delay(100)
        withTimeout(3000) { job.cancelAndJoin() }

        assertCancelledOutcome(outcome.get())
        assertEquals(1, p2Attempts.get())
        assertTrue(settings.lastRefreshWrites.isEmpty())
    }

    @Test
    fun refreshAllPodcasts_sameTransient500Then200WithoutCancellation_writesTimestampOnce() = runBlocking {
        db.podcastDao().insert(
            PodcastEntity(feedUrl = server.url("/p1.xml").toString(), title = "P1", description = "")
        )
        db.podcastDao().insert(
            PodcastEntity(feedUrl = server.url("/p2.xml").toString(), title = "P2", description = "")
        )
        val p2Attempts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl?.encodedPath) {
                    "/p1.xml" -> rssResponse("P1 updated", "p1-ep")
                    "/p2.xml" -> {
                        if (p2Attempts.incrementAndGet() == 1) {
                            MockResponse().setResponseCode(500).setBody("temporary error")
                        } else {
                            rssResponse("P2 recovered", "p2-ep")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = repository.refreshAllPodcasts()

        assertTrue("Expected refreshAllPodcasts to succeed on retry, got $result", result.isSuccess)
        assertEquals(2, p2Attempts.get())
        assertEquals(1, settings.lastRefreshWrites.size)
    }

    @Test
    fun refreshPodcast_cancelledDuringSlowBodyRead_cancelsCallPromptlyWithoutRetry() = runBlocking {
        val podcastId = db.podcastDao().insert(
            PodcastEntity(
                feedUrl = server.url("/slow-body.xml").toString(),
                title = "Slow body feed",
                description = "Desc",
                lastRefreshedAt = 9012L
            )
        )
        val slowBody = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<rss version=\"2.0\"><channel><title>Slow</title>" +
            "<!-- " + "x".repeat(4096) + " -->" +
            "<item><guid>slow-ep</guid><title>Ep</title>" +
            "<enclosure url=\"https://audio.example/slow.mp3\" type=\"audio/mpeg\" />" +
            "</item></channel></rss>"
        val requestStarted = CountDownLatch(1)
        val requests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                requestStarted.countDown()
                // Headers arrive immediately; body trickles slowly so RssFeedParser.parse blocks
                // on OkHttp's Dispatcher thread until call.cancel() aborts the socket stream.
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/rss+xml")
                    .setBody(slowBody)
                    .throttleBody(16, 400, TimeUnit.MILLISECONDS)
            }
        }

        val outcome = AtomicReference<Any?>()
        val job = launch(Dispatchers.IO) {
            try {
                outcome.set(repository.refreshPodcast(podcastId))
            } catch (t: Throwable) {
                outcome.set(t)
            }
        }

        try {
            assertTrue("Expected slow-body HTTP request to start", requestStarted.await(5, TimeUnit.SECONDS))
            // Allow 200 OK headers to arrive so onResponse/RssFeedParser.parse is actively reading body bytes.
            delay(250)
            val dispatcher = clientFactory.createClient().dispatcher
            assertEquals(
                "Expected body-reading OkHttp call to still be active before cancellation",
                1,
                dispatcher.runningCallsCount()
            )

            withTimeout(3000) { job.cancelAndJoin() }

            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (dispatcher.runningCallsCount() > 0 && System.nanoTime() < deadlineNs) {
                delay(20)
            }
            assertEquals(
                "Expected slow-body OkHttp call to abort promptly after cancellation",
                0,
                dispatcher.runningCallsCount()
            )
            assertCancelledOutcome(outcome.get())
            assertEquals(1, requests.get())
            assertEquals(9012L, db.podcastDao().getPodcastById(podcastId)?.lastRefreshedAt)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun refreshPodcast_cancelledDuringInFlightHttpRequest_cancelsCallPromptlyWithoutRetry() = runBlocking {
        val podcastId = db.podcastDao().insert(
            PodcastEntity(
                feedUrl = server.url("/stalled.xml").toString(),
                title = "Stalled feed",
                description = "Desc",
                lastRefreshedAt = 5678L
            )
        )
        val requestStarted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val requests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                requestStarted.countDown()
                releaseServer.await(15, TimeUnit.SECONDS)
                return rssResponse("Stalled feed updated", "stalled-ep")
            }
        }

        val outcome = AtomicReference<Any?>()
        val job = launch(Dispatchers.IO) {
            try {
                outcome.set(repository.refreshPodcast(podcastId))
            } catch (t: Throwable) {
                outcome.set(t)
            }
        }

        try {
            assertTrue("Expected stalled HTTP request to start", requestStarted.await(5, TimeUnit.SECONDS))
            withTimeout(3000) { job.cancelAndJoin() }

            // Verify OkHttp Call itself was cancelled while the server is still stalled
            // (not left orphaned until the 25s callTimeout expires).
            val dispatcher = clientFactory.createClient().dispatcher
            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (dispatcher.runningCallsCount() > 0 && System.nanoTime() < deadlineNs) {
                delay(20)
            }
            assertEquals(
                "Expected OkHttp call to be cancelled promptly",
                0,
                dispatcher.runningCallsCount()
            )
            assertCancelledOutcome(outcome.get())
            assertEquals(1, requests.get())
            assertEquals(5678L, db.podcastDao().getPodcastById(podcastId)?.lastRefreshedAt)
        } finally {
            releaseServer.countDown()
        }
    }

    @Test
    fun refreshPodcast_transient500Then200_retriesAndUpdatesPodcast() = runBlocking {
        val podcastId = db.podcastDao().insert(
            PodcastEntity(
                feedUrl = server.url("/flaky.xml").toString(),
                title = "Old title",
                description = "Desc"
            )
        )
        val requests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (requests.incrementAndGet() == 1) {
                    MockResponse().setResponseCode(500).setBody("temporary error")
                } else {
                    rssResponse("Recovered title", "recovered-ep")
                }
            }
        }

        val result = repository.refreshPodcast(podcastId)

        assertTrue("Expected retry to succeed, got $result", result.isSuccess)
        assertEquals(2, requests.get())
        assertEquals("Recovered title", db.podcastDao().getPodcastById(podcastId)?.title)
        assertTrue(
            db.episodeDao().getEpisodesByPodcastId(podcastId).any { it.guid == "recovered-ep" }
        )
    }

    private fun assertCancelledOutcome(outcome: Any?) {
        assertTrue("Expected CancellationException, got $outcome", outcome is CancellationException)
    }

    private fun opmlFor(vararg urls: String): String {
        val outlines = urls.mapIndexed { index, url ->
            """    <outline text="Feed ${index + 1}" title="Feed ${index + 1}" type="rss" xmlUrl="$url" />"""
        }.joinToString("\n")
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<opml version=\"2.0\">\n" +
            "  <head><title>Feeds</title></head>\n" +
            "  <body>\n" +
            outlines + "\n" +
            "  </body>\n" +
            "</opml>"
    }

    private fun rssResponse(title: String, guid: String) = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/rss+xml")
        .setBody(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>$title</title>
                <description>$title description</description>
                <item>
                  <guid>$guid</guid>
                  <title>$title episode</title>
                  <enclosure url="https://audio.example/$guid.mp3" type="audio/mpeg" />
                </item>
              </channel>
            </rss>
            """.trimIndent()
        )

    private class RecordingSettingsStore : FakeAppSettingsStore(AppSettings()) {
        val lastRefreshWrites: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override suspend fun setLastRefreshTime(formatted: String) {
            lastRefreshWrites += formatted
            stateFlow.value = stateFlow.value.copy(lastRefreshTimeFormatted = formatted)
        }
    }
}

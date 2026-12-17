package com.paab.app.ui.components

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paab.app.data.local.PaabDatabase
import com.paab.app.data.local.preferences.FakeAppSettingsStore
import com.paab.app.data.network.ProxyHttpClientFactory
import com.paab.app.data.network.resolver.AudioLinkResolver
import com.paab.app.data.network.resolver.ResolvedAudioMetadata
import com.paab.app.data.repository.PodcastRepository
import com.paab.app.data.repository.SingleTrackRepository
import com.paab.app.playback.PlaybackQueueInvalidator
import com.paab.app.playback.SmartListeningManager
import com.paab.app.ui.theme.PaabTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class PaabStatusBannerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: PaabDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, PaabDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun errorBannerWithoutActionDisplaysDismissAndClosesOnClick() {
        var visible by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            PaabTheme {
                if (visible) {
                    PaabStatusBanner(
                        message = "Imported 8 podcasts (1 skipped)",
                        type = StatusBannerType.Error,
                        actionLabel = null,
                        onAction = null,
                        onDismiss = {
                            dismissCount += 1
                            visible = false
                        }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Imported 8 podcasts (1 skipped)").assertIsDisplayed()
        composeRule.onNodeWithText("Details").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Dismiss")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithText("Imported 8 podcasts (1 skipped)").assertDoesNotExist()
    }

    @Test
    fun opmlPartialFailureShowsDismissibleBannerWithoutDetailsAndReopeningAddShowsForm() {
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            val rssXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>Valid Local Podcast</title>
                    <description>Test feed</description>
                    <item>
                      <title>Episode 1</title>
                      <guid>ep-1</guid>
                      <enclosure url="https://example.com/ep1.mp3" type="audio/mpeg" />
                    </item>
                  </channel>
                </rss>
            """.trimIndent()
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val responseBytes = if (requestLine.contains("/good.xml")) {
                            val body = rssXml.toByteArray(StandardCharsets.UTF_8)
                            ("HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/rss+xml\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "Connection: close\r\n\r\n").toByteArray(StandardCharsets.UTF_8) + body
                        } else {
                            ("HTTP/1.1 404 Not Found\r\n" +
                                "Content-Length: 0\r\n" +
                                "Connection: close\r\n\r\n").toByteArray(StandardCharsets.UTF_8)
                        }
                        socket.getOutputStream().write(responseBytes)
                        socket.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                    if (server.isClosed) break
                }
            }
        }

        val opmlFile = File(context.cacheDir, "test_partial_import.opml")
        opmlFile.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="2.0">
              <body>
                <outline text="Good" title="Good" xmlUrl="http://127.0.0.1:${server.localPort}/good.xml" />
                <outline text="Broken" title="Broken" xmlUrl="http://127.0.0.1:${server.localPort}/missing.xml" />
              </body>
            </opml>
            """.trimIndent()
        )

        try {
            val proxyHttpClientFactory = ProxyHttpClientFactory()
            val fakeSettingsStore = FakeAppSettingsStore()
            val queueInvalidator = PlaybackQueueInvalidator()
            val smartListeningManager = SmartListeningManager(
                context = context,
                playlistDao = database.playlistDao(),
                episodeDao = database.episodeDao(),
                proxyHttpClientFactory = proxyHttpClientFactory
            )
            val podcastRepository = PodcastRepository(
                podcastDao = database.podcastDao(),
                episodeDao = database.episodeDao(),
                appSettingsDataStore = fakeSettingsStore,
                proxyHttpClientFactory = proxyHttpClientFactory,
                smartListeningManager = smartListeningManager,
                queueInvalidator = queueInvalidator
            )
            val singleTrackRepository = SingleTrackRepository(
                podcastDao = database.podcastDao(),
                episodeDao = database.episodeDao(),
                playlistDao = database.playlistDao(),
                appSettingsDataStore = fakeSettingsStore,
                queueInvalidator = queueInvalidator,
                audioLinkResolver = object : AudioLinkResolver {
                    override suspend fun resolve(rawUrl: String): Result<ResolvedAudioMetadata> =
                        Result.success(ResolvedAudioMetadata(rawUrl, "Track"))
                }
            )
            val viewModel = AddPodcastViewModel(
                context = context,
                podcastRepository = podcastRepository,
                singleTrackRepository = singleTrackRepository,
                savedStateHandle = SavedStateHandle()
            )

            var showModal by mutableStateOf(false)

            composeRule.setContent {
                val state by viewModel.state.collectAsStateWithLifecycle()
                val bannerState by viewModel.bannerState.collectAsStateWithLifecycle()
                PaabTheme {
                    bannerState?.let { banner ->
                        PaabStatusBanner(
                            message = banner.message,
                            type = banner.type,
                            actionLabel = banner.actionLabel,
                            onAction = null,
                            onDismiss = { viewModel.dismissBanner() }
                        )
                    }
                    if (showModal) {
                        AddPodcastModal(
                            onDismiss = {
                                viewModel.reset()
                                showModal = false
                            },
                            onAddUrl = {},
                            onImportOpml = {},
                            initialMode = state.mode,
                            isSubmitting = state.isSubmitting,
                            errorMessage = state.errorMessage,
                            importResult = state.importResult,
                            controlledMode = state.mode,
                            controlledUrl = state.rssUrl,
                            onModeChange = viewModel::setMode,
                            onUrlChange = viewModel::setRssUrl
                        )
                    }
                }
            }

            composeRule.runOnIdle {
                viewModel.importOpml(Uri.fromFile(opmlFile)) {}
            }

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                viewModel.bannerState.value?.type == StatusBannerType.Error
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Imported 1 podcasts (1 skipped)").assertIsDisplayed()
            composeRule.onNodeWithText("Details").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Dismiss")
                .assertIsDisplayed()
                .performClick()

            composeRule.waitForIdle()
            assertNull(viewModel.bannerState.value)
            composeRule.onNodeWithText("Imported 1 podcasts (1 skipped)").assertDoesNotExist()

            // Reopening Add Podcast shows the form instead of "Import completed".
            composeRule.runOnIdle {
                viewModel.begin(AddPodcastMode.RssFeedUrl)
                showModal = true
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Paste RSS feed URL").assertIsDisplayed()
            composeRule.onNodeWithText("Import completed").assertDoesNotExist()
            assertEquals(1, database.podcastDao().getAllPodcasts().size)
        } finally {
            opmlFile.delete()
            server.close()
            serverThread.join(1_000L)
        }
    }
}

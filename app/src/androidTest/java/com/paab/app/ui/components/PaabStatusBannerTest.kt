package com.paab.app.ui.components

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paab.app.data.local.PaabDatabase
import com.paab.app.data.local.entity.PodcastEntity
import com.paab.app.data.local.preferences.FakeAppSettingsStore
import com.paab.app.data.network.ProxyHttpClientFactory
import com.paab.app.data.network.resolver.AudioLinkResolver
import com.paab.app.data.network.resolver.ResolvedAudioMetadata
import com.paab.app.data.repository.PodcastRepository
import com.paab.app.data.repository.SingleTrackRepository
import com.paab.app.playback.PlaybackQueueInvalidator
import com.paab.app.playback.SmartListeningManager
import com.paab.app.ui.navigation.AddPodcastBannerHost
import com.paab.app.ui.navigation.AddPodcastDialogContent
import com.paab.app.ui.navigation.Screen
import com.paab.app.ui.navigation.handleOpmlPicked
import com.paab.app.ui.navigation.openAddPodcastModal
import com.paab.app.ui.theme.PaabTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

    private fun createViewModel(): AddPodcastViewModel {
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
        return AddPodcastViewModel(
            context = context,
            podcastRepository = podcastRepository,
            singleTrackRepository = singleTrackRepository,
            savedStateHandle = SavedStateHandle()
        )
    }

    @Test
    fun errorBannerWithoutActionDisplaysDismissAndClosesOnClick() {
        var visible by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            PaabTheme {
                if (visible) {
                    PaabStatusBanner(
                        message = "Imported 8 podcasts, 1 failed",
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

        composeRule.onNodeWithText("Imported 8 podcasts, 1 failed").assertIsDisplayed()
        composeRule.onNodeWithText("Details").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Dismiss")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithText("Imported 8 podcasts, 1 failed").assertDoesNotExist()
    }

    @Test
    fun errorBannerWithActionAndDismissDisplaysBothAndInvokesSeparately() {
        var actionCalls = 0
        var dismissCalls = 0

        composeRule.setContent {
            PaabTheme {
                PaabStatusBanner(
                    message = "Failed to refresh 1 podcast(s):\nUWP: connection closed",
                    type = StatusBannerType.Error,
                    actionLabel = "Try again",
                    onAction = { actionCalls += 1 },
                    onDismiss = { dismissCalls += 1 }
                )
            }
        }

        composeRule.onNodeWithText("Failed to refresh 1 podcast(s):\nUWP: connection closed").assertIsDisplayed()
        composeRule.onNodeWithText("Try again")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        composeRule.onNodeWithContentDescription("Dismiss")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()

        composeRule.runOnIdle {
            assertEquals(1, actionCalls)
            assertEquals(1, dismissCalls)
        }
    }

    @Test
    fun unsubscribeUndoBannerDisplaysUndoAndDismissAndInvokesSeparately() {
        var undoCalls = 0
        var dismissCalls = 0

        composeRule.setContent {
            PaabTheme {
                UnsubscribeUndoBanner(
                    podcastTitle = "The Watch",
                    secondsRemaining = 15,
                    onUndo = { undoCalls += 1 },
                    onDismiss = { dismissCalls += 1 }
                )
            }
        }

        composeRule.onNodeWithText("The Watch podcast will be unsubscribed in 15 sec").assertIsDisplayed()
        composeRule.onNodeWithText("Undo")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        composeRule.onNodeWithContentDescription("Dismiss")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()

        composeRule.runOnIdle {
            assertEquals(1, undoCalls)
            assertEquals(1, dismissCalls)
        }
    }

    @Test
    fun unsubscribeUndoBannerAddsLeadingTheWhenMissing() {
        composeRule.setContent {
            PaabTheme {
                UnsubscribeUndoBanner(
                    podcastTitle = "Decoder Ring",
                    secondsRemaining = 10,
                    onUndo = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("The Decoder Ring podcast will be unsubscribed in 10 sec").assertIsDisplayed()
    }

    @Test
    fun loadingBannerCannotBeDismissedEvenWhenOnDismissProvided() {
        var dismissCalls = 0
        var actionCalls = 0
        composeRule.setContent {
            PaabTheme {
                PaabStatusBanner(
                    message = "Adding shared audio…",
                    type = StatusBannerType.Loading,
                    actionLabel = "Try again",
                    onAction = { actionCalls += 1 },
                    onDismiss = { dismissCalls += 1 }
                )
            }
        }

        composeRule.onNodeWithText("Adding shared audio…").assertIsDisplayed()
        composeRule.onNodeWithText("Try again").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Dismiss").assertDoesNotExist()
        assertEquals(0, actionCalls)
        assertEquals(0, dismissCalls)
    }

    @Test
    fun loadingBannerInProductionHostCannotBeDismissed() {
        var dismissCalls = 0
        composeRule.setContent {
            PaabTheme {
                AddPodcastBannerHost(
                    bannerState = AddPodcastBannerUiState(
                        message = "Importing OPML podcasts...",
                        type = StatusBannerType.Loading
                    ),
                    onRetryLastAction = {},
                    onDismiss = { dismissCalls += 1 }
                )
            }
        }

        composeRule.onNodeWithText("Importing OPML podcasts...").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss").assertDoesNotExist()
        assertEquals(0, dismissCalls)
    }

    @Test
    fun opmlPartialFailureThroughNavigationHostShowsDismissibleBannerWithoutDetailsAndReopeningAddShowsForm() {
        val goodFeedRequested = CountDownLatch(1)
        val allowServerResponse = CountDownLatch(1)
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
                        if (requestLine.contains("/good.xml")) {
                            goodFeedRequested.countDown()
                            allowServerResponse.await(5, TimeUnit.SECONDS)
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
            val viewModel = createViewModel()
            lateinit var navController: NavHostController
            var refreshCount by mutableIntStateOf(0)

            composeRule.setContent {
                navController = rememberNavController()
                val addPodcastState by viewModel.state.collectAsStateWithLifecycle()
                val bannerState by viewModel.bannerState.collectAsStateWithLifecycle()
                PaabTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NavHost(
                            navController = navController,
                            startDestination = Screen.Home.route
                        ) {
                            composable(Screen.Home.route) {
                                Text("Home")
                            }
                            dialog(
                                route = Screen.AddPodcast.route,
                                dialogProperties = DialogProperties(usePlatformDefaultWidth = false)
                            ) {
                                AddPodcastDialogContent(
                                    addPodcastState = addPodcastState,
                                    addPodcastViewModel = viewModel,
                                    onDismiss = {
                                        viewModel.reset()
                                        navController.popBackStack()
                                    },
                                    onSubmitValidRss = {},
                                    onSubmitValidAudio = {},
                                    onLaunchOpmlPicker = {}
                                )
                            }
                        }
                        AddPodcastBannerHost(
                            bannerState = bannerState,
                            onRetryLastAction = {
                                viewModel.retryLastAction(
                                    onOpmlSuccess = { refreshCount += 1 }
                                )
                            },
                            onDismiss = { viewModel.dismissBanner() },
                            modifier = Modifier.align(Alignment.TopCenter)
                        )
                    }
                }
            }

            // 1. Open Add Podcast modal in OPML mode.
            composeRule.runOnIdle {
                openAddPodcastModal(navController, viewModel, AddPodcastMode.ImportOpmlFile)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Browse files").assertIsDisplayed()

            // 2. Simulate Android picker callback -> modal closes immediately and loading banner cannot be dismissed.
            composeRule.runOnIdle {
                handleOpmlPicked(
                    uri = Uri.fromFile(opmlFile),
                    navController = navController,
                    addPodcastViewModel = viewModel,
                    onSuccess = { refreshCount += 1 }
                )
            }
            assertTrue(goodFeedRequested.await(5, TimeUnit.SECONDS))
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Browse files").assertDoesNotExist()
            composeRule.onNodeWithText("Importing OPML podcasts...").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Dismiss").assertDoesNotExist()

            // Reopening Add Podcast while loading keeps Loading banner visible above disabled state.
            composeRule.runOnIdle {
                openAddPodcastModal(navController, viewModel, AddPodcastMode.RssFeedUrl)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Please wait...").assertIsDisplayed()
            composeRule.onNodeWithText("Importing OPML podcasts...").assertIsDisplayed()
            composeRule.runOnIdle {
                navController.popBackStack()
            }

            // 3. Complete import with 1 valid + 1 404 feed.
            allowServerResponse.countDown()
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                viewModel.bannerState.value?.type == StatusBannerType.Error
            }
            composeRule.waitForIdle()

            assertEquals(1, refreshCount)
            composeRule.onNodeWithText("Imported 1 podcast, 1 failed").assertIsDisplayed()
            composeRule.onNodeWithText("Details").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Dismiss")
                .assertIsDisplayed()
                .performClick()

            composeRule.waitForIdle()
            assertNull(viewModel.bannerState.value)
            composeRule.onNodeWithText("Imported 1 podcast, 1 failed").assertDoesNotExist()

            // 4. Reopening Add Podcast even without begin() renders the form, never "Import completed".
            composeRule.runOnIdle {
                navController.navigate(Screen.AddPodcast.route)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Paste RSS feed URL").assertIsDisplayed()
            composeRule.onNodeWithText("Import completed").assertDoesNotExist()
            assertEquals(1, database.podcastDao().getAllPodcasts().size)
        } finally {
            allowServerResponse.countDown()
            opmlFile.delete()
            server.close()
            serverThread.join(1_000L)
        }
    }

    @Test
    fun opmlReadFailureShowsTryAgainAndRetryThroughNavigationHostSucceeds() {
        val server = ServerSocket(0)
        val allowResponse = CountDownLatch(1)
        val feedRequested = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            val rssXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>Retried Podcast</title>
                    <description>Test feed</description>
                    <item>
                      <title>Episode 1</title>
                      <guid>ep-retry</guid>
                      <enclosure url="https://example.com/retry.mp3" type="audio/mpeg" />
                    </item>
                  </channel>
                </rss>
            """.trimIndent()
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        feedRequested.countDown()
                        allowResponse.await(5, TimeUnit.SECONDS)
                        val body = rssXml.toByteArray(StandardCharsets.UTF_8)
                        val responseBytes = ("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/rss+xml\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(StandardCharsets.UTF_8) + body
                        socket.getOutputStream().write(responseBytes)
                        socket.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                    if (server.isClosed) break
                }
            }
        }

        val opmlFile = File(context.cacheDir, "test_retry_import.opml")
        opmlFile.delete()

        try {
            val viewModel = createViewModel()
            lateinit var navController: NavHostController
            var refreshCount by mutableIntStateOf(0)

            composeRule.setContent {
                navController = rememberNavController()
                val addPodcastState by viewModel.state.collectAsStateWithLifecycle()
                val bannerState by viewModel.bannerState.collectAsStateWithLifecycle()
                PaabTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NavHost(
                            navController = navController,
                            startDestination = Screen.Home.route
                        ) {
                            composable(Screen.Home.route) {
                                Text("Home")
                            }
                            dialog(
                                route = Screen.AddPodcast.route,
                                dialogProperties = DialogProperties(usePlatformDefaultWidth = false)
                            ) {
                                AddPodcastDialogContent(
                                    addPodcastState = addPodcastState,
                                    addPodcastViewModel = viewModel,
                                    onDismiss = {
                                        viewModel.reset()
                                        navController.popBackStack()
                                    },
                                    onSubmitValidRss = {},
                                    onSubmitValidAudio = {},
                                    onLaunchOpmlPicker = {}
                                )
                            }
                        }
                        AddPodcastBannerHost(
                            bannerState = bannerState,
                            onRetryLastAction = {
                                viewModel.retryLastAction(
                                    onOpmlSuccess = { refreshCount += 1 }
                                )
                            },
                            onDismiss = { viewModel.dismissBanner() },
                            modifier = Modifier.align(Alignment.TopCenter)
                        )
                    }
                }
            }

            composeRule.runOnIdle {
                openAddPodcastModal(navController, viewModel, AddPodcastMode.ImportOpmlFile)
                handleOpmlPicked(
                    uri = Uri.fromFile(opmlFile),
                    navController = navController,
                    addPodcastViewModel = viewModel,
                    onSuccess = { refreshCount += 1 }
                )
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                viewModel.bannerState.value?.type == StatusBannerType.Error
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Try again").assertIsDisplayed()

            // Create valid OPML file and tap "Try again" in production banner host.
            opmlFile.writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <opml version="2.0">
                  <body>
                    <outline text="Retried" title="Retried" xmlUrl="http://127.0.0.1:${server.localPort}/retry.xml" />
                  </body>
                </opml>
                """.trimIndent()
            )
            composeRule.onNodeWithText("Try again").performClick()

            assertTrue(feedRequested.await(5, TimeUnit.SECONDS))
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Importing OPML podcasts...").assertIsDisplayed()

            allowResponse.countDown()
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                viewModel.bannerState.value?.type == StatusBannerType.Info
            }
            composeRule.waitForIdle()
            assertEquals(1, refreshCount)
            composeRule.onNodeWithText("Imported 1 podcast").assertIsDisplayed()
            assertEquals(1, database.podcastDao().getAllPodcasts().size)
        } finally {
            allowResponse.countDown()
            opmlFile.delete()
            server.close()
            serverThread.join(1_000L)
        }
    }

    @Test
    fun opmlDuplicatesOnlyShowsInfoBannerWithAlreadyAddedAndDoesNotDuplicate() {
        val existingUrl = "http://127.0.0.1:9/existing.xml"
        database.podcastDao().insert(
            PodcastEntity(
                feedUrl = existingUrl,
                title = "Existing Podcast",
                description = "Desc",
                author = "Author",
                artworkUrl = "",
                link = "",
                lastBuildDate = "",
                lastRefreshedAt = 0L
            )
        )

        val opmlFile = File(context.cacheDir, "test_duplicates_only.opml")
        opmlFile.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="2.0">
              <body>
                <outline text="Existing" title="Existing" xmlUrl="$existingUrl" />
              </body>
            </opml>
            """.trimIndent()
        )

        try {
            val viewModel = createViewModel()
            lateinit var navController: NavHostController
            composeRule.setContent {
                navController = rememberNavController()
                val addPodcastState by viewModel.state.collectAsStateWithLifecycle()
                val bannerState by viewModel.bannerState.collectAsStateWithLifecycle()
                PaabTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NavHost(
                            navController = navController,
                            startDestination = Screen.Home.route
                        ) {
                            composable(Screen.Home.route) { Text("Home") }
                            dialog(
                                route = Screen.AddPodcast.route,
                                dialogProperties = DialogProperties(usePlatformDefaultWidth = false)
                            ) {
                                AddPodcastDialogContent(
                                    addPodcastState = addPodcastState,
                                    addPodcastViewModel = viewModel,
                                    onDismiss = {
                                        viewModel.reset()
                                        navController.popBackStack()
                                    },
                                    onSubmitValidRss = {},
                                    onSubmitValidAudio = {},
                                    onLaunchOpmlPicker = {}
                                )
                            }
                        }
                        AddPodcastBannerHost(
                            bannerState = bannerState,
                            onRetryLastAction = {},
                            onDismiss = { viewModel.dismissBanner() },
                            modifier = Modifier.align(Alignment.TopCenter)
                        )
                    }
                }
            }

            composeRule.runOnIdle {
                openAddPodcastModal(navController, viewModel, AddPodcastMode.ImportOpmlFile)
                handleOpmlPicked(
                    uri = Uri.fromFile(opmlFile),
                    navController = navController,
                    addPodcastViewModel = viewModel,
                    onSuccess = {}
                )
            }

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                viewModel.bannerState.value?.type == StatusBannerType.Info
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("No podcasts imported (1 already added)").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Dismiss")
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            assertNull(viewModel.bannerState.value)
            assertEquals(1, database.podcastDao().getAllPodcasts().size)
        } finally {
            opmlFile.delete()
        }
    }

    @Test
    fun opmlMixedImportedDuplicateAndFailureShowsErrorBannerWithSeparateCountsAt320dp() {
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            val rssXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>New Podcast</title>
                    <description>Test feed</description>
                    <item>
                      <title>Episode 1</title>
                      <guid>ep-new</guid>
                      <enclosure url="https://example.com/new.mp3" type="audio/mpeg" />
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

        val existingUrl = "http://127.0.0.1:${server.localPort}/existing.xml"
        database.podcastDao().insert(
            PodcastEntity(
                feedUrl = existingUrl,
                title = "Existing Podcast",
                description = "Desc",
                author = "Author",
                artworkUrl = "",
                link = "",
                lastBuildDate = "",
                lastRefreshedAt = 0L
            )
        )

        val opmlFile = File(context.cacheDir, "test_mixed_import.opml")
        opmlFile.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="2.0">
              <body>
                <outline text="Existing" title="Existing" xmlUrl="$existingUrl" />
                <outline text="Good" title="Good" xmlUrl="http://127.0.0.1:${server.localPort}/good.xml" />
                <outline text="Broken" title="Broken" xmlUrl="http://127.0.0.1:${server.localPort}/missing.xml" />
              </body>
            </opml>
            """.trimIndent()
        )

        try {
            val viewModel = createViewModel()
            lateinit var navController: NavHostController
            composeRule.setContent {
                navController = rememberNavController()
                val addPodcastState by viewModel.state.collectAsStateWithLifecycle()
                val bannerState by viewModel.bannerState.collectAsStateWithLifecycle()
                PaabTheme {
                    Box(modifier = Modifier.width(320.dp).fillMaxSize()) {
                        NavHost(
                            navController = navController,
                            startDestination = Screen.Home.route
                        ) {
                            composable(Screen.Home.route) { Text("Home") }
                            dialog(
                                route = Screen.AddPodcast.route,
                                dialogProperties = DialogProperties(usePlatformDefaultWidth = false)
                            ) {
                                AddPodcastDialogContent(
                                    addPodcastState = addPodcastState,
                                    addPodcastViewModel = viewModel,
                                    onDismiss = {
                                        viewModel.reset()
                                        navController.popBackStack()
                                    },
                                    onSubmitValidRss = {},
                                    onSubmitValidAudio = {},
                                    onLaunchOpmlPicker = {}
                                )
                            }
                        }
                        AddPodcastBannerHost(
                            bannerState = bannerState,
                            onRetryLastAction = {},
                            onDismiss = { viewModel.dismissBanner() },
                            modifier = Modifier.align(Alignment.TopCenter)
                        )
                    }
                }
            }

            composeRule.runOnIdle {
                openAddPodcastModal(navController, viewModel, AddPodcastMode.ImportOpmlFile)
                handleOpmlPicked(
                    uri = Uri.fromFile(opmlFile),
                    navController = navController,
                    addPodcastViewModel = viewModel,
                    onSuccess = {}
                )
            }

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                viewModel.bannerState.value?.type == StatusBannerType.Error
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Imported 1 podcast, 1 failed (1 already added)").assertIsDisplayed()
            composeRule.onNodeWithText("Details").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Dismiss")
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            assertNull(viewModel.bannerState.value)
            assertEquals(2, database.podcastDao().getAllPodcasts().size)
        } finally {
            opmlFile.delete()
            server.close()
            serverThread.join(1_000L)
        }
    }
}

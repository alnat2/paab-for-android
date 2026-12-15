package com.paab.app.playback

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paab.app.MainActivity
import com.paab.app.PaabApplication
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.entity.EpisodeEntity
import com.paab.app.data.local.entity.PodcastEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class AudiobookPlaybackE2ETest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private var app: PaabApplication? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var controller: MediaController? = null
    private val tempAudioFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<PaabApplication>()
        app = application
        stopPlaybackServiceAndWait(application)
        runBlocking {
            application.database.clearAllTables()
            application.appSettingsDataStore.setActiveQueueItemId(null)
            application.appSettingsDataStore.setMiniPlayerEnabled(true)
            application.appSettingsDataStore.setAudiobooksFolderUri(null)
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null

        controller?.let { activeController ->
            runOnMain {
                activeController.stop()
                activeController.clearMediaItems()
                activeController.release()
            }
        }
        controller = null

        app?.let { application ->
            stopPlaybackServiceAndWait(application)
            runBlocking {
                application.database.clearAllTables()
                application.appSettingsDataStore.setActiveQueueItemId(null)
            }
        }
        tempAudioFiles.forEach { it.delete() }
        tempAudioFiles.clear()
    }

    @Test
    fun coldStartWithStalePodcastActiveEpisodeId_playsAudiobookFromHomePlayButton() {
        val (bookId, track1Id, _) = seedAudiobookInPlaylist(staleActiveEpisodeId = 999_999L)

        scenario = ActivityScenario.launch(MainActivity::class.java)
        val activeController = connectMediaController()

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeRule.onAllNodesWithText("E2E Audiobook").onFirst().assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        val expectedMediaId = "audiobook:$bookId:$track1Id"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isConnected && activeController.mediaItemCount > 0
            }
        }

        composeRule.onAllNodesWithContentDescription("Play").onFirst().performClick()

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId &&
                    activeController.playbackState == Player.STATE_READY
            }
        }

        val (mediaId, isPlaying) = runOnMain {
            activeController.currentMediaItem?.mediaId to activeController.isPlaying
        }
        assertEquals(expectedMediaId, mediaId)
        assertTrue("Expected ExoPlayer to be playing audiobook", isPlaying)
        assertPositionAdvances(activeController)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onAllNodesWithContentDescription("Pause").onFirst().assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun stalePodcastActiveEpisodeId_miniPlayerPlayOnAbooksTabStartsPlayback() {
        val (bookId, track1Id, _) = seedAudiobookInPlaylist(staleActiveEpisodeId = 888_888L)

        scenario = ActivityScenario.launch(MainActivity::class.java)
        val activeController = connectMediaController()

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeRule.onNodeWithText("Abooks").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Abooks").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("mini_player").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        val expectedMediaId = "audiobook:$bookId:$track1Id"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isConnected && activeController.mediaItemCount > 0
            }
        }

        composeRule.onNodeWithTag("mini_player_play_pause").performClick()

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId
            }
        }
        assertPositionAdvances(activeController)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("mini_player_play_pause")
                    .assertContentDescriptionEquals("Pause")
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun emptyPlayerCommand_andAudiobookSwitch_clearStaleActiveEpisodeId() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_switch_ch1.wav", durationSeconds = 30)
        val epFile = createTestWavFile(application, "e2e_ep.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += epFile

        val (episodeId, bookId, track1Id) = runBlocking(Dispatchers.IO) {
            val podcastId = application.database.podcastDao().insert(
                PodcastEntity(feedUrl = "https://example.com/feed.xml", title = "E2E Podcast")
            )
            val epId = application.database.episodeDao().insertEpisode(
                EpisodeEntity(
                    podcastId = podcastId,
                    guid = "ep-1",
                    title = "Queued Episode",
                    audioUrl = "https://example.com/ep1.mp3",
                    isDownloaded = true,
                    localFilePath = epFile.absolutePath,
                    durationSeconds = 30L
                )
            )
            val bId = application.database.audiobookDao().insertAudiobook(
                AudiobookEntity(
                    title = "Switched Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 30L
                )
            )
            val tId = application.database.audiobookDao().insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            application.playlistRepository.addEpisodeToPlaylist(epId)
            application.playlistRepository.addAudiobookToPlaylist(bId)
            application.appSettingsDataStore.setActiveEpisodeId(epId)
            Triple(epId, bId, tId)
        }

        val activeController = connectMediaController()
        val expectedBookMediaId = "audiobook:$bookId:$track1Id"

        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, expectedBookMediaId)
                putLong(PlaybackService.EXTRA_PREFERRED_TRACK_ID, track1Id)
            }
            activeController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == expectedBookMediaId
            }
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runBlocking {
                application.appSettingsDataStore.getActiveEpisodeId() == null &&
                    application.appSettingsDataStore.getActiveQueueItemId() == "audiobook:$bookId"
            }
        }
        assertNull(runBlocking { application.appSettingsDataStore.getActiveEpisodeId() })
        assertEquals("audiobook:$bookId", runBlocking { application.appSettingsDataStore.getActiveQueueItemId() })
        assertTrue(episodeId > 0)
    }

    @Test
    fun mixedQueue_audiobookActiveAcrossServiceRestart_resumesAudiobookInsteadOfPodcast() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_restart_ch1.wav", durationSeconds = 30)
        val epFile = createTestWavFile(application, "e2e_restart_ep.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += epFile

        val (bookId, track1Id) = runBlocking(Dispatchers.IO) {
            val podcastId = application.database.podcastDao().insert(
                PodcastEntity(feedUrl = "https://example.com/restart.xml", title = "Restart Pod")
            )
            val epId = application.database.episodeDao().insertEpisode(
                EpisodeEntity(
                    podcastId = podcastId,
                    guid = "restart-ep-1",
                    title = "Queued Episode First",
                    audioUrl = "https://example.com/restart_ep1.mp3",
                    isDownloaded = true,
                    localFilePath = epFile.absolutePath,
                    durationSeconds = 30L
                )
            )
            val bId = application.database.audiobookDao().insertAudiobook(
                AudiobookEntity(
                    title = "Resumed Audiobook",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 30L
                )
            )
            val tId = application.database.audiobookDao().insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            application.playlistRepository.addEpisodeToPlaylist(epId)
            application.playlistRepository.addAudiobookToPlaylist(bId)
            bId to tId
        }

        val expectedBookMediaId = "audiobook:$bookId:$track1Id"
        val firstController = connectMediaController()
        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, expectedBookMediaId)
            }
            firstController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                firstController.isPlaying && firstController.currentMediaItem?.mediaId == expectedBookMediaId
            }
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runBlocking { application.appSettingsDataStore.getActiveQueueItemId() == "audiobook:$bookId" }
        }

        runOnMain { firstController.release() }
        controller = null
        stopPlaybackServiceAndWait(application)

        val restartedController = connectMediaController()
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain { restartedController.isConnected && restartedController.mediaItemCount > 0 }
        }
        val resumedMediaId = runOnMain { restartedController.currentMediaItem?.mediaId }
        assertEquals(expectedBookMediaId, resumedMediaId)
    }

    @Test
    fun missingAudioFile_surfacesErrorAndRetryAfterRestoreStartsPlayback() {
        val application = app ?: error("Application not initialized")
        val targetFile = File(application.filesDir, "e2e_retry_ep.wav").apply { delete() }
        tempAudioFiles += targetFile

        val epId = runBlocking(Dispatchers.IO) {
            val podcastId = application.database.podcastDao().insert(
                PodcastEntity(feedUrl = "https://example.com/retry.xml", title = "Retry Podcast")
            )
            val insertedEpId = application.database.episodeDao().insertEpisode(
                EpisodeEntity(
                    podcastId = podcastId,
                    guid = "retry-ep-1",
                    title = "Retry Episode",
                    audioUrl = Uri.fromFile(targetFile).toString(),
                    isDownloaded = true,
                    localFilePath = targetFile.absolutePath,
                    durationSeconds = 30L
                )
            )
            application.playlistRepository.addEpisodeToPlaylist(insertedEpId)
            insertedEpId
        }

        scenario = ActivityScenario.launch(MainActivity::class.java)
        val activeController = connectMediaController()

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeRule.onAllNodesWithText("Retry Episode").onFirst().assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain { activeController.isConnected && activeController.mediaItemCount > 0 }
        }

        composeRule.onAllNodesWithContentDescription("Play").onFirst().performClick()

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain { activeController.playerError != null }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Could not play this episode. Check its audio source and try again.")
                    .assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Restore missing local file and tap Play again -> prepare() clears error and starts playback
        createTestWavFile(application, "e2e_retry_ep.wav", durationSeconds = 30)
        composeRule.onAllNodesWithContentDescription("Play").onFirst().performClick()

        val expectedMediaId = "episode:$epId"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.playerError == null &&
                    activeController.isPlaying &&
                    activeController.playbackState == Player.STATE_READY &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId
            }
        }
        assertPositionAdvances(activeController)
    }

    @Test
    fun customCommandChapterSwitch_playsTargetChapterTrack() {
        val (bookId, _, track2Id) = seedAudiobookInPlaylist(staleActiveEpisodeId = null)
        val activeController = connectMediaController()

        val expectedMediaId = "audiobook:$bookId:$track2Id"
        runOnMain {
            val command = SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY)
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, expectedMediaId)
                putLong(PlaybackService.EXTRA_PREFERRED_TRACK_ID, track2Id)
            }
            activeController.sendCustomCommand(command, args)
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId &&
                    activeController.playbackState == Player.STATE_READY
            }
        }
    }

    @Test
    fun emptyPlayer_bundleEmptyCustomCommand_loadsAndStartsAudiobook() {
        val (bookId, track1Id, _) = seedAudiobookInPlaylist(staleActiveEpisodeId = 777_777L)
        val activeController = connectMediaController()
        val expectedMediaId = "audiobook:$bookId:$track1Id"

        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { activeController.isConnected && activeController.mediaItemCount > 0 }
        }

        // Simulate tapping MiniPlayer Play while ExoPlayer has 0 MediaItems (Bundle.EMPTY command).
        runOnMain {
            activeController.stop()
            activeController.clearMediaItems()
            assertEquals(0, activeController.mediaItemCount)
            activeController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                Bundle.EMPTY
            )
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId &&
                    activeController.playbackState == Player.STATE_READY
            }
        }
    }

    @Test
    fun gaplessTransitionOnTrackEnd_advancesToChapter2AndMarksChapter1Listened() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_gapless_ch1.wav", durationSeconds = 5)
        val ch2File = createTestWavFile(application, "e2e_gapless_ch2.wav", durationSeconds = 10)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File

        val (bookId, track1Id, track2Id) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Gapless Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 15L
                )
            )
            val t1 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 5L,
                    isAvailable = true
                )
            )
            val t2 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 2",
                    fileUri = Uri.fromFile(ch2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 10L,
                    isAvailable = true
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            Triple(bId, t1, t2)
        }

        val activeController = connectMediaController()
        val ch1MediaId = "audiobook:$bookId:$track1Id"
        val ch2MediaId = "audiobook:$bookId:$track2Id"

        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, ch1MediaId)
                putLong(PlaybackService.EXTRA_SEEK_POSITION_MS, 4_000L)
            }
            activeController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == ch2MediaId
            }
        }

        waitUntilCondition(timeoutMs = 5_000L) {
            runBlocking(Dispatchers.IO) {
                application.database.audiobookDao().getTrackById(track1Id)?.isListened == true
            }
        }
    }

    @Test
    fun finalChapterEnded_withQueuedNextEpisode_preservesResetProgressAndPlaysNext() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_final_ch1.wav", durationSeconds = 6)
        val epFile = createTestWavFile(application, "e2e_next_ep.wav", durationSeconds = 10)
        tempAudioFiles += ch1File
        tempAudioFiles += epFile

        val (bookId, track1Id, epId) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Single Chapter Ending Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 6L
                )
            )
            val t1 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Only Chapter",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 6L,
                    isAvailable = true
                )
            )
            val podId = application.database.podcastDao().insert(
                PodcastEntity(feedUrl = "https://example.com/ended.xml", title = "Next Pod")
            )
            val nextEpId = application.database.episodeDao().insertEpisode(
                EpisodeEntity(
                    podcastId = podId,
                    guid = "ended-next-ep",
                    title = "Next Episode After Ended",
                    audioUrl = "https://example.com/ended_next.mp3",
                    isDownloaded = true,
                    localFilePath = epFile.absolutePath,
                    durationSeconds = 10L
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            Triple(bId, t1, nextEpId)
        }

        val activeController = connectMediaController()
        val ch1MediaId = "audiobook:$bookId:$track1Id"
        val nextEpMediaId = "episode:$epId"

        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, ch1MediaId)
                putLong(PlaybackService.EXTRA_SEEK_POSITION_MS, 2_000L)
            }
            activeController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == ch1MediaId &&
                    activeController.mediaItemCount == 1
            }
        }

        // Queue episode directly in Room without pre-buffering it as window.next, so ch1 reaches STATE_ENDED
        // cleanly and handleTrackCompleted rebuilds the queue while ExoPlayer is in STATE_ENDED.
        runBlocking(Dispatchers.IO) {
            application.playlistRepository.addEpisodeToPlaylist(epId)
        }

        waitUntilCondition(timeoutMs = 10_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == nextEpMediaId &&
                    activeController.playbackState == Player.STATE_READY
            }
        }

        waitUntilCondition(timeoutMs = 5_000L) {
            runBlocking(Dispatchers.IO) {
                val track = application.database.audiobookDao().getTrackById(track1Id)
                val queue = application.playlistRepository.getPlayableItems()
                track != null &&
                    track.playbackPositionMs == 0L &&
                    !track.isListened &&
                    queue.none { it.queueItemId == "audiobook:$bookId" } &&
                    queue.any { it.queueItemId == "episode:$epId" }
            }
        }
    }

    @Test
    fun emptyPlayer_homePlayButton_loadsAndStartsAudiobook() {
        val (bookId, track1Id, _) = seedAudiobookInPlaylist(staleActiveEpisodeId = 777_777L)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val activeController = connectMediaController()
        val expectedMediaId = "audiobook:$bookId:$track1Id"

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeRule.onAllNodesWithText("E2E Audiobook").onFirst().assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain { activeController.isConnected && activeController.mediaItemCount > 0 }
        }

        runOnMain {
            activeController.stop()
            activeController.clearMediaItems()
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain {
                activeController.mediaItemCount == 0 &&
                    activeController.playbackState == Player.STATE_IDLE
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithContentDescription("Play").onFirst().performClick()

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId &&
                    activeController.playbackState == Player.STATE_READY
            }
        }
        assertPositionAdvances(activeController)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onAllNodesWithContentDescription("Pause").onFirst().assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun emptyPlayer_miniPlayerPlayButton_loadsAndStartsAudiobook() {
        val (bookId, track1Id, _) = seedAudiobookInPlaylist(staleActiveEpisodeId = 666_666L)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val activeController = connectMediaController()
        val expectedMediaId = "audiobook:$bookId:$track1Id"

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeRule.onNodeWithText("Abooks").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Abooks").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("mini_player").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain { activeController.isConnected && activeController.mediaItemCount > 0 }
        }

        runOnMain {
            activeController.stop()
            activeController.clearMediaItems()
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain {
                activeController.mediaItemCount == 0 &&
                    activeController.playbackState == Player.STATE_IDLE
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mini_player_play_pause").performClick()

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId &&
                    activeController.playbackState == Player.STATE_READY
            }
        }
        assertPositionAdvances(activeController)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("mini_player_play_pause")
                    .assertContentDescriptionEquals("Pause")
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun chapter2Active_acrossPauseAndServiceRestart_resumesChapter2AtSavedPosition() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_resume_ch1.wav", durationSeconds = 30)
        val ch2File = createTestWavFile(application, "e2e_resume_ch2.wav", durationSeconds = 30)
        val ch3File = createTestWavFile(application, "e2e_resume_ch3.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File
        tempAudioFiles += ch3File

        val (bookId, track2Id) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Multi-Chapter Resume Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 90L
                )
            )
            dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 30L,
                    isListened = false,
                    isAvailable = true
                )
            )
            val t2 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 2",
                    fileUri = Uri.fromFile(ch2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 30L,
                    isListened = false,
                    isAvailable = true
                )
            )
            dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 3",
                    fileUri = Uri.fromFile(ch3File).toString(),
                    trackNumber = 3,
                    durationSeconds = 30L,
                    isListened = false,
                    isAvailable = true
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            bId to t2
        }

        val expectedCh2MediaId = "audiobook:$bookId:$track2Id"
        val firstController = connectMediaController()
        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, expectedCh2MediaId)
                putLong(PlaybackService.EXTRA_PREFERRED_TRACK_ID, track2Id)
                putLong(PlaybackService.EXTRA_SEEK_POSITION_MS, 10_000L)
            }
            firstController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                firstController.isPlaying &&
                    firstController.currentMediaItem?.mediaId == expectedCh2MediaId &&
                    firstController.currentPosition >= 10_000L
            }
        }

        // Let playback advance past 10.5s, pause, and simulate app kill / service destruction.
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { firstController.currentPosition >= 10_500L }
        }
        runOnMain { firstController.pause() }
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { !firstController.isPlaying }
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runBlocking(Dispatchers.IO) {
                val track2 = application.database.audiobookDao().getTrackById(track2Id)
                val book = application.database.audiobookDao().getAudiobookById(bookId)
                book?.currentTrackId == track2Id && (track2?.playbackPositionMs ?: 0L) >= 10_500L
            }
        }

        runOnMain { firstController.release() }
        controller = null
        stopPlaybackServiceAndWait(application)

        val restartedController = connectMediaController()
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                restartedController.isConnected &&
                    restartedController.mediaItemCount > 0 &&
                    restartedController.playbackState == Player.STATE_READY
            }
        }
        val (resumedMediaId, resumedPosMs) = runOnMain {
            restartedController.currentMediaItem?.mediaId to restartedController.currentPosition
        }
        assertEquals(expectedCh2MediaId, resumedMediaId)
        assertTrue("Expected Chapter 2 to resume at >= 10_500ms, got $resumedPosMs", resumedPosMs >= 10_500L)
    }

    @Test
    fun sequentialPlaybackChapter1ToChapter2_acrossPauseAndServiceRestart_resumesChapter2() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_seq_ch1.wav", durationSeconds = 5)
        val ch2File = createTestWavFile(application, "e2e_seq_ch2.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File

        val (bookId, track1Id, track2Id) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Sequential Resume Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 35L
                )
            )
            val t1 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 5L,
                    isAvailable = true
                )
            )
            val t2 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 2",
                    fileUri = Uri.fromFile(ch2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            Triple(bId, t1, t2)
        }

        val ch1MediaId = "audiobook:$bookId:$track1Id"
        val ch2MediaId = "audiobook:$bookId:$track2Id"
        val firstController = connectMediaController()
        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, ch1MediaId)
                putLong(PlaybackService.EXTRA_SEEK_POSITION_MS, 4_000L)
            }
            firstController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                firstController.isPlaying && firstController.currentMediaItem?.mediaId == ch2MediaId
            }
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { firstController.currentPosition >= 1_000L }
        }
        runOnMain { firstController.pause() }
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { !firstController.isPlaying }
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runBlocking(Dispatchers.IO) {
                val track2 = application.database.audiobookDao().getTrackById(track2Id)
                val book = application.database.audiobookDao().getAudiobookById(bookId)
                book?.currentTrackId == track2Id && (track2?.playbackPositionMs ?: 0L) >= 1_000L
            }
        }

        runOnMain { firstController.release() }
        controller = null
        stopPlaybackServiceAndWait(application)

        val restartedController = connectMediaController()
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                restartedController.isConnected &&
                    restartedController.mediaItemCount > 0 &&
                    restartedController.playbackState == Player.STATE_READY
            }
        }
        val (resumedMediaId, resumedPosMs) = runOnMain {
            restartedController.currentMediaItem?.mediaId to restartedController.currentPosition
        }
        assertEquals(ch2MediaId, resumedMediaId)
        assertTrue("Expected Chapter 2 to resume at >= 1_000ms, got $resumedPosMs", resumedPosMs >= 1_000L)
    }

    @Test
    fun homeChaptersModal_selectInWindowAndOutOfWindowChapters_playsAndResumesAcrossRestart() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_modal_ch1.wav", durationSeconds = 30)
        val ch2File = createTestWavFile(application, "e2e_modal_ch2.wav", durationSeconds = 30)
        val ch3File = createTestWavFile(application, "e2e_modal_ch3.wav", durationSeconds = 30)
        val ch4File = createTestWavFile(application, "e2e_modal_ch4.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File
        tempAudioFiles += ch3File
        tempAudioFiles += ch4File

        val (bookId, track2Id, track3Id) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Modal Chapters Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 120L
                )
            )
            dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            val t2 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 2",
                    fileUri = Uri.fromFile(ch2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            val t3 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 3",
                    fileUri = Uri.fromFile(ch3File).toString(),
                    trackNumber = 3,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 4",
                    fileUri = Uri.fromFile(ch4File).toString(),
                    trackNumber = 4,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            Triple(bId, t2, t3)
        }

        scenario = ActivityScenario.launch(MainActivity::class.java)
        val activeController = connectMediaController()

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeRule.onAllNodesWithText("Modal Chapters Book").onFirst().assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain { activeController.isConnected && activeController.mediaItemCount == 2 }
        }

        // 1. Window is [Ch1, Ch2]: select Chapter 3 (out-of-window forward -> CUSTOM_COMMAND_PLAY_ITEM + EXTRA_PREFERRED_TRACK_ID),
        //    rebuilding the window to [Ch3, Ch4].
        composeRule.onAllNodesWithContentDescription("Show chapters").onFirst().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("filemanager_item_Chapter 3").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("filemanager_item_Chapter 3").performClick()

        val ch3MediaId = "audiobook:$bookId:$track3Id"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying && activeController.currentMediaItem?.mediaId == ch3MediaId &&
                    activeController.mediaItemCount == 2
            }
        }

        // 2. Window is [Ch3, Ch4]: select Chapter 1 (out-of-window backward -> CUSTOM_COMMAND_PLAY_ITEM),
        //    rebuilding the window to [Ch1, Ch2], then select Chapter 2 (in-window seekTo path).
        composeRule.onAllNodesWithContentDescription("Show chapters").onFirst().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").performClick()
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying && activeController.mediaItemCount == 2 &&
                    activeController.getMediaItemAt(1).mediaId == "audiobook:$bookId:$track2Id"
            }
        }

        composeRule.onAllNodesWithContentDescription("Show chapters").onFirst().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("filemanager_item_Chapter 2").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("filemanager_item_Chapter 2").performClick()

        val ch2MediaId = "audiobook:$bookId:$track2Id"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying && activeController.currentMediaItem?.mediaId == ch2MediaId
            }
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { activeController.currentPosition >= 1_000L }
        }
        runOnMain { activeController.pause() }
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { !activeController.isPlaying }
        }
        waitUntilCondition(timeoutMs = 5_000L) {
            runBlocking(Dispatchers.IO) {
                val track2 = application.database.audiobookDao().getTrackById(track2Id)
                val book = application.database.audiobookDao().getAudiobookById(bookId)
                book?.currentTrackId == track2Id && (track2?.playbackPositionMs ?: 0L) >= 1_000L
            }
        }

        // Close activity & stop service, then verify Chapter 2 resumes at its saved position
        scenario?.close()
        scenario = null
        runOnMain { activeController.release() }
        controller = null
        stopPlaybackServiceAndWait(application)

        val restartedController = connectMediaController()
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                restartedController.isConnected &&
                    restartedController.mediaItemCount > 0 &&
                    restartedController.playbackState == Player.STATE_READY
            }
        }
        val (resumedMediaId, resumedPosMs) = runOnMain {
            restartedController.currentMediaItem?.mediaId to restartedController.currentPosition
        }
        assertEquals(ch2MediaId, resumedMediaId)
        assertTrue("Expected Chapter 2 to resume at >= 1_000ms, got $resumedPosMs", resumedPosMs >= 1_000L)
    }

    @Test
    fun chapteredNovel_skippedEarlierChapter_finishesAtLastChapterResetsAndReaddsCleanly() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_novel_ch1.wav", durationSeconds = 10)
        val ch2File = createTestWavFile(application, "e2e_novel_ch2.wav", durationSeconds = 6)
        val epFile = createTestWavFile(application, "e2e_novel_next_ep.wav", durationSeconds = 10)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File
        tempAudioFiles += epFile

        val (bookId, ch1Id, ch2Id, epId) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Novel Skip Ending",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}/novel",
                    durationSeconds = 16L,
                    isCollection = false
                )
            )
            val t1 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Глава 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 10L,
                    playbackPositionMs = 3_000L,
                    lastUpdatedMs = 100L,
                    isAvailable = true
                )
            )
            val t2 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Глава 2",
                    fileUri = Uri.fromFile(ch2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 6L,
                    isAvailable = true
                )
            )
            val podId = application.database.podcastDao().insert(
                PodcastEntity(feedUrl = "https://example.com/novel.xml", title = "Novel Next Pod")
            )
            val nextEp = application.database.episodeDao().insertEpisode(
                EpisodeEntity(
                    podcastId = podId,
                    guid = "novel-next-ep",
                    title = "Episode After Novel",
                    audioUrl = "https://example.com/novel_next.mp3",
                    isDownloaded = true,
                    localFilePath = epFile.absolutePath,
                    durationSeconds = 10L
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            application.playlistRepository.addEpisodeToPlaylist(nextEp)
            listOf(bId, t1, t2, nextEp)
        }.let { Quad(it[0], it[1], it[2], it[3]) }

        val activeController = connectMediaController()
        val ch2MediaId = "audiobook:$bookId:$ch2Id"
        val nextEpMediaId = "episode:$epId"

        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, ch2MediaId)
                putLong(PlaybackService.EXTRA_SEEK_POSITION_MS, 3_500L)
            }
            activeController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }

        // SlidingWindow for a novel at its final chapter must preload the next episode, not Ch1
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == ch2MediaId &&
                    activeController.mediaItemCount == 2 &&
                    activeController.getMediaItemAt(1).mediaId == nextEpMediaId
            }
        }

        // Wait for Ch2 to finish and advance to next episode, skipping Ch1 and resetting book progress to 0
        waitUntilCondition(timeoutMs = 10_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == nextEpMediaId
            }
        }

        waitUntilCondition(timeoutMs = 5_000L) {
            runBlocking(Dispatchers.IO) {
                val track1 = application.database.audiobookDao().getTrackById(ch1Id)
                val track2 = application.database.audiobookDao().getTrackById(ch2Id)
                val book = application.database.audiobookDao().getAudiobookById(bookId)
                !application.playlistRepository.isAudiobookInPlaylist(bookId) &&
                    book?.currentTrackId == null &&
                    track1?.playbackPositionMs == 0L && track1.isListened == false &&
                    track2?.playbackPositionMs == 0L && track2.isListened == false
            }
        }

        // Re-adding must start cleanly at Ch1 position 0
        runBlocking(Dispatchers.IO) {
            application.playlistRepository.addAudiobookToPlaylist(bookId)
            val current = application.database.audiobookDao().getCurrentTrackForAudiobook(bookId)
            assertEquals(ch1Id, current?.id)
            assertEquals(0L, current?.playbackPositionMs)
        }
    }

    @Test
    fun collectionBook_unfinishedEarlierStory_wrapsAroundAndResumesHalfListenedPosition() {
        val application = app ?: error("Application not initialized")
        val story1File = createTestWavFile(application, "e2e_col_story1.wav", durationSeconds = 12)
        val story2File = createTestWavFile(application, "e2e_col_story2.wav", durationSeconds = 6)
        tempAudioFiles += story1File
        tempAudioFiles += story2File

        val (bookId, story1Id, story2Id) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Short Stories Anthology",
                    author = "Author",
                    folderUri = "file://${story1File.parentFile!!.absolutePath}/col",
                    durationSeconds = 18L,
                    isCollection = true
                )
            )
            val s1 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Куст Сирени",
                    fileUri = Uri.fromFile(story1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 12L,
                    playbackPositionMs = 4_000L,
                    lastUpdatedMs = 100L,
                    isAvailable = true
                )
            )
            val s2 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Бег Одиночки",
                    fileUri = Uri.fromFile(story2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 6L,
                    isAvailable = true
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            Triple(bId, s1, s2)
        }

        val activeController = connectMediaController()
        val story1MediaId = "audiobook:$bookId:$story1Id"
        val story2MediaId = "audiobook:$bookId:$story2Id"

        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, story2MediaId)
                putLong(PlaybackService.EXTRA_SEEK_POSITION_MS, 3_500L)
            }
            activeController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }

        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == story2MediaId &&
                    activeController.mediaItemCount == 2 &&
                    activeController.getMediaItemAt(1).mediaId == story1MediaId
            }
        }

        // Finishing Story 2 must wrap back to half-listened Story 1 at its saved >= 4_000ms position
        waitUntilCondition(timeoutMs = 10_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == story1MediaId &&
                    activeController.currentPosition >= 4_000L
            }
        }

        runBlocking(Dispatchers.IO) {
            assertTrue(application.playlistRepository.isAudiobookInPlaylist(bookId))
            val story2 = application.database.audiobookDao().getTrackById(story2Id)
            assertTrue(story2?.isListened == true)
        }
    }

    @Test
    fun removedAudiobookWhilePausedInPlayer_resetsProgressAndReaddStartsFromBeginning() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_rem_ch1.wav", durationSeconds = 20)
        val ch2File = createTestWavFile(application, "e2e_rem_ch2.wav", durationSeconds = 20)
        val epFile = createTestWavFile(application, "e2e_rem_ep.wav", durationSeconds = 20)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File
        tempAudioFiles += epFile

        val (bookId, ch1Id, ch2Id) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Removed Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}/rem",
                    durationSeconds = 40L
                )
            )
            val t1 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 20L,
                    isAvailable = true
                )
            )
            val t2 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 2",
                    fileUri = Uri.fromFile(ch2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 20L,
                    isAvailable = true
                )
            )
            val podId = application.database.podcastDao().insert(
                PodcastEntity(feedUrl = "https://example.com/rem.xml", title = "Remaining Pod")
            )
            val epId = application.database.episodeDao().insertEpisode(
                EpisodeEntity(
                    podcastId = podId,
                    guid = "rem-ep",
                    title = "Remaining Episode",
                    audioUrl = "https://example.com/rem_ep.mp3",
                    isDownloaded = true,
                    localFilePath = epFile.absolutePath,
                    durationSeconds = 20L
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            application.playlistRepository.addEpisodeToPlaylist(epId)
            Triple(bId, t1, t2)
        }

        val activeController = connectMediaController()
        val ch2MediaId = "audiobook:$bookId:$ch2Id"
        runOnMain {
            val args = Bundle().apply {
                putString(PlaybackService.EXTRA_TARGET_ITEM_ID, ch2MediaId)
                putLong(PlaybackService.EXTRA_SEEK_POSITION_MS, 5_000L)
            }
            activeController.sendCustomCommand(
                SessionCommand(PlaybackService.CUSTOM_COMMAND_PLAY_ITEM, Bundle.EMPTY),
                args
            )
        }
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.currentMediaItem?.mediaId == ch2MediaId &&
                    activeController.currentPosition >= 5_000L
            }
        }
        runOnMain { activeController.pause() }
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { !activeController.isPlaying }
        }

        // Remove the audiobook while paused at Ch2@5s with another episode in queue
        runBlocking(Dispatchers.IO) {
            application.playlistRepository.removeAudiobookFromPlaylist(bookId)
            application.queueInvalidator.invalidate()
        }

        // Player reconciles to remaining episode without overwriting Ch2 progress back into DB
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.currentMediaItem?.mediaId?.startsWith("episode:") == true
            }
        }
        runBlocking(Dispatchers.IO) {
            val track2 = application.database.audiobookDao().getTrackById(ch2Id)
            val book = application.database.audiobookDao().getAudiobookById(bookId)
            assertNull(book?.currentTrackId)
            assertEquals(0L, track2?.playbackPositionMs)

            application.playlistRepository.addAudiobookToPlaylist(bookId)
            val restored = application.database.audiobookDao().getCurrentTrackForAudiobook(bookId)
            assertEquals(ch1Id, restored?.id)
            assertEquals(0L, restored?.playbackPositionMs)
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    @Test
    fun homeChaptersModal_tappingCurrentlyPlayingChapter_pausesPlayback() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_pause_ch1.wav", durationSeconds = 30)
        val ch2File = createTestWavFile(application, "e2e_pause_ch2.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File

        val (bookId, track1Id) = runBlocking(Dispatchers.IO) {
            val dao = application.database.audiobookDao()
            val bId = dao.insertAudiobook(
                AudiobookEntity(
                    title = "Pause Modal Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 60L
                )
            )
            val t1 = dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            dao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 2",
                    fileUri = Uri.fromFile(ch2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bId)
            bId to t1
        }

        scenario = ActivityScenario.launch(MainActivity::class.java)
        val activeController = connectMediaController()
        val ch1MediaId = "audiobook:$bookId:$track1Id"

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeRule.onAllNodesWithText("Pause Modal Book").onFirst().assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onAllNodesWithContentDescription("Play").onFirst().performClick()
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying && activeController.currentMediaItem?.mediaId == ch1MediaId &&
                    activeController.currentPosition >= 500L
            }
        }

        composeRule.onAllNodesWithContentDescription("Show chapters").onFirst().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").performClick()

        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { !activeController.isPlaying }
        }
    }

    private fun seedAudiobookInPlaylist(staleActiveEpisodeId: Long?): Triple<Long, Long, Long> {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "e2e_ch1.wav", durationSeconds = 30)
        val ch2File = createTestWavFile(application, "e2e_ch2.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File

        return runBlocking {
            val audiobookDao = application.database.audiobookDao()
            val bookId = audiobookDao.insertAudiobook(
                AudiobookEntity(
                    title = "E2E Audiobook",
                    author = "E2E Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 60L
                )
            )
            val track1Id = audiobookDao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bookId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            val track2Id = audiobookDao.insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bookId,
                    title = "Chapter 2",
                    fileUri = Uri.fromFile(ch2File).toString(),
                    trackNumber = 2,
                    durationSeconds = 30L,
                    isAvailable = true
                )
            )
            application.playlistRepository.addAudiobookToPlaylist(bookId)
            application.appSettingsDataStore.setActiveEpisodeId(staleActiveEpisodeId)
            application.queueInvalidator.invalidate()
            Triple(bookId, track1Id, track2Id)
        }
    }

    private fun createTestWavFile(application: PaabApplication, name: String, durationSeconds: Int): File {
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val dataSize = byteRate * durationSeconds
        val file = File(application.filesDir, name)

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataSize)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * bitsPerSample / 8).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray())
            putInt(dataSize)
        }

        FileOutputStream(file).use { out ->
            out.write(header.array())
            out.write(ByteArray(dataSize))
        }
        return file
    }

    private fun connectMediaController(): MediaController {
        val application = app ?: error("Application not initialized")
        val future = MediaController.Builder(
            application,
            SessionToken(application, ComponentName(application, PlaybackService::class.java))
        ).buildAsync()
        val connected = future.get(10, TimeUnit.SECONDS)
        controller = connected
        return connected
    }

    private fun <T> runOnMain(block: () -> T): T {
        val result = AtomicReference<T>()
        val error = AtomicReference<Throwable?>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try {
                result.set(block())
            } catch (t: Throwable) {
                error.set(t)
            }
        }
        error.get()?.let { throw it }
        return result.get()
    }

    private fun stopPlaybackServiceAndWait(application: PaabApplication) {
        val intent = Intent(application, PlaybackService::class.java)
        application.stopService(intent)
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (!application.stopService(intent)) return
            Thread.sleep(50L)
        }
    }

    private fun assertPositionAdvances(activeController: MediaController, timeoutMs: Long = 3_000L) {
        val startPos = runOnMain { activeController.currentPosition }
        waitUntilCondition(timeoutMs = timeoutMs) {
            runOnMain { activeController.currentPosition > startPos }
        }
    }

    private fun waitUntilCondition(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100L)
        }
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", condition())
    }
}

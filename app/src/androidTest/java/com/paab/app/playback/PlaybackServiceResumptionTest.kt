package com.paab.app.playback

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paab.app.PaabApplication
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.entity.EpisodeEntity
import com.paab.app.data.local.entity.PodcastEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class PlaybackServiceResumptionTest {

    private var app: PaabApplication? = null
    private var controller: MediaController? = null
    private val tempAudioFiles = mutableListOf<File>()
    private var originalPodcastSpeed: Float = 1.3f
    private var originalAudiobookSpeed: Float = 1.0f

    @Before
    fun setUp() {
        PlaybackService.initialQueueLoadGate?.complete(Unit)
        PlaybackService.initialQueueLoadGate = null
        val application = ApplicationProvider.getApplicationContext<PaabApplication>()
        app = application
        stopPlaybackServiceAndWait(application)
        runBlocking {
            val settings = application.appSettingsDataStore.settingsFlow.first()
            originalPodcastSpeed = settings.playbackSpeed
            originalAudiobookSpeed = settings.audiobookPlaybackSpeed
            application.database.clearAllTables()
            application.appSettingsDataStore.setActiveQueueItemId(null)
            application.appSettingsDataStore.setActiveEpisodeId(null)
        }
    }

    @After
    fun tearDown() {
        PlaybackService.initialQueueLoadGate?.complete(Unit)
        PlaybackService.initialQueueLoadGate = null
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
                application.appSettingsDataStore.setActiveEpisodeId(null)
                application.appSettingsDataStore.setPlaybackSpeed(originalPodcastSpeed)
                application.appSettingsDataStore.setAudiobookPlaybackSpeed(originalAudiobookSpeed)
            }
        }
        tempAudioFiles.forEach { it.delete() }
        tempAudioFiles.clear()
    }

    @Test
    fun emptyPlayerPlay_resumesPodcastEpisodeFromSavedPositionWithPodcastSpeed() {
        val application = app ?: error("Application not initialized")
        val epFile = createTestWavFile(application, "resumption_ep1.wav", durationSeconds = 30)
        tempAudioFiles += epFile

        val epId = runBlocking(Dispatchers.IO) {
            application.appSettingsDataStore.setPlaybackSpeed(1.25f)
            application.appSettingsDataStore.setAudiobookPlaybackSpeed(1.6f)
            val podcastId = application.database.podcastDao().insert(
                PodcastEntity(feedUrl = "https://example.com/resumption.xml", title = "Resumption Podcast")
            )
            val insertedEpId = application.database.episodeDao().insertEpisode(
                EpisodeEntity(
                    podcastId = podcastId,
                    guid = "resumption-ep-1",
                    title = "Resumed Episode",
                    audioUrl = Uri.fromFile(epFile).toString(),
                    isDownloaded = true,
                    localFilePath = epFile.absolutePath,
                    durationSeconds = 30L,
                    playbackPositionMs = 5_000L
                )
            )
            application.playlistRepository.addEpisodeToPlaylist(insertedEpId)
            application.appSettingsDataStore.setActiveQueueItemId("episode:$insertedEpId")
            insertedEpId
        }

        val activeController = connectMediaController()
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { activeController.isConnected && activeController.mediaItemCount > 0 }
        }

        // Force an empty IDLE player so MediaSessionImpl must invoke Callback.onPlaybackResumption().
        runOnMain {
            activeController.stop()
            activeController.clearMediaItems()
            assertEquals(0, activeController.mediaItemCount)
            assertEquals(Player.STATE_IDLE, activeController.playbackState)
            activeController.play()
        }

        val expectedMediaId = "episode:$epId"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.playbackState == Player.STATE_READY &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId
            }
        }

        val (posMs, speed) = runOnMain {
            activeController.currentPosition to activeController.playbackParameters.speed
        }
        assertTrue("Expected resumed position >= 4500ms, was ${posMs}ms", posMs >= 4_500L)
        assertEquals(1.25f, speed, 0.01f)
        assertPositionAdvances(activeController)
    }

    @Test
    fun coldStartSinglePlay_resumesAudiobookSlidingWindowWithAudiobookSpeed() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "resumption_ch1.wav", durationSeconds = 30)
        val ch2File = createTestWavFile(application, "resumption_ch2.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File

        val (bookId, track1Id) = runBlocking(Dispatchers.IO) {
            application.appSettingsDataStore.setPlaybackSpeed(1.25f)
            application.appSettingsDataStore.setAudiobookPlaybackSpeed(1.6f)
            val bId = application.database.audiobookDao().insertAudiobook(
                AudiobookEntity(
                    title = "Resumption Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 60L
                )
            )
            val t1Id = application.database.audiobookDao().insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 30L,
                    playbackPositionMs = 4_000L,
                    isAvailable = true
                )
            )
            application.database.audiobookDao().insertTrack(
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
            application.appSettingsDataStore.setActiveQueueItemId("audiobook:$bId")
            bId to t1Id
        }

        // Hold loadInitialQueue() so cold-start Play deterministically hits an empty player
        // and races with loadInitialQueue() once the gate is released.
        val loadGate = CompletableDeferred<Unit>()
        PlaybackService.initialQueueLoadGate = loadGate
        val activeController = connectMediaController()
        try {
            runOnMain {
                assertEquals(0, activeController.mediaItemCount)
                assertNull(activeController.currentMediaItem)
                assertEquals(Player.STATE_IDLE, activeController.playbackState)
                activeController.play()
            }
        } finally {
            loadGate.complete(Unit)
        }

        val expectedMediaId = "audiobook:$bookId:$track1Id"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.playbackState == Player.STATE_READY &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId
            }
        }

        val (itemCount, posMs, speed) = runOnMain {
            Triple(
                activeController.mediaItemCount,
                activeController.currentPosition,
                activeController.playbackParameters.speed
            )
        }
        assertEquals(2, itemCount)
        assertTrue("Expected resumed position >= 3500ms, was ${posMs}ms", posMs >= 3_500L)
        assertEquals(1.6f, speed, 0.01f)
        assertPositionAdvances(activeController)
    }

    @Test
    fun emptyPlayerPlay_resumesAudiobookSlidingWindowWithAudiobookSpeed() {
        val application = app ?: error("Application not initialized")
        val ch1File = createTestWavFile(application, "resumption_empty_ch1.wav", durationSeconds = 30)
        val ch2File = createTestWavFile(application, "resumption_empty_ch2.wav", durationSeconds = 30)
        tempAudioFiles += ch1File
        tempAudioFiles += ch2File

        val (bookId, track1Id) = runBlocking(Dispatchers.IO) {
            application.appSettingsDataStore.setPlaybackSpeed(1.25f)
            application.appSettingsDataStore.setAudiobookPlaybackSpeed(1.6f)
            val bId = application.database.audiobookDao().insertAudiobook(
                AudiobookEntity(
                    title = "Empty Player Resumption Book",
                    author = "Author",
                    folderUri = "file://${ch1File.parentFile!!.absolutePath}",
                    durationSeconds = 60L
                )
            )
            val t1Id = application.database.audiobookDao().insertTrack(
                AudiobookTrackEntity(
                    audiobookId = bId,
                    title = "Chapter 1",
                    fileUri = Uri.fromFile(ch1File).toString(),
                    trackNumber = 1,
                    durationSeconds = 30L,
                    playbackPositionMs = 4_000L,
                    isAvailable = true
                )
            )
            application.database.audiobookDao().insertTrack(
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
            application.appSettingsDataStore.setActiveQueueItemId("audiobook:$bId")
            bId to t1Id
        }

        val activeController = connectMediaController()
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { activeController.isConnected && activeController.mediaItemCount > 0 }
        }

        runOnMain {
            activeController.stop()
            activeController.clearMediaItems()
            assertEquals(0, activeController.mediaItemCount)
            assertEquals(Player.STATE_IDLE, activeController.playbackState)
            activeController.play()
        }

        val expectedMediaId = "audiobook:$bookId:$track1Id"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.isPlaying &&
                    activeController.playbackState == Player.STATE_READY &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId
            }
        }

        val (itemCount, posMs, speed) = runOnMain {
            Triple(
                activeController.mediaItemCount,
                activeController.currentPosition,
                activeController.playbackParameters.speed
            )
        }
        assertEquals(2, itemCount)
        assertTrue("Expected resumed position >= 3500ms, was ${posMs}ms", posMs >= 3_500L)
        assertEquals(1.6f, speed, 0.01f)
        assertPositionAdvances(activeController)
    }

    @Test
    fun emptyQueuePlay_staysPausedAndDoesNotAutoPlayLaterAddedEpisode() {
        val application = app ?: error("Application not initialized")
        val epFile = createTestWavFile(application, "resumption_later.wav", durationSeconds = 30)
        tempAudioFiles += epFile

        val activeController = connectMediaController()
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { activeController.isConnected }
        }

        runOnMain {
            activeController.stop()
            activeController.clearMediaItems()
            activeController.play()
        }

        // Wait for MediaSessionImpl onFailure fallback to settle empty player into STATE_ENDED.
        waitUntilCondition(timeoutMs = 5_000L) {
            runOnMain { activeController.playbackState == Player.STATE_ENDED }
        }
        val (countAfterEmptyPlay, playingAfterEmptyPlay) = runOnMain {
            activeController.mediaItemCount to activeController.isPlaying
        }
        assertEquals(0, countAfterEmptyPlay)
        assertFalse(playingAfterEmptyPlay)

        val epId = runBlocking(Dispatchers.IO) {
            val podcastId = application.database.podcastDao().insert(
                PodcastEntity(feedUrl = "https://example.com/later.xml", title = "Later Podcast")
            )
            val insertedEpId = application.database.episodeDao().insertEpisode(
                EpisodeEntity(
                    podcastId = podcastId,
                    guid = "later-ep-1",
                    title = "Later Episode",
                    audioUrl = Uri.fromFile(epFile).toString(),
                    isDownloaded = true,
                    localFilePath = epFile.absolutePath,
                    durationSeconds = 30L
                )
            )
            application.playlistRepository.addEpisodeToPlaylist(insertedEpId)
            application.queueInvalidator.invalidate()
            insertedEpId
        }

        val expectedMediaId = "episode:$epId"
        waitUntilCondition(timeoutMs = 8_000L) {
            runOnMain {
                activeController.mediaItemCount == 1 &&
                    activeController.currentMediaItem?.mediaId == expectedMediaId &&
                    activeController.playbackState == Player.STATE_READY
            }
        }
        val (playWhenReady, isPlaying) = runOnMain {
            activeController.playWhenReady to activeController.isPlaying
        }
        assertFalse("Adding an episode later must not auto-play after empty-queue Play", playWhenReady)
        assertFalse(isPlaying)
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

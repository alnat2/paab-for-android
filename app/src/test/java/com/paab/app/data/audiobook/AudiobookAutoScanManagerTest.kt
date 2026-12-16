package com.paab.app.data.audiobook

import android.net.Uri
import com.paab.app.data.local.dao.AudiobookDao
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.preferences.AppSettings
import com.paab.app.data.local.preferences.AppSettingsStore
import com.paab.app.data.local.preferences.FakeAppSettingsStore
import com.paab.app.data.repository.AudiobookRepository
import com.paab.app.playback.PlaybackQueueInvalidator
import com.paab.app.testutil.any
import com.paab.app.testutil.mock
import com.paab.app.testutil.whenever
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class AudiobookAutoScanManagerTest {

    private lateinit var audiobookDao: AudiobookDao
    private lateinit var scanner: AudiobookStorageScanner
    private lateinit var appSettingsStore: FakeAppSettingsStore
    private lateinit var repository: AudiobookRepository
    private lateinit var queueInvalidator: PlaybackQueueInvalidator

    @Before
    fun setUp() {
        audiobookDao = mock()
        scanner = mock()
        appSettingsStore = FakeAppSettingsStore()
        repository = AudiobookRepository(audiobookDao, scanner, appSettingsStore)
        repository.uriParser = { uriStr ->
            val mockUri = mock<Uri>()
            whenever(mockUri.toString()).thenReturn(uriStr)
            mockUri
        }
        queueInvalidator = PlaybackQueueInvalidator()
    }

    private fun TestScope.createManager(
        clockOffsetMs: () -> Long = { 0L }
    ): AudiobookAutoScanManager {
        return AudiobookAutoScanManager(
            audiobookRepository = repository,
            appSettingsStore = appSettingsStore,
            queueInvalidator = queueInvalidator,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            intervalMs = AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS,
            elapsedClockMs = { testScheduler.currentTime + clockOffsetMs() }
        )
    }

    @Test
    fun start_whenNoFolderConfigured_doesNotScan() = runTest {
        val manager = createManager()

        manager.start()
        runCurrent()

        verify(scanner, times(0)).scanFolder(any())

        advanceTimeBy(AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS)
        runCurrent()
        verify(scanner, times(0)).scanFolder(any())

        manager.stop()
    }

    @Test
    fun start_whenFolderConfigured_scansImmediatelyAndEveryTenMinutes() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())
        whenever(scanner.scanFolder(any())).thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 5))

        val manager = createManager()
        manager.start()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        // Idempotent start() should not trigger an extra scan
        manager.start()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        // Before 10 minutes: no second scan yet
        advanceTimeBy(9L * 60L * 1000L)
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        // At 10 minutes: second scan runs
        advanceTimeBy(1L * 60L * 1000L)
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        // At 20 minutes: third scan runs
        advanceTimeBy(AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS)
        runCurrent()
        verify(scanner, times(3)).scanFolder(any())

        manager.stop()
    }

    @Test
    fun onAppForegrounded_onlyScansWhenIntervalElapsed() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())
        whenever(scanner.scanFolder(any())).thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 2))

        var extraClockJumpMs = 0L
        val manager = createManager(clockOffsetMs = { extraClockJumpMs })
        manager.start()

        // Immediately after start (simulating MainActivity.onStart() right after Application.onCreate()):
        // should NOT schedule a duplicate scan.
        manager.onAppForegrounded()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        // 5 minutes later: still within 10-minute cooldown
        advanceTimeBy(5L * 60L * 1000L)
        manager.onAppForegrounded()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        // Simulate process frozen in background for 10+ minutes without timer firing:
        extraClockJumpMs += AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS
        manager.onAppForegrounded()
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        // Immediately foregrounding again should respect the newly reset cooldown
        manager.onAppForegrounded()
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        manager.stop()
    }

    @Test
    fun manualScanCompletion_resetsTenMinuteCooldown() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())
        whenever(scanner.scanFolder(any())).thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 2))

        val manager = createManager()
        manager.start()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        // 6 minutes later, user performs a manual rescan
        advanceTimeBy(6L * 60L * 1000L)
        repository.rescanLibrary()
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        // At 10 minutes from start (only 4 minutes after manual rescan): auto-scan must NOT run
        advanceTimeBy(4L * 60L * 1000L)
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        // At 16 minutes from start (10 minutes after manual rescan): auto-scan runs
        advanceTimeBy(6L * 60L * 1000L)
        runCurrent()
        verify(scanner, times(3)).scanFolder(any())

        manager.stop()
    }

    @Test
    fun invalidatesQueueOnlyWhenAudiobooksChanged() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        val initialBook = AudiobookEntity(id = 1L, title = "Book 1", folderUri = "uri://1", durationSeconds = 100L)
        val addedBook = AudiobookEntity(id = 2L, title = "Book 2", folderUri = "uri://2", durationSeconds = 200L)
        val booksState = MutableStateFlow(listOf(initialBook))
        whenever(audiobookDao.getAllAudiobooks()).thenAnswer { booksState.value }
        whenever(scanner.scanFolder(any())).thenAnswer {
            if (booksState.value.size == 1) {
                booksState.value = listOf(initialBook, addedBook)
            }
            ScanSummary(booksScanned = booksState.value.size, tracksScanned = 4)
        }

        var invalidations = 0
        val collectorJob = backgroundScope.launch {
            queueInvalidator.events.collect { invalidations++ }
        }
        runCurrent()

        val manager = createManager()
        manager.start()
        runCurrent()
        // First scan changed library from [initialBook] to [initialBook, addedBook] -> invalidated once
        assertEquals(1, invalidations)

        // Second scan 10 minutes later leaves library unchanged -> no extra invalidation
        advanceTimeBy(AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS)
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())
        assertEquals(1, invalidations)

        collectorJob.cancel()
        manager.stop()
    }

    @Test
    fun invalidatesQueueWhenOnlyTracksChangeWhileBookEntityUnchanged() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        val book = AudiobookEntity(id = 1L, title = "Book 1", folderUri = "uri://1", durationSeconds = 100L)
        val restoredTrack = AudiobookTrackEntity(
            id = 10L,
            audiobookId = 1L,
            title = "Chapter 1",
            fileUri = "uri://1/ch1.mp3",
            trackNumber = 1,
            durationSeconds = 100L,
            isAvailable = true
        )
        val availableTracksState = MutableStateFlow<List<AudiobookTrackEntity>>(emptyList())
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(listOf(book))
        whenever(audiobookDao.getTracksForAudiobook(anyLong())).thenAnswer { availableTracksState.value }
        whenever(scanner.scanFolder(any())).thenAnswer {
            availableTracksState.value = listOf(restoredTrack)
            ScanSummary(booksScanned = 1, tracksScanned = 1)
        }

        var invalidations = 0
        val collectorJob = backgroundScope.launch {
            queueInvalidator.events.collect { invalidations++ }
        }
        runCurrent()

        val manager = createManager()
        manager.start()
        runCurrent()
        assertEquals(1, invalidations)

        // Next scan keeps both book and tracks unchanged -> no extra invalidation
        advanceTimeBy(AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS)
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())
        assertEquals(1, invalidations)

        collectorJob.cancel()
        manager.stop()
    }

    @Test
    fun settingsReadFailure_doesNotStopPeriodicSchedule() = runTest {
        var failRead = true
        val flakySettingsStore = object : AppSettingsStore by appSettingsStore {
            override val settingsFlow: Flow<AppSettings> = flow {
                if (failRead) {
                    throw IOException("Transient DataStore read error")
                }
                emit(AppSettings(audiobooksFolderUri = "content://audiobooks/root"))
            }
        }
        val flakyRepository = AudiobookRepository(audiobookDao, scanner, flakySettingsStore).apply {
            uriParser = repository.uriParser
        }
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())
        whenever(scanner.scanFolder(any())).thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 2))

        val manager = AudiobookAutoScanManager(
            audiobookRepository = flakyRepository,
            appSettingsStore = flakySettingsStore,
            queueInvalidator = queueInvalidator,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            intervalMs = AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS,
            elapsedClockMs = { testScheduler.currentTime }
        )

        manager.start()
        runCurrent()
        verify(scanner, times(0)).scanFolder(any())

        failRead = false
        advanceTimeBy(AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS)
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        manager.stop()
    }

    @Test
    fun scanErrorOrException_doesNotStopPeriodicSchedule() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())
        whenever(scanner.scanFolder(any()))
            .thenThrow(RuntimeException("SAF error"))
            .thenReturn(ScanSummary(errorMessage = "Read failed"))
            .thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 3))

        val manager = createManager()
        manager.start()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        advanceTimeBy(AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS)
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        advanceTimeBy(AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS)
        runCurrent()
        verify(scanner, times(3)).scanFolder(any())

        manager.stop()
    }

    @Test
    fun stop_cancelsFurtherPeriodicScans() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())
        whenever(scanner.scanFolder(any())).thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 1))

        val manager = createManager()
        manager.start()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        manager.stop()
        advanceTimeBy(30L * 60L * 1000L)
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())
    }

    @Test
    fun onAppForegrounded_afterMoreThanTenMinutes_andScanDirectoryResetsCooldown() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())
        whenever(scanner.scanFolder(any())).thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 2))

        var extraClockJumpMs = 0L
        val manager = createManager(clockOffsetMs = { extraClockJumpMs })
        manager.start()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        // > 10 minutes (12 minutes) elapsed while backgrounded: foregrounding triggers scan immediately
        extraClockJumpMs += 12L * 60L * 1000L
        manager.onAppForegrounded()
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        // 4 minutes later, user selects a directory via scanDirectory()
        advanceTimeBy(4L * 60L * 1000L)
        val pickedUri = mock<Uri>()
        whenever(pickedUri.toString()).thenReturn("content://audiobooks/picked")
        repository.scanDirectory(pickedUri)
        runCurrent()
        verify(scanner, times(3)).scanFolder(any())

        // 6 minutes after scanDirectory() (10 minutes since scan 2): periodic scan must NOT run yet
        advanceTimeBy(6L * 60L * 1000L)
        runCurrent()
        verify(scanner, times(3)).scanFolder(any())

        // 4 minutes later (10 minutes since scanDirectory()): periodic scan runs
        advanceTimeBy(4L * 60L * 1000L)
        runCurrent()
        verify(scanner, times(4)).scanFolder(any())

        manager.stop()
    }

    @Test
    fun scanError_updatesTimestampSoImmediateForegroundDoesNotRetry() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())
        whenever(scanner.scanFolder(any()))
            .thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 3))
            .thenThrow(RuntimeException("SAF error"))
            .thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 3))

        var extraClockJumpMs = 0L
        val manager = createManager(clockOffsetMs = { extraClockJumpMs })
        manager.start()
        runCurrent()
        verify(scanner, times(1)).scanFolder(any())

        // Jump 12 minutes so lastScanElapsedMs is stale, then fail via onAppForegrounded():
        // only finally { recordScanTimestamp() } brings lastScanElapsedMs up to 12m.
        extraClockJumpMs += 12L * 60L * 1000L
        manager.onAppForegrounded()
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        // 1 minute after failed scan (13m since t=0): onAppForegrounded() must respect cooldown
        advanceTimeBy(1L * 60L * 1000L)
        manager.onAppForegrounded()
        runCurrent()
        verify(scanner, times(2)).scanFolder(any())

        // Remaining 9 minutes pass (10m since failed scan): foreground scan retries and succeeds
        advanceTimeBy(9L * 60L * 1000L)
        manager.onAppForegrounded()
        runCurrent()
        verify(scanner, times(3)).scanFolder(any())

        manager.stop()
    }

    @Test
    fun inFlightScan_serializesWithDueForegroundAndSkipsDuplicate() = runTest {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/root")
        whenever(audiobookDao.getAllAudiobooks()).thenReturn(emptyList())

        val scanStarted = CompletableDeferred<Unit>()
        val allowScanFinish = CompletableDeferred<Unit>()
        var rescanCount = 0

        val suspendingRepo = object : AudiobookRepository(audiobookDao, scanner, appSettingsStore) {
            override suspend fun rescanLibrary(): ScanSummary? {
                rescanCount++
                scanStarted.complete(Unit)
                allowScanFinish.await()
                return ScanSummary(booksScanned = 1, tracksScanned = 2)
            }
        }

        var extraClockJumpMs = 0L
        val manager = AudiobookAutoScanManager(
            audiobookRepository = suspendingRepo,
            appSettingsStore = appSettingsStore,
            queueInvalidator = queueInvalidator,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            intervalMs = AudiobookAutoScanManager.DEFAULT_SCAN_INTERVAL_MS,
            elapsedClockMs = { testScheduler.currentTime + extraClockJumpMs }
        )

        manager.start()
        runCurrent()
        scanStarted.await()
        assertEquals(1, rescanCount)

        // While initial scan is suspended in flight, clock crosses 10+ minutes and foreground triggers.
        // onAppForegrounded() must wait on scanMutex instead of launching a parallel scan,
        // and then skip because finally updated lastScanElapsedMs when the first scan finished.
        extraClockJumpMs += 12L * 60L * 1000L
        manager.onAppForegrounded()
        runCurrent()
        assertEquals(1, rescanCount)

        allowScanFinish.complete(Unit)
        runCurrent()
        assertEquals(1, rescanCount)

        manager.stop()
    }
}

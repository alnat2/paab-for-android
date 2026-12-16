package com.paab.app.data.audiobook

import android.os.SystemClock
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.preferences.AppSettingsStore
import com.paab.app.data.repository.AudiobookRepository
import com.paab.app.playback.PlaybackQueueInvalidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Periodically rescans the configured audiobooks SAF folder while the app process is alive:
 * once on startup and then every 10 minutes, plus on foreground return if 10+ minutes have
 * elapsed since the last scan. Does not schedule background WorkManager jobs after app exit.
 */
@Singleton
class AudiobookAutoScanManager internal constructor(
    private val audiobookRepository: AudiobookRepository,
    private val appSettingsStore: AppSettingsStore,
    private val queueInvalidator: PlaybackQueueInvalidator,
    private val ioDispatcher: CoroutineDispatcher,
    private val intervalMs: Long,
    private val elapsedClockMs: () -> Long
) {
    @Inject
    constructor(
        audiobookRepository: AudiobookRepository,
        appSettingsStore: AppSettingsStore,
        queueInvalidator: PlaybackQueueInvalidator
    ) : this(
        audiobookRepository = audiobookRepository,
        appSettingsStore = appSettingsStore,
        queueInvalidator = queueInvalidator,
        ioDispatcher = Dispatchers.IO,
        intervalMs = DEFAULT_SCAN_INTERVAL_MS,
        elapsedClockMs = { SystemClock.elapsedRealtime() }
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lifecycleLock = Any()
    private val scanMutex = Mutex()

    @Volatile
    private var isStarted = false

    @Volatile
    private var lastScanElapsedMs: Long? = null

    fun start() {
        synchronized(lifecycleLock) {
            if (isStarted) return
            isStarted = true
            // Claim the startup slot immediately so MainActivity.onStart() right after
            // Application.onCreate() does not trigger a duplicate initial scan.
            lastScanElapsedMs = elapsedClockMs()

            scope.launch {
                audiobookRepository.scanCompletedEvents.collect {
                    recordScanTimestamp()
                }
            }

            scope.launch {
                scanMutex.withLock {
                    performScan()
                }
                while (currentCoroutineContext().isActive) {
                    delay(computeRemainingDelayMs())
                    scanMutex.withLock {
                        if (isDueForScan()) {
                            performScan()
                        }
                    }
                }
            }
        }
    }

    fun onAppForegrounded() {
        if (!isStarted || !isDueForScan()) return
        scope.launch {
            scanMutex.withLock {
                if (isStarted && isDueForScan()) {
                    performScan()
                }
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            isStarted = false
            lastScanElapsedMs = null
            scope.coroutineContext.cancelChildren()
        }
    }

    private fun isDueForScan(): Boolean {
        val last = lastScanElapsedMs ?: return true
        return elapsedClockMs() - last >= intervalMs
    }

    private fun computeRemainingDelayMs(): Long {
        val last = lastScanElapsedMs ?: return intervalMs
        val elapsed = (elapsedClockMs() - last).coerceAtLeast(0L)
        return (intervalMs - elapsed).coerceAtLeast(1L)
    }

    private fun recordScanTimestamp() {
        synchronized(lifecycleLock) {
            if (isStarted) {
                lastScanElapsedMs = elapsedClockMs()
            }
        }
    }

    private suspend fun snapshotLibrary(): List<Pair<AudiobookEntity, List<AudiobookTrackEntity>>>? {
        return try {
            audiobookRepository.getAllAudiobooks().map { book ->
                book to audiobookRepository.getTracksForAudiobook(book.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun performScan() {
        try {
            val folderUri = appSettingsStore.settingsFlow.first().audiobooksFolderUri
            if (folderUri.isNullOrBlank()) {
                return
            }

            val libraryBefore = snapshotLibrary()
            val summary = audiobookRepository.rescanLibrary()
            if (summary != null && summary.errorMessage == null) {
                val libraryAfter = snapshotLibrary()
                if (libraryBefore == null || libraryAfter == null || libraryBefore != libraryAfter) {
                    queueInvalidator.invalidate()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the periodic loop alive across transient DataStore or SAF storage errors.
        } finally {
            recordScanTimestamp()
        }
    }

    companion object {
        const val DEFAULT_SCAN_INTERVAL_MS: Long = 10L * 60L * 1000L
    }
}

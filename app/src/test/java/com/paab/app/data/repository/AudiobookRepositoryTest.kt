package com.paab.app.data.repository

import android.net.Uri
import com.paab.app.data.audiobook.AudiobookStorageScanner
import com.paab.app.data.audiobook.ScanSummary
import com.paab.app.data.local.dao.AudiobookDao
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.preferences.FakeAppSettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import com.paab.app.testutil.any
import com.paab.app.testutil.argThat
import com.paab.app.testutil.mock
import com.paab.app.testutil.verify
import com.paab.app.testutil.whenever

class AudiobookRepositoryTest {

    private lateinit var audiobookDao: AudiobookDao
    private lateinit var scanner: AudiobookStorageScanner
    private lateinit var appSettingsStore: FakeAppSettingsStore
    private lateinit var repository: AudiobookRepository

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
    }

    @Test
    fun rescanLibrary_whenNoUriConfigured_returnsNull(): Unit = runBlocking {
        val result = repository.rescanLibrary()
        assertNull(result)
    }

    @Test
    fun rescanLibrary_whenUriConfigured_callsScanner(): Unit = runBlocking {
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/my_books")
        val summary = ScanSummary(booksScanned = 2, tracksScanned = 10)
        whenever(scanner.scanFolder(any())).thenReturn(summary)

        val result = repository.rescanLibrary()

        assertEquals(summary, result)
        verify(scanner).scanFolder(argThat { toString() == "content://audiobooks/my_books" })
    }

    @Test
    fun scanDirectory_savesFolderUriAndDelegatesToScanner(): Unit = runBlocking {
        val uri = mock<Uri>()
        whenever(uri.toString()).thenReturn("content://audiobooks/tree")
        val summary = ScanSummary(booksScanned = 3, tracksScanned = 15)
        whenever(scanner.scanFolder(any())).thenReturn(summary)

        val result = repository.scanDirectory(uri)

        assertEquals(summary, result)
        assertEquals("content://audiobooks/tree", appSettingsStore.stateFlow.value.audiobooksFolderUri)
        verify(scanner).scanFolder(uri)
    }

    @Test
    fun setSelectedTracks_clearsAndInsertsPlaylistTracks(): Unit = runBlocking {
        repository.setSelectedTracks(42L, listOf(1L, 2L, 3L))
        verify(audiobookDao).clearPlaylistTracksForBook(42L)
        verify(audiobookDao).insertPlaylistTracks(argThat {
            size == 3 && all { it.audiobookId == 42L } && map { it.trackId } == listOf(1L, 2L, 3L)
        })
    }

    @Test
    fun getCurrentTrackForAudiobook_delegatesToDao(): Unit = runBlocking {
        val track = AudiobookTrackEntity(id = 1L, audiobookId = 10L, title = "Chapter 1", fileUri = "u.mp3", trackNumber = 1)
        whenever(audiobookDao.getCurrentTrackForAudiobook(10L)).thenReturn(track)

        val result = repository.getCurrentTrackForAudiobook(10L)
        assertEquals(track, result)
        verify(audiobookDao).getCurrentTrackForAudiobook(10L)
    }

    @Test
    fun resetAudiobookProgress_delegatesToDao(): Unit = runBlocking {
        repository.resetAudiobookProgress(101L)
        verify(audiobookDao).resetAudiobookProgress(101L)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun scanCompletedEvents_emitsOnlyOnSuccessfulScan() = runTest {
        var eventsCount = 0
        val job = backgroundScope.launch {
            repository.scanCompletedEvents.collect { eventsCount++ }
        }
        runCurrent()

        // No URI configured -> null -> no event
        repository.rescanLibrary()
        runCurrent()
        assertEquals(0, eventsCount)

        // Error summary -> no event
        appSettingsStore.setAudiobooksFolderUri("content://audiobooks/my_books")
        whenever(scanner.scanFolder(any())).thenReturn(ScanSummary(errorMessage = "Permission revoked"))
        repository.rescanLibrary()
        runCurrent()
        assertEquals(0, eventsCount)

        // Successful rescan -> emits event
        whenever(scanner.scanFolder(any())).thenReturn(ScanSummary(booksScanned = 1, tracksScanned = 2))
        repository.rescanLibrary()
        runCurrent()
        assertEquals(1, eventsCount)

        // Successful scanDirectory -> emits event
        val uri = mock<Uri>()
        whenever(uri.toString()).thenReturn("content://audiobooks/new_tree")
        repository.scanDirectory(uri)
        runCurrent()
        assertEquals(2, eventsCount)

        job.cancel()
    }
}

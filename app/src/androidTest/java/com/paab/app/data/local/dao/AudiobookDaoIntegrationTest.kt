package com.paab.app.data.local.dao

import android.content.ContentResolver
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paab.app.PaabApplication
import com.paab.app.data.audiobook.AudioMetadataExtractor
import com.paab.app.data.audiobook.AudiobookStorageScanner
import com.paab.app.data.audiobook.DocumentItem
import com.paab.app.data.audiobook.DocumentTreeHelper
import com.paab.app.data.audiobook.ExtractedAudioMetadata
import com.paab.app.data.local.PaabDatabase
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.model.PlayableItem
import com.paab.app.data.repository.PlaylistRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudiobookDaoIntegrationTest {

    private lateinit var database: PaabDatabase
    private lateinit var audiobookDao: AudiobookDao
    private lateinit var playlistDao: PlaylistDao
    private lateinit var playlistRepository: PlaylistRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<PaabApplication>()
        database = Room.inMemoryDatabaseBuilder(context, PaabDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        audiobookDao = database.audiobookDao()
        playlistDao = database.playlistDao()
        playlistRepository = PlaylistRepository(playlistDao, audiobookDao, database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun isAvailableFiltering_hidesUnavailableTracksInRealSqlite() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(
                title = "Room Book",
                author = "Author",
                folderUri = "content://tree/book",
                durationSeconds = 300L
            )
        )
        val availableTrackId = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Chapter 1",
                fileUri = "content://tree/ch1.mp3",
                trackNumber = 1,
                durationSeconds = 120L,
                isAvailable = true
            )
        )
        val unavailableTrackId = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Chapter 2",
                fileUri = "content://tree/ch2.mp3",
                trackNumber = 2,
                durationSeconds = 180L,
                isAvailable = false
            )
        )

        val visibleTracks = audiobookDao.getTracksForAudiobook(bookId)
        assertEquals(listOf(availableTrackId), visibleTracks.map { it.id })

        val allTracks = audiobookDao.getAllTracksForAudiobook(bookId)
        assertEquals(listOf(availableTrackId, unavailableTrackId), allTracks.map { it.id })

        assertTrue(playlistRepository.addAudiobookToPlaylist(bookId))
        val selectedBefore = audiobookDao.getSelectedTracksForAudiobook(bookId)
        assertEquals(listOf(availableTrackId), selectedBefore.map { it.id })
        assertEquals(availableTrackId, audiobookDao.getCurrentTrackForAudiobook(bookId)?.id)

        audiobookDao.updateTrackAvailability(availableTrackId, isAvailable = false)
        assertTrue(audiobookDao.getSelectedTracksForAudiobook(bookId).isEmpty())
        assertNull(audiobookDao.getCurrentTrackForAudiobook(bookId))

        val playable = playlistRepository.getPlayableItems().single() as PlayableItem.AudiobookItem
        assertTrue(playable.selectedTracks.isEmpty())
    }

    @Test
    fun deletingTracks_cascadesPlaylistTracksAndCleansOrphanPlaylistItem() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(
                title = "Cascade Book",
                author = "Author",
                folderUri = "content://tree/cascade",
                durationSeconds = 200L
            )
        )
        val track1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Ch 1",
                fileUri = "content://tree/c1.mp3",
                trackNumber = 1,
                durationSeconds = 100L,
                isAvailable = true
            )
        )
        val track2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Ch 2",
                fileUri = "content://tree/c2.mp3",
                trackNumber = 2,
                durationSeconds = 100L,
                isAvailable = true
            )
        )

        assertTrue(playlistRepository.addAudiobookToPlaylist(bookId))
        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))

        // Non-existent track ID must be filtered out instead of triggering SQLite FK violation
        playlistRepository.syncAudiobookSelection(bookId, listOf(track1, 999_999L))
        assertEquals(listOf(track1), audiobookDao.getSelectedTrackIdsForAudiobook(bookId))

        // Delete remaining selected track -> SQLite ON DELETE CASCADE removes playlist_track link
        audiobookDao.deleteTracksByIds(listOf(track1))
        assertTrue(audiobookDao.getSelectedTrackIdsForAudiobook(bookId).isEmpty())
        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))

        audiobookDao.deleteEmptyAudiobookPlaylistItems()
        assertEquals(false, playlistDao.isAudiobookInPlaylist(bookId))
        assertEquals(listOf(track2), audiobookDao.getAllTracksForAudiobook(bookId).map { it.id })
    }

    @Test
    fun rescan_preservesCurrentTrackIdAndClearsWhenDeletedInRealSqlite() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<PaabApplication>()
        val children = mutableMapOf<String, List<DocumentItem>>(
            "root" to listOf(DocumentItem("book_dir", "Book", "vnd.android.document/directory", 0L, isDirectory = true)),
            "book_dir" to listOf(
                DocumentItem("t1", "01.mp3", "audio/mpeg", 100L, isDirectory = false, lastModified = 10L),
                DocumentItem("t2", "02.mp3", "audio/mpeg", 200L, isDirectory = false, lastModified = 20L)
            )
        )
        val scanner = AudiobookStorageScanner(
            context = context,
            audiobookDao = audiobookDao,
            metadataExtractor = object : AudioMetadataExtractor {
                override fun extract(uri: Uri, includePicture: Boolean): ExtractedAudioMetadata =
                    ExtractedAudioMetadata(durationSeconds = 120L, artist = "Author")
            },
            database = database
        ).apply {
            treeHelper = object : DocumentTreeHelper {
                override fun getTreeDocumentId(treeUri: Uri): String = "root"
                override fun queryChildren(contentResolver: ContentResolver, treeUri: Uri, parentDocId: String): List<DocumentItem> =
                    children[parentDocId].orEmpty()
                override fun buildDocumentUri(treeUri: Uri, docId: String): Uri = Uri.parse("content://tree/$docId")
            }
        }

        val treeUri = Uri.parse("content://tree/root")
        scanner.scanFolder(treeUri)
        val book = audiobookDao.getAllAudiobooks().single()
        val track2 = audiobookDao.getAllTracksForAudiobook(book.id).first { it.trackNumber == 2 }
        audiobookDao.saveTrackPlaybackState(book.id, track2.id, positionMs = 35_000L, isListened = false, updatedAtMs = 999L)

        // Rescan with both tracks -> freshBook & freshTracks preserve currentTrackId, position, and timestamp
        scanner.scanFolder(treeUri)
        assertEquals(track2.id, audiobookDao.getAudiobookById(book.id)?.currentTrackId)
        val afterRescanTrack2 = audiobookDao.getTrackById(track2.id)
        assertEquals(35_000L, afterRescanTrack2?.playbackPositionMs)
        assertEquals(999L, afterRescanTrack2?.lastUpdatedMs)

        // Delete active track2 from storage and rescan -> currentTrackId is cleared in real Room DB
        children["book_dir"] = listOf(
            DocumentItem("t1", "01.mp3", "audio/mpeg", 100L, isDirectory = false, lastModified = 10L)
        )
        scanner.scanFolder(treeUri)
        assertNull(audiobookDao.getAudiobookById(book.id)?.currentTrackId)
    }
}

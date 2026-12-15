package com.paab.app.data.local.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paab.app.data.local.PaabDatabase
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookPlaylistTrackEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.entity.EpisodeEntity
import com.paab.app.data.local.entity.PlaylistItemEntity
import com.paab.app.data.local.entity.PodcastEntity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudiobookDaoTest {

    private lateinit var database: PaabDatabase
    private lateinit var audiobookDao: AudiobookDao
    private lateinit var playlistDao: PlaylistDao
    private lateinit var podcastDao: PodcastDao
    private lateinit var episodeDao: EpisodeDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PaabDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        audiobookDao = database.audiobookDao()
        playlistDao = database.playlistDao()
        podcastDao = database.podcastDao()
        episodeDao = database.episodeDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertAndRetrieveAudiobookWithTracks() = runBlocking {
        val book = AudiobookEntity(
            title = "The Hobbit",
            author = "J.R.R. Tolkien",
            folderUri = "content://audiobooks/hobbit",
            coverUri = "content://audiobooks/hobbit/cover.jpg",
            durationSeconds = 3600
        )
        val bookId = audiobookDao.insertAudiobook(book)
        assertTrue(bookId > 0)

        val track1 = AudiobookTrackEntity(
            audiobookId = bookId,
            title = "Chapter 1",
            fileUri = "content://audiobooks/hobbit/01.mp3",
            trackNumber = 1,
            durationSeconds = 1200
        )
        val track2 = AudiobookTrackEntity(
            audiobookId = bookId,
            title = "Chapter 2",
            fileUri = "content://audiobooks/hobbit/02.mp3",
            trackNumber = 2,
            durationSeconds = 2400
        )
        audiobookDao.insertTracks(listOf(track2, track1)) // insert out of order

        val retrievedBook = audiobookDao.getAudiobookById(bookId)
        assertNotNull(retrievedBook)
        assertEquals("The Hobbit", retrievedBook?.title)
        assertEquals("J.R.R. Tolkien", retrievedBook?.author)

        val tracks = audiobookDao.getTracksForAudiobook(bookId)
        assertEquals(2, tracks.size)
        // Check order by trackNumber ASC
        assertEquals(1, tracks[0].trackNumber)
        assertEquals("Chapter 1", tracks[0].title)
        assertEquals(2, tracks[1].trackNumber)
        assertEquals("Chapter 2", tracks[1].title)
    }

    @Test
    fun chapterSelectionAndCurrentTrackInvariant() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(
                title = "Clean Code",
                author = "Robert C. Martin",
                folderUri = "content://audiobooks/clean_code"
            )
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 2", fileUri = "2.mp3", trackNumber = 2)
        )
        val t3 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 3", fileUri = "3.mp3", trackNumber = 3)
        )

        // Select chapters 1 and 3 only
        audiobookDao.clearPlaylistTracksForBook(bookId)
        audiobookDao.insertPlaylistTracks(
            listOf(
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t3)
            )
        )

        val selected = audiobookDao.getSelectedTracksForAudiobook(bookId)
        assertEquals(2, selected.size)
        assertEquals(listOf(1, 3), selected.map { it.trackNumber })

        // Initial invariant: first unlistened selected track is Ch 1
        val currentInitial = audiobookDao.getCurrentTrackForAudiobook(bookId)
        assertEquals("Ch 1", currentInitial?.title)

        // Mark Ch 1 as listened
        audiobookDao.updateTrackProgress(t1, positionMs = 5000L, isListened = true)

        // Invariant: next unlistened selected track is Ch 3 (Ch 2 was not selected)
        val currentNext = audiobookDao.getCurrentTrackForAudiobook(bookId)
        assertEquals("Ch 3", currentNext?.title)

        // Mark Ch 3 as listened
        audiobookDao.updateTrackProgress(t3, positionMs = 9000L, isListened = true)

        // All selected are listened -> invariant falls back to first selected track (Ch 1)
        val currentAllDone = audiobookDao.getCurrentTrackForAudiobook(bookId)
        assertEquals("Ch 1", currentAllDone?.title)
    }

    @Test
    fun atomicProgressReset_resetsAllTracksOfAudiobook() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Dune", author = "Frank Herbert", folderUri = "content://audiobooks/dune")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Part 1",
                fileUri = "part1.mp3",
                trackNumber = 1,
                playbackPositionMs = 12345L,
                isListened = true
            )
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Part 2",
                fileUri = "part2.mp3",
                trackNumber = 2,
                playbackPositionMs = 67890L,
                isListened = true
            )
        )

        audiobookDao.resetAudiobookProgress(bookId)

        val updatedTracks = audiobookDao.getTracksForAudiobook(bookId)
        for (track in updatedTracks) {
            assertEquals(0L, track.playbackPositionMs)
            assertFalse(track.isListened)
        }
    }

    @Test
    fun cascadeDeleteAudiobook_removesTracksAndPlaylistItems() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "1984", author = "George Orwell", folderUri = "content://audiobooks/1984")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1)
        )
        audiobookDao.insertPlaylistTrack(AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1))
        playlistDao.insertPlaylistItem(PlaylistItemEntity(audiobookId = bookId, position = 0))

        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))
        assertEquals(1, audiobookDao.getTracksForAudiobook(bookId).size)

        // Delete audiobook
        audiobookDao.deleteAudiobookById(bookId)

        assertNull(audiobookDao.getAudiobookById(bookId))
        assertEquals(0, audiobookDao.getTracksForAudiobook(bookId).size)
        assertEquals(0, audiobookDao.getSelectedTracksForAudiobook(bookId).size)
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))
    }

    @Test
    fun polymorphicPlaylistSupportsBothEpisodesAndAudiobooks() = runBlocking {
        val podcastId = podcastDao.insert(
            PodcastEntity(feedUrl = "https://example.com/feed.xml", title = "Tech Podcast")
        )
        val episodeId = episodeDao.insertEpisode(
            EpisodeEntity(
                podcastId = podcastId,
                guid = "ep-1",
                title = "Episode 1",
                audioUrl = "https://example.com/ep1.mp3"
            )
        )
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Book 1", folderUri = "content://audiobooks/b1")
        )

        playlistDao.appendEpisodeIfMissing(episodeId)
        playlistDao.appendAudiobookIfMissing(bookId)

        val items = playlistDao.getAllPlaylistItems()
        assertEquals(2, items.size)
        assertEquals(0, items[0].position)
        assertEquals(episodeId, items[0].episodeId)
        assertNull(items[0].audiobookId)
        assertEquals(1, items[1].position)
        assertEquals(bookId, items[1].audiobookId)
        assertNull(items[1].episodeId)

        assertTrue(playlistDao.isEpisodeInPlaylist(episodeId))
        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))

        // Remove audiobook only
        playlistDao.removeAudiobookFromPlaylist(bookId)
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))
        assertTrue(playlistDao.isEpisodeInPlaylist(episodeId))
    }

    @Test
    fun upsertAudiobook_preservesTracksAndPlaylistOnConflict() = runBlocking {
        val folderUri = "content://audiobooks/persistent"
        val bookId = audiobookDao.upsertAudiobook(
            AudiobookEntity(title = "Initial Title", author = "Author", folderUri = folderUri)
        )
        val trackId = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1)
        )
        audiobookDao.insertPlaylistTrack(AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = trackId))
        playlistDao.appendAudiobookIfMissing(bookId)

        // Rescan / re-import with updated title
        val reimportedId = audiobookDao.upsertAudiobook(
            AudiobookEntity(title = "Updated Title", author = "Author", folderUri = folderUri)
        )

        assertEquals(bookId, reimportedId)
        val updatedBook = audiobookDao.getAudiobookById(bookId)
        assertEquals("Updated Title", updatedBook?.title)

        // Tracks, playlist tracks, and queue items are preserved!
        assertEquals(1, audiobookDao.getTracksForAudiobook(bookId).size)
        assertEquals(1, audiobookDao.getSelectedTracksForAudiobook(bookId).size)
        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))
    }

    @Test
    fun reorderPlaylist_episodesOnly_doesNotPruneAudiobooks() = runBlocking {
        val podcastId = podcastDao.insert(
            PodcastEntity(feedUrl = "https://example.com/feed.xml", title = "Podcast")
        )
        val ep1 = episodeDao.insertEpisode(
            EpisodeEntity(podcastId = podcastId, guid = "ep-1", title = "Ep 1", audioUrl = "ep1.mp3")
        )
        val ep2 = episodeDao.insertEpisode(
            EpisodeEntity(podcastId = podcastId, guid = "ep-2", title = "Ep 2", audioUrl = "ep2.mp3")
        )
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Book", folderUri = "content://audiobooks/book")
        )

        playlistDao.appendEpisodeIfMissing(ep1)
        playlistDao.appendAudiobookIfMissing(bookId)
        playlistDao.appendEpisodeIfMissing(ep2)

        // Reorder only episodes (as existing podcast code does)
        playlistDao.reorderPlaylist(
            listOf(
                PlaylistItemEntity(episodeId = ep2, position = 0),
                PlaylistItemEntity(episodeId = ep1, position = 2)
            )
        )

        // The audiobook must STILL be in the playlist!
        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))
        val items = playlistDao.getAllPlaylistItems()
        assertTrue(items.any { it.audiobookId == bookId })
    }

    @Test
    fun playlistItemEntityValidation_enforcesExclusivity() {
        // Valid: episode only
        val epItem = PlaylistItemEntity(episodeId = 1L, position = 0)
        assertEquals(1L, epItem.episodeId)
        assertNull(epItem.audiobookId)

        // Valid: audiobook only
        val bookItem = PlaylistItemEntity(audiobookId = 2L, position = 1)
        assertEquals(2L, bookItem.audiobookId)
        assertNull(bookItem.episodeId)

        // Invalid: neither
        assertThrows(IllegalArgumentException::class.java) {
            PlaylistItemEntity(episodeId = null, audiobookId = null, position = 0)
        }

        // Invalid: both
        assertThrows(IllegalArgumentException::class.java) {
            PlaylistItemEntity(episodeId = 1L, audiobookId = 2L, position = 0)
        }
    }

    @Test
    fun getPlaylistItemsWithAudiobooks_returnsAudiobookWithRelativePath() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(
                title = "Test Book",
                author = "Author",
                folderUri = "content://audiobooks/test",
                relativePath = "Subfolder/Test Book"
            )
        )
        playlistDao.appendAudiobookIfMissing(bookId)

        val flowItems = playlistDao.getPlaylistItemsWithAudiobooksFlow().first()
        assertEquals(1, flowItems.size)
        assertEquals(bookId, flowItems[0].audiobook.id)
        assertEquals("Subfolder/Test Book", flowItems[0].audiobook.relativePath)
        assertEquals("Test Book", flowItems[0].audiobook.title)
        assertEquals(0, flowItems[0].position)

        val listItems = playlistDao.getPlaylistItemsWithAudiobooks()
        assertEquals(1, listItems.size)
        assertEquals(bookId, listItems[0].audiobook.id)
        assertEquals("Subfolder/Test Book", listItems[0].audiobook.relativePath)
        assertEquals(0, listItems[0].position)
    }

    @Test
    fun appendAudiobookIfMissing_isIdempotent() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Book Once", folderUri = "content://audiobooks/once")
        )
        val firstAppend = playlistDao.appendAudiobookIfMissing(bookId)
        assertTrue(firstAppend)
        assertEquals(1, playlistDao.getAllPlaylistItems().size)

        val secondAppend = playlistDao.appendAudiobookIfMissing(bookId)
        assertFalse(secondAppend)
        assertEquals(1, playlistDao.getAllPlaylistItems().size)
    }

    @Test
    fun isAudiobookInPlaylist_reflectsAdditionAndRemoval() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Book A", folderUri = "content://audiobooks/a")
        )
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))

        playlistDao.appendAudiobookIfMissing(bookId)
        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))

        playlistDao.removeAudiobookFromPlaylist(bookId)
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))
    }

    @Test
    fun deleteAudiobooksNotIn_prunesExcludedAudiobooksAndKeepsEpisodes() = runBlocking {
        val podcastId = podcastDao.insert(
            PodcastEntity(feedUrl = "https://example.com/feed.xml", title = "Podcast")
        )
        val ep1 = episodeDao.insertEpisode(
            EpisodeEntity(podcastId = podcastId, guid = "ep-1", title = "Ep 1", audioUrl = "ep1.mp3")
        )
        val book1 = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Book 1", folderUri = "content://audiobooks/1")
        )
        val book2 = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Book 2", folderUri = "content://audiobooks/2")
        )

        playlistDao.appendEpisodeIfMissing(ep1)
        playlistDao.appendAudiobookIfMissing(book1)
        playlistDao.appendAudiobookIfMissing(book2)

        assertEquals(3, playlistDao.getAllPlaylistItems().size)

        // Delete audiobooks not in [book1]
        playlistDao.deleteAudiobooksNotIn(listOf(book1))

        val remaining = playlistDao.getAllPlaylistItems()
        assertEquals(2, remaining.size)
        assertTrue(remaining.any { it.episodeId == ep1 })
        assertTrue(remaining.any { it.audiobookId == book1 })
        assertFalse(remaining.any { it.audiobookId == book2 })
    }

    @Test
    fun syncAudiobookSelection_withRealDatabase_atomicallyUpdatesTracksAndQueue() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Sapiens", folderUri = "content://audiobooks/sapiens")
        )
        val track1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Part 1", fileUri = "1.mp3", trackNumber = 1)
        )
        val track2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Part 2", fileUri = "2.mp3", trackNumber = 2)
        )
        val track3 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Part 3", fileUri = "3.mp3", trackNumber = 3)
        )

        val repository = com.paab.app.data.repository.PlaylistRepository(
            playlistDao = playlistDao,
            audiobookDao = audiobookDao,
            database = database
        )

        // 1. Initially: book not in queue
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))

        // 2. Select track 1 and 2: book should be added to playlist_items atomically
        repository.syncAudiobookSelection(bookId, listOf(track1, track2))

        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))
        val selectedTracks = audiobookDao.getSelectedTracksForAudiobook(bookId)
        assertEquals(listOf(track1, track2), selectedTracks.map { it.id })

        // 3. Update selection to only track 3: old tracks cleared, track 3 inserted, book stays in queue
        repository.syncAudiobookSelection(bookId, listOf(track3))

        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))
        val updatedTracks = audiobookDao.getSelectedTracksForAudiobook(bookId)
        assertEquals(listOf(track3), updatedTracks.map { it.id })

        // 4. Deselect all tracks (emptyList()): tracks cleared AND book removed from playlist_items
        repository.syncAudiobookSelection(bookId, emptyList())

        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))
        assertTrue(audiobookDao.getSelectedTracksForAudiobook(bookId).isEmpty())
    }

    @Test
    fun endToEnd_selectChapters_visibleInPlayableItemsFlow_persistsAcrossReopen(): Unit = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(folderUri = "uri://book_e2e", title = "E2E Book", author = "Author")
        )
        val track1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Chapter 1", fileUri = "1.mp3", trackNumber = 1)
        )
        val track2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Chapter 2", fileUri = "2.mp3", trackNumber = 2)
        )

        val repo = com.paab.app.data.repository.PlaylistRepository(
            playlistDao = playlistDao,
            audiobookDao = audiobookDao,
            database = database
        )

        // 1. User selects chapters 1 and 2
        repo.syncAudiobookSelection(bookId, listOf(track1, track2))

        // Verify visible in playable items flow
        val items1 = repo.getPlayableItemsFlow().first()
        assertTrue(items1.any { it is com.paab.app.data.local.model.PlayableItem.AudiobookItem && it.audiobook.id == bookId })

        // 2. User deselects all chapters
        repo.syncAudiobookSelection(bookId, emptyList())

        // Verify removed from playable items flow
        val items2 = repo.getPlayableItemsFlow().first()
        assertFalse(items2.any { it is com.paab.app.data.local.model.PlayableItem.AudiobookItem && it.audiobook.id == bookId })
    }

    @Test
    fun unavailableTracks_areFilteredFromQueries_andDeleteEmptyPlaylistItemsRemovesOrphanedQueueEntries() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Filter Book", folderUri = "content://audiobooks/filter")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Available", fileUri = "1.mp3", trackNumber = 1, isAvailable = true)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Unavailable", fileUri = "2.mp3", trackNumber = 2, isAvailable = false)
        )
        audiobookDao.insertPlaylistTracks(
            listOf(
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t2)
            )
        )
        playlistDao.appendAudiobookIfMissing(bookId)

        assertEquals(listOf(t1), audiobookDao.getTracksForAudiobook(bookId).map { it.id })
        assertEquals(listOf(t1), audiobookDao.getSelectedTracksForAudiobook(bookId).map { it.id })
        assertEquals(listOf(t1, t2), audiobookDao.getAllTracksForAudiobook(bookId).map { it.id })

        audiobookDao.deleteTracksByIds(listOf(t1, t2))
        audiobookDao.deleteEmptyAudiobookPlaylistItems()

        assertTrue(audiobookDao.getAllTracksForAudiobook(bookId).isEmpty())
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))

        audiobookDao.deleteAudiobooksByIds(listOf(bookId))
        assertNull(audiobookDao.getAudiobookById(bookId))
    }

    @Test
    fun syncAudiobookSelection_withUnavailableAndNonExistentTrackIds_filtersSafelyWithoutForeignKeyError() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "FK Safe Book", folderUri = "content://audiobooks/fk_safe")
        )
        val availableTrackId = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Valid", fileUri = "1.mp3", trackNumber = 1, isAvailable = true)
        )
        val unavailableTrackId = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Gone", fileUri = "2.mp3", trackNumber = 2, isAvailable = false)
        )

        val repo = com.paab.app.data.repository.PlaylistRepository(
            playlistDao = playlistDao,
            audiobookDao = audiobookDao,
            database = database
        )

        repo.syncAudiobookSelection(bookId, listOf(availableTrackId, unavailableTrackId, 999_999L))

        val persisted = audiobookDao.getSelectedTracksForAudiobook(bookId)
        assertEquals(listOf(availableTrackId), persisted.map { it.id })
        assertTrue(playlistDao.isAudiobookInPlaylist(bookId))
    }

    @Test
    fun currentTrack_prioritizesExplicitCurrentTrackEvenWhenEarlierChapterUnlistened() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Chapter Resume Book", folderUri = "content://audiobooks/resume")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1, isListened = false)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 2", fileUri = "2.mp3", trackNumber = 2, isListened = false)
        )
        val t3 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 3", fileUri = "3.mp3", trackNumber = 3, isListened = false)
        )
        audiobookDao.insertPlaylistTracks(
            listOf(
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t2),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t3)
            )
        )

        audiobookDao.saveTrackPlaybackState(
            audiobookId = bookId,
            trackId = t2,
            positionMs = 42_000L,
            isListened = false,
            updatedAtMs = 2_000L
        )

        val current = audiobookDao.getCurrentTrackForAudiobook(bookId)
        assertEquals(t2, current?.id)
        assertEquals(42_000L, current?.playbackPositionMs)
    }

    @Test
    fun currentTrack_fallsBackToMostRecentlyPlayedSelectedTrack_whenExplicitCurrentCleared() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Recent Progress Book", folderUri = "content://audiobooks/recent")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1, isListened = false)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 2", fileUri = "2.mp3", trackNumber = 2, isListened = false)
        )
        val t3 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 3", fileUri = "3.mp3", trackNumber = 3, isListened = false)
        )
        audiobookDao.insertPlaylistTracks(
            listOf(
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t2),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t3)
            )
        )

        audiobookDao.updateTrackProgressWithTimestamp(t1, positionMs = 10_000L, isListened = false, updatedAtMs = 1_000L)
        audiobookDao.updateTrackProgressWithTimestamp(t3, positionMs = 25_000L, isListened = false, updatedAtMs = 3_000L)
        audiobookDao.setCurrentTrackId(bookId, null)

        val current = audiobookDao.getCurrentTrackForAudiobook(bookId)
        assertEquals(t3, current?.id)
        assertEquals(25_000L, current?.playbackPositionMs)
    }

    @Test
    fun completeTrackAndAdvanceCurrent_wrapsToUnlistenedAndResetsWhenAllDone() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Advance Book", folderUri = "content://audiobooks/advance", isCollection = true)
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1, isListened = false)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 2", fileUri = "2.mp3", trackNumber = 2, isListened = false)
        )
        val t3 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 3", fileUri = "3.mp3", trackNumber = 3, isListened = false)
        )
        audiobookDao.insertPlaylistTracks(
            listOf(
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t2),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t3)
            )
        )

        val afterCh2 = audiobookDao.completeTrackAndAdvanceCurrent(bookId, t2, updatedAtMs = 1_000L)
        assertEquals(t3, afterCh2?.id)
        assertEquals(t3, audiobookDao.getCurrentTrackForAudiobook(bookId)?.id)

        // Completing final track wraps to remaining unlistened Ch 1
        val afterCh3 = audiobookDao.completeTrackAndAdvanceCurrent(bookId, t3, updatedAtMs = 2_000L)
        assertEquals(t1, afterCh3?.id)
        assertEquals(t1, audiobookDao.getCurrentTrackForAudiobook(bookId)?.id)

        // Completing Ch 1 leaves no unlistened tracks -> returns null and clears currentTrackId
        val afterCh1 = audiobookDao.completeTrackAndAdvanceCurrent(bookId, t1, updatedAtMs = 3_000L)
        assertNull(afterCh1)
        assertNull(audiobookDao.getAudiobookById(bookId)?.currentTrackId)

        audiobookDao.resetAudiobookProgress(bookId)
        val resetTracks = audiobookDao.getTracksForAudiobook(bookId)
        assertTrue(resetTracks.all { !it.isListened && it.playbackPositionMs == 0L && it.lastUpdatedMs == 0L })
    }

    @Test
    fun currentTrack_ignoresDeselectedOrUnavailableExplicitTrack() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Fallback Book", folderUri = "content://audiobooks/fallback")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1, isListened = false)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 2", fileUri = "2.mp3", trackNumber = 2, isListened = false)
        )
        audiobookDao.insertPlaylistTracks(
            listOf(
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t2)
            )
        )
        audiobookDao.setCurrentTrackId(bookId, t2)
        assertEquals(t2, audiobookDao.getCurrentTrackForAudiobook(bookId)?.id)

        audiobookDao.removePlaylistTrack(bookId, t2)
        assertEquals(t1, audiobookDao.getCurrentTrackForAudiobook(bookId)?.id)
    }

    @Test
    fun activateTrackForPlayback_clearsIsListenedSetsCurrentAndPreservesPosition() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Replay Book", folderUri = "content://audiobooks/replay")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Ch 1",
                fileUri = "1.mp3",
                trackNumber = 1,
                playbackPositionMs = 33_000L,
                isListened = true,
                lastUpdatedMs = 100L
            )
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Ch 2",
                fileUri = "2.mp3",
                trackNumber = 2,
                isListened = false,
                lastUpdatedMs = 200L
            )
        )
        audiobookDao.insertPlaylistTracks(
            listOf(
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t2)
            )
        )

        audiobookDao.activateTrackForPlayback(audiobookId = bookId, trackId = t1, updatedAtMs = 5_000L)

        val activated = audiobookDao.getTrackById(t1)
        assertFalse(activated!!.isListened)
        assertEquals(33_000L, activated.playbackPositionMs)
        assertEquals(5_000L, activated.lastUpdatedMs)
        assertEquals(t1, audiobookDao.getAudiobookById(bookId)?.currentTrackId)
        assertEquals(t1, audiobookDao.getCurrentTrackForAudiobook(bookId)?.id)
    }

    @Test
    fun saveTrackPlaybackStateIfUnlistened_ignoresCompletedTrackAndDoesNotRevertCurrentTrackId() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Completed Guard Book", folderUri = "content://audiobooks/guard")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 2", fileUri = "2.mp3", trackNumber = 2)
        )
        audiobookDao.insertPlaylistTracks(
            listOf(
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t1),
                AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = t2)
            )
        )

        audiobookDao.completeTrackAndAdvanceCurrent(bookId, t1, updatedAtMs = 1_000L)
        assertEquals(t2, audiobookDao.getAudiobookById(bookId)?.currentTrackId)

        // Late save from Ch 1 must NOT revert isListened or currentTrackId back to t1
        val saved = audiobookDao.saveTrackPlaybackStateIfUnlistened(
            audiobookId = bookId,
            trackId = t1,
            positionMs = 45_000L,
            updatedAtMs = 2_000L
        )
        assertFalse(saved)
        val track1 = audiobookDao.getTrackById(t1)
        assertTrue(track1!!.isListened)
        assertEquals(0L, track1.playbackPositionMs)
        assertEquals(t2, audiobookDao.getAudiobookById(bookId)?.currentTrackId)
    }

    @Test
    fun setCurrentTrackId_withSameId_doesNotTriggerDuplicateFlowEmission() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Flow Guard Book", folderUri = "content://audiobooks/flow_guard")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 1", fileUri = "1.mp3", trackNumber = 1)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Ch 2", fileUri = "2.mp3", trackNumber = 2)
        )

        val emissions = Channel<Long?>(Channel.UNLIMITED)
        val job = launch {
            audiobookDao.getAudiobookByIdFlow(bookId).collect { book ->
                emissions.send(book?.currentTrackId)
            }
        }
        try {
            assertEquals(null, withTimeout(2_000L) { emissions.receive() })

            audiobookDao.setCurrentTrackId(bookId, t1)
            assertEquals(t1, withTimeout(2_000L) { emissions.receive() })

            // Repeating the same trackId must be a SQL no-op (WHERE currentTrackId IS NOT :trackId)
            audiobookDao.setCurrentTrackId(bookId, t1)
            audiobookDao.setCurrentTrackId(bookId, t2)
            assertEquals(t2, withTimeout(2_000L) { emissions.receive() })
            assertTrue(emissions.isEmpty)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun completeAudiobookTrack_transactionAtomicallyRemovesFromPlaylistAndResetsProgress() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Atomic Reset Book", folderUri = "content://audiobooks/atomic_reset")
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Only Chapter",
                fileUri = "1.mp3",
                trackNumber = 1,
                playbackPositionMs = 15_000L,
                isListened = false,
                lastUpdatedMs = 500L
            )
        )
        val repo = com.paab.app.data.repository.PlaylistRepository(
            playlistDao = playlistDao,
            audiobookDao = audiobookDao,
            database = database
        )
        repo.addAudiobookToPlaylist(bookId)
        audiobookDao.setCurrentTrackId(bookId, t1)

        val next = repo.completeAudiobookTrack(bookId, t1, updatedAtMs = 1_000L)
        assertNull(next)
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))
        assertTrue(audiobookDao.getSelectedTracksForAudiobook(bookId).isEmpty())
        assertNull(audiobookDao.getAudiobookById(bookId)?.currentTrackId)
        val track = audiobookDao.getTrackById(t1)
        assertFalse(track!!.isListened)
        assertEquals(0L, track.playbackPositionMs)
        assertEquals(0L, track.lastUpdatedMs)
    }

    @Test
    fun completeTrackAndAdvanceCurrent_chapteredNovel_skipsListenedForwardAndFinishesAtLastSelected() = runBlocking {
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Novel Book", folderUri = "content://audiobooks/novel", isCollection = false)
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Глава 1", fileUri = "1.mp3", trackNumber = 1, isListened = false)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Глава 2", fileUri = "2.mp3", trackNumber = 2, isListened = false)
        )
        val t3 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Глава 3", fileUri = "3.mp3", trackNumber = 3, isListened = true)
        )
        val t4 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Глава 4", fileUri = "4.mp3", trackNumber = 4, isListened = false)
        )
        val t5 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Глава 5", fileUri = "5.mp3", trackNumber = 5, isListened = false)
        )
        audiobookDao.insertPlaylistTracks(
            listOf(t1, t2, t3, t4, t5).map { AudiobookPlaylistTrackEntity(audiobookId = bookId, trackId = it) }
        )

        // Completing Ch2 skips already-listened Ch3 forward and advances to Ch4 (without jumping back to Ch1)
        val afterCh2 = audiobookDao.completeTrackAndAdvanceCurrent(bookId, t2, updatedAtMs = 1_000L)
        assertEquals(t4, afterCh2?.id)
        assertEquals(t4, audiobookDao.getCurrentTrackForAudiobook(bookId)?.id)

        // Finishing last selected Ch5 ends the novel even though Ch1 and Ch4 remain unlistened
        val afterCh5 = audiobookDao.completeTrackAndAdvanceCurrent(bookId, t5, updatedAtMs = 2_000L)
        assertNull(afterCh5)
        assertNull(audiobookDao.getAudiobookById(bookId)?.currentTrackId)
    }

    @Test
    fun novelCompletionAndManualRemoval_resetProgressSoReaddStartsAtZero() = runBlocking {
        val repo = com.paab.app.data.repository.PlaylistRepository(
            playlistDao = playlistDao,
            audiobookDao = audiobookDao,
            database = database
        )
        val bookId = audiobookDao.insertAudiobook(
            AudiobookEntity(title = "Novel Reset Book", folderUri = "content://audiobooks/novel_reset", isCollection = false)
        )
        val t1 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Глава 1", fileUri = "1.mp3", trackNumber = 1, playbackPositionMs = 20_000L, lastUpdatedMs = 100L)
        )
        val t2 = audiobookDao.insertTrack(
            AudiobookTrackEntity(audiobookId = bookId, title = "Глава 2", fileUri = "2.mp3", trackNumber = 2, playbackPositionMs = 12_000L, lastUpdatedMs = 200L)
        )
        repo.addAudiobookToPlaylist(bookId)

        // 1. Finishing final chapter of novel resets all chapters (including skipped Ch1) and removes from queue
        assertNull(repo.completeAudiobookTrack(bookId, t2, updatedAtMs = 1_000L))
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))
        repo.addAudiobookToPlaylist(bookId)
        val afterCompletionReadd = audiobookDao.getCurrentTrackForAudiobook(bookId)
        assertEquals(t1, afterCompletionReadd?.id)
        assertEquals(0L, afterCompletionReadd?.playbackPositionMs)

        // 2. Manual removal while mid-Ch2 also resets progress so re-adding starts from Ch1 at 0ms
        audiobookDao.saveTrackPlaybackState(bookId, t2, positionMs = 45_000L, isListened = false, updatedAtMs = 3_000L)
        repo.removeAudiobookFromPlaylist(bookId)
        assertFalse(playlistDao.isAudiobookInPlaylist(bookId))
        assertNull(audiobookDao.getAudiobookById(bookId)?.currentTrackId)

        repo.addAudiobookToPlaylist(bookId)
        val afterManualReadd = audiobookDao.getCurrentTrackForAudiobook(bookId)
        assertEquals(t1, afterManualReadd?.id)
        assertEquals(0L, afterManualReadd?.playbackPositionMs)
    }
}

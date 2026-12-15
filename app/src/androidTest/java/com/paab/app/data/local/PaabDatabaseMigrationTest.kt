package com.paab.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.entity.PendingShareImportEntity
import com.paab.app.data.local.entity.ShareImportStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Version 1 data survives the first Share-import schema migration. */
@RunWith(AndroidJUnit4::class)
class PaabDatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PaabDatabase::class.java
    )

    private var database: PaabDatabase? = null

    @After
    fun tearDown() {
        database?.close()
        ApplicationProvider.getApplicationContext<Context>().deleteDatabase(TEST_DATABASE)
    }

    @Test
    fun version1Schema_migratesToVersion2WithoutLosingExistingData() = runBlocking {
        helper.createDatabase(TEST_DATABASE, 1).apply {
            insertVersion1Fixture()
            close()
        }

        helper.runMigrationsAndValidate(
            TEST_DATABASE,
            2,
            true,
            PaabDatabaseMigrations.MIGRATION_1_2
        ).close()

        database = Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(),
            PaabDatabase::class.java,
            TEST_DATABASE
        ).addMigrations(*ALL_MIGRATIONS).build()

        val podcast = database!!.podcastDao().getPodcastById(PODCAST_ID)
        val episode = database!!.episodeDao().getEpisodeById(EPISODE_ID)
        val playlist = database!!.playlistDao().getAllPlaylistItems()
        val pendingImports = database!!.pendingShareImportDao().getByStatuses(
            listOf(ShareImportStatus.ENQUEUED, ShareImportStatus.COPYING, ShareImportStatus.IMPORTING)
        )

        assertNotNull(podcast)
        assertEquals("Migration fixture", podcast!!.title)
        assertNotNull(episode)
        assertEquals("Fixture episode", episode!!.title)
        assertEquals(PODCAST_ID, episode.podcastId)
        assertEquals(listOf(EPISODE_ID), playlist.map { it.episodeId })
        assertEquals(emptyList<Any>(), pendingImports)

        val pendingShare = PendingShareImportEntity(
            token = "migration-share-token",
            payload = "content://test/audio/1",
            title = "Shared audio",
            status = ShareImportStatus.COPYING,
            sourceUri = "content://test/audio/1",
            copyPath = "/data/user/0/com.paab.app/files/share-imports/migration-share-token.audio",
            attempts = 1,
            batchId = "migration-batch",
            fingerprint = "migration-fingerprint",
            progressBytes = 512,
            totalBytes = 1024,
            createdAt = 100L,
            updatedAt = 200L
        )
        database!!.pendingShareImportDao().insertIfMissing(pendingShare)
        database!!.close()
        database = Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(),
            PaabDatabase::class.java,
            TEST_DATABASE
        ).addMigrations(*ALL_MIGRATIONS).build()
        val restoredShare = database!!.pendingShareImportDao().getByToken(pendingShare.token)
        assertEquals(ShareImportStatus.COPYING, restoredShare?.status)
        assertEquals(pendingShare.copyPath, restoredShare?.copyPath)
        assertEquals(512L, restoredShare?.progressBytes)
        database!!.pendingShareImportDao().updateStatus(
            token = pendingShare.token,
            status = ShareImportStatus.FAILED,
            error = "Import cancelled.",
            attempts = pendingShare.attempts,
            updatedAt = 300L
        )
        val lateProgressUpdate = database!!.pendingShareImportDao().updateCopyProgress(
            token = pendingShare.token,
            status = ShareImportStatus.IMPORTING,
            copyPath = pendingShare.copyPath,
            progressBytes = 1024L,
            totalBytes = 1024L,
            error = null,
            updatedAt = 400L
        )
        assertEquals(0, lateProgressUpdate)
        assertEquals(ShareImportStatus.FAILED, database!!.pendingShareImportDao().getByToken(pendingShare.token)?.status)
    }

    @Test
    fun version2Schema_migratesToVersion3WithoutLosingExistingData() = runBlocking {
        helper.createDatabase(TEST_DATABASE, 2).apply {
            insertVersion2Fixture()
            close()
        }

        helper.runMigrationsAndValidate(
            TEST_DATABASE,
            3,
            true,
            PaabDatabaseMigrations.MIGRATION_2_3
        ).close()

        database = Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(),
            PaabDatabase::class.java,
            TEST_DATABASE
        ).addMigrations(*ALL_MIGRATIONS).build()

        val podcast = database!!.podcastDao().getPodcastById(PODCAST_ID)
        val episode = database!!.episodeDao().getEpisodeById(EPISODE_ID)
        val playlist = database!!.playlistDao().getAllPlaylistItems()
        val pendingShare = database!!.pendingShareImportDao().getByToken("v2-token")

        assertNotNull(podcast)
        assertEquals("Migration fixture", podcast!!.title)
        assertNotNull(episode)
        assertEquals("Fixture episode", episode!!.title)
        assertEquals(1, playlist.size)
        assertEquals(EPISODE_ID, playlist[0].episodeId)
        assertNull(playlist[0].audiobookId)
        assertNotNull(pendingShare)
        assertEquals(ShareImportStatus.COPYING, pendingShare?.status)

        val bookId = database!!.audiobookDao().insertAudiobook(
            AudiobookEntity(
                title = "Migrated Book",
                author = "Author",
                folderUri = "content://audiobooks/migrated"
            )
        )
        database!!.audiobookDao().insertTrack(
            AudiobookTrackEntity(
                audiobookId = bookId,
                title = "Chapter 1",
                fileUri = "content://audiobooks/migrated/1.mp3",
                trackNumber = 1
            )
        )
        database!!.playlistDao().appendAudiobookIfMissing(bookId)
        val updatedPlaylist = database!!.playlistDao().getAllPlaylistItems()
        assertEquals(2, updatedPlaylist.size)
        assertEquals(bookId, updatedPlaylist[1].audiobookId)
    }

    @Test
    fun version5Schema_migratesToVersion6WithoutLosingExistingData() = runBlocking {
        helper.createDatabase(TEST_DATABASE, 5).apply {
            insertVersion5AudiobookFixture()
            close()
        }

        helper.runMigrationsAndValidate(
            TEST_DATABASE,
            6,
            true,
            PaabDatabaseMigrations.MIGRATION_5_6
        ).close()

        database = Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(),
            PaabDatabase::class.java,
            TEST_DATABASE
        ).addMigrations(*ALL_MIGRATIONS).build()

        val migratedBook = database!!.audiobookDao().getAudiobookById(10L)
        assertNotNull(migratedBook)
        assertEquals("V5 Audiobook", migratedBook!!.title)
        assertNull(migratedBook.currentTrackId)

        val migratedTracks = database!!.audiobookDao().getTracksForAudiobook(10L)
        assertEquals(2, migratedTracks.size)
        assertEquals(45_000L, migratedTracks[1].playbackPositionMs)
        assertEquals(0L, migratedTracks[1].lastUpdatedMs)

        database!!.audiobookDao().saveTrackPlaybackState(
            audiobookId = 10L,
            trackId = 102L,
            positionMs = 60_000L,
            isListened = false,
            updatedAtMs = 5_000L
        )
        val current = database!!.audiobookDao().getCurrentTrackForAudiobook(10L)
        assertEquals(102L, current?.id)
        assertEquals(60_000L, current?.playbackPositionMs)
    }

    @Test
    fun version6Schema_migratesToVersion7WithoutLosingExistingData() = runBlocking {
        helper.createDatabase(TEST_DATABASE, 6).apply {
            insertVersion6AudiobookFixture()
            close()
        }

        helper.runMigrationsAndValidate(
            TEST_DATABASE,
            7,
            true,
            PaabDatabaseMigrations.MIGRATION_6_7
        ).close()

        database = Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(),
            PaabDatabase::class.java,
            TEST_DATABASE
        ).addMigrations(*ALL_MIGRATIONS).build()

        val migratedBook = database!!.audiobookDao().getAudiobookById(20L)
        assertNotNull(migratedBook)
        assertEquals("V6 Audiobook", migratedBook!!.title)
        assertEquals(201L, migratedBook.currentTrackId)
        assertEquals(false, migratedBook.isCollection)
    }

    private fun SupportSQLiteDatabase.insertVersion6AudiobookFixture() {
        execSQL(
            """INSERT INTO audiobooks
               (id, title, author, folderUri, coverUri, durationSeconds, isSingleFile, addedAt, relativePath, currentTrackId)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(20L, "V6 Audiobook", "Author", "content://v6/book", null, 600L, 0, 1_000L, "Author/V6 Audiobook", 201L)
        )
        execSQL(
            """INSERT INTO audiobook_tracks
               (id, audiobookId, title, fileUri, trackNumber, durationSeconds, playbackPositionMs, isListened, isAvailable, fileSizeBytes, lastModifiedMs, lastUpdatedMs)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(201L, 20L, "Ch 1", "content://v6/book/1.mp3", 1, 300L, 25_000L, 0, 1, 1024L, 100L, 500L)
        )
    }

    private fun SupportSQLiteDatabase.insertVersion5AudiobookFixture() {
        execSQL(
            """INSERT INTO audiobooks
               (id, title, author, folderUri, coverUri, durationSeconds, isSingleFile, addedAt, relativePath)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(10L, "V5 Audiobook", "Author", "content://v5/book", null, 600L, 0, 1_000L, "Author/V5 Audiobook")
        )
        execSQL(
            """INSERT INTO audiobook_tracks
               (id, audiobookId, title, fileUri, trackNumber, durationSeconds, playbackPositionMs, isListened, isAvailable, fileSizeBytes, lastModifiedMs)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(101L, 10L, "Ch 1", "content://v5/book/1.mp3", 1, 300L, 0L, 0, 1, 1024L, 100L)
        )
        execSQL(
            """INSERT INTO audiobook_tracks
               (id, audiobookId, title, fileUri, trackNumber, durationSeconds, playbackPositionMs, isListened, isAvailable, fileSizeBytes, lastModifiedMs)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(102L, 10L, "Ch 2", "content://v5/book/2.mp3", 2, 300L, 45_000L, 0, 1, 1024L, 200L)
        )
        execSQL(
            "INSERT INTO audiobook_playlist_tracks (audiobookId, trackId, addedAt) VALUES (?, ?, ?)",
            arrayOf(10L, 101L, 1_000L)
        )
        execSQL(
            "INSERT INTO audiobook_playlist_tracks (audiobookId, trackId, addedAt) VALUES (?, ?, ?)",
            arrayOf(10L, 102L, 1_000L)
        )
        execSQL(
            "INSERT INTO playlist_items (id, audiobookId, position) VALUES (?, ?, ?)",
            arrayOf(1L, 10L, 0)
        )
    }

    private fun SupportSQLiteDatabase.insertVersion2Fixture() {
        insertVersion1Fixture()
        execSQL(
            """INSERT INTO pending_share_imports
               (token, payload, title, status, sourceUri, copyPath, error, attempts, batchId,
                fingerprint, progressBytes, totalBytes, completionAcknowledged, createdAt, updatedAt)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(
                "v2-token", "content://test/share", "V2 Share", "COPYING", "content://test/share",
                "/tmp/v2.audio", null, 1, "v2-batch", "v2-fp", 256L, 1024L, 0, 100L, 200L
            )
        )
    }

    private fun SupportSQLiteDatabase.insertVersion1Fixture() {
        execSQL(
            """INSERT INTO podcasts
               (id, feedUrl, title, description, author, artworkUrl, link, lastBuildDate, lastRefreshedAt)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(PODCAST_ID, "https://test.invalid/feed", "Migration fixture", "", "", "", "", "", 1L)
        )
        execSQL(
            """INSERT INTO episodes
               (id, podcastId, guid, title, description, audioUrl, durationSeconds, publishedAt,
                publishedAtString, isListened, playbackPositionMs, isDownloaded, localFilePath)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(
                EPISODE_ID, PODCAST_ID, "migration-guid", "Fixture episode", "",
                "https://test.invalid/audio.mp3", 0L, 0L, "", 0, 0L, 0, null
            )
        )
        execSQL(
            "INSERT INTO playlist_items (id, episodeId, position) VALUES (?, ?, ?)",
            arrayOf(1L, EPISODE_ID, 0)
        )
    }

    private companion object {
        const val TEST_DATABASE = "paab-migration-test"
        const val PODCAST_ID = 101L
        const val EPISODE_ID = 201L
        val ALL_MIGRATIONS = arrayOf(
            PaabDatabaseMigrations.MIGRATION_1_2,
            PaabDatabaseMigrations.MIGRATION_2_3,
            PaabDatabaseMigrations.MIGRATION_3_4,
            PaabDatabaseMigrations.MIGRATION_4_5,
            PaabDatabaseMigrations.MIGRATION_5_6,
            PaabDatabaseMigrations.MIGRATION_6_7
        )
    }
}

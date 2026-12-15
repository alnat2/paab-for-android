package com.paab.app.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookPlaylistTrackEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AudiobookDao {

    // --- Audiobooks ---

    @Upsert
    suspend fun upsertAudiobook(audiobook: AudiobookEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAudiobook(audiobook: AudiobookEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAudiobooks(audiobooks: List<AudiobookEntity>): List<Long>

    @Update
    suspend fun updateAudiobook(audiobook: AudiobookEntity)

    @Delete
    suspend fun deleteAudiobook(audiobook: AudiobookEntity)

    @Query("DELETE FROM audiobooks WHERE id = :audiobookId")
    suspend fun deleteAudiobookById(audiobookId: Long)

    @Query("DELETE FROM audiobooks")
    suspend fun deleteAllAudiobooks()

    @Query("DELETE FROM audiobooks WHERE folderUri NOT IN (:retainedFolderUris)")
    suspend fun deleteAudiobooksNotIn(retainedFolderUris: List<String>)

    @Query("DELETE FROM audiobooks WHERE id IN (:audiobookIds)")
    suspend fun deleteAudiobooksByIds(audiobookIds: List<Long>)

    @Query("SELECT * FROM audiobooks WHERE id = :audiobookId")
    suspend fun getAudiobookById(audiobookId: Long): AudiobookEntity?

    @Query("SELECT * FROM audiobooks WHERE id = :audiobookId")
    fun getAudiobookByIdFlow(audiobookId: Long): Flow<AudiobookEntity?>

    @Query("SELECT * FROM audiobooks WHERE folderUri = :folderUri")
    suspend fun getAudiobookByFolderUri(folderUri: String): AudiobookEntity?

    @Query("SELECT * FROM audiobooks ORDER BY title ASC")
    suspend fun getAllAudiobooks(): List<AudiobookEntity>

    @Query("SELECT * FROM audiobooks ORDER BY title ASC")
    fun getAllAudiobooksFlow(): Flow<List<AudiobookEntity>>

    @Query("SELECT COUNT(*) FROM audiobooks")
    suspend fun getAudiobookCount(): Int

    // --- Tracks ---

    @Upsert
    suspend fun upsertTrack(track: AudiobookTrackEntity): Long

    @Upsert
    suspend fun upsertTracks(tracks: List<AudiobookTrackEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTrack(track: AudiobookTrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTracks(tracks: List<AudiobookTrackEntity>): List<Long>

    @Update
    suspend fun updateTrack(track: AudiobookTrackEntity)

    @Update
    suspend fun updateTracks(tracks: List<AudiobookTrackEntity>)

    @Query("SELECT * FROM audiobook_tracks WHERE audiobookId = :audiobookId AND fileUri = :fileUri")
    suspend fun getTrackByFileUri(audiobookId: Long, fileUri: String): AudiobookTrackEntity?

    @Query("UPDATE audiobook_tracks SET playbackPositionMs = :positionMs, isListened = :isListened WHERE id = :trackId")
    suspend fun updateTrackProgress(trackId: Long, positionMs: Long, isListened: Boolean)

    @Query("UPDATE audiobook_tracks SET playbackPositionMs = :positionMs, isListened = :isListened, lastUpdatedMs = :updatedAtMs WHERE id = :trackId")
    suspend fun updateTrackProgressWithTimestamp(trackId: Long, positionMs: Long, isListened: Boolean, updatedAtMs: Long)

    @Query("UPDATE audiobook_tracks SET playbackPositionMs = :positionMs, lastUpdatedMs = :updatedAtMs WHERE id = :trackId AND isListened = 0")
    suspend fun updateUnlistenedTrackPosition(trackId: Long, positionMs: Long, updatedAtMs: Long): Int

    @Query("UPDATE audiobook_tracks SET isListened = 0, lastUpdatedMs = :updatedAtMs WHERE id = :trackId")
    suspend fun markTrackActiveForPlayback(trackId: Long, updatedAtMs: Long)

    @Query("UPDATE audiobooks SET currentTrackId = :trackId WHERE id = :audiobookId AND currentTrackId IS NOT :trackId")
    suspend fun setCurrentTrackId(audiobookId: Long, trackId: Long?)

    @Transaction
    suspend fun saveTrackPlaybackState(
        audiobookId: Long,
        trackId: Long,
        positionMs: Long,
        isListened: Boolean,
        updatedAtMs: Long
    ) {
        updateTrackProgressWithTimestamp(trackId, positionMs, isListened, updatedAtMs)
        if (!isListened) {
            setCurrentTrackId(audiobookId, trackId)
        }
    }

    @Transaction
    suspend fun saveTrackPlaybackStateIfUnlistened(
        audiobookId: Long,
        trackId: Long,
        positionMs: Long,
        updatedAtMs: Long
    ): Boolean {
        val updated = updateUnlistenedTrackPosition(trackId, positionMs, updatedAtMs)
        if (updated > 0) {
            setCurrentTrackId(audiobookId, trackId)
            return true
        }
        return false
    }

    @Transaction
    suspend fun activateTrackForPlayback(audiobookId: Long, trackId: Long, updatedAtMs: Long) {
        setCurrentTrackId(audiobookId, trackId)
        markTrackActiveForPlayback(trackId, updatedAtMs)
    }

    @Query("UPDATE audiobook_tracks SET isAvailable = :isAvailable WHERE id = :trackId")
    suspend fun updateTrackAvailability(trackId: Long, isAvailable: Boolean)

    @Query("SELECT * FROM audiobook_tracks WHERE id = :trackId")
    suspend fun getTrackById(trackId: Long): AudiobookTrackEntity?

    @Query("SELECT * FROM audiobook_tracks WHERE audiobookId = :audiobookId AND isAvailable = 1 ORDER BY trackNumber ASC")
    suspend fun getTracksForAudiobook(audiobookId: Long): List<AudiobookTrackEntity>

    @Query("SELECT * FROM audiobook_tracks WHERE audiobookId = :audiobookId AND isAvailable = 1 ORDER BY trackNumber ASC")
    fun getTracksForAudiobookFlow(audiobookId: Long): Flow<List<AudiobookTrackEntity>>

    @Query("SELECT * FROM audiobook_tracks WHERE audiobookId = :audiobookId ORDER BY trackNumber ASC")
    suspend fun getAllTracksForAudiobook(audiobookId: Long): List<AudiobookTrackEntity>

    @Query("DELETE FROM audiobook_tracks WHERE id IN (:trackIds)")
    suspend fun deleteTracksByIds(trackIds: List<Long>)

    @Query("DELETE FROM audiobook_tracks WHERE audiobookId = :audiobookId")
    suspend fun deleteTracksForAudiobook(audiobookId: Long)

    // --- Playlist Tracks (Selected chapters) ---

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistTrack(playlistTrack: AudiobookPlaylistTrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistTracks(playlistTracks: List<AudiobookPlaylistTrackEntity>)

    @Query("DELETE FROM audiobook_playlist_tracks WHERE audiobookId = :audiobookId AND trackId = :trackId")
    suspend fun removePlaylistTrack(audiobookId: Long, trackId: Long)

    @Query("DELETE FROM audiobook_playlist_tracks WHERE audiobookId = :audiobookId")
    suspend fun clearPlaylistTracksForBook(audiobookId: Long)

    @Query("SELECT trackId FROM audiobook_playlist_tracks WHERE audiobookId = :audiobookId")
    suspend fun getSelectedTrackIdsForAudiobook(audiobookId: Long): List<Long>

    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.audiobookId = :audiobookId AND t.isAvailable = 1
        ORDER BY t.trackNumber ASC
    """)
    suspend fun getSelectedTracksForAudiobook(audiobookId: Long): List<AudiobookTrackEntity>

    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.audiobookId = :audiobookId AND t.isAvailable = 1
        ORDER BY t.trackNumber ASC
    """)
    fun getSelectedTracksForAudiobookFlow(audiobookId: Long): Flow<List<AudiobookTrackEntity>>

    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        INNER JOIN playlist_items p ON pt.audiobookId = p.audiobookId
        WHERE t.isAvailable = 1
    """)
    fun getPlaylistAudiobookTracksFlow(): Flow<List<AudiobookTrackEntity>>

    @Query("""
        DELETE FROM playlist_items
        WHERE audiobookId IS NOT NULL
        AND NOT EXISTS (
            SELECT 1 FROM audiobook_playlist_tracks pt
            WHERE pt.audiobookId = playlist_items.audiobookId
        )
    """)
    suspend fun deleteEmptyAudiobookPlaylistItems()

    // Invariant (aligned with mda ListQueue):
    // 1) Explicit active chapter on audiobooks.currentTrackId (if selected, available, unlistened)
    // 2) Most recently played selected unlistened chapter (lastUpdatedMs DESC)
    // 3) First unlistened selected chapter (trackNumber ASC)
    // 4) Fallback to first selected chapter if all are listened
    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        INNER JOIN audiobooks a ON a.id = pt.audiobookId
        WHERE pt.audiobookId = :audiobookId
          AND t.id = a.currentTrackId
          AND t.isListened = 0
          AND t.isAvailable = 1
        LIMIT 1
    """)
    suspend fun getExplicitCurrentSelectedTrack(audiobookId: Long): AudiobookTrackEntity?

    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.audiobookId = :audiobookId
          AND t.isListened = 0
          AND t.isAvailable = 1
          AND t.lastUpdatedMs > 0
        ORDER BY t.lastUpdatedMs DESC, t.trackNumber ASC, t.id ASC
        LIMIT 1
    """)
    suspend fun getMostRecentlyPlayedSelectedTrack(audiobookId: Long): AudiobookTrackEntity?

    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.audiobookId = :audiobookId AND t.isListened = 0 AND t.isAvailable = 1
        ORDER BY t.trackNumber ASC, t.id ASC
        LIMIT 1
    """)
    suspend fun getFirstUnlistenedSelectedTrack(audiobookId: Long): AudiobookTrackEntity?

    @Query("SELECT isCollection FROM audiobooks WHERE id = :audiobookId")
    suspend fun isCollectionBook(audiobookId: Long): Boolean?

    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.audiobookId = :audiobookId AND t.isListened = 0 AND t.isAvailable = 1
        ORDER BY
            CASE WHEN t.trackNumber > COALESCE((SELECT trackNumber FROM audiobook_tracks WHERE id = :completedTrackId), 0) THEN 0 ELSE 1 END,
            t.trackNumber ASC,
            t.id ASC
        LIMIT 1
    """)
    suspend fun getNextUnlistenedSelectedTrackAfter(audiobookId: Long, completedTrackId: Long): AudiobookTrackEntity?

    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        INNER JOIN audiobook_tracks c ON c.id = :completedTrackId
        WHERE pt.audiobookId = :audiobookId
          AND t.isListened = 0
          AND t.isAvailable = 1
          AND (t.trackNumber > c.trackNumber OR (t.trackNumber = c.trackNumber AND t.id > c.id))
        ORDER BY t.trackNumber ASC, t.id ASC
        LIMIT 1
    """)
    suspend fun getNextForwardUnlistenedSelectedTrackAfter(audiobookId: Long, completedTrackId: Long): AudiobookTrackEntity?

    @Query("""
        SELECT t.* FROM audiobook_tracks t
        INNER JOIN audiobook_playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.audiobookId = :audiobookId AND t.isAvailable = 1
        ORDER BY t.trackNumber ASC, t.id ASC
        LIMIT 1
    """)
    suspend fun getFirstSelectedTrack(audiobookId: Long): AudiobookTrackEntity?

    @Transaction
    suspend fun getCurrentTrackForAudiobook(audiobookId: Long): AudiobookTrackEntity? {
        return getExplicitCurrentSelectedTrack(audiobookId)
            ?: getMostRecentlyPlayedSelectedTrack(audiobookId)
            ?: getFirstUnlistenedSelectedTrack(audiobookId)
            ?: getFirstSelectedTrack(audiobookId)
    }

    @Transaction
    suspend fun completeTrackAndAdvanceCurrent(
        audiobookId: Long,
        completedTrackId: Long,
        updatedAtMs: Long
    ): AudiobookTrackEntity? {
        updateTrackProgressWithTimestamp(
            trackId = completedTrackId,
            positionMs = 0L,
            isListened = true,
            updatedAtMs = updatedAtMs
        )
        val isCollection = isCollectionBook(audiobookId) ?: false
        val nextTrack = if (isCollection) {
            getNextUnlistenedSelectedTrackAfter(audiobookId, completedTrackId)
        } else {
            getNextForwardUnlistenedSelectedTrackAfter(audiobookId, completedTrackId)
        }
        setCurrentTrackId(audiobookId, nextTrack?.id)
        return nextTrack
    }

    // --- Atomic Progress Reset (ABK-10) ---

    @Query("UPDATE audiobook_tracks SET playbackPositionMs = 0, isListened = 0, lastUpdatedMs = 0 WHERE audiobookId = :audiobookId")
    suspend fun resetAudiobookTracksProgress(audiobookId: Long)

    @Transaction
    suspend fun resetAudiobookProgress(audiobookId: Long) {
        resetAudiobookTracksProgress(audiobookId)
        setCurrentTrackId(audiobookId, null)
    }
}

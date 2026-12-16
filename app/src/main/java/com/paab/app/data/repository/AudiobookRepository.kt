package com.paab.app.data.repository

import android.net.Uri
import com.paab.app.data.audiobook.AudiobookStorageScanner
import com.paab.app.data.audiobook.ScanSummary
import com.paab.app.data.local.dao.AudiobookDao
import com.paab.app.data.local.entity.AudiobookEntity
import com.paab.app.data.local.entity.AudiobookPlaylistTrackEntity
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.data.local.preferences.AppSettingsStore
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class AudiobookRepository @Inject constructor(
    private val audiobookDao: AudiobookDao,
    private val scanner: AudiobookStorageScanner,
    private val appSettingsStore: AppSettingsStore
) {
    val audiobooksFlow: Flow<List<AudiobookEntity>> = audiobookDao.getAllAudiobooksFlow()

    private val _scanCompletedEvents = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val scanCompletedEvents: SharedFlow<Unit> = _scanCompletedEvents.asSharedFlow()

    suspend fun getAllAudiobooks(): List<AudiobookEntity> = audiobookDao.getAllAudiobooks()

    suspend fun getAudiobookById(id: Long): AudiobookEntity? = audiobookDao.getAudiobookById(id)

    fun getAudiobookByIdFlow(id: Long): Flow<AudiobookEntity?> = audiobookDao.getAudiobookByIdFlow(id)

    suspend fun getTracksForAudiobook(id: Long): List<AudiobookTrackEntity> =
        audiobookDao.getTracksForAudiobook(id)

    fun getTracksForAudiobookFlow(id: Long): Flow<List<AudiobookTrackEntity>> =
        audiobookDao.getTracksForAudiobookFlow(id)

    suspend fun getSelectedTracksForAudiobook(id: Long): List<AudiobookTrackEntity> =
        audiobookDao.getSelectedTracksForAudiobook(id)

    fun getSelectedTracksForAudiobookFlow(id: Long): Flow<List<AudiobookTrackEntity>> =
        audiobookDao.getSelectedTracksForAudiobookFlow(id)

    suspend fun setSelectedTracks(audiobookId: Long, trackIds: List<Long>) {
        audiobookDao.clearPlaylistTracksForBook(audiobookId)
        val now = System.currentTimeMillis()
        val entries = trackIds.map { AudiobookPlaylistTrackEntity(audiobookId = audiobookId, trackId = it, addedAt = now) }
        audiobookDao.insertPlaylistTracks(entries)
    }

    suspend fun getCurrentTrackForAudiobook(audiobookId: Long): AudiobookTrackEntity? {
        return audiobookDao.getCurrentTrackForAudiobook(audiobookId)
    }

    suspend fun scanDirectory(treeUri: Uri): ScanSummary {
        appSettingsStore.setAudiobooksFolderUri(treeUri.toString())
        val summary = scanner.scanFolder(treeUri)
        if (summary.errorMessage == null) {
            _scanCompletedEvents.tryEmit(Unit)
        }
        return summary
    }

    internal var uriParser: (String) -> Uri = { Uri.parse(it) }

    open suspend fun rescanLibrary(): ScanSummary? {
        val folderUriString = appSettingsStore.settingsFlow.first().audiobooksFolderUri ?: return null
        val treeUri = uriParser(folderUriString)
        val summary = scanner.scanFolder(treeUri)
        if (summary.errorMessage == null) {
            _scanCompletedEvents.tryEmit(Unit)
        }
        return summary
    }

    suspend fun scanSingleAudioFile(fileUri: Uri): AudiobookEntity? {
        return scanner.scanSingleAudioFile(fileUri)
    }

    suspend fun resetAudiobookProgress(audiobookId: Long) {
        audiobookDao.resetAudiobookProgress(audiobookId)
    }
}

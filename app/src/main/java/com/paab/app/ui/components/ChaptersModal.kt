package com.paab.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.paab.app.R
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.ui.util.formatAudiobookProgressDuration
import com.paab.app.ui.util.formatEpisodeDuration

enum class ChaptersModalMode {
    Player,
    FileManager
}

@Composable
fun ChaptersModal(
    title: String,
    author: String,
    coverUri: String?,
    tracks: List<AudiobookTrackEntity>,
    currentTrackId: Long? = null,
    isPlaying: Boolean = false,
    mode: ChaptersModalMode = ChaptersModalMode.Player,
    selectedTrackIds: Set<Long> = emptySet(),
    onDismiss: () -> Unit,
    onSelectChapter: (AudiobookTrackEntity) -> Unit = {},
    onToggleTrackSelection: ((AudiobookTrackEntity) -> Unit)? = null
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier.padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .figmaDropShadow(style = FigmaShadowStyle.Md, radius = 20.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(20.dp)
                    )
                    .padding(start = 12.dp, top = 20.dp, end = 12.dp, bottom = 16.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Header (Figma 1309:12272)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            // Thumbnail 64x64, radius 6dp
                            var imageLoaded by remember(coverUri) { mutableStateOf(false) }
                            val hasCoverUri = !coverUri.isNullOrBlank()
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .testTag("chapters_modal_thumbnail")
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (!imageLoaded) {
                                    Image(
                                        painter = painterResource(id = R.drawable.audiobook_fallback),
                                        contentDescription = "$title fallback cover",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("chapters_modal_fallback_cover")
                                    )
                                }
                                if (hasCoverUri) {
                                    AsyncImage(
                                        model = coverUri,
                                        contentDescription = if (imageLoaded) "$title cover" else null,
                                        contentScale = ContentScale.Crop,
                                        onLoading = { imageLoaded = false },
                                        onSuccess = { imageLoaded = true },
                                        onError = { imageLoaded = false },
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .alpha(if (imageLoaded) 1f else 0f)
                                    )
                                }
                            }

                            // Wrap (Title + Author)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("chapters_modal_heading_text"),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = title,
                                    fontSize = 24.sp,
                                    lineHeight = 32.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (author.isNotBlank()) {
                                    Text(
                                        text = author,
                                        fontSize = 16.sp,
                                        lineHeight = 24.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Close Button (44x44, radius 10dp)
                        SquareIconButton(
                            iconRes = R.drawable.ic_huge_multiplication_sign,
                            contentDescription = "Close",
                            containerColor = MaterialTheme.colorScheme.background,
                            contentColor = MaterialTheme.colorScheme.primary,
                            size = 44.dp,
                            iconSize = 24.dp,
                            radius = 10.dp,
                            shadowStyle = FigmaShadowStyle.Sm,
                            testTag = "chapters_modal_close_button",
                            onClick = onDismiss
                        )
                    }

                    // Chapters list (height up to 360dp + vertical shadow padding)
                    val availableTracks = remember(tracks) {
                        tracks.filter { it.isAvailable }
                    }
                    val currentBookId = availableTracks.firstOrNull()?.audiobookId
                    val currentScrollKey = if (mode == ChaptersModalMode.Player && currentBookId != null) {
                        mode to currentBookId
                    } else {
                        null
                    }
                    val initialTargetIndex = remember {
                        if (mode == ChaptersModalMode.Player && currentTrackId != null) {
                            availableTracks.indexOfFirst { it.id == currentTrackId }.coerceAtLeast(0)
                        } else {
                            0
                        }
                    }
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialTargetIndex)
                    val initialTargetFound = mode == ChaptersModalMode.Player &&
                        currentBookId != null &&
                        currentTrackId != null &&
                        availableTracks.any { it.id == currentTrackId }
                    var completedScrollKey by remember {
                        mutableStateOf<Pair<ChaptersModalMode, Long?>?>(
                            if (initialTargetFound) currentScrollKey else null
                        )
                    }
                    var abandonedScrollKey by remember {
                        mutableStateOf<Pair<ChaptersModalMode, Long?>?>(null)
                    }

                    val needsAutoScroll = currentScrollKey != null &&
                        completedScrollKey != currentScrollKey &&
                        abandonedScrollKey != currentScrollKey

                    if (needsAutoScroll) {
                        LaunchedEffect(listState, currentScrollKey) {
                            listState.interactionSource.interactions.collect { interaction ->
                                if (interaction is DragInteraction.Start) {
                                    abandonedScrollKey = currentScrollKey
                                }
                            }
                        }

                        LaunchedEffect(currentScrollKey, availableTracks, currentTrackId) {
                            if (currentTrackId != null && availableTracks.isNotEmpty()) {
                                val targetIndex = availableTracks.indexOfFirst { it.id == currentTrackId }
                                if (targetIndex >= 0) {
                                    listState.scrollToItem(targetIndex)
                                    completedScrollKey = currentScrollKey
                                }
                            }
                        }
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 366.dp)
                            .testTag("chapters_modal_list"),
                        contentPadding = PaddingValues(start = 4.dp, top = 2.dp, end = 4.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                    items(availableTracks, key = { it.id }) { track ->
                        val durationFormatted = formatEpisodeDuration(track.durationSeconds.toInt())

                        if (mode == ChaptersModalMode.FileManager) {
                            val isSelected = selectedTrackIds.contains(track.id)
                            val actionIcon = if (isSelected) {
                                R.drawable.ic_huge_playlist_remove
                            } else {
                                R.drawable.ic_huge_playlist_add
                            }

                            FilemanagerItem(
                                title = track.title,
                                type = FilemanagerItemType.AudioFile,
                                durationText = durationFormatted,
                                actionIconRes = actionIcon,
                                actionContentDescription = if (isSelected) "Remove from playlist" else "Add to playlist",
                                pulseOnActionIconChange = true,
                                onActionClick = { onToggleTrackSelection?.invoke(track) },
                                isHighlighted = false,
                                isMuted = false,
                                onClick = { onToggleTrackSelection?.invoke(track) }
                            )
                        } else {
                            val isCurrent = track.id == currentTrackId
                            val isListened = track.isListened

                            val durationDisplay = if (isCurrent) {
                                formatAudiobookProgressDuration(
                                    positionSeconds = (track.playbackPositionMs / 1000L).toInt(),
                                    durationSeconds = track.durationSeconds.toInt()
                                )
                            } else {
                                durationFormatted
                            }

                            val actionIcon = when {
                                isCurrent && isPlaying -> R.drawable.ic_huge_pause
                                isCurrent && !isPlaying -> R.drawable.ic_huge_play
                                isListened -> R.drawable.ic_huge_replay
                                else -> R.drawable.ic_huge_play
                            }

                            FilemanagerItem(
                                title = track.title,
                                type = FilemanagerItemType.AudioFile,
                                durationText = durationDisplay,
                                actionIconRes = actionIcon,
                                actionContentDescription = if (isCurrent && isPlaying) "Pause" else "Play",
                                pulseOnActionIconChange = true,
                                onActionClick = { onSelectChapter(track) },
                                isHighlighted = isCurrent,
                                isMuted = isListened && !isCurrent,
                                onClick = { onSelectChapter(track) }
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

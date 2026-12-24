package com.paab.app.ui.components

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paab.app.R
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.ui.theme.PaabTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SquareIconButtonPulseTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun squareIconButton_pulsesOnlyWhenEnabledAndIconChanges() {
        var iconRes by mutableIntStateOf(R.drawable.ic_huge_playlist_add)
        var pulseEnabled by mutableStateOf(true)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            PaabTheme {
                SquareIconButton(
                    iconRes = iconRes,
                    contentDescription = "Playlist action",
                    size = 44.dp,
                    iconSize = 24.dp,
                    radius = 10.dp,
                    pulseOnIconChange = pulseEnabled,
                    onClick = {}
                )
            }
        }

        val initialWidth = composeRule.onNodeWithContentDescription("Playlist action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width

        // No pulse on initial composition
        composeRule.mainClock.advanceTimeBy(150L)
        composeRule.waitForIdle()
        val widthAfterInitialDelay = composeRule.onNodeWithContentDescription("Playlist action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertEquals(initialWidth, widthAfterInitialDelay, 0.5f)

        // Pulse when icon changes while enabled
        composeRule.runOnIdle {
            iconRes = R.drawable.ic_huge_playlist_remove
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val peakWidth = composeRule.onNodeWithContentDescription("Playlist action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected scaled width > ${initialWidth * 1.1f}, got $peakWidth (initial $initialWidth)",
            peakWidth > initialWidth * 1.1f
        )

        composeRule.mainClock.advanceTimeBy(250L)
        val settledWidth = composeRule.onNodeWithContentDescription("Playlist action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertEquals(initialWidth, settledWidth, 0.5f)

        // No pulse when disabled
        composeRule.runOnIdle {
            pulseEnabled = false
            iconRes = R.drawable.ic_huge_playlist_add
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val disabledWidth = composeRule.onNodeWithContentDescription("Playlist action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertEquals(initialWidth, disabledWidth, 0.5f)

        // Re-enabling pulseOnIconChange should not trigger a spurious pulse on the current icon
        composeRule.runOnIdle {
            pulseEnabled = true
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        assertEquals(
            initialWidth,
            composeRule.onNodeWithContentDescription("Playlist action").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )
    }

    @Test
    fun subscriptionEpisodeItem_pulsesPlaylistAndListenedButtonsOnToggle() {
        var inPlaylist by mutableStateOf(false)
        var isListened by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            PaabTheme {
                SubscriptionEpisodeItem(
                    title = "Episode 1",
                    duration = "10m",
                    date = "Today",
                    inPlaylist = inPlaylist,
                    isListened = isListened,
                    actionsEnabled = true,
                    modifier = Modifier.width(320.dp)
                )
            }
        }

        val initialPlaylistWidth = composeRule.onNodeWithTag("episode_action_icon_playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        val initialListenedWidth = composeRule.onNodeWithTag("episode_action_icon_listened")
            .fetchSemanticsNode()
            .boundsInRoot
            .width

        // Toggle playlist add -> remove
        composeRule.runOnIdle { inPlaylist = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val playlistPeakWidthAdd = composeRule.onNodeWithTag("episode_action_icon_playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected playlist button to pulse on add ($playlistPeakWidthAdd vs $initialPlaylistWidth)",
            playlistPeakWidthAdd > initialPlaylistWidth * 1.1f
        )
        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialPlaylistWidth,
            composeRule.onNodeWithTag("episode_action_icon_playlist").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )

        // Toggle playlist remove -> add
        composeRule.runOnIdle { inPlaylist = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val playlistPeakWidthRemove = composeRule.onNodeWithTag("episode_action_icon_playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected playlist button to pulse on remove ($playlistPeakWidthRemove vs $initialPlaylistWidth)",
            playlistPeakWidthRemove > initialPlaylistWidth * 1.1f
        )
        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialPlaylistWidth,
            composeRule.onNodeWithTag("episode_action_icon_playlist").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )

        // Toggle listened false -> true
        composeRule.runOnIdle { isListened = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val listenedPeakWidth = composeRule.onNodeWithTag("episode_action_icon_listened")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected listened button to pulse on toggle ($listenedPeakWidth vs $initialListenedWidth)",
            listenedPeakWidth > initialListenedWidth * 1.1f
        )
        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialListenedWidth,
            composeRule.onNodeWithTag("episode_action_icon_listened").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )

        // Toggle listened true -> false
        composeRule.runOnIdle { isListened = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val listenedPeakWidthOff = composeRule.onNodeWithTag("episode_action_icon_listened")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected listened button to pulse on unlistened toggle ($listenedPeakWidthOff vs $initialListenedWidth)",
            listenedPeakWidthOff > initialListenedWidth * 1.1f
        )
        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialListenedWidth,
            composeRule.onNodeWithTag("episode_action_icon_listened").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )

        // Notes button stays unscaled
        assertEquals(
            initialPlaylistWidth,
            composeRule.onNodeWithTag("episode_action_icon_notes").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )
    }

    @Test
    fun filemanagerItem_pulsesActionButtonWhenEnabled() {
        var inPlaylist by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            PaabTheme {
                FilemanagerItem(
                    title = "Book 1",
                    type = FilemanagerItemType.AudioFile,
                    durationText = "1h",
                    actionIconRes = if (inPlaylist) R.drawable.ic_huge_playlist_remove else R.drawable.ic_huge_playlist_add,
                    actionContentDescription = if (inPlaylist) "Remove from playlist" else "Add to playlist",
                    pulseOnActionIconChange = true,
                    onActionClick = {},
                    modifier = Modifier.width(320.dp),
                    onClick = {}
                )
            }
        }

        val initialWidth = composeRule.onNodeWithContentDescription("Add to playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width

        composeRule.runOnIdle { inPlaylist = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val peakWidth = composeRule.onNodeWithContentDescription("Remove from playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected FilemanagerItem action button to pulse ($peakWidth vs $initialWidth)",
            peakWidth > initialWidth * 1.1f
        )

        composeRule.mainClock.advanceTimeBy(250L)
        val settledWidth = composeRule.onNodeWithContentDescription("Remove from playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertEquals(initialWidth, settledWidth, 0.5f)
    }

    @Test
    fun playerPlaylistItem_keepsPlayDownloadPulseAndDoesNotPulseRemoveButton() {
        var downloaded by mutableStateOf(false)
        var isPlaying by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            PaabTheme {
                PlayerPlaylistItem(
                    title = "Queued Episode",
                    duration = "12m",
                    isCurrent = true,
                    isPlaying = isPlaying,
                    downloaded = downloaded,
                    actionsEnabled = true,
                    modifier = Modifier.width(320.dp)
                )
            }
        }

        val initialPlayWidth = composeRule.onNodeWithTag("player_episode_play_action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        val initialRemoveWidth = composeRule.onNodeWithTag("player_episode_remove_action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width

        // Toggling play/pause without downloading should not pulse play button or remove button
        composeRule.runOnIdle { isPlaying = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        assertEquals(
            initialPlayWidth,
            composeRule.onNodeWithTag("player_episode_play_action").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )
        assertEquals(
            initialRemoveWidth,
            composeRule.onNodeWithTag("player_episode_remove_action").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )

        // Downloading still triggers the existing play button pulse and leaves remove button untouched
        composeRule.runOnIdle { downloaded = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val playPeakWidth = composeRule.onNodeWithTag("player_episode_play_action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected PlayerPlaylistItem play button to keep download pulse ($playPeakWidth vs $initialPlayWidth)",
            playPeakWidth > initialPlayWidth * 1.1f
        )
        assertEquals(
            initialRemoveWidth,
            composeRule.onNodeWithTag("player_episode_remove_action").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )
        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialPlayWidth,
            composeRule.onNodeWithTag("player_episode_play_action").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )

        // Resetting downloaded true -> false -> true resets cleanly and re-triggers the pulse
        composeRule.runOnIdle { downloaded = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        assertEquals(
            initialPlayWidth,
            composeRule.onNodeWithTag("player_episode_play_action").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )
        composeRule.runOnIdle { downloaded = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val secondPlayPeakWidth = composeRule.onNodeWithTag("player_episode_play_action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected PlayerPlaylistItem play button to re-trigger download pulse ($secondPlayPeakWidth vs $initialPlayWidth)",
            secondPlayPeakWidth > initialPlayWidth * 1.1f
        )
        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialPlayWidth,
            composeRule.onNodeWithTag("player_episode_play_action").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )
    }

    @Test
    fun squareIconButton_rapidMidPulseToggle_completesSecondPulseAndSettles() {
        var iconRes by mutableIntStateOf(R.drawable.ic_huge_playlist_add)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            PaabTheme {
                SquareIconButton(
                    iconRes = iconRes,
                    contentDescription = "Playlist action",
                    size = 44.dp,
                    iconSize = 24.dp,
                    radius = 10.dp,
                    pulseOnIconChange = true,
                    onClick = {}
                )
            }
        }

        val initialWidth = composeRule.onNodeWithContentDescription("Playlist action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width

        // Start first pulse and interrupt it mid-animation
        composeRule.runOnIdle { iconRes = R.drawable.ic_huge_playlist_remove }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(100L)

        // Toggle back mid-pulse (must not drop the second pulse or snap prematurely to 1f)
        composeRule.runOnIdle { iconRes = R.drawable.ic_huge_playlist_add }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val secondPeakWidth = composeRule.onNodeWithContentDescription("Playlist action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected second pulse peak > ${initialWidth * 1.1f}, got $secondPeakWidth (initial $initialWidth)",
            secondPeakWidth > initialWidth * 1.1f
        )

        composeRule.mainClock.advanceTimeBy(250L)
        val settledWidth = composeRule.onNodeWithContentDescription("Playlist action")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertEquals(initialWidth, settledWidth, 0.5f)
    }

    @Test
    fun chaptersModal_pulsesPlaylistToggleInFileManagerMode() {
        var selectedIds by mutableStateOf(emptySet<Long>())
        val tracks = listOf(
            AudiobookTrackEntity(
                id = 1L,
                audiobookId = 10L,
                title = "Chapter 1",
                fileUri = "file:///1.mp3",
                trackNumber = 1,
                durationSeconds = 300L,
                isAvailable = true
            )
        )
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            PaabTheme {
                ChaptersModal(
                    title = "Book",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    mode = ChaptersModalMode.FileManager,
                    selectedTrackIds = selectedIds,
                    onDismiss = {},
                    onToggleTrackSelection = { track ->
                        selectedIds = if (track.id in selectedIds) selectedIds - track.id else selectedIds + track.id
                    }
                )
            }
        }

        val initialWidth = composeRule.onNodeWithContentDescription("Add to playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width

        composeRule.runOnIdle { selectedIds = setOf(1L) }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val peakWidth = composeRule.onNodeWithContentDescription("Remove from playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected ChaptersModal FileManager action button to pulse ($peakWidth vs $initialWidth)",
            peakWidth > initialWidth * 1.1f
        )

        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialWidth,
            composeRule.onNodeWithContentDescription("Remove from playlist").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )
    }

    @Test
    fun chaptersModal_pulsesPlayPauseReplayInPlayerMode() {
        var isPlaying by mutableStateOf(false)
        var isListened by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            val tracks = listOf(
                AudiobookTrackEntity(
                    id = 1L,
                    audiobookId = 10L,
                    title = "Chapter 1",
                    fileUri = "file:///1.mp3",
                    trackNumber = 1,
                    durationSeconds = 300L,
                    isAvailable = true,
                    isListened = isListened
                )
            )
            PaabTheme {
                ChaptersModal(
                    title = "Book",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = if (isListened) null else 1L,
                    isPlaying = isPlaying,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        val initialWidth = composeRule.onNodeWithContentDescription("Play")
            .fetchSemanticsNode()
            .boundsInRoot
            .width

        // play -> pause
        composeRule.runOnIdle { isPlaying = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val pausePeakWidth = composeRule.onNodeWithContentDescription("Pause")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected ChaptersModal Player button to pulse on play->pause ($pausePeakWidth vs $initialWidth)",
            pausePeakWidth > initialWidth * 1.1f
        )
        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialWidth,
            composeRule.onNodeWithContentDescription("Pause").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )

        // pause -> replay
        composeRule.runOnIdle {
            isPlaying = false
            isListened = true
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val replayPeakWidth = composeRule.onNodeWithContentDescription("Play")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected ChaptersModal Player button to pulse on pause->replay ($replayPeakWidth vs $initialWidth)",
            replayPeakWidth > initialWidth * 1.1f
        )
        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialWidth,
            composeRule.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot.width,
            0.5f
        )
    }

    @Test
    fun subscriptionEpisodeItem_disabledButtonPulsesWithoutOuterAlphaClip() {
        var inPlaylist by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            PaabTheme {
                SubscriptionEpisodeItem(
                    title = "Episode 1",
                    duration = "10m",
                    date = "Today",
                    inPlaylist = inPlaylist,
                    isListened = false,
                    actionsEnabled = false,
                    modifier = Modifier.width(320.dp)
                )
            }
        }

        val initialPlaylistWidth = composeRule.onNodeWithTag("episode_action_icon_playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width

        composeRule.runOnIdle { inPlaylist = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(150L)
        val peakWidth = composeRule.onNodeWithTag("episode_action_icon_playlist")
            .fetchSemanticsNode()
            .boundsInRoot
            .width
        assertTrue(
            "Expected disabled playlist button to pulse unclipped ($peakWidth vs $initialPlaylistWidth)",
            peakWidth > initialPlaylistWidth * 1.1f
        )

        composeRule.mainClock.advanceTimeBy(250L)
        assertEquals(
            initialPlaylistWidth,
            composeRule.onNodeWithTag("episode_action_icon_playlist")
                .fetchSemanticsNode()
                .boundsInRoot
                .width,
            0.5f
        )
    }
}

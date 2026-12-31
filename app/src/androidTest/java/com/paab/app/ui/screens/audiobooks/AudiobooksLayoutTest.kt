package com.paab.app.ui.screens.audiobooks

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.paab.app.R
import com.paab.app.data.local.entity.AudiobookTrackEntity
import com.paab.app.ui.components.ChaptersModal
import com.paab.app.ui.components.ChaptersModalMode
import com.paab.app.ui.components.FilemanagerItem
import com.paab.app.ui.components.FilemanagerItemType
import com.paab.app.ui.theme.PaabTheme
import com.paab.app.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AudiobooksLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun filemanagerItem_wrapsTitleToTwoLinesWithoutVerticalClipping() {
        val longTitle = "Folder with audiobook chapters and long title"
        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                FilemanagerItem(
                    title = longTitle,
                    type = FilemanagerItemType.AudiobookDirectory,
                    durationText = "43h 12m",
                    actionIconRes = R.drawable.ic_huge_playlist_add,
                    actionContentDescription = "Add to playlist",
                    onActionClick = {},
                    modifier = Modifier.width(320.dp),
                    onClick = {}
                )
            }
        }

        composeRule.onNodeWithText(longTitle).assertIsDisplayed()
        composeRule.onNodeWithText("43h 12m").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Add to playlist").assertIsDisplayed()

        val textBounds = composeRule.onNodeWithText(longTitle).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected 2-line wrapped height (> 24dp), got ${textBounds.bottom - textBounds.top}",
            (textBounds.bottom - textBounds.top) > 24.dp
        )
    }

    @Test
    fun audiobooksScreen_uses16dpHeaderGapAnd4dpItemGap() {
        val items = listOf(
            FilemanagerItemUi(
                id = "dir-1",
                title = "Folder with abooks",
                type = FilemanagerItemType.Directory
            ),
            FilemanagerItemUi(
                id = "book-1",
                title = "A story.mp3",
                type = FilemanagerItemType.AudioFile,
                durationText = "1h 24m",
                audiobookId = 1L,
                isInPlaylist = true
            )
        )
        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                AudiobooksScreen(
                    state = AudiobooksUiState(
                        audiobooksFolderUri = "content://abooks",
                        items = items,
                        totalBooksCount = 1
                    )
                )
            }
        }

        val headerBounds = composeRule.onNodeWithTag("audiobooks_header").getUnclippedBoundsInRoot()
        val breadcrumbsBounds = composeRule.onNodeWithTag("audiobooks_breadcrumbs").getUnclippedBoundsInRoot()
        val firstCardBounds = composeRule.onNodeWithTag("filemanager_item_Folder with abooks").getUnclippedBoundsInRoot()
        val secondCardBounds = composeRule.onNodeWithTag("filemanager_item_A story.mp3").getUnclippedBoundsInRoot()

        // PageHeader has bottom = 12dp inside modifier, so PageHeader container bottom to breadcrumbs top is 4dp
        // while visual header content bottom to breadcrumbs top is 16dp.
        assertEquals(16f, (breadcrumbsBounds.top - (headerBounds.bottom - 12.dp)).value, 1.5f)
        assertEquals(4f, (firstCardBounds.top - breadcrumbsBounds.bottom).value, 1.5f)
        assertEquals(4f, (secondCardBounds.top - firstCardBounds.bottom).value, 1.5f)
    }

    @Test
    fun chaptersModal_rendersHeaderAndItemsWith4dpSpacing() {
        val tracks = listOf(
            AudiobookTrackEntity(
                id = 1L,
                audiobookId = 10L,
                title = "Chapter1.mp3",
                fileUri = "file:///1.mp3",
                trackNumber = 1,
                durationSeconds = 900L,
                isListened = true
            ),
            AudiobookTrackEntity(
                id = 2L,
                audiobookId = 10L,
                title = "Chapter2.mp3",
                fileUri = "file:///2.mp3",
                trackNumber = 2,
                durationSeconds = 1440L,
                playbackPositionMs = 720_000L
            )
        )

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Abook title",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = 2L,
                    isPlaying = true,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("Abook title").assertIsDisplayed()
        composeRule.onNodeWithText("Author").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close").assertIsDisplayed()

        val firstCard = composeRule.onNodeWithTag("filemanager_item_Chapter1.mp3").getUnclippedBoundsInRoot()
        val secondCard = composeRule.onNodeWithTag("filemanager_item_Chapter2.mp3").getUnclippedBoundsInRoot()
        assertEquals(4f, (secondCard.top - firstCard.bottom).value, 1.5f)
    }

    @Test
    fun audiobooksScreen_whenInsideEmptySubfolder_keepsBreadcrumbsVisible() {
        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                AudiobooksScreen(
                    state = AudiobooksUiState(
                        audiobooksFolderUri = "content://abooks",
                        currentPath = listOf("Missing Author"),
                        items = emptyList(),
                        totalBooksCount = 1
                    )
                )
            }
        }

        composeRule.onNodeWithTag("audiobooks_breadcrumbs").assertIsDisplayed()
        composeRule.onNodeWithText("Missing Author").assertIsDisplayed()
        composeRule.onNodeWithText("No audiobooks found").assertIsDisplayed()
    }

    @Test
    fun chaptersModal_formatsActiveChapterWithZeroDurationWithoutDanglingSlash() {
        val tracks = listOf(
            AudiobookTrackEntity(
                id = 1L,
                audiobookId = 10L,
                title = "Chapter1.mp3",
                fileUri = "file:///1.mp3",
                trackNumber = 1,
                durationSeconds = 0L,
                playbackPositionMs = 10_000L
            )
        )

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Abook title",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = 1L,
                    isPlaying = false,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("00:10 / 00:00").assertIsDisplayed()
    }

    @Test
    fun chaptersModal_playerMode_autoScrollsToCurrentChapterAtTop() {
        val initialTracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "Chapter $idx",
                fileUri = "file:///$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L,
                isListened = idx < 8,
                playbackPositionMs = if (idx == 8) 120_000L else 0L
            )
        }
        var tracksState by mutableStateOf(initialTracks)

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Long Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracksState,
                    currentTrackId = 8L,
                    isPlaying = true,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("filemanager_item_Chapter 8").assertIsDisplayed()
        composeRule.onNodeWithTag("filemanager_item_Chapter 7").assertIsNotDisplayed()
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertDoesNotExist()

        val listBounds = composeRule.onNodeWithTag("chapters_modal_list").getUnclippedBoundsInRoot()
        val currentBounds = composeRule.onNodeWithTag("filemanager_item_Chapter 8").getUnclippedBoundsInRoot()
        assertEquals(2f, (currentBounds.top - listBounds.top).value, 1f)

        composeRule.onNodeWithTag("chapters_modal_list").performScrollToIndex(0)
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()

        // Playback position tick must not override manual scroll in instant-open path
        composeRule.runOnUiThread {
            tracksState = initialTracks.map {
                if (it.id == 8L) it.copy(playbackPositionMs = 125_000L) else it
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()
    }

    @Test
    fun chaptersModal_playerMode_scrollsToLastChapterClampedAtBottom() {
        val tracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "Chapter $idx",
                fileUri = "file:///$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L,
                isListened = idx < 15
            )
        }

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Long Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = 15L,
                    isPlaying = true,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("filemanager_item_Chapter 15").assertIsDisplayed()
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertDoesNotExist()
    }

    @Test
    fun chaptersModal_playerMode_skipsUnavailableTracksWhenCalculatingScrollIndex() {
        val tracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "Chapter $idx",
                fileUri = "file:///$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L,
                isAvailable = idx > 3
            )
        }

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Long Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = 10L,
                    isPlaying = true,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("filemanager_item_Chapter 10").assertIsDisplayed()
        composeRule.onNodeWithTag("filemanager_item_Chapter 9").assertIsNotDisplayed()
        val listBounds = composeRule.onNodeWithTag("chapters_modal_list").getUnclippedBoundsInRoot()
        val currentBounds = composeRule.onNodeWithTag("filemanager_item_Chapter 10").getUnclippedBoundsInRoot()
        assertEquals(2f, (currentBounds.top - listBounds.top).value, 1f)
    }

    @Test
    fun chaptersModal_playerMode_scrollsOnceAfterAsyncLoadWithoutOverridingManualScroll() {
        val loadedTracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "Chapter $idx",
                fileUri = "file:///$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L,
                isListened = idx < 8,
                playbackPositionMs = if (idx == 8) 120_000L else 0L
            )
        }
        var tracksState by mutableStateOf<List<AudiobookTrackEntity>>(emptyList())

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Long Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracksState,
                    currentTrackId = 8L,
                    isPlaying = true,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        composeRule.runOnUiThread {
            tracksState = loadedTracks
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("filemanager_item_Chapter 8").assertIsDisplayed()
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertDoesNotExist()

        composeRule.onNodeWithTag("chapters_modal_list").performScrollToIndex(0)
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()

        // Simulate playback position tick updating tracks while modal remains open
        composeRule.runOnUiThread {
            tracksState = loadedTracks.map {
                if (it.id == 8L) it.copy(playbackPositionMs = 125_000L) else it
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()
    }

    @Test
    fun chaptersModal_playerMode_doesNotHijackScrollIfUserDragsBeforeTrackIdArrives() {
        val tracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "Chapter $idx",
                fileUri = "file:///$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L
            )
        }
        var activeTrackId by mutableStateOf<Long?>(null)

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Long Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = activeTrackId,
                    isPlaying = true,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("chapters_modal_list").performTouchInput {
            swipeUp()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertDoesNotExist()

        composeRule.runOnUiThread {
            activeTrackId = 1L
        }
        composeRule.waitForIdle()

        // Late currentTrackId must not pull the list back to Chapter 1 after user scrolled
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertDoesNotExist()
    }

    @Test
    fun chaptersModal_modeSwitchFromFileManagerToPlayer_autoScrollsToCurrentChapter() {
        val tracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "Chapter $idx",
                fileUri = "file:///$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L
            )
        }
        var modalMode by mutableStateOf(ChaptersModalMode.FileManager)

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Long Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = 8L,
                    isPlaying = true,
                    mode = modalMode,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()

        composeRule.runOnUiThread {
            modalMode = ChaptersModalMode.Player
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("filemanager_item_Chapter 8").assertIsDisplayed()
        composeRule.onNodeWithTag("filemanager_item_Chapter 7").assertIsNotDisplayed()
    }

    @Test
    fun chaptersModal_bookChangeWhileOpen_autoScrollsToNewBooksCurrentChapter() {
        val bookATracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "BookA Chapter $idx",
                fileUri = "file:///a/$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L
            )
        }
        val bookBTracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = (100 + idx).toLong(),
                audiobookId = 20L,
                title = "BookB Chapter $idx",
                fileUri = "file:///b/$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L
            )
        }
        var tracksState by mutableStateOf(bookATracks)
        var activeTrackId by mutableStateOf<Long?>(8L)

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracksState,
                    currentTrackId = activeTrackId,
                    isPlaying = true,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("filemanager_item_BookA Chapter 8").assertIsDisplayed()

        composeRule.runOnUiThread {
            tracksState = bookBTracks
            activeTrackId = 109L
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("filemanager_item_BookB Chapter 9").assertIsDisplayed()
        composeRule.onNodeWithTag("filemanager_item_BookB Chapter 8").assertIsNotDisplayed()
    }

    @Test
    fun chaptersModal_fileManagerMode_startsAtFirstChapter() {
        val tracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "Chapter $idx",
                fileUri = "file:///$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L
            )
        }

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Long Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = 8L,
                    mode = ChaptersModalMode.FileManager,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()
        composeRule.onNodeWithTag("filemanager_item_Chapter 8").assertDoesNotExist()
    }

    @Test
    fun chaptersModal_playerMode_handlesLateCurrentTrackIdAndMissingId() {
        val tracks = (1..15).map { idx ->
            AudiobookTrackEntity(
                id = idx.toLong(),
                audiobookId = 10L,
                title = "Chapter $idx",
                fileUri = "file:///$idx.mp3",
                trackNumber = idx,
                durationSeconds = 600L
            )
        }
        var activeTrackId by mutableStateOf<Long?>(999L)

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Long Audiobook",
                    author = "Author",
                    coverUri = null,
                    tracks = tracks,
                    currentTrackId = activeTrackId,
                    isPlaying = true,
                    mode = ChaptersModalMode.Player,
                    onDismiss = {}
                )
            }
        }

        // Unknown track ID stays safely at the start of the list
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertIsDisplayed()

        // Once the valid currentTrackId arrives, it jumps to that chapter
        composeRule.runOnUiThread {
            activeTrackId = 10L
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("filemanager_item_Chapter 10").assertIsDisplayed()
        composeRule.onNodeWithTag("filemanager_item_Chapter 1").assertDoesNotExist()
    }

    @Test
    fun chaptersModal_missingCover_showsFallbackArtworkAndTopAlignsHeader() {
        val tracks = listOf(
            AudiobookTrackEntity(
                id = 1L,
                audiobookId = 10L,
                title = "01chapter",
                fileUri = "file:///1.mp3",
                trackNumber = 1,
                durationSeconds = 973L
            )
        )

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Любовь к трем цукербринам",
                    author = "пелевин",
                    coverUri = null,
                    tracks = tracks,
                    mode = ChaptersModalMode.FileManager,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("chapters_modal_fallback_cover", useUnmergedTree = true).assertIsDisplayed()

        val thumbnailBounds = composeRule.onNodeWithTag("chapters_modal_thumbnail", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val headingTextBounds = composeRule.onNodeWithTag("chapters_modal_heading_text", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val closeButtonBounds = composeRule.onNodeWithTag("chapters_modal_close_button", useUnmergedTree = true).getUnclippedBoundsInRoot()

        assertEquals(thumbnailBounds.top.value, headingTextBounds.top.value, 1.5f)
        assertEquals(thumbnailBounds.top.value, closeButtonBounds.top.value, 1.5f)
    }

    @Test
    fun chaptersModal_blankOrInvalidCover_keepsFallbackArtworkDisplayed() {
        val tracks = listOf(
            AudiobookTrackEntity(
                id = 1L,
                audiobookId = 10L,
                title = "01chapter",
                fileUri = "file:///1.mp3",
                trackNumber = 1,
                durationSeconds = 973L
            )
        )
        var coverUri by mutableStateOf<String?>("")

        composeRule.setContent {
            PaabTheme(themeMode = ThemeMode.Dark) {
                ChaptersModal(
                    title = "Book",
                    author = "Author",
                    coverUri = coverUri,
                    tracks = tracks,
                    mode = ChaptersModalMode.FileManager,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("chapters_modal_fallback_cover", useUnmergedTree = true).assertIsDisplayed()

        composeRule.runOnUiThread {
            coverUri = "file:///nonexistent_paab_cover_12345.jpg"
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chapters_modal_fallback_cover", useUnmergedTree = true).assertIsDisplayed()
    }
}

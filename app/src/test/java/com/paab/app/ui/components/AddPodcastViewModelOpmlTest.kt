package com.paab.app.ui.components

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import com.paab.app.data.repository.PodcastRepository
import com.paab.app.data.repository.SingleTrackRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class AddPodcastViewModelOpmlTest {

    private val testDispatcher = StandardTestDispatcher()
    private val context = mock(Context::class.java)
    private val contentResolver = mock(ContentResolver::class.java)
    private val singleTrackRepository = mock(SingleTrackRepository::class.java)

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        `when`(context.contentResolver).thenReturn(contentResolver)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun awaitImportCompletion(viewModel: AddPodcastViewModel) {
        val deadlineNs = System.nanoTime() + 5_000_000_000L
        while (viewModel.state.value.isSubmitting && System.nanoTime() < deadlineNs) {
            testDispatcher.scheduler.runCurrent()
            if (viewModel.state.value.isSubmitting) {
                Thread.sleep(5)
            }
        }
        testDispatcher.scheduler.runCurrent()
        assertFalse("Timed out waiting for OPML import to finish", viewModel.state.value.isSubmitting)
    }

    @Test
    fun importOpml_withSkippedErrors_setsDismissibleErrorBannerWithoutDetailsOrImportResult() = runTest {
        val uri = mock(Uri::class.java)
        val stream = ByteArrayInputStream(ByteArray(0))
        val podcastRepository = mock(PodcastRepository::class.java)
        `when`(contentResolver.openInputStream(uri)).thenReturn(stream)
        `when`(podcastRepository.importOpml(stream))
            .thenReturn(
                Result.success(
                    PodcastRepository.OpmlImportSummary(
                        imported = 8,
                        skipped = 1,
                        errors = listOf("Broken Feed: HTTP 404")
                    )
                )
            )

        val viewModel = AddPodcastViewModel(
            context = context,
            podcastRepository = podcastRepository,
            singleTrackRepository = singleTrackRepository,
            savedStateHandle = SavedStateHandle()
        )

        var successCalled = false
        viewModel.importOpml(uri) { successCalled = true }
        awaitImportCompletion(viewModel)

        assertTrue(successCalled)

        val banner = viewModel.bannerState.value
        assertNotNull(banner)
        assertEquals(StatusBannerType.Error, banner?.type)
        assertEquals("Imported 8 podcasts, 1 failed", banner?.message)
        assertNull(banner?.actionLabel)

        testDispatcher.scheduler.advanceTimeBy(10_000L)
        testDispatcher.scheduler.runCurrent()
        assertNotNull("Error banner must stay visible until dismissed", viewModel.bannerState.value)

        viewModel.dismissBanner()
        assertNull(viewModel.bannerState.value)
    }

    @Test
    fun importOpml_withSkippedDuplicatesAndNoErrors_setsAutoDismissingInfoBanner() = runTest {
        val uri = mock(Uri::class.java)
        val stream = ByteArrayInputStream(ByteArray(0))
        val podcastRepository = mock(PodcastRepository::class.java)
        `when`(contentResolver.openInputStream(uri)).thenReturn(stream)
        `when`(podcastRepository.importOpml(stream))
            .thenReturn(
                Result.success(
                    PodcastRepository.OpmlImportSummary(
                        imported = 0,
                        skipped = 3,
                        errors = emptyList()
                    )
                )
            )

        val viewModel = AddPodcastViewModel(
            context = context,
            podcastRepository = podcastRepository,
            singleTrackRepository = singleTrackRepository,
            savedStateHandle = SavedStateHandle()
        )

        viewModel.importOpml(uri) {}
        awaitImportCompletion(viewModel)

        val banner = viewModel.bannerState.value
        assertEquals(StatusBannerType.Info, banner?.type)
        assertEquals("No podcasts imported (3 already added)", banner?.message)
        assertNull(banner?.actionLabel)

        testDispatcher.scheduler.advanceTimeBy(5_000L)
        testDispatcher.scheduler.runCurrent()
        assertNull(viewModel.bannerState.value)
    }

    @Test
    fun importOpml_whenStreamCannotBeOpened_setsErrorBannerWithTryAgain_andRetryReimports() = runTest {
        val uri = mock(Uri::class.java)
        val retryStream = ByteArrayInputStream(ByteArray(0))
        val retryStarted = CountDownLatch(1)
        val allowRetryFinish = CountDownLatch(1)
        val podcastRepository = mock(PodcastRepository::class.java)
        `when`(contentResolver.openInputStream(uri)).thenReturn(null).thenAnswer {
            retryStarted.countDown()
            assertTrue(allowRetryFinish.await(5, TimeUnit.SECONDS))
            retryStream
        }
        `when`(podcastRepository.importOpml(retryStream)).thenReturn(
            Result.success(
                PodcastRepository.OpmlImportSummary(
                    imported = 2,
                    skipped = 0,
                    errors = emptyList()
                )
            )
        )

        val viewModel = AddPodcastViewModel(
            context = context,
            podcastRepository = podcastRepository,
            singleTrackRepository = singleTrackRepository,
            savedStateHandle = SavedStateHandle()
        )

        viewModel.importOpml(uri) {}
        awaitImportCompletion(viewModel)

        val initialBanner = viewModel.bannerState.value
        assertEquals(StatusBannerType.Error, initialBanner?.type)
        assertEquals("Could not open file stream", initialBanner?.message)
        assertEquals("Try again", initialBanner?.actionLabel)

        var retrySuccessCalled = false
        viewModel.retryLastAction(onOpmlSuccess = { retrySuccessCalled = true })
        testDispatcher.scheduler.runCurrent()
        assertTrue(retryStarted.await(5, TimeUnit.SECONDS))
        assertEquals(StatusBannerType.Loading, viewModel.bannerState.value?.type)
        assertEquals("Importing OPML podcasts...", viewModel.bannerState.value?.message)
        assertTrue(viewModel.state.value.isSubmitting)

        allowRetryFinish.countDown()
        awaitImportCompletion(viewModel)

        assertTrue(retrySuccessCalled)
        assertFalse(viewModel.state.value.isSubmitting)
        assertEquals(StatusBannerType.Info, viewModel.bannerState.value?.type)
        assertEquals("Imported 2 podcasts", viewModel.bannerState.value?.message)
        assertNull(viewModel.bannerState.value?.actionLabel)
    }

    @Test
    fun beginAndReset_clearCompletedErrorBannerButPreserveActiveLoadingBanner() = runTest {
        val uri = mock(Uri::class.java)
        val stream1 = ByteArrayInputStream(ByteArray(0))
        val stream2 = ByteArrayInputStream(ByteArray(0))
        val podcastRepository = mock(PodcastRepository::class.java)
        `when`(contentResolver.openInputStream(uri)).thenReturn(stream1, stream2)
        `when`(podcastRepository.importOpml(stream1))
            .thenReturn(
                Result.success(
                    PodcastRepository.OpmlImportSummary(
                        imported = 1,
                        skipped = 1,
                        errors = listOf("Failed feed: timeout")
                    )
                )
            )
        `when`(podcastRepository.importOpml(stream2))
            .thenReturn(
                Result.success(
                    PodcastRepository.OpmlImportSummary(
                        imported = 1,
                        skipped = 1,
                        errors = listOf("Failed feed: timeout")
                    )
                )
            )

        val viewModel = AddPodcastViewModel(
            context = context,
            podcastRepository = podcastRepository,
            singleTrackRepository = singleTrackRepository,
            savedStateHandle = SavedStateHandle()
        )

        viewModel.importOpml(uri) {}
        awaitImportCompletion(viewModel)
        assertEquals(StatusBannerType.Error, viewModel.bannerState.value?.type)

        viewModel.begin(AddPodcastMode.RssFeedUrl)
        assertNull(viewModel.bannerState.value)

        viewModel.importOpml(uri) {}
        awaitImportCompletion(viewModel)
        assertEquals(StatusBannerType.Error, viewModel.bannerState.value?.type)

        viewModel.reset()
        assertNull(viewModel.bannerState.value)

        // Active loading banner and in-flight submission guard must not be cleared by dismissBanner/begin/reset.
        viewModel.addAudioUrl("https://example.com/episode.mp3") {}
        assertEquals(StatusBannerType.Loading, viewModel.bannerState.value?.type)
        assertTrue(viewModel.state.value.isSubmitting)
        viewModel.dismissBanner()
        assertEquals(StatusBannerType.Loading, viewModel.bannerState.value?.type)
        viewModel.begin(AddPodcastMode.ImportOpmlFile)
        assertEquals(StatusBannerType.Loading, viewModel.bannerState.value?.type)
        assertTrue(viewModel.state.value.isSubmitting)
        viewModel.reset()
        assertEquals(StatusBannerType.Loading, viewModel.bannerState.value?.type)
        assertTrue(viewModel.state.value.isSubmitting)
    }

    @Test
    fun beginAndReset_duringInFlightOpmlImport_keepSubmittingGuardAndBlockConcurrentImports() = runTest {
        val uri1 = mock(Uri::class.java)
        val uri2 = mock(Uri::class.java)
        val stream1 = ByteArrayInputStream(ByteArray(0))
        val stream2 = ByteArrayInputStream(ByteArray(0))
        val importStarted = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val podcastRepository = mock(PodcastRepository::class.java)
        `when`(contentResolver.openInputStream(uri1)).thenAnswer {
            importStarted.countDown()
            assertTrue(allowFinish.await(5, TimeUnit.SECONDS))
            stream1
        }
        `when`(contentResolver.openInputStream(uri2)).thenReturn(stream2)
        `when`(podcastRepository.importOpml(stream1)).thenReturn(
            Result.success(PodcastRepository.OpmlImportSummary(imported = 2, skipped = 0))
        )

        val viewModel = AddPodcastViewModel(
            context = context,
            podcastRepository = podcastRepository,
            singleTrackRepository = singleTrackRepository,
            savedStateHandle = SavedStateHandle()
        )

        viewModel.importOpml(uri1) {}
        testDispatcher.scheduler.runCurrent()
        assertTrue(importStarted.await(5, TimeUnit.SECONDS))
        assertTrue(viewModel.state.value.isSubmitting)

        viewModel.begin(AddPodcastMode.RssFeedUrl)
        assertTrue(viewModel.state.value.isSubmitting)
        assertEquals(StatusBannerType.Loading, viewModel.bannerState.value?.type)

        viewModel.reset()
        assertTrue(viewModel.state.value.isSubmitting)
        assertEquals(StatusBannerType.Loading, viewModel.bannerState.value?.type)

        // Concurrent RSS or OPML submission must be rejected while in-flight.
        viewModel.addRssFeed("https://example.com/feed.xml") {}
        viewModel.importOpml(uri2) {}
        verify(contentResolver, times(0)).openInputStream(uri2)

        allowFinish.countDown()
        awaitImportCompletion(viewModel)
        assertFalse(viewModel.state.value.isSubmitting)
        assertEquals(StatusBannerType.Info, viewModel.bannerState.value?.type)
        assertEquals("Imported 2 podcasts", viewModel.bannerState.value?.message)
    }

    @Test
    fun importOpml_withMixedDuplicatesAndErrors_setsErrorBannerWithSeparateCounts() = runTest {
        val uri = mock(Uri::class.java)
        val stream = ByteArrayInputStream(ByteArray(0))
        val podcastRepository = mock(PodcastRepository::class.java)
        `when`(contentResolver.openInputStream(uri)).thenReturn(stream)
        `when`(podcastRepository.importOpml(stream))
            .thenReturn(
                Result.success(
                    PodcastRepository.OpmlImportSummary(
                        imported = 1,
                        skipped = 7,
                        errors = listOf("Feed A: HTTP 404", "Feed B: timeout"),
                        alreadyAdded = 5
                    )
                )
            )

        val viewModel = AddPodcastViewModel(
            context = context,
            podcastRepository = podcastRepository,
            singleTrackRepository = singleTrackRepository,
            savedStateHandle = SavedStateHandle()
        )

        viewModel.importOpml(uri) {}
        awaitImportCompletion(viewModel)

        val banner = viewModel.bannerState.value
        assertEquals(StatusBannerType.Error, banner?.type)
        assertEquals("Imported 1 podcast, 2 failed (5 already added)", banner?.message)
        assertNull(banner?.actionLabel)
    }

    @Test
    fun formatOpmlImportSummaryMessage_coversAllCountCombinationsAndPluralization() {
        assertEquals(
            "Imported 1 podcast",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(imported = 1, skipped = 0)
            )
        )
        assertEquals(
            "Imported 2 podcasts",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(imported = 2, skipped = 0)
            )
        )
        assertEquals(
            "Imported 1 podcast (7 already added)",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(imported = 1, skipped = 7, alreadyAdded = 7)
            )
        )
        assertEquals(
            "Imported 1 podcast, 7 failed",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(
                    imported = 1,
                    skipped = 7,
                    errors = List(7) { "Feed $it: error" },
                    alreadyAdded = 0
                )
            )
        )
        assertEquals(
            "Imported 1 podcast, 2 failed (5 already added)",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(
                    imported = 1,
                    skipped = 7,
                    errors = listOf("A: 404", "B: 500"),
                    alreadyAdded = 5
                )
            )
        )
        assertEquals(
            "No podcasts imported (3 already added)",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(imported = 0, skipped = 3, alreadyAdded = 3)
            )
        )
        assertEquals(
            "No podcasts imported, 3 failed",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(
                    imported = 0,
                    skipped = 3,
                    errors = List(3) { "Feed $it: error" },
                    alreadyAdded = 0
                )
            )
        )
        assertEquals(
            "No podcasts imported, 2 failed (3 already added)",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(
                    imported = 0,
                    skipped = 5,
                    errors = listOf("A: 404", "B: 500"),
                    alreadyAdded = 3
                )
            )
        )
        assertEquals(
            "No podcasts imported",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(imported = 0, skipped = 0)
            )
        )
        assertEquals(
            "Imported 2 podcasts (1 already added)",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(imported = 2, skipped = 1, alreadyAdded = 1)
            )
        )
        // Clamping when skipped < errors.size and negative input guards
        val clamped = PodcastRepository.OpmlImportSummary(
            imported = 1,
            skipped = 1,
            errors = listOf("A: 404", "B: 500")
        )
        assertEquals(0, clamped.alreadyAdded)
        assertEquals("Imported 1 podcast, 2 failed", formatOpmlImportSummaryMessage(clamped))
        assertEquals(
            "No podcasts imported",
            formatOpmlImportSummaryMessage(
                PodcastRepository.OpmlImportSummary(imported = -1, skipped = 0, alreadyAdded = -2)
            )
        )
    }
}

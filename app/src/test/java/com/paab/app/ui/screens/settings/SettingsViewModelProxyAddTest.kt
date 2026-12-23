package com.paab.app.ui.screens.settings

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.paab.app.data.local.preferences.AppSettings
import com.paab.app.data.local.preferences.FakeAppSettingsStore
import com.paab.app.data.local.preferences.ProxyServerConfig
import com.paab.app.data.network.IpGeoService
import com.paab.app.data.network.ProxyCheckResult
import com.paab.app.data.network.ProxyHealthService
import com.paab.app.data.network.ProxyHttpClientFactory
import com.paab.app.data.repository.PodcastRepository
import com.paab.app.playback.AutoRefreshScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/**
 * Tests for adding proxy servers in [SettingsViewModel.addProxyServer].
 *
 * Verifies:
 * 1. Existing servers are retained and not lost when adding a new server.
 * 2. Optimistic UI update: the new server is immediately visible in [SettingsViewModel.state]
 *    before the background DataStore coroutine finishes.
 * 3. Correct active server resolution (first server becomes active; existing active server retained).
 * 4. State rollback if the DataStore write fails.
 * 5. Input validation (blank name, blank host, invalid ports).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelProxyAddTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var store: FakeAppSettingsStore
    private lateinit var viewModel: SettingsViewModel

    private val server1 = ProxyServerConfig(
        id = "server-1",
        name = "First Server",
        host = "10.0.0.1",
        port = 1080
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        store = FakeAppSettingsStore(
            AppSettings(
                proxyServers = listOf(server1),
                selectedProxyServerId = server1.id
            )
        )
        viewModel = buildViewModel(store)
        testDispatcher.scheduler.runCurrent()
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    // ----------------------------------------------------------------
    // Core preservation test: adding new server preserves existing ones
    // ----------------------------------------------------------------

    @Test
    fun addProxyServer_preservesExistingServers_inStateAndStore() {
        val result = viewModel.addProxyServer(
            name = "Second Server",
            host = "10.0.0.2",
            port = 8080
        )
        assertTrue("Expected addProxyServer to succeed", result.isSuccess)

        // Optimistically present in state
        val stateServers = viewModel.state.value.proxyServers
        assertEquals("Both existing and new server must be in state", 2, stateServers.size)
        assertEquals("First Server", stateServers[0].name)
        assertEquals("Second Server", stateServers[1].name)

        // Run scheduler so DataStore coroutine completes
        testDispatcher.scheduler.runCurrent()

        // Check store persistence
        val storedServers = store.stateFlow.value.proxyServers
        assertEquals("Both existing and new server must be in store", 2, storedServers.size)
        assertEquals("First Server", storedServers[0].name)
        assertEquals("Second Server", storedServers[1].name)
    }

    // ----------------------------------------------------------------
    // Optimistic update before DataStore write
    // ----------------------------------------------------------------

    @Test
    fun addProxyServer_optimisticallyUpdatesState_beforeDataStoreCompletes() {
        viewModel.addProxyServer(
            name = "Second Server",
            host = "10.0.0.2",
            port = 8080
        )

        // State has 2 servers immediately
        assertEquals(2, viewModel.state.value.proxyServers.size)
        assertEquals("Second Server", viewModel.state.value.proxyServers[1].name)

        // Store still only has 1 server before scheduler runs
        assertEquals(1, store.stateFlow.value.proxyServers.size)

        // Advance scheduler
        testDispatcher.scheduler.runCurrent()

        // Store now also has 2 servers
        assertEquals(2, store.stateFlow.value.proxyServers.size)
    }

    // ----------------------------------------------------------------
    // Active server resolution
    // ----------------------------------------------------------------

    @Test
    fun addProxyServer_whenEmpty_becomesActiveProxyServer() {
        val emptyStore = FakeAppSettingsStore(AppSettings(proxyServers = emptyList()))
        val emptyVm = buildViewModel(emptyStore)
        testDispatcher.scheduler.runCurrent()

        emptyVm.addProxyServer(
            name = "Sole Server",
            host = "192.168.1.50",
            port = 9050
        )

        // Sole server immediately becomes active
        assertNotNull(emptyVm.state.value.activeProxyServer)
        assertEquals("Sole Server", emptyVm.state.value.activeProxyServer?.name)

        testDispatcher.scheduler.runCurrent()
        assertEquals("Sole Server", emptyVm.state.value.activeProxyServer?.name)

        emptyVm.viewModelScope.cancel()
    }

    @Test
    fun addProxyServer_whenNonEmpty_retainsExistingActiveServer() {
        viewModel.addProxyServer(
            name = "Second Server",
            host = "10.0.0.2",
            port = 8080
        )

        // Active server remains server1
        assertEquals("First Server", viewModel.state.value.activeProxyServer?.name)

        testDispatcher.scheduler.runCurrent()
        assertEquals("First Server", viewModel.state.value.activeProxyServer?.name)
    }

    // ----------------------------------------------------------------
    // Rollback on DataStore failure
    // ----------------------------------------------------------------

    @Test
    fun addProxyServer_rollsBackState_whenDataStoreWriteFails() {
        val failingStore = object : FakeAppSettingsStore(
            AppSettings(
                proxyServers = listOf(server1),
                selectedProxyServerId = server1.id
            )
        ) {
            override suspend fun addProxyServer(server: ProxyServerConfig): ProxyServerConfig {
                throw java.io.IOException("Disk full")
            }
        }
        val failingVm = buildViewModel(failingStore)
        testDispatcher.scheduler.runCurrent()

        val result = failingVm.addProxyServer(
            name = "Doomed Server",
            host = "10.0.0.99",
            port = 1080
        )
        assertTrue(result.isSuccess)

        // Optimistic state has 2 servers
        assertEquals(2, failingVm.state.value.proxyServers.size)

        // Advance scheduler -> exception thrown -> rollback
        testDispatcher.scheduler.runCurrent()

        assertEquals("State must roll back to 1 server on failure", 1, failingVm.state.value.proxyServers.size)
        assertEquals("First Server", failingVm.state.value.proxyServers[0].name)
        assertTrue(
            "proxyMessage must report the failure",
            failingVm.state.value.proxyMessage?.contains("Failed to add proxy server") == true
        )

        failingVm.viewModelScope.cancel()
    }

    @Test
    fun addProxyServer_rethrowsCancellationException() {
        val cancellingStore = object : FakeAppSettingsStore(
            AppSettings(
                proxyServers = listOf(server1),
                selectedProxyServerId = server1.id
            )
        ) {
            override suspend fun addProxyServer(server: ProxyServerConfig): ProxyServerConfig {
                throw kotlinx.coroutines.CancellationException("Scope cancelled")
            }
        }
        val cancellingVm = buildViewModel(cancellingStore)
        testDispatcher.scheduler.runCurrent()

        cancellingVm.addProxyServer(
            name = "Cancelled Server",
            host = "10.0.0.99",
            port = 1080
        )

        testDispatcher.scheduler.runCurrent()

        // CancellationException must not trigger rollback or set an error message
        assertEquals(2, cancellingVm.state.value.proxyServers.size)
        assertEquals("Cancelled Server", cancellingVm.state.value.proxyServers[1].name)
        assertNull(cancellingVm.state.value.proxyMessage)

        cancellingVm.viewModelScope.cancel()
    }

    // ----------------------------------------------------------------
    // Input validation
    // ----------------------------------------------------------------

    @Test
    fun addProxyServer_blankName_returnsFailureAndDoesNotChangeState() {
        val result = viewModel.addProxyServer(
            name = "   ",
            host = "10.0.0.2",
            port = 1080
        )
        assertTrue(result.isFailure)
        assertEquals(1, viewModel.state.value.proxyServers.size)
    }

    @Test
    fun addProxyServer_blankHost_returnsFailureAndDoesNotChangeState() {
        val result = viewModel.addProxyServer(
            name = "Valid Name",
            host = "   ",
            port = 1080
        )
        assertTrue(result.isFailure)
        assertEquals(1, viewModel.state.value.proxyServers.size)
    }

    @Test
    fun addProxyServer_invalidPort_returnsFailureAndDoesNotChangeState() {
        val resultLow = viewModel.addProxyServer(name = "Valid", host = "10.0.0.2", port = 0)
        assertTrue(resultLow.isFailure)

        val resultHigh = viewModel.addProxyServer(name = "Valid", host = "10.0.0.2", port = 65536)
        assertTrue(resultHigh.isFailure)

        assertEquals(1, viewModel.state.value.proxyServers.size)
    }

    @Test
    fun addProxyServer_trimmedFields_savedWithoutSurroundingSpaces() {
        viewModel.addProxyServer(
            name = "  Padded Name  ",
            host = "  10.0.0.3  ",
            port = 1080
        )
        testDispatcher.scheduler.runCurrent()

        val added = store.stateFlow.value.proxyServers.last()
        assertEquals("Padded Name", added.name)
        assertEquals("10.0.0.3", added.host)
    }

    @Test
    fun init_whenProxyEnabled_verifiesConnectionAndSetsIpGeo() {
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(server1),
                selectedProxyServerId = server1.id
            )
        )
        val vm = buildViewModel(proxyStore)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Current IP: 0.0.0.0\nGeo: XX", vm.state.value.currentIpGeoText)
        assertNull(vm.state.value.activeProxyError)
        vm.viewModelScope.cancel()
    }

    @Test
    fun init_whenProxyReturnsUnknownOrBlankGeo_displaysGeoUnknown() {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(server1),
                selectedProxyServerId = server1.id
            )
        )
        val unknownHealthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult =
                ProxyCheckResult.Success("84.32.190.246", "Unknown")
        }
        val blankGeoIpService = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("84.32.190.246" to "")
        }

        val vm = SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = proxyStore,
            podcastRepository = Mockito.mock(PodcastRepository::class.java),
            autoRefreshScheduler = Mockito.mock(AutoRefreshScheduler::class.java),
            proxyHttpClientFactory = factory,
            ipGeoService = blankGeoIpService,
            proxyHealthService = unknownHealthService
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Current IP: 84.32.190.246\nGeo: Unknown", vm.state.value.currentIpGeoText)

        vm.loadCurrentIpGeo()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Current IP: 84.32.190.246\nGeo: Unknown", vm.state.value.currentIpGeoText)
        vm.viewModelScope.cancel()
    }

    @Test
    fun formatIpGeoText_alwaysIncludesGeoLine() {
        assertEquals("Current IP: 1.2.3.4\nGeo: US", formatIpGeoText("1.2.3.4", "US"))
        assertEquals("Current IP: 1.2.3.4\nGeo: Unknown", formatIpGeoText("1.2.3.4", "Unknown"))
        assertEquals("Current IP: 1.2.3.4\nGeo: Unknown", formatIpGeoText("1.2.3.4", ""))
        assertEquals("Current IP: 1.2.3.4\nGeo: Unknown", formatIpGeoText("1.2.3.4", "   "))
    }

    @Test
    fun staleProxyCheck_doesNotOverwriteNewerDirectIpGeo() {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()
        val serverA = ProxyServerConfig(id = "a", name = "A", host = "10.0.0.1", port = 1080)
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(serverA),
                selectedProxyServerId = serverA.id
            )
        )
        val staleGate = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        val slowHealthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult = staleGate.await()
        }
        val directIpService = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("9.9.9.9" to "DE")
        }

        val vm = SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = proxyStore,
            podcastRepository = Mockito.mock(PodcastRepository::class.java),
            autoRefreshScheduler = Mockito.mock(AutoRefreshScheduler::class.java),
            proxyHttpClientFactory = factory,
            ipGeoService = directIpService,
            proxyHealthService = slowHealthService
        )
        testDispatcher.scheduler.runCurrent()

        vm.setProxyEnabled(false)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Current IP: 9.9.9.9\nGeo: DE", vm.state.value.currentIpGeoText)

        // Complete the stale proxy probe after direct lookup finished
        staleGate.complete(ProxyCheckResult.ProxyFailed("timed out"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Current IP: 9.9.9.9\nGeo: DE", vm.state.value.currentIpGeoText)
        assertNull(vm.state.value.activeProxyError)
        vm.viewModelScope.cancel()
    }

    @Test
    fun addAndUpdateProxyServer_whenProxyDisabled_doesNotLeaveIsProxyCheckingTrue() {
        val disabledStore = FakeAppSettingsStore(AppSettings(isProxyEnabled = false))
        val vm = buildViewModel(disabledStore)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.addProxyServer(name = "First", host = "10.0.0.1", port = 1080)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.state.value.isProxyChecking)

        val addedId = vm.state.value.proxyServers.single().id
        vm.updateProxyServer(id = addedId, name = "Renamed", host = "10.0.0.2", port = 1080)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.state.value.isProxyChecking)
        vm.viewModelScope.cancel()
    }

    @Test
    fun staleBackgroundEditCheck_doesNotOverwriteNewerForegroundCheckForSameServer() {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(server1),
                selectedProxyServerId = server1.id
            )
        )
        val bgGate = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        val fgGate = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        var callIndex = 0
        val healthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult {
                return when (++callIndex) {
                    1 -> ProxyCheckResult.Success("1.1.1.1", "US") // init
                    2 -> bgGate.await() // background edit check for server1
                    else -> fgGate.await() // newer foreground select check for server1
                }
            }
        }
        val ipService = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("9.9.9.9" to "DE")
        }

        val vm = SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = proxyStore,
            podcastRepository = Mockito.mock(PodcastRepository::class.java),
            autoRefreshScheduler = Mockito.mock(AutoRefreshScheduler::class.java),
            proxyHttpClientFactory = factory,
            ipGeoService = ipService,
            proxyHealthService = healthService
        )
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Current IP: 1.1.1.1\nGeo: US", vm.state.value.currentIpGeoText)

        // Start background edit check for active server1
        vm.updateProxyServer(id = server1.id, name = "Edited", host = "10.0.0.10", port = 1080)
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.isProxyChecking)

        // Before background check finishes, user re-selects the same server1 -> starts foreground check
        vm.selectProxyServer(server1.id)
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.isProxyChecking)

        // Complete the stale background check (even if non-cancellable) while foreground check is still running
        bgGate.complete(ProxyCheckResult.Success("2.2.2.2", "NL"))
        testDispatcher.scheduler.runCurrent()

        assertTrue("Foreground check must remain active", vm.state.value.isProxyChecking)
        assertEquals("Current IP: 1.1.1.1\nGeo: US", vm.state.value.currentIpGeoText)

        // Now complete the newer foreground check
        fgGate.complete(ProxyCheckResult.Success("84.32.190.246", "LT"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.state.value.isProxyChecking)
        assertEquals("Current IP: 84.32.190.246\nGeo: LT", vm.state.value.currentIpGeoText)
        assertNull(vm.state.value.activeProxyError)
        vm.viewModelScope.cancel()
    }

    @Test
    fun inactiveBackgroundCheck_doesNotOverwriteActiveUiAfterSwitchingToThatServer() {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()
        val server2 = ProxyServerConfig(id = "server-2", name = "Second", host = "10.0.0.2", port = 1080)
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(server1, server2),
                selectedProxyServerId = server1.id
            )
        )
        val bgGate = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        val fgGate = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        val healthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            private var server2Calls = 0
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult {
                return if (server.id == server1.id) {
                    ProxyCheckResult.Success("1.1.1.1", "US")
                } else {
                    if (++server2Calls == 1) bgGate.await() else fgGate.await()
                }
            }
        }
        val ipService = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("9.9.9.9" to "DE")
        }

        val vm = SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = proxyStore,
            podcastRepository = Mockito.mock(PodcastRepository::class.java),
            autoRefreshScheduler = Mockito.mock(AutoRefreshScheduler::class.java),
            proxyHttpClientFactory = factory,
            ipGeoService = ipService,
            proxyHealthService = healthService
        )
        testDispatcher.scheduler.advanceUntilIdle()

        // Edit inactive server2 -> starts un-keyed background check
        vm.updateProxyServer(id = server2.id, name = "Second Edited", host = "10.0.0.20", port = 1080)
        testDispatcher.scheduler.runCurrent()

        // User switches to server2 while its old background check is still pending
        vm.selectProxyServer(server2.id)
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.isProxyChecking)

        // Old background check finishes with stale IP/status
        bgGate.complete(ProxyCheckResult.Success("2.2.2.2", "NL"))
        testDispatcher.scheduler.runCurrent()

        assertTrue("Foreground check for server2 must remain active", vm.state.value.isProxyChecking)
        assertEquals("Current IP: 1.1.1.1\nGeo: US", vm.state.value.currentIpGeoText)

        fgGate.complete(ProxyCheckResult.Success("84.32.190.246", "LT"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.state.value.isProxyChecking)
        assertEquals("Current IP: 84.32.190.246\nGeo: LT", vm.state.value.currentIpGeoText)
        vm.viewModelScope.cancel()
    }

    @Test
    fun deletedInactiveServer_pendingBackgroundFailureDoesNotResurrectNotification() {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()
        val server2 = ProxyServerConfig(id = "server-2", name = "Second", host = "10.0.0.2", port = 1080)
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(server1, server2),
                selectedProxyServerId = server1.id
            )
        )
        val bgGate = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        val healthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult {
                return if (server.id == server1.id) {
                    ProxyCheckResult.Success("1.1.1.1", "US")
                } else {
                    bgGate.await()
                }
            }
        }
        val ipService = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("9.9.9.9" to "DE")
        }

        val vm = SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = proxyStore,
            podcastRepository = Mockito.mock(PodcastRepository::class.java),
            autoRefreshScheduler = Mockito.mock(AutoRefreshScheduler::class.java),
            proxyHttpClientFactory = factory,
            ipGeoService = ipService,
            proxyHealthService = healthService
        )
        testDispatcher.scheduler.advanceUntilIdle()

        vm.updateProxyServer(id = server2.id, name = "Second Edited", host = "10.0.0.20", port = 1080)
        testDispatcher.scheduler.runCurrent()

        vm.deleteProxyServer(server2.id)
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.state.value.topProxyNotification)

        // Even if the stale background check completes with failure, it must not resurrect the notification
        bgGate.complete(ProxyCheckResult.ProxyFailed("boom"))
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.state.value.topProxyNotification)
        vm.viewModelScope.cancel()
    }

    @Test
    fun inactiveBackgroundCheck_exceptionDoesNotRollBackSavedServer() {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()
        val server2 = ProxyServerConfig(id = "server-2", name = "Second", host = "10.0.0.2", port = 1080)
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(server1, server2),
                selectedProxyServerId = server1.id
            )
        )
        val healthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult {
                if (server.id == server2.id) throw IllegalStateException("probe exploded")
                return ProxyCheckResult.Success("1.1.1.1", "US")
            }
        }
        val ipService = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("9.9.9.9" to "DE")
        }

        val vm = SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = proxyStore,
            podcastRepository = Mockito.mock(PodcastRepository::class.java),
            autoRefreshScheduler = Mockito.mock(AutoRefreshScheduler::class.java),
            proxyHttpClientFactory = factory,
            ipGeoService = ipService,
            proxyHealthService = healthService
        )
        testDispatcher.scheduler.advanceUntilIdle()

        val server3CountBefore = vm.state.value.proxyServers.size
        vm.updateProxyServer(id = server2.id, name = "Committed Name", host = "10.0.0.20", port = 1080)
        // Must not throw uncaught exception into viewModelScope or roll back saved server.
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(server3CountBefore, vm.state.value.proxyServers.size)
        assertEquals("Committed Name", vm.state.value.proxyServers.first { it.id == server2.id }.name)
        assertEquals("Proxy server updated.", vm.state.value.proxyMessage)
        assertEquals(server2.id, vm.state.value.topProxyNotification?.serverId)
        assertEquals("Committed Name cant connect to proxy", vm.state.value.topProxyNotification?.message)
        vm.viewModelScope.cancel()
    }

    @Test
    fun disablingProxyDuringActiveEditCheck_staleFailureDoesNotRestoreNotification() {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(server1),
                selectedProxyServerId = server1.id
            )
        )
        val editGate = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        var staleResultReturned = false
        var server1Calls = 0
        val healthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult {
                return if (++server1Calls == 1) {
                    ProxyCheckResult.Success("1.1.1.1", "US")
                } else {
                    // Ignore coroutine cancellation so checkProxy actually returns the stale result into verifyProxyConnection.
                    kotlin.coroutines.suspendCoroutine<ProxyCheckResult> { continuation ->
                        editGate.invokeOnCompletion {
                            continuation.resumeWith(Result.success(editGate.getCompleted()))
                        }
                    }.also { staleResultReturned = true }
                }
            }
        }
        val ipService = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("9.9.9.9" to "DE")
        }

        val vm = SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = proxyStore,
            podcastRepository = Mockito.mock(PodcastRepository::class.java),
            autoRefreshScheduler = Mockito.mock(AutoRefreshScheduler::class.java),
            proxyHttpClientFactory = factory,
            ipGeoService = ipService,
            proxyHealthService = healthService
        )
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Current IP: 1.1.1.1\nGeo: US", vm.state.value.currentIpGeoText)

        // Edit active proxy -> starts background+foreground check
        vm.updateProxyServer(id = server1.id, name = "Edited Active", host = "10.0.0.10", port = 1080)
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.isProxyChecking)

        // Disable proxy while check is pending -> clears notification and switches to direct IP
        vm.setProxyEnabled(false)
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.state.value.topProxyNotification)
        assertNull(vm.state.value.activeProxyError)
        assertFalse(vm.state.value.isProxyChecking)
        assertEquals("Current IP: 9.9.9.9\nGeo: DE", vm.state.value.currentIpGeoText)

        // Stale active edit check completes with failure -> must not restore notification or overwrite UI
        editGate.complete(ProxyCheckResult.ProxyFailed("timed out"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("Expected stale non-cancellable checkProxy call to return its result", staleResultReturned)
        assertNull(vm.state.value.topProxyNotification)
        assertNull(vm.state.value.activeProxyError)
        assertFalse(vm.state.value.isProxyChecking)
        assertEquals("Current IP: 9.9.9.9\nGeo: DE", vm.state.value.currentIpGeoText)
        vm.viewModelScope.cancel()
    }

    @Test
    fun disablingProxyDuringInactiveEditCheck_staleFailureDoesNotRestoreNotification() {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()
        val server2 = ProxyServerConfig(id = "server-2", name = "Inactive", host = "10.0.0.2", port = 1080)
        val proxyStore = FakeAppSettingsStore(
            AppSettings(
                isProxyEnabled = true,
                proxyServers = listOf(server1, server2),
                selectedProxyServerId = server1.id
            )
        )
        val editGate = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        var staleResultReturned = false
        val healthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult {
                return if (server.id == server1.id) {
                    ProxyCheckResult.Success("1.1.1.1", "US")
                } else {
                    // Inactive edit has expectedGeneration == null, so only background generation invalidation blocks it.
                    kotlin.coroutines.suspendCoroutine<ProxyCheckResult> { continuation ->
                        editGate.invokeOnCompletion {
                            continuation.resumeWith(Result.success(editGate.getCompleted()))
                        }
                    }.also { staleResultReturned = true }
                }
            }
        }
        val ipService = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("9.9.9.9" to "DE")
        }

        val vm = SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = proxyStore,
            podcastRepository = Mockito.mock(PodcastRepository::class.java),
            autoRefreshScheduler = Mockito.mock(AutoRefreshScheduler::class.java),
            proxyHttpClientFactory = factory,
            ipGeoService = ipService,
            proxyHealthService = healthService
        )
        testDispatcher.scheduler.advanceUntilIdle()

        // Edit inactive server2 -> starts background-only check (expectedGeneration == null)
        vm.updateProxyServer(id = server2.id, name = "Inactive Edited", host = "10.0.0.20", port = 1080)
        testDispatcher.scheduler.runCurrent()

        // Disable proxy while inactive background check is pending -> must invalidate its background generation
        vm.setProxyEnabled(false)
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.state.value.topProxyNotification)

        // Complete the stale non-cancellable check with failure -> must NOT restore topProxyNotification
        editGate.complete(ProxyCheckResult.ProxyFailed("timed out"))
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("Expected stale non-cancellable checkProxy call to return its result", staleResultReturned)
        assertNull(vm.state.value.topProxyNotification)
        assertNull(vm.state.value.activeProxyError)
        assertFalse(vm.state.value.isProxyChecking)
        assertEquals("Current IP: 9.9.9.9\nGeo: DE", vm.state.value.currentIpGeoText)
        vm.viewModelScope.cancel()
    }

    // ----------------------------------------------------------------
    // Helpers
    // ----------------------------------------------------------------

    private fun buildViewModel(appStore: FakeAppSettingsStore): SettingsViewModel {
        val mockContext = Mockito.mock(Context::class.java)
        val factory = ProxyHttpClientFactory()

        val noOpHealthService = object : ProxyHealthService(mockContext) {
            override fun isDeviceOnline() = true
            override suspend fun checkProxy(server: ProxyServerConfig): ProxyCheckResult =
                ProxyCheckResult.Success("0.0.0.0", "XX")
        }

        val noOpIpGeo = object : IpGeoService(factory) {
            override suspend fun fetchCurrentIpGeo(client: OkHttpClient?): Result<Pair<String, String>> =
                Result.success("0.0.0.0" to "XX")
        }

        val noOpScheduler = Mockito.mock(AutoRefreshScheduler::class.java)
        val noOpRepository = Mockito.mock(PodcastRepository::class.java)

        return SettingsViewModel(
            context = mockContext,
            appSettingsDataStore = appStore,
            podcastRepository = noOpRepository,
            autoRefreshScheduler = noOpScheduler,
            proxyHttpClientFactory = factory,
            ipGeoService = noOpIpGeo,
            proxyHealthService = noOpHealthService
        )
    }
}

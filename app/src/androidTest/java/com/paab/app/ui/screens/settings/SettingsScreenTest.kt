package com.paab.app.ui.screens.settings

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.paab.app.ui.theme.PaabTheme
import com.paab.app.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun settingsShowsHeaderStatusAndSections() {
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState()
                )
            }
        }

        composeRule.onNodeWithText("Settings").assertIsDisplayed()
        composeRule.onNodeWithText("Auto refresh").assertIsDisplayed()
        composeRule.onNodeWithText("Use SOCKS5 proxy").assertIsDisplayed()
        composeRule.onNodeWithText("Turn on if direct connection update fails.").assertIsDisplayed()
        composeRule.onNodeWithText("Use dark theme").assertIsDisplayed()
        composeRule.onNodeWithText("Use this option if it feels more comfortable for you.").assertIsDisplayed()
        composeRule.onNodeWithText("Use mini player").assertIsDisplayed()
        composeRule.onNodeWithText("Control playback from any screen with compact player.").assertIsDisplayed()
        composeRule.onNodeWithText("Export OPML").assertIsDisplayed()
        composeRule.onNodeWithText("Export").assertIsDisplayed()
    }

    @Test
    fun darkThemeToggleSwitchesThemeMode() {
        var selectedMode: ThemeMode? = null
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(),
                    themeMode = ThemeMode.Light,
                    onThemeModeChange = { selectedMode = it }
                )
            }
        }

        composeRule.onNodeWithText("Use dark theme").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Use dark theme").performClick()
        composeRule.runOnIdle { assertEquals(ThemeMode.Dark, selectedMode) }
    }

    @Test
    fun miniPlayerToggleSwitchesSetting() {
        var toggledState: Boolean? = null
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(isMiniPlayerEnabled = true),
                    onMiniPlayerToggle = { toggledState = it }
                )
            }
        }

        composeRule.onNodeWithText("Use mini player").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Use mini player").performClick()
        composeRule.runOnIdle { assertEquals(false, toggledState) }
    }

    @Test
    fun autoRefreshAccordionRevealsDailyRefreshTime() {
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(
                        isAutoRefreshEnabled = true,
                        dailyRefreshTime = "04:00"
                    )
                )
            }
        }

        composeRule.onNodeWithText("Feed daily refresh").assertIsDisplayed()
        composeRule.onNodeWithText("Save time").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Daily refresh time").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Daily refresh time").performClick()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("OK").assertIsDisplayed()
    }

    @Test
    fun socksProxyAccordionRevealsProxyControls() {
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(
                        isProxyEnabled = true,
                        proxyHost = "127.0.0.1",
                        proxyPort = 1080
                    )
                )
            }
        }

        composeRule.onNodeWithText("Choose proxy server").assertIsDisplayed()
        composeRule.onNodeWithText("No proxy set up. Add at least one").assertIsDisplayed()
        composeRule.onNodeWithText("Add new proxy").assertIsDisplayed()
    }

    @Test
    fun settingsDispatchesExportOpml() {
        var exports = 0
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(),
                    onExportOpml = { exports += 1 }
                )
            }
        }

        composeRule.onNode(hasText("Export") and hasClickAction()).performClick()
        composeRule.runOnIdle { assertEquals(1, exports) }
    }

    @Test
    fun settingsShowsAppBuildInfo() {
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(appBuild = "Paab v1.0.17")
                )
            }
        }

        composeRule.onNodeWithText("Current app build: Paab v1.0.17").assertIsDisplayed()
    }

    @Test
    fun settingsErrorBannerCanBeDismissed() {
        var dismissed = 0
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(errorMessage = "Could not write to selected file."),
                    onDismissError = { dismissed += 1 }
                )
            }
        }

        composeRule.onNodeWithText("Could not write to selected file.").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss")
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun settingsProxyNotificationDisplaysEditAndDismiss() {
        var editedServerId: String? = null
        var dismissed = 0
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(
                        topProxyNotification = ProxyErrorNotification(
                            serverId = "proxy-1",
                            serverName = "EU Proxy",
                            message = "Proxy EU Proxy connection failed"
                        )
                    ),
                    onNavigateToEditProxy = { editedServerId = it },
                    onDismissProxyNotification = { dismissed += 1 }
                )
            }
        }

        composeRule.onNodeWithText("Proxy EU Proxy connection failed").assertIsDisplayed()
        composeRule.onNodeWithText("Edit").assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals("proxy-1", editedServerId)
            assertEquals(1, dismissed)
        }
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(2, dismissed)
        }
    }

    @Test
    fun settingsExportMessageBannerCanBeDismissed() {
        var dismissed = 0
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(exportMessage = "OPML export saved."),
                    onDismissExportMessage = { dismissed += 1 }
                )
            }
        }

        composeRule.onNodeWithText("OPML export saved.").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss")
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun socksProxyCardDisplaysIpAndGeoUnknown() {
        val display = formatIpGeoText("84.32.190.246", "Unknown")
        composeRule.setContent {
            PaabTheme {
                SettingsScreen(
                    state = SettingsUiState(
                        isProxyEnabled = true,
                        currentIpGeoText = display
                    )
                )
            }
        }

        composeRule.onNodeWithText("Current IP: 84.32.190.246\nGeo: Unknown").assertIsDisplayed()
    }
}

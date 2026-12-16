package org.ownersss.tgws.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.ownersss.tgws.Actions
import org.ownersss.tgws.AppState
import org.ownersss.tgws.BuildConfig
import org.ownersss.tgws.update.UpdateState

class AboutScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun manualDownloadNeedsAnExplicitTap() {
        var downloads = 0
        val available = UpdateState.Available("v2.0.0", "a".repeat(64))
        val state = mutableStateOf(AppState(update = available))
        compose.setContent {
            ProxyApp(state.value, Actions(
                downloadUpdate = { downloads++ },
                setAutoUpdate = { state.value = state.value.copy(autoUpdate = it) }
            ))
        }
        compose.onNodeWithText("Настройки").performClick()
        val toggle = compose.onNodeWithText("Автообновление")
        toggle.performScrollTo().assertIsOff().performClick().assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("О проекте").performClick()
        val download = compose.onNodeWithTag("downloadUpdate").performScrollTo()
        compose.runOnIdle { assertEquals(0, downloads) }
        download.performClick()
        compose.runOnIdle { assertEquals(1, downloads) }
    }

    @Test fun manualCheckAndLinksAreIndependentOfProxy() {
        var requests = 0
        var projects = 0
        var downloads = 0
        val state = mutableStateOf(AppState())
        compose.setContent {
            ProxyApp(state.value, Actions(
                checkUpdates = {
                    requests++
                    state.value = state.value.copy(update = UpdateState.Checking)
                },
                openProject = { projects++ },
                downloadUpdate = { downloads++ }
            ))
        }
        compose.onNodeWithText("О проекте").performClick()
        compose.onNodeWithText(BuildConfig.VERSION_NAME, substring = true).assertIsDisplayed()
        compose.onNodeWithTag("downloadUpdate").assertDoesNotExist()
        val project = compose.onNodeWithTag("openProject").performScrollTo()
        compose.onNodeWithText("royalowners/tg-ws-proxy-android", useUnmergedTree = true).assertIsDisplayed()
        project.performClick()
        compose.runOnIdle {
            assertEquals(1, projects)
            assertEquals(0, requests)
        }
        val check = compose.onNodeWithTag("checkUpdates")
        check.performScrollTo().performClick()
        check.assertIsNotEnabled()
        compose.onNodeWithText("Прокси").performClick()
        compose.runOnIdle { state.value = state.value.copy(update = UpdateState.Available("v2.10.0", "b".repeat(64))) }
        compose.onNodeWithText("О проекте").performClick()
        compose.onNodeWithText("Доступно обновление").assertExists()
        compose.onNodeWithTag("openProject").assertDoesNotExist()
        compose.onNodeWithTag("checkUpdates").assertDoesNotExist()
        compose.onNodeWithText("Обновить").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, downloads)
            assertEquals(1, projects)
            assertEquals(1, requests)
        }
    }

    @Test fun failuresNeverReportAnUpToDateAppAndAllowRetry() {
        val results = listOf(
            UpdateState.Unavailable to "Релиз недоступен",
            UpdateState.RateLimited to "Слишком много запросов",
            UpdateState.Invalid to "Версия не распознана",
            UpdateState.Error to "Ошибка проверки",
            UpdateState.Current("v${BuildConfig.VERSION_NAME}") to "Обновлений нет"
        )
        val update = mutableStateOf<UpdateState>(UpdateState.Idle)
        val responses = results.iterator()
        compose.setContent {
            ProxyApp(AppState(update = update.value), Actions(checkUpdates = { update.value = responses.next().first }))
        }
        compose.onNodeWithText("О проекте").performClick()
        results.forEach { (_, title) ->
            compose.onNodeWithTag("checkUpdates").assertIsEnabled().performScrollTo().performClick()
            compose.onNodeWithText(title).assertExists()
            compose.onNodeWithTag("downloadUpdate").assertDoesNotExist()
        }
    }
}

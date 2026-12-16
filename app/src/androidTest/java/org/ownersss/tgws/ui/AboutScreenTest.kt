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

    @Test fun manualCheckAndLinksAreIndependentOfProxy() {
        var requests = 0
        var projects = 0
        var release = ""
        val state = mutableStateOf(AppState())
        compose.setContent {
            ProxyApp(state.value, Actions(
                checkUpdates = {
                    requests++
                    state.value = state.value.copy(update = UpdateState.Checking)
                },
                openProject = { projects++ },
                openRelease = { release = it }
            ))
        }
        compose.onNodeWithText("О проекте").performClick()
        compose.onNodeWithText(BuildConfig.VERSION_NAME, substring = true).assertIsDisplayed()
        compose.onNodeWithTag("openRelease").assertDoesNotExist()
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
        compose.runOnIdle { state.value = state.value.copy(update = UpdateState.Available("v2.10.0")) }
        compose.onNodeWithText("О проекте").performClick()
        compose.onNodeWithText("Доступно обновление").assertExists()
        compose.onNodeWithTag("openRelease").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("v2.10.0", release)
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
            compose.onNodeWithTag("openRelease").assertDoesNotExist()
        }
    }
}

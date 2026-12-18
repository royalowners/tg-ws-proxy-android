package org.ownersss.tgws.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.ownersss.tgws.Actions
import org.ownersss.tgws.AppState
import org.ownersss.tgws.Status

class ProxyAppTest {
    @get:Rule val compose = createComposeRule()
    private val initial = AppState(secret = "e".repeat(32))

    private fun click(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    @Test fun autopilotConfirmsOnlyWhenRunningAndKeepsTelegramLink() {
        val state = mutableStateOf(initial)
        compose.setContent {
            ProxyApp(state.value, Actions(setAutopilot = { enabled ->
                state.value = state.value.copy(engine = state.value.engine.copy(autopilot = enabled))
            }))
        }
        compose.onNodeWithText("Настройки").performClick()
        val toggle = compose.onNodeWithText("Автопилот")
        toggle.assertIsOff().performClick()
        toggle.assertIsOn()
        compose.runOnIdle { state.value = state.value.copy(status = Status.RUNNING) }
        toggle.performClick()
        compose.onNodeWithText("Отмена").performClick()
        toggle.assertIsOn().performClick()
        compose.onNodeWithText("Перезапустить").performClick()
        toggle.assertIsOff()
        compose.runOnIdle { assertEquals(initial.copy(status = Status.RUNNING).link, state.value.link) }
        compose.runOnIdle { state.value = state.value.copy(status = Status.STARTING) }
        toggle.assertIsNotEnabled()
    }

    @Test fun advancedDraftValidatesAndApplies() {
        var saved = initial.engine
        val current = initial.copy(engine = initial.engine.copy(autopilot = true))
        compose.setContent { ProxyApp(current, Actions(saveEngine = { saved = it; null })) }
        compose.onNodeWithText("Настройки").performClick()
        click("Расширенные настройки")
        click("Пул соединений")
        compose.onNode(hasSetTextAction()).performTextReplacement("17")
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Проверьте значение", substring = true).assertExists()
        compose.onNode(hasSetTextAction()).performTextReplacement("3")
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Сохранить").performClick()
        compose.runOnIdle { assertEquals(current.engine.copy(poolSize = 3), saved) }
        compose.onNodeWithText("Расширенные настройки").assertExists()
        compose.onNodeWithText("Диагностика").assertDoesNotExist()
    }

    @Test fun startWaitsForSettings() {
        compose.setContent { ProxyApp(AppState(), Actions()) }
        compose.onNodeWithText("Запустить").assertIsNotEnabled()
        compose.onNodeWithText("Прокси").assertIsSelected()
        compose.onNodeWithText("127.0.0.1:1443").assertHasNoClickAction()
    }

    @Test fun connectionControlsFollowService() {
        val state = mutableStateOf(initial)
        var commands = ""
        compose.setContent {
            ProxyApp(state.value, Actions(start = { commands += "start" },
                openTelegram = { commands += "open" }, stop = { commands += "stop" },
                restart = { commands += "restart" }))
        }
        compose.onNodeWithText("Открыть Telegram").assertIsNotEnabled()
        click("Запустить")
        compose.runOnIdle { state.value = initial.copy(status = Status.RUNNING) }
        compose.onNodeWithText("Попробовать другой способ (DD)").assertDoesNotExist()
        click("Открыть Telegram")
        click("127.0.0.1:1443")
        compose.onNodeWithText("Откройте Telegram и подтвердите подключение").assertExists()
        compose.runOnIdle { state.value = state.value.copy(sent = 47) }
        compose.onNodeWithText("Ждём ответа от Telegram").assertExists()
        compose.runOnIdle { state.value = state.value.copy(received = 106) }
        compose.onNodeWithText("Ответ от Telegram получен").assertExists()
        compose.onNodeWithText("Перезапустить").performClick()
        compose.onNodeWithContentDescription("Скопировать ссылку").assertIsEnabled()
        compose.runOnIdle { state.value = initial.copy(status = Status.OFFLINE) }
        compose.onNodeWithText("Ожидание сети").assertExists()
        compose.onNodeWithText("Открыть Telegram").assertIsNotEnabled()
        click("Остановить")
        compose.runOnIdle { assertEquals("startopenrestartstop", commands) }
    }

    @Test fun modeRemainsSelectableAfterTelegramReplies() {
        val state = mutableStateOf(initial)
        var opened = ""
        compose.setContent {
            ProxyApp(state.value, Actions(
                setMode = { state.value = state.value.copy(mode = it) },
                openTelegram = { opened = state.value.link }
            ))
        }
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("DD").assertIsSelected()
        compose.runOnIdle { state.value = initial.copy(status = Status.RUNNING, received = 512) }
        click("EE")
        compose.onNodeWithText("EE").assertIsSelected()
        compose.onNodeWithText("Прокси").performClick()
        click("Открыть Telegram")
        compose.runOnIdle { assertEquals("ee", opened.substringAfter("secret=").take(2)) }
        compose.onNodeWithText("Прокси").performClick()
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("EE").assertIsSelected()
        click("DD")
        compose.onNodeWithText("Прокси").performClick()
        click("Открыть Telegram")
        compose.runOnIdle { assertEquals("dd", opened.substringAfter("secret=").take(2)) }
    }

    @Test fun settingsValidateAndSave() {
        var settings: Pair<Int, String>? = null
        compose.setContent {
            ProxyApp(initial, Actions(generateSecret = { "b".repeat(32) },
                save = { port, secret -> settings = port to secret }))
        }
        compose.onNodeWithText("Настройки").performClick()
        val port = compose.onNodeWithTag("port")
        port.performScrollTo().performTextReplacement("65536")
        compose.onNodeWithText("Сохранить").assertIsNotEnabled()
        port.performTextReplacement("2443")
        click("Обновить")
        click("Сохранить")
        compose.runOnIdle { assertEquals(2443 to "b".repeat(32), settings) }
    }

    @Test fun themeAndLogs() {
        val state = mutableStateOf(initial.copy(logs = listOf("Остановка")))
        compose.setContent {
            ProxyApp(state.value, Actions(
                setDark = { state.value = state.value.copy(dark = it) },
                clearLogs = { state.value = state.value.copy(logs = emptyList()) }
            ))
        }
        compose.onNodeWithContentDescription("Светлая тема").performClick()
        compose.onNodeWithContentDescription("Тёмная тема").assertExists()
        compose.onNodeWithText("Журнал").performClick()
        compose.onNodeWithText("Остановка").assertExists()
        compose.onNodeWithText("Очистить").performClick()
        compose.onNodeWithText("Журнал пуст").assertExists()
        compose.onNodeWithText("Прокси").performClick()
        compose.onNodeWithText("Запустить").assertExists()
    }

    @Test fun palettesAndMotionSurviveTabChanges() {
        val state = mutableStateOf(initial)
        compose.setContent {
            ProxyApp(state.value, Actions(
                setPalette = { state.value = state.value.copy(palette = it) },
                setMotion = { state.value = state.value.copy(motion = it) }
            ))
        }
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Мята").assertIsSelected()
        click("Ирис")
        compose.onNodeWithText("Ирис").assertIsSelected()
        click("Небо")
        click("Анимация кнопки")
        compose.onNodeWithText("Прокси").performClick()
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Небо").assertIsSelected()
        compose.onNodeWithText("Анимация кнопки").assertIsOff()
    }

    @Test fun journalPagesInBothDirections() {
        val logs = List(100) { "Запись $it" }
        compose.setContent { ProxyApp(initial.copy(logs = logs), Actions()) }
        compose.onNodeWithText("Журнал").performClick()
        val newer = compose.onNodeWithContentDescription("К новым записям")
        val older = compose.onNodeWithContentDescription("К старым записям")
        newer.assertIsNotEnabled()
        older.assertIsEnabled().performClick()
        newer.assertIsEnabled().performClick()
        compose.onNodeWithText("Запись 99").assertIsDisplayed()
        compose.onNodeWithTag("events").performScrollToIndex(99)
        compose.onNodeWithText("Запись 0").assertIsDisplayed()
        older.assertIsNotEnabled()
    }

    @Test fun fastStartShowsIntermediateShapeUntilReady() {
        val state = mutableStateOf(initial)
        compose.setContent { ProxyApp(state.value, Actions()) }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { state.value = initial.copy(status = Status.RUNNING) }
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithText("Запуск прокси…").assertExists()
            compose.onNodeWithText("Запуск…").assertIsNotEnabled()
            compose.mainClock.advanceTimeBy(1500)
            compose.onNodeWithText("Прокси включён").assertExists()
            compose.onNodeWithText("Остановить").assertIsEnabled()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}

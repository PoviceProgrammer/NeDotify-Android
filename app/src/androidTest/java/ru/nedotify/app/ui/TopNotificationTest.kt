package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.ui.style.controls.LocalTopNotifications
import ru.nedotify.app.ui.style.controls.LocalTransferNotice
import ru.nedotify.app.ui.style.controls.TopNotificationHost
import ru.nedotify.app.ui.style.controls.TopNotificationLayer

class TopNotificationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun dialogReceivesCurrentNoticeAndClosingItReturnsToTransferProgress() {
        val layer = TopNotificationLayer(SnackbarHostState())
        val dialog = mutableStateOf(false)
        compose.setContent {
            NeDotifyTheme(true) {
                CompositionLocalProvider(
                    LocalTopNotifications provides layer,
                    LocalTransferNotice provides TransferCaption(TransferPhase.Processing, "Обработано · 3 из 5"),
                    LocalReduceMotion provides true,
                ) {
                    LaunchedEffect(Unit) {
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            layer.queue.showSnackbar("Файл сохранён", duration = SnackbarDuration.Indefinite)
                        }
                        layer.queue.showSnackbar("Трек добавлен", duration = SnackbarDuration.Indefinite)
                    }
                    Box(Modifier.fillMaxSize()) {
                        if (layer.dialogs.isEmpty()) TopNotificationHost(Modifier.align(Alignment.TopCenter))
                        if (dialog.value) NeDotifyDialog({ dialog.value = false }) { Text("Диалог") }
                    }
                }
            }
        }
        compose.onNodeWithText("Файл сохранён").assertIsDisplayed()
        compose.runOnIdle { dialog.value = true }
        compose.onNodeWithText("Диалог").assertIsDisplayed()
        compose.onNodeWithText("Файл сохранён").assertIsDisplayed()
        compose.onNodeWithContentDescription("Закрыть уведомление").performClick()
        compose.onNodeWithText("Трек добавлен").assertIsDisplayed()
        compose.onNodeWithContentDescription("Закрыть уведомление").performClick()
        compose.runOnIdle { dialog.value = false }
        compose.onNodeWithText("Обработано · 3 из 5").assertIsDisplayed()
    }
}

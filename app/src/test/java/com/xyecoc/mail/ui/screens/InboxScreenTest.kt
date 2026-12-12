package com.xyecoc.mail.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.xyecoc.mail.data.model.MailPreview
import com.xyecoc.mail.ui.components.MailListItem
import com.xyecoc.mail.ui.screens.inbox.InboxScreen
import com.xyecoc.mail.ui.viewmodel.InboxViewModel
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [24], qualifiers = "w320dp-h568dp")
class InboxScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun starKeepsItsTouchTargetWithoutChangingRowHeightOnSelection() {
        val selected = mutableStateOf(false)
        val important = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                MailListItem(
                    mail = MailPreview(id = 1, fromName = "Анна", subject = "Счёт", important = important.value),
                    onClick = { error("Star tap opened the message") },
                    onStarClick = { important.value = !important.value },
                    onSelect = { selected.value = !selected.value },
                    selected = selected.value,
                    selecting = selected.value,
                    modifier = Modifier.testTag("mail"),
                )
            }
        }

        val row = compose.onNodeWithTag("mail")
        row.assertHeightIsEqualTo(68.dp)
        // Tap below the painted star, within the button's touch target.
        row.performTouchInput { click(Offset(width - 28.dp.toPx(), height - 10.dp.toPx())) }
        compose.onNodeWithContentDescription("Убрать из важных").assertIsDisplayed()
        compose.onNodeWithContentDescription("Выбрать письмо «Счёт»").performClick()
        compose.onNodeWithContentDescription("Убрать из важных").assertDoesNotExist()
        row.assertHeightIsEqualTo(68.dp)
    }

    private fun showInbox(
        inbox: MutableStateFlow<List<MailPreview>>? = null,
        onSettings: () -> Unit = {},
    ): InboxViewModel {
        val model = mockk<InboxViewModel>(relaxUnitFun = true)
        every { model.mails } returns (inbox ?: MutableStateFlow(
            listOf(
                MailPreview(id = 1, fromName = "Анна", subject = "Счёт", tagName = "Работа", tagColor = "#008899"),
                MailPreview(id = 2, fromName = "Иван", subject = "Встреча", read = true),
                MailPreview(id = 3, fromName = "Маша", subject = "Книга", read = true, hasAttachments = true),
            ),
        ))
        every { model.folders } returns MutableStateFlow(emptyList())
        every { model.tags } returns MutableStateFlow(emptyList())
        every { model.currentFolder } returns MutableStateFlow("inbox")
        every { model.isRefreshing } returns MutableStateFlow(false)
        every { model.searchQuery } returns MutableStateFlow("")
        every { model.loadError } returns MutableStateFlow(null)
        every { model.isLoadingMore } returns MutableStateFlow(false)
        every { model.hasMore } returns MutableStateFlow(false)
        compose.setContent {
            MaterialTheme {
                InboxScreen({}, {}, onSettings, {}, model, "me@example.org")
            }
        }
        return model
    }

    @Test
    fun readAllIsOnTheToolbarAndImportantAndSettingsAreInTheDrawer() {
        var settingsOpened = false
        val model = showInbox { settingsOpened = true }
        compose.onNodeWithText("Почта").assertDoesNotExist()
        compose.onNodeWithText("Важное").assertIsNotDisplayed()
        compose.onNodeWithText("Настройки").assertIsNotDisplayed()
        compose.onNodeWithContentDescription("Поиск писем").assertIsDisplayed()
        compose.onNodeWithContentDescription("Поддержка").assertIsDisplayed()
        compose.onNodeWithContentDescription("Отметить всё прочитанным").assertIsDisplayed().performClick()
        verify(exactly = 1) { model.markAllRead() }
        compose.onNodeWithContentDescription("Открыть меню папок").performClick()
        compose.onNodeWithText("Важное").assertIsDisplayed()
        compose.onNodeWithText("Отметить всё прочитанным").assertDoesNotExist()
        compose.onNodeWithText("Настройки").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { org.junit.Assert.assertTrue(settingsOpened) }
        compose.onNodeWithText("Настройки").assertIsNotDisplayed()
    }

    @Test
    @Config(sdk = [28], qualifiers = "w320dp-h568dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tappingSettingsInTheDrawerOpensSettingsAndClosesTheDrawer() {
        var settingsOpened = 0
        showInbox { settingsOpened++ }
        compose.onNodeWithContentDescription("Открыть меню папок").performClick()
        compose.onNodeWithText("Настройки").assertIsDisplayed().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(1, settingsOpened) }
        compose.onNodeWithText("Настройки").assertIsNotDisplayed()
    }

    @Test
    fun liveTagAndArrivalUpdatesDoNotRequireARefreshOrLoseTheNewestMessage() {
        fun message(id: Long) = MailPreview(id = id, subject = "Письмо $id", fromName = "Анна")
        val inbox = MutableStateFlow((20L downTo 1L).map { message(it) })
        val model = showInbox(inbox)
        compose.onNodeWithText("Письмо 20").assertIsDisplayed()
        compose.runOnIdle {
            inbox.value = listOf(message(20).copy(tagName = "Работа", tagColor = "224488")) + inbox.value.drop(1)
        }
        compose.onNodeWithText("Работа").assertIsDisplayed()
        compose.runOnIdle { inbox.value = listOf(message(21)) + inbox.value }
        compose.onNodeWithText("Письмо 21").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Письмо 21")))
            .performScrollToIndex(13)
        compose.onNodeWithText("Письмо 21").assertDoesNotExist()
        compose.runOnIdle { inbox.value = inbox.value.map { it.copy(read = true) } }
        compose.onNodeWithText("Письмо 21").assertDoesNotExist()
        compose.runOnIdle { inbox.value = listOf(message(23), message(22)) + inbox.value }
        compose.onNodeWithText("Письмо 23").assertIsDisplayed()
        verify(exactly = 0) { model.refresh() }
    }

    @Test
    fun filteringAndSelectionOnlyAffectVisibleMail() {
        val model = showInbox()
        compose.onNodeWithText("С файлами").assertDoesNotExist()
        compose.onNodeWithText("Загрузить ещё").assertDoesNotExist()
        compose.onNodeWithText("Работа").assertExists()
        compose.onNodeWithText("Встреча").assertExists()
        compose.onNodeWithText("Непрочитанные", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Встреча").assertDoesNotExist()
        compose.onNodeWithText("Книга").assertDoesNotExist()
        compose.onNodeWithContentDescription("Выбрать письмо «Счёт»").performClick()
        compose.onNodeWithContentDescription("Удалить выбранные").performClick()
        compose.onNodeWithText("Отмена").performClick()
        verify(exactly = 0) { model.batchDelete(any()) }
        compose.onNodeWithContentDescription("Отметить прочитанными").performClick()
        verify(exactly = 1) { model.setRead(listOf(1L), true) }
        compose.onNodeWithContentDescription("Открыть меню папок").performClick()
        compose.onNodeWithText("Главные папки").assertIsDisplayed()
        compose.onNodeWithContentDescription("Закрыть меню").performClick()
    }
}

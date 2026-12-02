package kg.comfort.path

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class ScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun placeDetails() {
        ui.onNodeWithText("Места").performClick()
        ui.waitUntil(6000) {
            ui.onAllNodesWithText("Дубовый парк").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Дубовый парк").performClick()
        ui.onNodeWithText("Пройти сюда").assertExists()
    }

    @Test
    fun purchaseForm() {
        ui.onNodeWithText("Покупки").performClick()
        ui.onNodeWithText("Название покупки").performTextInput("Хлеб")
        ui.onNodeWithText("Добавить").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Хлеб").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun themeSetting() {
        ui.onNodeWithText("Настройки").performClick()
        ui.onNodeWithText("Тёмная тема").assertExists()
    }
}

package kg.comfort.path

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.layers.LineLayer

@HiltAndroidTest
class ScreenTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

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
        ui.onNodeWithText("Настройки").performClick()
        ui.onNodeWithText("Список покупок").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Название покупки").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Название покупки").performTextInput("Хлеб")
        ui.onNodeWithText("Добавить").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Хлеб").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun themeSetting() {
        ui.onNodeWithText("Настройки").performClick()
        ui.onNodeWithText("Тёмная тема").assertExists()
    }

    @Test
    fun addressSearchClosesBackToEndpoints() {
        ui.onNodeWithText("Откуда").performClick()
        ui.onNodeWithText("Откуда · улица и дом").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Откуда").assertIsFocused()
        ui.onNodeWithText("Откуда · улица и дом").assertDoesNotExist()
    }

    @Test
    fun resultsSurviveActivityRecreation() {
        ui.onNodeWithText("Построить маршрут").performClick()
        ui.waitUntil(12000) { ui.onAllNodesWithText("Быстрый").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Быстрый").performClick().assertIsSelected()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("Быстрый").assertIsSelected()
        ui.onNodeWithText("Ала-Тоо").assertExists()
        ui.onNodeWithText("Пересчитать").assertDoesNotExist()
        ui.onNodeWithContentDescription("Свернуть сравнение").performClick()
        ui.onNodeWithText("+25%").assertDoesNotExist()
        ui.onNodeWithContentDescription("Развернуть сравнение").performClick()
        ui.onNodeWithText("+25%").assertIsDisplayed()
        ui.onNodeWithText("Сохранить маршрут").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Маршрут сохранён").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Маршрут сохранён").assertIsNotEnabled()
    }

    @Test
    fun interruptedRouteCanBeRetried() {
        val pending = CompletableDeferred<Unit>()
        TestRoutingService.nextRequestCompletion.set(pending)
        try {
            ui.onNodeWithText("Построить маршрут").performClick()
            ui.onNodeWithText("Расчёт маршрутов…").assertIsDisplayed().assertIsNotEnabled()
            ui.onNodeWithText("Откуда").assertIsDisplayed().assertHasClickAction()
            pending.completeExceptionally(IOException("connection lost during the request"))
            ui.waitUntil(5000) { ui.onAllNodesWithText("Повторить").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Маршрут недоступен. Проверьте подключение").assertIsDisplayed()
            ui.onNodeWithText("Повторить").performClick()
            ui.waitUntil(12000) { ui.onAllNodesWithText("Быстрый").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Повторить").assertDoesNotExist()
        } finally {
            TestRoutingService.nextRequestCompletion.set(null)
            pending.cancel()
        }
    }

    @Test
    fun singleCandidateKeepsTheFastRouteAvailable() {
        TestRoutingService.singleRoute.set(true)
        try {
            ui.onNodeWithText("Построить маршрут").performClick()
            ui.waitUntil(12000) {
                ui.onAllNodesWithText("Сервис нашёл один путь в центре").fetchSemanticsNodes()
                    .isNotEmpty()
            }
            ui.onNodeWithText("Быстрый").assertIsSelected()
            ui.onNodeWithText("Комфортный").assertDoesNotExist()
            ui.onNodeWithText("Сохранить маршрут").assertIsEnabled()
        } finally {
            TestRoutingService.singleRoute.set(false)
        }
    }

    @Test
    fun swapSaveDeleteReEnablesSaveAndOpenSavedClosesSearch() {
        ui.onNodeWithContentDescription("Поменять местами").performClick()
        ui.onNodeWithText("Построить маршрут").performClick()
        ui.waitUntil(12000) { ui.onAllNodesWithText("Быстрый").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Сохранить маршрут").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Маршрут сохранён").fetchSemanticsNodes().isNotEmpty()
        }

        // Open search, then switch to Settings and open the saved route: search must close
        ui.onNodeWithText("Откуда").performClick()
        ui.onNodeWithText("Откуда · улица и дом").assertIsDisplayed()
        ui.onNodeWithText("Настройки").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Парк Панфилова → Ала-Тоо").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithText("Парк Панфилова → Ала-Тоо")[0].performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Быстрый").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Откуда · улица и дом").assertDoesNotExist()
        ui.onNodeWithText("Маршрут сохранён").assertIsNotEnabled()

        // Delete the saved route in Settings and return to Map: Save must re-enable
        ui.onNodeWithText("Настройки").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("Удалить маршрут Парк Панфилова → Ала-Тоо")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        ui.onAllNodesWithContentDescription("Удалить маршрут Парк Панфилова → Ала-Тоо")[0]
            .performClick()
        ui.onNodeWithText("Карта").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Сохранить маршрут").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Сохранить маршрут").assertIsEnabled()
    }

    @Test
    fun placeGoHereClosesSearchAndPickerWithoutBreakingStartField() {
        val vm = ViewModelProvider(ui.activity)[CityModel::class.java]

        // 1. Open search on "Откуда" (startField = true), navigate to Places -> "Пройти сюда"
        ui.onNodeWithText("Откуда").performClick()
        ui.onNodeWithText("Откуда · улица и дом").assertIsDisplayed()
        ui.onNodeWithText("Построить маршрут").assertDoesNotExist()
        assertTrue(vm.startField)

        ui.onNodeWithText("Места").performClick()
        ui.waitUntil(6000) {
            ui.onAllNodesWithText("Дубовый парк").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Дубовый парк").performClick()
        ui.onNodeWithText("Пройти сюда").performClick()

        ui.waitForIdle()
        ui.onNodeWithText("Откуда · улица и дом").assertDoesNotExist()
        ui.onNodeWithText("Построить маршрут").assertIsDisplayed()
        ui.onNodeWithText("Ала-Тоо").assertExists()
        ui.onNodeWithText("Дубовый парк").assertExists()
        assertTrue("startField=true must be preserved", vm.startField)

        // 2. Open map picker from "Куда" (startField = false), navigate to Places -> "Пройти сюда"
        ui.onNodeWithText("Куда").performClick()
        assertFalse(vm.startField)
        ui.onNodeWithText("Выбрать на карте").performClick()
        ui.onNodeWithText("Коснитесь карты, чтобы выбрать точку").assertIsDisplayed()
        ui.onNodeWithText("Построить маршрут").assertDoesNotExist()

        ui.onNodeWithText("Места").performClick()
        ui.waitUntil(6000) {
            ui.onAllNodesWithText("Парк Панфилова").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Парк Панфилова").performClick()
        ui.onNodeWithText("Пройти сюда").performClick()

        ui.waitForIdle()
        ui.onNodeWithText("Коснитесь карты, чтобы выбрать точку").assertDoesNotExist()
        ui.onNodeWithText("Построить маршрут").assertIsDisplayed()
        ui.onNodeWithText("Ала-Тоо").assertExists()
        ui.onNodeWithText("Парк Панфилова").assertExists()
        assertFalse("startField=false must be preserved", vm.startField)
    }

    @Test
    fun openExternalUrlHandlesMissingActivitySafely() {
        val noBrowserContext =
            object : ContextWrapper(ui.activity.applicationContext) {
                override fun startActivity(intent: Intent?) {
                    throw ActivityNotFoundException("No browser installed")
                }
            }
        assertFalse(
            openExternalUrl(
                noBrowserContext,
                "https://commons.wikimedia.org/wiki/File:Ala-Too-Square-2025.jpg",
            )
        )

        var captured: Intent? = null
        val okContext =
            object : ContextWrapper(ui.activity.applicationContext) {
                override fun startActivity(intent: Intent?) {
                    captured = intent
                }
            }
        assertTrue(
            openExternalUrl(
                okContext,
                "https://commons.wikimedia.org/wiki/File:Ala-Too-Square-2025.jpg",
            )
        )
        assertEquals(Intent.ACTION_VIEW, captured?.action)
        assertEquals(
            "https://commons.wikimedia.org/wiki/File:Ala-Too-Square-2025.jpg",
            captured?.dataString,
        )
        assertTrue((captured?.flags ?: 0) and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun offlineDepartureChangeOnOpenedSavedRouteRescoresLocallyInUi() {
        val vm = ViewModelProvider(ui.activity)[CityModel::class.java]
        ui.onNodeWithText("Построить маршрут").performClick()
        ui.waitUntil(12000) { ui.onAllNodesWithText("Быстрый").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Сохранить маршрут").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Маршрут сохранён").fetchSemanticsNodes().isNotEmpty()
        }

        ui.onNodeWithText("Настройки").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Ала-Тоо → Парк Панфилова").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithText("Ала-Тоо → Парк Панфилова")[0].performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Быстрый").fetchSemanticsNodes().isNotEmpty() }

        // Force Valhalla network failure for the next request and change departure time
        val offline = CompletableDeferred<Unit>().apply {
            completeExceptionally(IOException("offline"))
        }
        TestRoutingService.nextRequestCompletion.set(offline)
        try {
            val noon = java.time.Instant.parse("2026-06-21T07:00:00Z").epochSecond
            val night = java.time.Instant.parse("2026-06-21T18:00:00Z").epochSecond
            val nextTime = if (vm.epoch == noon) night else noon
            ui.runOnIdle { vm.departAt(nextTime) }
            ui.waitUntil(5000) {
                ui.onAllNodesWithText("Нет сети · тень пересчитана локально")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            ui.onNodeWithText("Быстрый").assertIsDisplayed()
            ui.onNodeWithText("Повторить").assertDoesNotExist()
        } finally {
            TestRoutingService.nextRequestCompletion.set(null)
        }
    }

    @Test
    fun mapRouteLayerZOrderFollowsActiveRoute() {
        TestRoutingService.preferShadedAlternate.set(true)
        try {
            val vm = ViewModelProvider(ui.activity)[CityModel::class.java]
            val winterNoon = java.time.Instant.parse("2026-12-01T07:00:00Z").epochSecond
            ui.runOnIdle { vm.departAt(winterNoon) }
            ui.onNodeWithText("Построить маршрут").performClick()
            ui.waitUntil(12000) {
                ui.onAllNodesWithText("Комфортный").fetchSemanticsNodes().isNotEmpty()
            }

            fun findMapView(root: View): MapView? {
                if (root is MapView) return root
                if (root is ViewGroup) {
                    for (i in 0 until root.childCount) {
                        findMapView(root.getChildAt(i))?.let { return it }
                    }
                }
                return null
            }

            fun readLayerState(): Pair<List<String>, Pair<Boolean, Boolean>>? {
                val result = AtomicReference<Pair<List<String>, Pair<Boolean, Boolean>>?>(null)
                ui.activityRule.scenario.onActivity { activity ->
                    val mv = findMapView(activity.window.decorView) ?: return@onActivity
                    mv.getMapAsync { map ->
                        val s = map.style
                        if (s != null && s.isFullyLoaded) {
                            val ids = s.layers.map { it.id }
                            val shadeLineDashed =
                                (s.getLayerAs<LineLayer>("shade-line")?.lineDasharray?.value?.isNotEmpty() ==
                                    true)
                            val shadeOutlineDashed =
                                (s.getLayerAs<LineLayer>("shade-outline")?.lineDasharray?.value?.isNotEmpty() ==
                                    true)
                            result.set(ids to (shadeLineDashed to shadeOutlineDashed))
                        }
                    }
                }
                return result.get()
            }

            ui.waitUntil(12000) {
                val state = readLayerState()
                state != null && state.first.contains("destination-dot")
            }

            // Default selection with 2 routes: "Комфортный" (shade) active on top of "Быстрый" (fast)
            val initial = readLayerState()!!
            val ids1 = initial.first
            assertTrue("shade-line should be dashed", initial.second.first)
            assertFalse("shade-outline should be solid halo without dash phase drift", initial.second.second)
            assertTrue(ids1.indexOf("fast-outline") < ids1.indexOf("fast-line"))
            assertTrue(ids1.indexOf("fast-line") < ids1.indexOf("shade-outline"))
            assertTrue(ids1.indexOf("shade-outline") < ids1.indexOf("shade-line"))
            assertTrue(ids1.indexOf("shade-line") < ids1.indexOf("origin-dot"))
            assertTrue(ids1.indexOf("origin-dot") < ids1.indexOf("destination-dot"))

            // Switch to "Быстрый": fast-outline & fast-line must move above shade-line, still below origin-dot
            ui.onNodeWithText("Быстрый").performClick().assertIsSelected()
            ui.waitUntil(5000) {
                val ids = readLayerState()?.first ?: return@waitUntil false
                ids.indexOf("shade-line") < ids.indexOf("fast-outline")
            }
            val ids2 = readLayerState()!!.first
            assertTrue(ids2.indexOf("shade-outline") < ids2.indexOf("shade-line"))
            assertTrue(ids2.indexOf("shade-line") < ids2.indexOf("fast-outline"))
            assertTrue(ids2.indexOf("fast-outline") < ids2.indexOf("fast-line"))
            assertTrue(ids2.indexOf("fast-line") < ids2.indexOf("origin-dot"))
            assertTrue(ids2.indexOf("origin-dot") < ids2.indexOf("destination-dot"))

            // Switch back to "Комфортный": shade-outline & shade-line must return above fast-line
            ui.onNodeWithText("Комфортный").performClick().assertIsSelected()
            ui.waitUntil(5000) {
                val ids = readLayerState()?.first ?: return@waitUntil false
                ids.indexOf("fast-line") < ids.indexOf("shade-outline")
            }
            val ids3 = readLayerState()!!.first
            assertTrue(ids3.indexOf("fast-outline") < ids3.indexOf("fast-line"))
            assertTrue(ids3.indexOf("fast-line") < ids3.indexOf("shade-outline"))
            assertTrue(ids3.indexOf("shade-outline") < ids3.indexOf("shade-line"))
            assertTrue(ids3.indexOf("shade-line") < ids3.indexOf("origin-dot"))
        } finally {
            TestRoutingService.preferShadedAlternate.set(false)
        }
    }

    @Test
    fun shadeTargetChipsWorkWithRealOfflineRouter() {
        TestOfflineRoutingService.useRealOffline.set(true)
        try {
            val vm = ViewModelProvider(ui.activity)[CityModel::class.java]
            val winterNoon = java.time.Instant.parse("2026-12-01T07:00:00Z").epochSecond
            ui.runOnIdle { vm.departAt(winterNoon) }
            ui.onNodeWithText("Построить маршрут").performClick()
            ui.waitUntil(15000) {
                ui.onAllNodesWithText("Быстрый").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("50%").performClick()
            ui.runOnIdle { assertEquals(50, vm.minShade) }
            ui.onNodeWithText("Макс").performClick()
            ui.runOnIdle { assertEquals(90, vm.minShade) }
            ui.onNodeWithText("Любая").performClick()
            ui.runOnIdle { assertEquals(0, vm.minShade) }
        } finally {
            TestOfflineRoutingService.useRealOffline.set(false)
        }
    }
}

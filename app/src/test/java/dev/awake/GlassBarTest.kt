package dev.awake

import androidx.activity.ComponentActivity
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import dev.awake.ui.*
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val FOLDED = "w412dp-h915dp-420dpi"

/** What the bar does, and pictures of it to look at: `recordRoborazziDebug` draws them into app/build/outputs/roborazzi. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = FOLDED, application = android.app.Application::class)
class GlassBarTest {
    /** The empty screen the tests draw on: here, and not in the manifest, as the debug build is the one that's published. */
    @get:Rule(order = 0) val screen = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<android.app.Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(android.content.ComponentName(app, ComponentActivity::class.java))
        }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val perms = Perms(true, true, true, true, true, true, {}, {}, {}, {}, {}, {}, {})
    private val shown = mutableStateOf(true)
    private val canSwipe = mutableStateOf(true)

    private fun show(start: Tab = Tab.Eyes) {
        rule.setContent {
            AwakeTheme {
                val pager = rememberPagerState(start.ordinal) { Tab.entries.size }
                val scope = rememberCoroutineScope()
                GlassPages(pager, shown.value, canSwipe.value, { scope.launch { pager.animateScrollToPage(it.ordinal) } }) {
                    val s = Settings(); val status = Status()
                    CompositionLocalProvider(LocalPerms provides perms, androidx.compose.material3.LocalContentColor provides androidx.compose.material3.MaterialTheme.colorScheme.onSurface) {
                        when (it) {
                            Tab.Eyes -> EyesScreen(s, status, perms)
                            Tab.Hand -> HandScreen(s, status)
                            Tab.Rotate -> RotateScreen(s, status, perms)
                            Tab.Apps -> AppsScreen(s, status, perms)
                            Tab.Schedules -> SchedulesScreen(s, status, perms)
                            Tab.App -> AppSettingsScreen(s, status, perms, null) {}
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun tab(t: Tab) = rule.onNode(hasText(t.label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    @Test fun eyes() { show(); shot("eyes") }
    @Test @Config(qualifiers = "w412dp-h915dp-night-420dpi") fun schedulesDark() { show(Tab.Schedules); shot("schedules-dark") }
    @Test @Config(qualifiers = "w412dp-h915dp-420dpi", fontScale = 2f) fun largeText() { show(Tab.Schedules); shot("large") }
    @Test @Config(qualifiers = "w852dp-h883dp-390dpi") fun unfolded() { show(Tab.Rotate); shot("unfolded") }
    @Test @Config(qualifiers = "w852dp-h883dp-night-390dpi") fun unfoldedDark() { show(Tab.App); shot("unfolded-dark") }
    @Test @Config(sdk = [31]) fun withoutGlass() { show(Tab.Rotate); shot("android-12") }

    @Test fun moving() {
        show(); rule.mainClock.autoAdvance = false
        tab(Tab.Rotate).performClick()
        repeat(4) { rule.mainClock.advanceTimeBy(90); shot("moving-$it") }
    }

    @Test fun everyTabOpens() {
        show()
        Tab.entries.reversed().forEach { tab(it).performClick(); rule.waitForIdle(); tab(it).assertIsSelected() }
    }

    @Test fun swipingGoesToTheNextTab() {
        show()
        rule.onRoot().performTouchInput { swipeLeft() }; rule.waitForIdle(); tab(Tab.Hand).assertIsSelected()
        rule.onRoot().performTouchInput { swipeRight() }; rule.waitForIdle(); tab(Tab.Eyes).assertIsSelected()
    }

    private fun dragTwoTabs() {
        tab(Tab.Eyes).performTouchInput { down(center); repeat(20) { moveBy(Offset(width * 2f / 20, 0f), 30) }; advanceEventTime(200); up() }
        rule.waitForIdle()
    }

    @Test fun theLensCanBeDragged() { show(); dragTwoTabs(); tab(Tab.Rotate).assertIsSelected() }

    @Test fun notFromAPageInsideSettings() {
        canSwipe.value = false; show(); dragTwoTabs(); tab(Tab.Eyes).assertIsSelected()
        rule.onRoot().performTouchInput { swipeLeft() }; rule.waitForIdle(); tab(Tab.Eyes).assertIsSelected()
    }

    /** What fades away under the bar can't be pressed by a tap that just misses it; a swipe there still turns the page. */
    @Test fun aTapBesideTheBarPressesNothing() {
        show(Tab.Eyes)
        val before = SettingsStore.value
        for (x in listOf(8f, 500f, 900f)) for (up in listOf(4f, 12f)) rule.onRoot().performTouchInput { click(Offset(x, height - up)) }
        rule.waitForIdle(); org.junit.Assert.assertEquals(before, SettingsStore.value); tab(Tab.Eyes).assertIsSelected()
        rule.onRoot().performTouchInput { swipe(Offset(900f, height - 8f), Offset(200f, height - 8f), 200) }; rule.waitForIdle()
        tab(Tab.Hand).assertIsSelected()
    }

    @Test fun itHidesAndComesBack() {
        show(); shown.value = false; rule.waitForIdle()
        tab(Tab.Eyes).assertDoesNotExist(); shot("hidden")
        shown.value = true; rule.waitForIdle(); tab(Tab.Eyes).assertIsDisplayed()
    }
}

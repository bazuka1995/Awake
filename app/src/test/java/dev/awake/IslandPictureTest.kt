package dev.awake

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import dev.awake.ui.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pictures of the Island's pages and its settings (`recordRoborazziDebug`), and that a button passes on its tap. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h1500dp-420dpi", application = android.app.Application::class)
class IslandPictureTest {
    @get:Rule(order = 0) val screen = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<android.app.Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(android.content.ComponentName(app, ComponentActivity::class.java))
        }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun pages() {
        val pressed = mutableListOf<String>()
        val shown = Island.Shown(
            Island.Content(R.drawable.ic_eye, "Looking", "Kept on by YouTube", "While YouTube is open\nFollowing your face", false, true, "Follow face"),
            Island.Caffeinate(true, "4:52 pm", 30))
        rule.setContent {
            AwakeTheme(dark = true) {
                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    for (s in listOf(Island.MAIN, Island.CAFFEINATE)) Column(Modifier.width(380.dp).background(Color.Black, RoundedCornerShape(32.dp)).padding(16.dp)) {
                        IslandPage(Island.page(shown, s)!!) { pressed += it }
                    }
                }
            }
        }
        rule.onNodeWithText("Turn off").performClick()
        rule.onNodeWithText("Eyes").performClick()
        assertEquals(listOf("caf_off", "eyes"), pressed)
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/island-pages.png")
    }

    @Test fun settings() {
        rule.setContent {
            AwakeTheme { androidx.compose.material3.Surface { Column(Modifier.verticalScroll(rememberScrollState())) { IslandGroup(Settings(islandEnabled = true)) } } }
        }
        rule.onNodeWithText("Get Island").assertExists()
        rule.onNodeWithText("How to set it up").performClick()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/island-settings.png")
    }
}

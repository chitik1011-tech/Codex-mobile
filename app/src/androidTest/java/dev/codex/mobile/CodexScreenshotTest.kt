package dev.codex.mobile

import android.os.Environment
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.codex.mobile.ui.CodexApp
import dev.codex.mobile.ui.Dispatch
import dev.codex.mobile.ui.Theme
import dev.codex.mobile.ui.UiState
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CodexScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val noOp: Dispatch = {}

    @Test
    fun desktopControlsHaveStableSemantics() {
        compose.setContent { CodexApp(UiState(theme = Theme.LIGHT), noOp) }
        compose.onNodeWithText("What should we work on?").assertExists()
        compose.onNodeWithContentDescription("Add").assertExists()
        compose.onNodeWithContentDescription("Files").assertExists()
        compose.onNodeWithContentDescription("Review").assertExists()
        compose.onNodeWithContentDescription("Terminal").assertExists()
        compose.onNodeWithContentDescription("Permissions").assertExists()
        compose.onNodeWithContentDescription("Model and effort").assertExists()
        compose.onNodeWithContentDescription("Send").assertExists()
    }

    @Test
    fun capturesLightAndDarkPortraitAndLandscape() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.executeShellCommand("mkdir -p /sdcard/Download/codex-screenshots")
        capture(device, Theme.LIGHT, "light-portrait")
        device.setOrientationLeft()
        compose.waitForIdle()
        capture(device, Theme.LIGHT, "light-landscape")
        compose.setContent { CodexApp(UiState(theme = Theme.DARK), noOp) }
        compose.waitForIdle()
        capture(device, Theme.DARK, "dark-landscape")
        device.setOrientationNatural()
        compose.waitForIdle()
        capture(device, Theme.DARK, "dark-portrait")
    }

    private fun capture(device: UiDevice, theme: Theme, name: String) {
        compose.setContent { CodexApp(UiState(theme = theme), noOp) }
        compose.waitForIdle()
        val file = File("/sdcard/Download/codex-screenshots/$name.png")
        check(device.takeScreenshot(file)) { "Screenshot failed for $name" }
    }
}

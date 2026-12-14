package dev.codex.mobile

import android.content.res.Configuration
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.codex.mobile.ui.*
import dev.codex.providers.ProviderProfile
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Each instrumentation invocation runs in one fixed emulator orientation and theme. */
@RunWith(AndroidJUnit4::class)
class CodexScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val theme = Theme.valueOf(args.getString("theme", "LIGHT"))
    private val rotation = args.getString("rotation", "0")
    private val device = UiDevice.getInstance(instrumentation)

    private fun capture(name: String) {
        compose.waitForIdle()
        SystemClock.sleep(350) // Ensure popups have reached SurfaceFlinger.
        val folder = File(requireNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "screenshots")
        check(folder.isDirectory || folder.mkdirs())
        val file = File(folder, "${theme.name.lowercase()}-$rotation-$name.png")
        check(device.takeScreenshot(file) && file.length() > 0) { "Unable to capture $name" }
    }

    private fun render() {
        val profile = ProviderProfile.presets.first().copy(model = "gpt-5.4", effort = "medium")
        val data = UiState(
            theme = theme, project = "Sample", projects = listOf("Sample", "Library"),
            profiles = listOf(profile), profile = profile, models = listOf(profile.model, "gpt-5.4-mini"),
            files = listOf("README.md", "src/Main.kt"),
            diff = "--- src/Main.kt\n+++ src/Main.kt\n@@ -1 +1 @@\n-val count = 1\n+val count = 2",
            threads = listOf(ThreadItem("1", "Sample", "Review navigation", System.currentTimeMillis(), true))
        )
        compose.setContent { CodexApp(data) {} }
    }

    @Test fun home() {
        render()
        val landscape = compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (args.containsKey("rotation")) check(landscape == (rotation == "1"))
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
        capture("home")
    }

    private fun open(label: String, name: String) {
        render()
        compose.onAllNodesWithContentDescription(label).onFirst().assertIsDisplayed().performClick()
        capture(name)
    }

    @Test fun sidebar() = open("Toggle sidebar", "toggle-sidebar")
    @Test fun attachments() = open("Add", "add")
    @Test fun permissions() = open("Permissions", "permissions")
    @Test fun model() = open("Model picker", "model")
    private fun picker(label: String, name: String) {
        render()
        compose.onNodeWithContentDescription("Model picker").performClick()
        compose.onNodeWithText(label).performClick()
        capture(name)
    }

    @Test fun models() = picker("Model", "models")
    @Test fun effort() = picker("Reasoning effort", "effort")
    @Test fun speed() = picker("Speed", "speed")
    @Test fun advanced() = picker("Advanced", "advanced")
    @Test fun files() = open("Files", "files")
    @Test fun review() = open("Review", "review")
    @Test fun terminal() = open("Terminal", "terminal")

    @Test fun keyboard() {
        render()
        compose.onAllNodes(hasSetTextAction()).onFirst().performClick().performTextInput("Review changes")
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
        capture("keyboard")
    }
}

package io.github.joanrra2.pocketwake.ui

import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.joanrra2.pocketwake.core.RemoteAccess
import io.github.joanrra2.pocketwake.ui.theme.PocketWakeTheme
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The remote desktop dialog for docs/SETUP.md. Kept apart from [ScreenshotTest]: with a
 * wNNNdp-hNNNdp screen qualifier, Robolectric never goes idle for this dialog.
 * Runs only when recording:  ./gradlew recordRoborazziDebug
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "xxhdpi")
class RemoteDialogScreenshotTest {
    @get:Rule val compose = createComposeRule()

    @Before fun onlyWhenRecording() = assumeTrue(System.getProperty("roborazzi.test.record") == "true")

    @Test fun otherApp() {
        compose.setContent {
            PocketWakeTheme(dark = false, dynamic = false) {
                RemoteDialog("MEDIA-PC", RemoteAccess("912345678", app = "AnyDesk", link = "anydesk:{id}"), onSave = {}, onDismiss = {})
            }
        }
        captureScreenRoboImage("../docs/screenshots/remote-dialog.png")
    }
}

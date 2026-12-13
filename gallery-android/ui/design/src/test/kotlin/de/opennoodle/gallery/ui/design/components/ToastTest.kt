package de.opennoodle.gallery.ui.design.components

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.design.Host
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToastTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun `the action stands after what happened, never over it`() {
    val state = SnackbarHostState()
    compose.setContent {
      Host {
        ToastHost(state)
        LaunchedEffect(Unit) { state.showSnackbar("Restored 1 asset.", actionLabel = "Undo") }
      }
    }
    compose.waitUntil(5_000) { compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty() }
    val text = compose.onNodeWithText("Restored 1 asset.").getBoundsInRoot()
    val action = compose.onNodeWithTag("toast-action").getBoundsInRoot()
    assertTrue("$text, $action", action.left >= text.right)
  }
}

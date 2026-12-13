package de.opennoodle.gallery.ui.timeline

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FactsLoaderTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun `a loader made again stops the one before, and the last stops with the grid`() {
    var watching = 0
    val marks: (List<RowKey>) -> Flow<List<TileMarks>> = {
      flow {
        watching++
        try {
          awaitCancellation()
        } finally {
          watching--
        }
      }
    }
    val words = mutableIntStateOf(0)
    val shown = androidx.compose.runtime.mutableStateOf(true)
    val list = photos(3)
    compose.setContent {
      if (shown.value) {
        val loader = rememberFactsLoader(words.intValue, marks = marks, count = { "$it" }) {}
        loader.want(list, 0, 2)
      }
    }
    compose.waitForIdle()
    assertEquals(1, watching)
    words.intValue = 1
    compose.waitForIdle()
    words.intValue = 2
    compose.waitForIdle()
    assertEquals("only the newest loader reads", 1, watching)
    shown.value = false
    compose.waitForIdle()
    assertEquals(0, watching)
  }
}

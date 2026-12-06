package de.opennoodle.gallery.ui.design.shell

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BackOrderTest {
  @get:Rule val compose = createComposeRule()

  private val order = BackOrder()
  private val left = mutableListOf<String>()
  private var open by mutableStateOf(setOf<BackLayer>())
  private var pageOpen by mutableStateOf(setOf<BackLayer>())

  private fun show() = compose.setContent {
    CompositionLocalProvider(LocalBackOrder provides order) {
      // Later ones are composed later; the order must not depend on it.
      for (layer in BackLayer.entries.reversed()) OnBack(layer, layer in open) { left += "$layer" }
      CompositionLocalProvider(LocalBackDepth provides 1) {
        for (layer in BackLayer.entries) OnBack(layer, layer in pageOpen) { left += "page $layer" }
      }
    }
  }

  private fun back() = compose.runOnIdle { runBlocking { order.go(emptyFlow()) } }

  @Test
  fun `zoom, details, viewer, typing, sheet, edit mode, the Filters page, selection, search, page, tab, and out`() {
    open = BackLayer.entries.toSet()
    show()
    val expected = listOf("Zoom", "Details", "Viewer", "Typing", "Sheet", "Editing", "Filters", "Selection", "Search", "Page", "Tab")
    for (layer in expected) {
      compose.runOnIdle { assertEquals(layer, "${order.next}") }
      back()
      open = open - BackLayer.valueOf(layer)
    }
    compose.runOnIdle {
      assertEquals(expected, left)
      assertFalse(order.isWaited)
      assertNull(order.next)
    }
  }

  @Test
  fun `a page comes before whatever lies under it`() {
    open = setOf(BackLayer.Tab, BackLayer.Selection)
    pageOpen = setOf(BackLayer.Page)
    show()
    back()
    pageOpen = pageOpen + BackLayer.Selection
    back()
    pageOpen = emptySet()
    back()
    assertEquals(listOf("page Page", "page Selection", "Selection"), left)
  }

  @Test
  fun `a gesture goes to its end with the one it started with`() = runTest(UnconfinedTestDispatcher()) {
    val gesture = Channel<BackGesture>()
    order.add(BackOrder.Waiting(0, BackLayer.Tab) { it.collect { }; left += "tab" })
    launch { order.go(gesture.consumeAsFlow()) }
    order.add(BackOrder.Waiting(1, BackLayer.Page) { left += "page" })
    gesture.close()
    assertEquals(listOf("tab"), left)
  }

  @Test
  fun `a gesture that is let go at the edge leaves nothing`() = runTest(UnconfinedTestDispatcher()) {
    val seen = mutableListOf<Float>()
    var cancelled = false
    val handle: suspend (Flow<BackGesture>) -> Unit = {
      try {
        it.collect { event -> seen += event.progress }
        left += "left"
      } catch (e: CancellationException) {
        cancelled = true
        throw e
      }
    }
    order.add(BackOrder.Waiting(0, BackLayer.Tab, handle))
    val gesture = Channel<BackGesture>()
    val job = launch { order.go(gesture.consumeAsFlow()) }
    gesture.send(BackGesture(.2f))
    gesture.send(BackGesture(.4f))
    job.cancelAndJoin()
    assertEquals(listOf(.2f, .4f), seen)
    assertTrue(cancelled)
    assertTrue(left.isEmpty())
  }

  @Test
  fun `with nobody waiting a gesture is only followed`() = runBlocking { order.go(flowOf(BackGesture(.5f))) }
}

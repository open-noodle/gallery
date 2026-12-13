package de.opennoodle.gallery.feature.photos

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.EmptyTimeline
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.backup.TileUpload
import de.opennoodle.gallery.ui.timeline.TileUploads
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhotosModelTest {
  private class Scene(test: TestScope) {
    val timelines = FakeTimelines()
    val settings = FakeSettings()
    val status = MutableStateFlow<SyncStatus?>(SyncStatus(completedAt = 1))
    val link = MutableStateFlow<ServerLink?>(ServerLink("x", ServerState.Reachable))
    val model = PhotosModel(test.backgroundScope, timelines, settings, status, link)
    val seen = ArrayList<PhotosState>()
    val test = test

    fun watch() = test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) { model.state.collect { seen += it } }
    val content get() = model.state.value.content
  }

  private fun scene(block: suspend Scene.() -> Unit) = runTest { Scene(this).block() }

  @Test fun `nothing is read while nobody looks`() = scene {
    test.runCurrent()
    assertTrue(timelines.opened.isEmpty())
    watch()
    test.runCurrent()
    assertEquals(listOf<TimelineScope>(TimelineScope.Main()), timelines.opened.map { it.scope })
  }

  @Test fun `a page that is left for a moment finds its photos, one that is left for long lets go`() = scene {
    val job = watch()
    test.runCurrent()
    job.cancel()
    test.advanceTimeBy(1_000)
    assertEquals(0, timelines.opened.single().closes)
    test.advanceTimeBy(10_000)
    assertEquals(1, timelines.opened.single().closes)
  }

  @Test fun `photos are shown as they come`() = scene {
    watch()
    test.runCurrent()
    assertEquals(PhotosContent.Loading, content)
    val list = list(3)
    timelines.opened.single().state.value = TimelineState.Ready(list)
    test.runCurrent()
    assertSame(list, (content as PhotosContent.Photos).snapshot)
  }

  // ---- why there are none

  private fun Scene.empty() {
    watch()
    test.runCurrent()
    timelines.opened.last().state.value = TimelineState.Ready(list(0))
    test.runCurrent()
  }

  @Test fun `after a whole sync there is nothing here`() = scene {
    empty()
    assertEquals(PhotosContent.Empty(EmptyTimeline.NothingHere), content)
  }

  @Test fun `before that they may be on their way, and how many came is said`() = scene {
    status.value = SyncStatus(isRunning = true, received = 1200)
    empty()
    assertEquals(PhotosContent.Empty(EmptyTimeline.Arriving, 1200), content)
    status.value = SyncStatus()
    link.value = ServerLink("x", ServerState.Unreachable)
    test.runCurrent()
    assertEquals(PhotosContent.Empty(EmptyTimeline.Unreachable), content)
  }

  @Test fun `a narrowed view says that it is the view`() = scene {
    settings.state.value = AppSettings(photoGrid = PhotoGridSettings(libraryView = LibraryView.Spaces))
    timelines.hasTimelineSpace.value = true
    empty()
    assertEquals(PhotosContent.Empty(EmptyTimeline.NothingInView), content)
  }

  @Test fun `signed out, the phone's photos are all there is`() = scene {
    status.value = null
    empty()
    assertEquals(PhotosContent.Empty(EmptyTimeline.NothingHere), content)
  }

  @Test fun `an index that cannot be read is neither empty nor loading, and can be asked for again`() = scene {
    watch()
    test.runCurrent()
    timelines.opened.single().state.value = TimelineState.Failed(IllegalStateException())
    test.runCurrent()
    assertEquals(PhotosContent.Failed, content)
    model.retry()
    assertEquals(1, timelines.opened.single().refreshes)
  }

  @Test fun `a running sync does not make a new state of the photos`() = scene {
    watch()
    test.runCurrent()
    timelines.opened.single().state.value = TimelineState.Ready(list(3))
    test.runCurrent()
    val before = seen.size
    repeat(20) {
      status.value = SyncStatus(isRunning = true, received = it)
      test.runCurrent()
    }
    assertEquals(before, seen.size)
  }

  // ---- library view

  @Test fun `the remembered view is used at once, and the timeline is not opened twice`() = scene {
    settings.state.value = AppSettings(photoGrid = PhotoGridSettings(libraryView = LibraryView.Personal))
    timelines.hasTimelineSpace.value = true
    watch()
    test.runCurrent()
    assertEquals(listOf<TimelineScope>(TimelineScope.Main(LibraryView.Personal)), timelines.opened.map { it.scope })
    assertTrue(model.state.value.canChooseView)
  }

  @Test fun `without a space on the timeline the view is Both, whatever is remembered`() = scene {
    settings.state.value = AppSettings(photoGrid = PhotoGridSettings(libraryView = LibraryView.Spaces))
    timelines.hasTimelineSpace.value = false
    watch()
    test.runCurrent()
    assertEquals(TimelineScope.Main(LibraryView.Both), timelines.opened.last().scope)
    assertEquals(LibraryView.Both, model.state.value.view)
    assertTrue(!model.state.value.canChooseView)
    assertEquals("it is still remembered", LibraryView.Spaces, settings.state.value.photoGrid.libraryView)
  }

  @Test fun `another view is another list, and the one before is closed`() = scene {
    timelines.hasTimelineSpace.value = true
    watch()
    test.runCurrent()
    model.choose(LibraryView.Spaces)
    test.runCurrent()
    assertEquals(listOf(1, 0), timelines.opened.map { it.closes })
    assertEquals(LibraryView.Spaces, model.state.value.view)
    assertEquals(LibraryView.Spaces, settings.state.value.photoGrid.libraryView)
  }

  @Test fun `what is selected outlives the page for a while, and another view has its own`() = scene {
    timelines.hasTimelineSpace.value = true
    val job = watch()
    test.runCurrent()
    val list = list(5)
    timelines.opened.single().state.value = TimelineState.Ready(list)
    test.runCurrent()
    model.selection.value!!.set(list, 1..3, true)
    assertEquals(3, model.selection.value!!.state.value.size)
    job.cancel()
    test.advanceTimeBy(60_000)
    assertEquals(null, model.selection.value)
    watch()
    test.runCurrent()
    timelines.opened.last().state.value = TimelineState.Ready(list)
    test.runCurrent()
    assertEquals(3, model.selection.value!!.state.value.size)
    model.choose(LibraryView.Personal)
    test.runCurrent()
    assertEquals(0, model.selection.value!!.state.value.size)
  }

  @Test fun `what is selected comes back after the process ended`() = scene {
    watch()
    test.runCurrent()
    val list = list(5)
    timelines.opened.single().state.value = TimelineState.Ready(list)
    test.runCurrent()
    model.selection.value!!.set(list, 1..3, true)
    val saved = model.saveSelection()!!
    val next = PhotosModel(test.backgroundScope, timelines, settings, status, link)
    next.restoreSelection(saved)
    test.backgroundScope.launch { next.state.collect { } }
    test.runCurrent()
    timelines.opened.last().state.value = TimelineState.Ready(list)
    test.runCurrent()
    assertEquals(3, next.selection.value!!.state.value.size)
  }

  @Test fun `an upload's state is the tile's`() = assertEquals(
    listOf(TileUploads.WAITING, .4f, 1f, TileUploads.DONE, TileUploads.FAILED),
    listOf(TileUpload.Queued, TileUpload.Sending(.4f), TileUpload.Sending(1.2f), TileUpload.Uploaded, TileUpload.Failed).map { it.mark },
  )

  @Test fun `details and marks are those of the timeline that is shown`() = scene {
    watch()
    test.runCurrent()
    model.details(emptyList())
    assertEquals(1, timelines.opened.single().asked)
  }

  @Test fun `tiles per row is where the grid starts again`() {
    val settings = PhotoGridSettings(density = 4).withTilesPerRow(9)
    assertEquals(6, settings.tilesPerRow)
    assertEquals(null, settings.density)
  }
}

private fun list(size: Int) = IndexSnapshot(1, size, null, LongArray(size) { it + 1L }, IntArray(size) { 20_000 }, IntArray(size), IntArray(size) { 32 }, if (size > 0) intArrayOf(0) else IntArray(0))

private class FakeSettings : AppSettingsPort {
  override val state = MutableStateFlow(AppSettings())
  override fun change(edit: (AppSettings) -> AppSettings) {
    state.value = edit(state.value)
  }
}

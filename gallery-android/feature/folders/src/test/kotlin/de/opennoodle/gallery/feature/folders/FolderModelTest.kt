package de.opennoodle.gallery.feature.folders

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.FolderOrder
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** folder.page.dart, folder.provider.dart and folder_provider_test.dart, without the screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class FolderModelTest {
  private val lists = FakeFolders()
  private val timelines = FakeTimelines()
  private val settings = FakeSettings()
  private val online = MutableStateFlow(true)
  private val synced = MutableStateFlow<Long?>(null)
  private var watching: Job? = null

  private fun TestScope.model(path: String = "") = FolderModel(backgroundScope, lists, timelines, settings, online, synced, path, StandardTestDispatcher(testScheduler)).also { model ->
    watching = backgroundScope.launch { model.state.collect { } }
    runCurrent()
  }

  private fun FolderModel.shown() = state.value.content as FolderContent.Shown
  private fun FolderModel.names() = shown().folder.children.map { it.name }

  @Test
  fun `the folders come from the server's paths, a to z at first`() = runTest {
    val root = model()
    assertEquals(FolderContent.Loading, root.state.value.content)
    assertTrue("the paths are asked for while somebody looks", lists.paths.isLookedAt)
    lists.paths.set(listOf("/b/x", "/a"))
    runCurrent()
    assertEquals(listOf("a", "b"), root.names())
    assertNull(root.shown().staleSince)
    assertEquals(FolderOrder.Ascending, root.state.value.order)
  }

  @Test
  fun `the order is turned for names and photos, and kept`() = runTest {
    lists.paths.set(listOf("/a/one", "/a/two", "/a"))
    lists.photos("a").set(listOf(id(1), id(2)))
    val a = model("a")
    assertEquals(listOf("one", "two"), a.names())
    assertEquals(TimelineScope.RemoteAssets(listOf(id(1), id(2)), oldestFirst = true), timelines.opened.single().scope)
    timelines.opened.single().state.value = TimelineState.Ready(snapshot(2))
    runCurrent()
    a.toggleOrder()
    runCurrent()
    assertEquals(FolderOrder.Descending, settings.state.value.folderOrder)
    assertEquals(listOf("two", "one"), a.names())
    assertEquals(TimelineScope.RemoteAssets(listOf(id(1), id(2)), oldestFirst = false), timelines.opened.last().scope)
    assertSame("while the new order is read, the photos stay", timelines.opened.first(), (a.state.value.photos as FolderPhotos.Shown).source)
    assertFalse(timelines.opened.first().isClosed)
    timelines.opened.last().state.value = TimelineState.Ready(snapshot(2))
    runCurrent()
    assertSame(timelines.opened.last(), (a.state.value.photos as FolderPhotos.Shown).source)
    assertTrue("the old list is closed once the new one is there", timelines.opened.first().isClosed)
    assertEquals("a page opened later has it", listOf("two", "one"), model("a").names())
  }

  @Test
  fun `a search keeps the folders and photos whose names match, and reads the names once`() = runTest {
    lists.paths.set(listOf("/a/beach", "/a/alps", "/a"))
    lists.photos("a").set(listOf(id(1), id(2)))
    timelines.names += mapOf(1L to "beach_party.jpg", 2L to "IMG_2.jpg")
    val a = model("a")
    timelines.opened.single().state.value = TimelineState.Ready(snapshot(2))
    runCurrent()
    a.search("beach")
    runCurrent()
    assertEquals(listOf("beach"), a.state.value.folders.map { it.name })
    assertSame("while the names are read, the photos stay", timelines.opened.first(), (a.state.value.photos as FolderPhotos.Shown).source)
    timelines.opened.last().state.value = TimelineState.Ready(snapshot(2))
    runCurrent()
    assertTrue("what the names were read by is closed", timelines.opened[1].isClosed)
    assertEquals(TimelineScope.RemoteAssets(listOf(id(1)), oldestFirst = true), timelines.opened.last().scope)
    timelines.opened.last().state.value = TimelineState.Ready(snapshot(1))
    runCurrent()
    assertEquals(1 to 0, (a.state.value.photos as FolderPhotos.Shown).let { it.snapshot.size to it.notHere })
    a.search("img")
    runCurrent()
    assertEquals("not read again", 4, timelines.opened.size)
    assertEquals(TimelineScope.RemoteAssets(listOf(id(2)), oldestFirst = true), timelines.opened.last().scope)
    a.search(null)
    runCurrent()
    assertEquals(2, a.state.value.folders.size)
    assertEquals(TimelineScope.RemoteAssets(listOf(id(1), id(2)), oldestFirst = true), timelines.opened.last().scope)
  }

  @Test
  fun `a folder's photos are the server's ids that are here, counted`() = runTest {
    lists.paths.set(listOf("/a"))
    lists.photos("a").set(listOf(id(1), id(2), id(3)))
    val a = model("a")
    assertEquals(FolderPhotos.Loading, a.state.value.photos)
    timelines.opened.single().state.value = TimelineState.Ready(snapshot(2))
    runCurrent()
    val photos = a.state.value.photos as FolderPhotos.Shown
    assertEquals(2, photos.snapshot.size)
    assertEquals("one is not on this phone yet", 1, photos.notHere)
    assertSame(timelines.opened.single(), photos.source)
  }

  @Test
  fun `a folder with only folders in it asks for no photos`() = runTest {
    lists.paths.set(listOf("/a/b"))
    val a = model("a")
    assertEquals(FolderPhotos.None, a.state.value.photos)
    assertTrue(lists.folders.isEmpty())
    assertTrue(timelines.opened.isEmpty())
    val root = model()
    assertEquals("nor does the root", FolderPhotos.None, root.state.value.photos)
    assertTrue(lists.folders.isEmpty())
  }

  @Test
  fun `offline, what was read last is shown and said to be so`() = runTest {
    lists.paths.stale(listOf("/a"), NOW - 1000)
    lists.photos("a").stale(listOf(id(1)), NOW - 2000)
    val a = model("a")
    assertEquals(NOW - 1000, a.shown().staleSince)
    timelines.opened.single().state.value = TimelineState.Ready(snapshot(1))
    runCurrent()
    assertEquals(NOW - 2000, (a.state.value.photos as FolderPhotos.Shown).staleSince)

    lists.paths.set(listOf("/a"))
    online.value = false
    runCurrent()
    assertEquals("without the server, even a fresh answer is as of then", NOW, a.shown().staleSince)
  }

  @Test
  fun `with nothing read, it needs the server`() = runTest {
    lists.paths.missing(AppError.Unreachable)
    val root = model()
    assertEquals(FolderContent.Missing(AppError.Unreachable), root.state.value.content)
    lists.paths.set(listOf("/a"))
    lists.photos("a").missing(AppError.Offline)
    val a = model("a")
    assertEquals(FolderPhotos.Missing(AppError.Offline), a.state.value.photos)
  }

  @Test
  fun `a folder that is no longer listed is gone`() = runTest {
    lists.paths.set(listOf("/a/b"))
    val b = model("a/b")
    assertTrue(b.state.value.content is FolderContent.Shown)
    lists.paths.set(listOf("/a/c"))
    runCurrent()
    assertEquals(FolderContent.Gone, b.state.value.content)
  }

  @Test
  fun `a finished sync reads again what is looked at, and the first state is no news`() = runTest {
    lists.paths.set(listOf("/a"))
    synced.value = 5
    model()
    assertEquals(0, lists.agains)
    synced.value = 6
    runCurrent()
    assertEquals(1, lists.agains)
  }

  @Test
  fun `retry asks for the folders and the photos`() = runTest {
    lists.paths.set(listOf("/a"))
    lists.photos("a").missing()
    val a = model("a")
    a.retry()
    runCurrent()
    assertEquals(1, lists.paths.refreshed)
    assertEquals(1, lists.photos("a").refreshed)
  }

  @Test
  fun `nothing is read or held open while nobody looks`() = runTest {
    lists.paths.set(listOf("/a"))
    lists.photos("a").set(listOf(id(1)))
    model("a")
    assertTrue(lists.photos("a").isLookedAt)
    watching?.cancel()
    // What a turn of the window takes, then no more.
    advanceTimeBy(5_001)
    runCurrent()
    assertFalse(lists.paths.isLookedAt)
    assertFalse(lists.photos("a").isLookedAt)
    assertTrue(timelines.opened.single().isClosed)
  }

  @Test
  fun `a page that comes back after the process ended finds its folder by its path`() = runTest {
    settings.state.value = AppSettings(folderOrder = FolderOrder.Descending)
    lists.paths.stale(listOf("/x/y/z"), NOW, error = null)
    val z = model("x/y/z")
    assertEquals(listOf("x", "y", "z"), z.shown().folder.crumbs.map { it.name })
    assertEquals(FolderOrder.Descending, z.state.value.order)
  }
}

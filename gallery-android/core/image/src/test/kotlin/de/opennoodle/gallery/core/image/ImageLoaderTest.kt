package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Pictures are texts here: what they were decoded from, and how large. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImageLoaderTest {
  @get:Rule val folder = TemporaryFolder()

  private inner class Scene(val test: TestScope) {
    val asked = mutableListOf<String>()
    val squares = mutableListOf<Boolean>()
    val deviceSquares = mutableListOf<Boolean>()
    var serverHas: suspend (ImageLocation.Server) -> ByteArray = { "${it.size} of the server".toByteArray() }
    var deviceHas: suspend (ImageLocation.Device) -> String = { "device" }
    var decode: (String, Int) -> String = { text, side -> "$text at $side" }
    var preferRemote = false
    val thumbnails = DiskCache(File(folder.root, "thumbs"), 1_000)
    val previews = DiskCache(File(folder.root, "previews"), 1_000)
    private val dispatcher = StandardTestDispatcher(test.testScheduler)
    val loader = ImageLoader(
      test.backgroundScope,
      { location -> asked += location.size.name; serverHas(location) },
      { location, _, isSquare -> asked += "device"; deviceSquares += isSquare; deviceHas(location) },
      { bytes, side, isSquare ->
        squares += isSquare
        decode(bytes.decodeToString(), side)
      },
      thumbnails, previews, { preferRemote }, dispatcher, dispatcher, now = { test.currentTime },
    )

    suspend fun load(request: ImageRequest = cell()) = loader.load(request)
    suspend fun fails(request: ImageRequest = cell()): ImageError = runCatching { loader.load(request) }.exceptionOrNull() as ImageError
    fun pass(ms: Long) {
      test.advanceTimeBy(ms)
      test.runCurrent()
    }

    fun offline() {
      serverHas = { throw AppException(AppError.Offline) }
    }
  }

  private fun scene(block: suspend Scene.() -> Unit) = runTest { Scene(this).block() }

  @Test
  fun `the server is asked once, then the disk`() = scene {
    assertEquals("Thumbnail of the server at 100", load().picture)
    assertEquals("Thumbnail of the server at 100", load().picture)
    assertEquals(listOf("Thumbnail"), asked)
    assertTrue(load().isExact)
    load(ImageRequest(photo(), ImagePurpose.Preview, 1_000))
    assertEquals("a cell is cut to its middle, a preview is not", listOf(true, true, true, false), squares)
    assertEquals("each size has a cache of its own", listOf(true, true), listOf(thumbnails.size > 0, previews.size > 0))
  }

  @Test
  fun `a whole picture is the cell's bytes, not cut to its middle`() = scene {
    load(cell(side = 300))
    assertEquals("the thumbnail on the disk serves it", "Thumbnail of the server at 300", load(ImageRequest(photo(), ImagePurpose.Whole, 300)).picture)
    assertEquals("Preview of the server at 720", load(ImageRequest(photo(), ImagePurpose.Whole, 720)).picture)
    assertEquals(listOf("Thumbnail", "Preview"), asked)
    assertEquals(listOf(true, false, false), squares)
    load(ImageRequest(photo(device = deviceKey), ImagePurpose.Whole, 720))
    assertEquals("the phone's copy is not cut either", listOf(false), deviceSquares)
  }

  @Test
  fun `the phone's copy first, and the server when it is gone`() = scene {
    val merged = cell(photo(device = deviceKey))
    assertEquals("device", load(merged).picture)
    assertEquals(listOf("device"), asked)
    deviceHas = { throw ImageError.Missing() }
    assertEquals("Thumbnail of the server at 100", load(merged).picture)
    deviceHas = { throw ImageError.Undecodable("image/jxl") }
    assertEquals("Thumbnail of the server at 100", load(merged).picture)
  }

  @Test
  fun `offline it is the phone's copy, also for who prefers remote pictures`() = scene {
    preferRemote = true
    offline()
    assertEquals("device", load(cell(photo(device = deviceKey))).picture)
    assertEquals(listOf("Thumbnail", "device"), asked)
  }

  @Test
  fun `offline another size is better than none, and says so`() = scene {
    load(ImageRequest(photo(), ImagePurpose.Preview, 1_000))
    offline()
    val tile = load()
    assertEquals("Preview of the server at 100" to false, tile.picture to tile.isExact)
    assertTrue("a photo that was never here", fails(cell(photo(remote = de.opennoodle.gallery.core.model.RemoteId(5, 5)))) is ImageError.Unavailable)
  }

  @Test
  fun `offline the thumbnail stands in for the preview and the original`() = scene {
    load()
    offline()
    assertEquals("Thumbnail of the server at 900", load(ImageRequest(photo(), ImagePurpose.Preview, 900)).picture)
    assertEquals("Thumbnail of the server at 900", load(ImageRequest(photo(), ImagePurpose.Original, 900)).picture)
  }

  @Test
  fun `a server that says it has none is believed`() = scene {
    load(ImageRequest(photo(), ImagePurpose.Preview, 1_000))
    serverHas = { throw AppException(AppError.Gone) }
    assertTrue(fails() is ImageError.Missing)
  }

  @Test
  fun `a locked photo and an original are kept nowhere`() = scene {
    repeat(2) { load(cell(photo(locked = true))) }
    repeat(2) { load(ImageRequest(photo(locked = true), ImagePurpose.Preview, 1_000)) }
    repeat(2) { load(ImageRequest(photo(), ImagePurpose.Original, 1_000)) }
    assertEquals(6, asked.size)
    assertEquals(0L, thumbnails.size + previews.size)
    assertFalse(loader.keep(cell(photo(locked = true))))
  }

  @Test
  fun `a photo that is locked is forgotten, whatever it was kept by`() = scene {
    val ways = listOf(
      photo(hash = "h"), photo(hash = "h", edited = true),
      // Named by its id alone.
      photo(hash = null), photo(hash = null, edited = true),
    )
    for (way in ways) {
      load(cell(way))
      load(ImageRequest(way, ImagePurpose.Preview, 1_000))
    }
    val other = photo(remote = de.opennoodle.gallery.core.model.RemoteId(5, 5), hash = "h")
    load(cell(other))
    asked.clear()
    loader.forget(listOf(photo(hash = "h", locked = true)))
    assertEquals(0L, previews.size)
    load(cell(other))
    assertEquals("and no other is", 0, asked.size)
    for (way in ways) load(cell(way))
    assertEquals(4, asked.size)
  }

  @Test
  fun `one that is under way while it is locked is not kept either`() = scene {
    val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
    serverHas = { answer.await(); "late".toByteArray() }
    val loading = test.backgroundScope.async { runCatching { load() } }
    test.runCurrent()
    val forgetting = test.backgroundScope.async { loader.forget(listOf(photo(locked = true))) }
    test.runCurrent()
    answer.complete(Unit)
    test.runCurrent()
    forgetting.await()
    assertTrue(loading.await().exceptionOrNull() is ImageError.Unavailable)
    assertEquals(0L, thumbnails.size)
  }

  @Test
  fun `what cannot be decoded is fetched again once, and not kept`() = scene {
    load()
    decode = { _, _ -> throw ImageError.Undecodable("text") }
    assertTrue(fails() is ImageError.Undecodable)
    assertEquals(listOf("Thumbnail", "Thumbnail"), asked)
    assertEquals(0L, thumbnails.size)
    decode = { text, _ -> text }
    assertEquals("Thumbnail of the server", load().picture)
  }

  @Test
  fun `an empty answer is no picture`() = scene {
    serverHas = { ByteArray(0) }
    assertTrue(fails() is ImageError.Unavailable)
    assertEquals(0L, thumbnails.size)
  }

  @Test
  fun `those who want one picture share one request`() = scene {
    val gate = CompletableDeferred<Unit>()
    serverHas = { gate.await(); "x".toByteArray() }
    val loads = List(5) { test.async { load() } }
    test.runCurrent()
    gate.complete(Unit)
    assertEquals(List(5) { "x at 100" }, loads.map { it.await().picture })
    assertEquals(1, asked.size)
  }

  @Test
  fun `a request ends with the last who waits for it, unless somebody comes again`() = scene {
    var cancelled = false
    serverHas = { try { awaitCancellation() } finally { cancelled = true } }
    val one = test.launch { load() }
    val two = test.launch { load() }
    test.runCurrent()
    one.cancelAndJoin()
    pass(ImageLoader.LINGER + 1)
    assertFalse(cancelled)
    two.cancelAndJoin()
    pass(ImageLoader.LINGER - 100)
    assertFalse("the answer may be on its way", cancelled)
    pass(101)
    assertTrue(cancelled)
    serverHas = { "again".toByteArray() }
    assertEquals("again at 100", load().picture)
  }

  @Test
  fun `the answer to what nobody waits for any more is kept, and is whose who asks again`() = scene {
    serverHas = { delay(1_000); "x".toByteArray() }
    val one = test.launch { load() }
    pass(100)
    one.cancelAndJoin()
    pass(100)
    val again = test.async { load() }
    pass(700)
    assertFalse(again.isCompleted)
    pass(200)
    assertEquals("x at 100", again.await().picture)
    val other = cell(photo(remote = de.opennoodle.gallery.core.model.RemoteId(9, 9)))
    val gone = test.launch { load(other) }
    pass(100)
    gone.cancelAndJoin()
    pass(1_000)
    assertEquals("x at 100", loader.near(other)?.picture)
    assertEquals("one request each", 2, asked.size)
  }

  @Test
  fun `what was not sent yet is not sent when nobody waits for it`() = scene {
    serverHas = { awaitCancellation() }
    val loads = List(10) { i -> test.launch { load(cell(photo(remote = de.opennoodle.gallery.core.model.RemoteId(9, i.toLong())))) } }
    test.runCurrent()
    assertEquals(6, asked.size)
    loads.drop(6).forEach { it.cancelAndJoin() }
    loads[0].cancelAndJoin()
    pass(ImageLoader.LINGER + 1)
    assertEquals(6, asked.size)
    loads.forEach { it.cancel() }
  }

  @Test
  fun `near is the phone and the disk, and asks no server`() = scene {
    assertEquals(null, loader.near(cell()))
    assertEquals("device", loader.near(cell(photo(device = deviceKey)))?.picture)
    deviceHas = { throw ImageError.Missing() }
    assertEquals(null, loader.near(cell(photo(device = deviceKey))))
    assertEquals(null, loader.near(cell(photo(remote = null, device = deviceKey))))
    assertFalse("Thumbnail" in asked)
    load()
    assertEquals("Thumbnail of the server at 100", loader.near(cell())?.picture)
    assertEquals(1, asked.count { it == "Thumbnail" })
    preferRemote = true
    deviceHas = { "device" }
    assertEquals("the server's comes first", null, loader.near(cell(photo(remote = de.opennoodle.gallery.core.model.RemoteId(9, 9), device = deviceKey))))
  }

  @Test
  fun `a damaged file is not near, and heals`() = scene {
    load()
    val fine = decode
    decode = { _, _ -> throw ImageError.Undecodable("text") }
    assertEquals(null, loader.near(cell()))
    assertEquals(0L, thumbnails.size)
    decode = fine
    preferRemote = true
    load(cell(photo(device = deviceKey)))
    decode = { _, _ -> throw ImageError.Undecodable("text") }
    assertEquals("nor is the phone's for who prefers the server's", null, loader.near(cell(photo(device = deviceKey))))
    decode = fine
    assertEquals("Thumbnail of the server at 100", load().picture)
  }

  @Test
  fun `cancelling ends the phone's work too`() = scene {
    var cancelled = false
    deviceHas = { try { awaitCancellation() } finally { cancelled = true } }
    val job = test.launch { load(cell(photo(device = deviceKey))) }
    test.runCurrent()
    job.cancelAndJoin()
    assertTrue(cancelled)
    assertEquals("and does not try elsewhere", listOf("device"), asked)
  }

  @Test
  fun `few thumbnails at a time, and a preview does not wait for them`() = scene {
    val open = HashMap<ServerSize, Int>()
    val gate = CompletableDeferred<Unit>()
    serverHas = {
      open.merge(it.size, 1, Int::plus)
      gate.await()
      "x".toByteArray()
    }
    fun remote(i: Int) = photo(remote = de.opennoodle.gallery.core.model.RemoteId(9, i.toLong()))
    val cells = List(20) { i -> test.async { load(cell(remote(i))) } }
    val previews = List(20) { i -> test.async { load(ImageRequest(remote(i), ImagePurpose.Preview, 1_000)) } }
    test.runCurrent()
    assertEquals(mapOf(ServerSize.Thumbnail to 6, ServerSize.Preview to 8), open)
    gate.complete(Unit)
    (cells + previews).forEach { it.await() }
  }

  @Test
  fun `clearing leaves nothing, not even of what was on its way`() = scene {
    load()
    val gate = CompletableDeferred<Unit>()
    serverHas = { gate.await(); "late".toByteArray() }
    val waiting = test.async(start = CoroutineStart.UNDISPATCHED) { fails(ImageRequest(photo(), ImagePurpose.Preview, 1_000)) }
    test.runCurrent()
    loader.clear()
    gate.complete(Unit)
    assertTrue(waiting.await() is ImageError.Unavailable)
    assertEquals(0L, thumbnails.size + previews.size)
  }

  @Test
  fun `a picture can be fetched ahead, once`() = scene {
    assertTrue(loader.keep(cell()))
    assertFalse(loader.keep(cell()))
    assertEquals(listOf("Thumbnail"), asked)
    offline()
    assertEquals("Thumbnail of the server at 100", load().picture)
    assertFalse("only of the phone", loader.keep(cell(photo(remote = null, device = deviceKey))))
  }

  @Test
  fun `faces are kept with the thumbnails`() = scene {
    val face = cell(ImageSubject.Face(remoteId))
    load(face)
    offline()
    assertEquals("Thumbnail of the server at 100", load(face).picture)
  }
}

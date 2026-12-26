package de.opennoodle.gallery.feature.create

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.FilmOrder
import de.opennoodle.gallery.core.model.create.FilmServer
import de.opennoodle.gallery.core.model.create.MadeFilm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

/** The same cases as the iPhone app's `FilmModelTests`. */
@RunWith(AndroidJUnit4::class)
class FilmModelTest {
  private lateinit var ports: FakePorts
  private val server = FakeFilms()

  private fun CoroutineScope.model(start: Route.Film): FilmModel {
    ports = FakePorts(this)
    return FilmModel(ports, FilmShelf(server), start, ports.music, EmptyCoroutineContext)
  }

  @Test
  fun `starts with all photos, in their shape`() = runBlocking {
    val model = model(Route.Film(photos(1..40, 300, 400), "a".repeat(100)))
    assertEquals(30, model.chosen.size)
    assertEquals(Film.Shape.Portrait, model.shape)
    assertEquals(80, model.title.length)
    assertTrue(model.canMake)
  }

  @Test
  fun `a photo that comes back is where it was`() = runBlocking {
    val model = model(Route.Film(photos(1..4)))
    model.toggle(id(2))
    assertEquals(listOf(1, 3, 4).map(::id), model.chosen)
    model.toggle(id(1))
    assertFalse("two are too few", model.canMake)
    assertNull(model.make())
    model.toggle(id(2))
    model.toggle(id(1))
    assertEquals((1..4).map(::id), model.chosen)
    for (number in 1..4) model.toggle(id(number))
    assertEquals("a film has a photo to show", listOf(id(4)), model.chosen)
  }

  @Test
  fun `the film is sent as it is, and once until it changes`() = runBlocking {
    val model = model(Route.Film(photos(1..4), " Iceland "))
    ports.music.chosen = Neon
    model.toggle(id(3))
    model.paceTo(Film.Pace.Quick)
    model.make()!!.join()
    assertEquals(FilmModel.Sending.Sent, model.sending)
    val order = server.orders.single()
    assertEquals(listOf(1, 2, 4).map(::id), order.photos)
    assertEquals(Film.Shape.Landscape to "Iceland", order.shape to order.title)
    assertEquals(Film.Pace.Quick.hold(Neon.beat), order.hold, 0.0)
    assertEquals(Neon.samples, order.loopSamples)
    assertArrayEquals("neon".encodeToByteArray(), order.music)
    assertNotNull(order.titlePicture)
    assertEquals(listOf(id(901)), model.made)
    assertEquals(MadeFilm.Stage.Making, model.shelf.films.value.single().stage)
    assertNull("not twice", model.make())
    model.titleTo(" ")
    ports.music.chosen = null
    model.songChanged()
    assertEquals(FilmModel.Sending.None, model.sending)
    model.make()!!.join()
    val silent = server.orders.last()
    assertEquals(listOf("", null, null, null, 2.0), listOf(silent.title, silent.titlePicture, silent.music, silent.loopSamples, silent.hold))
  }

  @Test
  fun `a refused film can be sent again, and so can one whose song cannot be read`() = runBlocking {
    val model = model(Route.Film(photos(1..3)))
    server.refuses = true
    model.make()!!.join()
    assertEquals(FilmModel.Sending.Failed, model.sending)
    assertTrue(model.canMake && model.made.isEmpty())
    server.refuses = false
    ports.music.onFile = { throw IOException("gone") }
    model.make()!!.join()
    assertEquals(FilmModel.Sending.Failed, model.sending)
    assertTrue("no silent film in its place", server.orders.isEmpty())
    ports.music.onFile = { null }
    model.make()!!.join()
    assertEquals(FilmModel.Sending.Sent, model.sending)
  }

  @Test
  fun `what is changed while it is sent is another film`() = runBlocking {
    val model = model(Route.Film(photos(1..3)))
    val gate = CompletableDeferred<Unit>()
    val slow = FilmModel(ports, FilmShelf(object : FilmServer by server {
      override suspend fun make(order: FilmOrder): MadeFilm {
        gate.await()
        return server.make(order)
      }
    }), Route.Film(model.photos), ports.music, EmptyCoroutineContext)
    val sending = slow.make()!!
    slow.shapeTo(Film.Shape.Square)
    assertEquals(FilmModel.Sending.Busy, slow.sending)
    gate.complete(Unit)
    sending.join()
    assertEquals(FilmModel.Sending.None, slow.sending)
    assertEquals(Film.Shape.Landscape, server.orders.single().shape)
    assertEquals(1, slow.made.size)
  }

  @Test
  fun `a clock leads a silent film, which stops at its end`() = runBlocking {
    val model = model(Route.Film(photos(1..3)))
    val second = 1_000_000_000L
    assertEquals(FilmModel.POSTER, model.shown, 0.0)
    assertEquals(9.0, model.film.length, 0.0)
    model.tick(1000 * second)
    assertEquals("it does not play", 0.0, model.time, 0.0)
    model.play()
    assertFalse(ports.music.isPaused)
    model.tick(1000 * second)
    assertEquals(0.0, model.shown, 0.0)
    model.tick(1002 * second + second / 2)
    model.stop()
    assertTrue(ports.music.isPaused)
    model.tick(1060 * second)
    assertEquals(2.5, model.time, 1e-9)
    model.play()
    model.tick(1070 * second)
    model.tick(1071 * second)
    assertEquals("the time it stood still does not count", 3.5, model.time, 1e-9)
    model.tick(1080 * second)
    assertFalse(model.isPlaying)
    assertEquals(0.0 to FilmModel.POSTER, model.time to model.shown)
    assertEquals("only from the start", 1, ports.music.restarts)
  }

  @Test
  fun `the music leads where there is any`() = runBlocking {
    val model = model(Route.Film(photos(1..3)))
    model.play()
    ports.music.at = 4.25
    model.tick(1)
    assertEquals(4.25, model.time, 0.0)
    model.chooseMusic(true)
    assertEquals(listOf(false, 0.0, false), listOf(model.isPlaying, model.time, ports.music.isPaused))
    model.chooseMusic(false)
    assertTrue(ports.music.isPaused)
  }

  @Test
  fun `loads what is in the film, and again in another shape`() = runBlocking {
    val model = model(Route.Film(photos(1..5)))
    var isBroken = true
    ports.onPicture = { photo, _ -> if (isBroken && photo.id == id(1)) throw AppException(AppError.Offline) else picture(40, 30, 0x808080) }
    model.toggle(id(5))
    model.load()
    assertEquals((1..4).map(::id), ports.pictured.map { it.first })
    assertEquals(3, model.frames.size)
    isBroken = false
    model.load()
    assertEquals(5 to 4, ports.pictured.size to model.frames.size)
    model.shapeTo(Film.Shape.Square)
    assertTrue(model.frames.isEmpty())
    model.load()
    assertEquals(4, model.frames.size)
    assertTrue(model.frames.values.all { it.width == 540 && it.height == 540 })
  }

  @Test
  fun `how it looks outlives the process`() = runBlocking {
    val start = Route.Film(photos(1..4), "Iceland")
    val model = model(start)
    model.toggle(id(2))
    model.shapeTo(Film.Shape.Square)
    model.paceTo(Film.Pace.Slow)
    model.titleTo("June")
    model.make()!!.join()
    val saver = FilmModel.saver { FilmModel(ports, model.shelf, start, ports.music, EmptyCoroutineContext, it) }
    val kept = with(saver) { Savable.save(model) }!!
    val again = saver.restore(kept)!!
    assertEquals(listOf(model.chosen, model.shape, model.pace, "June", model.made), listOf(again.chosen, again.shape, again.pace, again.title, again.made))
    assertNotNull(again.titlePicture)
  }
}

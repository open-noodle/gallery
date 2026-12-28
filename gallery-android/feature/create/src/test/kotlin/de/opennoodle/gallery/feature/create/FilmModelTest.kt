package de.opennoodle.gallery.feature.create

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.CreatePhoto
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
  fun `a suggestion is answered once, when its film was sent`() = runBlocking {
    val model = model(Route.Film(photos(1..4), "Lisbon", id(7)))
    server.refuses = true
    model.make()!!.join()
    assertTrue("not yet", ports.filmed.isEmpty())
    server.refuses = false
    model.make()!!.join()
    assertEquals(listOf(id(7)), ports.filmed)
    model.titleTo("Porto")
    model.make()!!.join()
    assertEquals(2, server.orders.size)
    assertEquals("the second one is one's own", listOf(id(7)), ports.filmed)
    val own = FilmModel(ports, model.shelf, Route.Film(model.photos), ports.music, EmptyCoroutineContext)
    own.make()!!.join()
    assertEquals(1, ports.filmed.size)
  }

  @Test
  fun `an unfinished film is kept until it was sent`() = runBlocking {
    val start = Route.Film(photos(1..4), "Lisbon", id(7))
    val left = model(start)
    val shelf = left.shelf
    fun again(from: Route.Film = start) = FilmModel(ports, shelf, from, ports.music, EmptyCoroutineContext)
    assertEquals("Lisbon", again().title)
    left.toggle(id(2))
    left.titleTo("Porto")
    left.shapeTo(Film.Shape.Square)
    left.paceTo(Film.Pace.Slow)
    val back = again()
    assertEquals(listOf(1, 3, 4).map(::id), back.chosen)
    assertEquals(listOf("Porto", Film.Shape.Square, Film.Pace.Slow), listOf(back.title, back.shape, back.pace))
    assertEquals("other photos are another film", "Lisbon", again(Route.Film(photos(1..3), "Lisbon", id(7))).title)
    server.refuses = true
    back.make()!!.join()
    assertEquals("Porto", again().title)
    server.refuses = false
    back.make()!!.join()
    assertEquals("Lisbon", again().title)
    assertEquals(4, again().chosen.size)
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

  // Videos.

  private fun CoroutineScope.model(items: List<CreatePhoto>, vararg tapes: Pair<Int, Tape>) =
    model(Route.Film(items)).also { for ((number, tape) in tapes) ports.tapes[id(number)] = tape }

  private val second = 1_000_000_000.0

  /** Seconds after the film began. */
  private fun FilmModel.at(seconds: Double) = tick(((1000 + seconds) * second).toLong())

  @Test
  fun `a video is shown for longer, and sent with its part`() = runBlocking {
    val model = model(photos(1..2) + video(3) + video(4, 1.0))
    assertEquals(listOf(1, 1, 2, 1) to 15.0, model.film.holds to model.film.length)
    assertEquals(listOf(2, 3), model.clips.map { it.index })
    model.clipTo(id(3), Film.ClipChoice(5.0, 3))
    assertEquals(listOf(1, 1, 3, 1) to 11.0, model.film.holds to model.clips[0].part.room)
    assertEquals("where it begins, once only it is seen", 6.2, model.shown, 1e-9)
    model.paceTo(Film.Pace.Slow)
    assertEquals(Film.Clip(5.0, 3, 5.0) to FilmModel.POSTER, model.clips[0].part to model.shown)
    model.heardTo(false)
    model.make()!!.join()
    val order = server.orders.single()
    assertEquals(listOf(FilmOrder.Clip(id(3), 5.0, 3), FilmOrder.Clip(id(4), 0.0, 1)) to false, order.clips to order.clipSound)
    assertFalse(model.canMake)
    model.heardTo(true)
    assertTrue("another film", model.canMake)
    model.clipTo(id(1), Film.ClipChoice(1.0))
    assertEquals("a photo has no part", 1, model.choices.size)
    model.toggle(id(1))
    assertEquals(listOf(1, 2) to listOf(1, 3, 1), model.clips.map { it.index } to model.film.holds)
  }

  @Test
  fun `a film that is too long is not sent`() = runBlocking {
    val model = model((1..12).map { video(it, 600.0) })
    for (number in 1..12) model.clipTo(id(number), Film.ClipChoice(0.0, 8))
    assertEquals(288.0 to true, model.film.length to model.isTooLong)
    assertNull(model.make())
    model.toggle(id(1))
    model.toggle(id(2))
    assertEquals(240.0 to true, model.film.length to model.canMake)
  }

  @Test
  fun `the videos play in step with the film`() = runBlocking {
    val first = Tape()
    val next = Tape()
    val model = model(listOf(video(1), video(2)) + photos(3..3), 1 to first, 2 to next)
    model.follow()
    assertEquals(listOf(FilmModel.POSTER) to false, first.jumps to first.isPlaying)
    assertEquals("one that is not seen is not loaded", setOf(id(1)), model.playing.ready.keys.toSet())
    model.clipTo(id(1), Film.ClipChoice(4.0))
    assertEquals(4.0 to 0.0, first.position to model.shown)
    model.play()
    assertEquals(true to 1.0, first.isPlaying to first.loudness)
    model.at(0.0)
    // It runs a little behind, and then too far.
    first.position = 5.8
    model.at(2.0)
    assertEquals(5.8, first.position, 0.0)
    assertEquals("the music is quieter", .3, ports.music.loudness, 1e-6)
    first.position = 5.0
    model.at(2.1)
    assertEquals(6.1, first.position, 1e-3)
    assertTrue(id(2) in model.playing.ready && !next.isPlaying)
    // The cross-fade: 6 seconds for the first, and both are heard as they are seen.
    model.at(5.9)
    assertTrue(first.isPlaying && next.isPlaying)
    assertEquals(.25, next.loudness, 1e-3)
    assertEquals(.75, first.loudness, 1e-3)
    model.heardTo(false)
    assertEquals(0.0 to 0.0, first.loudness to next.loudness)
    model.at(7.0)
    assertTrue("a phone plays only a few at once", first.isReleased && next.isPlaying)
    next.onInterrupted()
    assertTrue("headphones were pulled out", !next.isPlaying && !model.isPlaying && ports.music.isPaused)
    assertEquals(1.0, ports.music.loudness, 0.0)
    model.close()
    assertTrue(next.isReleased && model.playing.ready.isEmpty())
  }

  @Test
  fun `never more than three are open`() = runBlocking {
    val model = model((1..9).map(::video), *(1..9).map { it to Tape() }.toTypedArray())
    model.paceTo(Film.Pace.Quick)
    for (number in 1..9) model.clipTo(id(number), Film.ClipChoice(holds = 1))
    model.play()
    model.at(0.0)
    for (step in 1..85) {
      model.at(step / 5.0)
      assertTrue("at $step", model.playing.players.size <= 3)
    }
    assertEquals("those that were seen are closed", setOf(id(9)), model.playing.players.keys.toSet())
  }

  @Test
  fun `a video that waits or ends is left alone`() = runBlocking {
    val tape = Tape().apply { duration = 2.0 }
    val model = model(listOf(video(1, 2.0)) + photos(2..3), 1 to tape)
    model.play()
    model.at(0.0)
    tape.isBusy = true
    tape.position = .1
    val jumps = tape.jumps.size
    model.at(1.0)
    assertEquals("it waits for more of the video", jumps, tape.jumps.size)
    tape.isBusy = false
    model.at(2.5)
    assertEquals("at its end it stands still", false to 1.95, tape.isPlaying to tape.position)
    tape.hasFailed = true
    tape.onChange()
    assertTrue("then its picture stays", model.playing.ready.isEmpty())
  }

  @Test
  fun `what was chosen before videos had parts is still read`() = runBlocking {
    val start = Route.Film(photos(1..4))
    val model = model(start)
    val saver = FilmModel.saver { FilmModel(ports, model.shelf, start, ports.music, EmptyCoroutineContext, it) }
    val kept = with(saver) { Savable.save(model) }!!
    assertTrue("only what was changed is kept", "choices" !in kept && "isHeard" !in kept)
    assertEquals(model.chosen to true, saver.restore(kept)!!.let { it.chosen to it.isHeard })
  }

  @Test
  fun `how it looks outlives the process`() = runBlocking {
    val start = Route.Film(photos(1..3) + video(4), "Iceland")
    val model = model(start)
    model.toggle(id(2))
    model.shapeTo(Film.Shape.Square)
    model.paceTo(Film.Pace.Slow)
    model.titleTo("June")
    model.clipTo(id(4), Film.ClipChoice(3.0, 2))
    model.heardTo(false)
    model.make()!!.join()
    val saver = FilmModel.saver { FilmModel(ports, model.shelf, start, ports.music, EmptyCoroutineContext, it) }
    val kept = with(saver) { Savable.save(model) }!!
    val again = saver.restore(kept)!!
    assertEquals(listOf(model.chosen, model.shape, model.pace, "June", model.made), listOf(again.chosen, again.shape, again.pace, again.title, again.made))
    assertEquals(model.choices to false, again.choices to again.isHeard)
    assertNotNull(again.titlePicture)
  }
}

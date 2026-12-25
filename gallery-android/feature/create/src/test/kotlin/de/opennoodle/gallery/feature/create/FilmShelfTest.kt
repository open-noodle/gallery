package de.opennoodle.gallery.feature.create

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.FilmOrder
import de.opennoodle.gallery.core.model.create.MadeFilm
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class FilmShelfTest {
  private val server = FakeFilms()
  private val making = MadeFilm(id(1), "", MadeFilm.Stage.Making)
  private val old = MadeFilm(id(2), "", MadeFilm.Stage.Ready(id(8)))

  @Test
  fun `films are offered once a server answered for them`() = runTest {
    val shelf = FilmShelf(server)
    val ports = FakePorts(backgroundScope)
    ports.films.value = shelf
    ports.answers["Iceland"] = Result.success(Described("Iceland", emptyList(), photos(1..3)))
    server.answer = { throw AppException(AppError.Offline) }
    val create = CreateModel(backgroundScope, ports, { "en" })
    backgroundScope.launch { create.follow() }
    create.text = "Iceland"
    create.find()
    runCurrent()
    assertNotNull(create.collage)
    assertNull(create.film)
    server.answer = { emptyList() }
    shelf.load()
    runCurrent()
    assertEquals(3 to "Iceland", create.film?.let { it.photos.size to it.title })
    assertNull(create.film(CreateModel.Moment(id(7), "A day", photos(1..2))))
    server.answer = { throw AppException(AppError.Offline) }
    shelf.load()
    runCurrent()
    assertTrue("it did not forget how", create.hasFilms)
    server.answer = { throw AppException(AppError.Unsupported) }
    shelf.load()
    runCurrent()
    assertFalse("another server, or an older one again", create.hasFilms)
    ports.films.value = FilmShelf(FakeFilms().apply { made = listOf(old) })
    runCurrent()
    assertEquals(listOf(old), create.films)
    ports.films.value = null
    runCurrent()
    assertEquals(false to emptyList<MadeFilm>(), create.hasFilms to create.films)
  }

  @Test
  fun `follows a film until it is ready, and then asks for it`() = runTest {
    var arrivals = 0
    val shelf = FilmShelf(server) { arrivals++ }
    server.made = listOf(making, old)
    backgroundScope.launch { shelf.follow(3.seconds) }
    runCurrent()
    advanceTimeBy(6.5.seconds)
    assertEquals(3 to 0, server.asked to arrivals)
    server.made = listOf(making.copy(stage = MadeFilm.Stage.Ready(id(9))), old)
    advanceTimeBy(3.seconds)
    assertEquals(4 to 1, server.asked to arrivals)
    advanceTimeBy(60.seconds)
    assertEquals("nothing is being made", 4 to 1, server.asked to arrivals)
    shelf.make(FilmOrder(emptyList(), Film.Shape.Square, 3.0))
    runCurrent()
    assertEquals("the next one is", 5, server.asked)
  }

  @Test
  fun `videos are offered where the server takes them`() = runTest {
    val takes = MutableStateFlow(false)
    val ports = FakePorts(backgroundScope)
    ports.films.value = FilmShelf(server, takes)
    val create = CreateModel(backgroundScope, ports, { "en" })
    backgroundScope.launch { create.follow() }
    ports.lane.value = listOf(memory(100, memoryPhoto(1), memoryPhoto(2), memoryPhoto(3, isVideo = true)))
    runCurrent()
    val moment = create.moments.single()
    assertNull("two photos are too few", create.film(moment))
    assertEquals("a collage has none", 2, moment.collage.photos.size)
    takes.value = true
    runCurrent()
    val film = create.film(moment)!!
    assertEquals(listOf(null, null, 0.0), film.photos.map { it.seconds })
  }

  @Test
  fun `an answer from before a film does not take it away`() = runTest {
    val shelf = FilmShelf(server)
    server.meanwhile = { shelf.make(FilmOrder(emptyList(), Film.Shape.Square, 3.0)) }
    shelf.load()
    assertEquals(1 to true, shelf.films.value.size to shelf.isSupported.value)
  }
}

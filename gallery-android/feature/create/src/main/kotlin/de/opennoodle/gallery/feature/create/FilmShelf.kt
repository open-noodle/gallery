package de.opennoodle.gallery.feature.create

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.FilmOrder
import de.opennoodle.gallery.core.model.create.FilmServer
import de.opennoodle.gallery.core.model.create.MadeFilm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The films the server was asked for in the last days, and how far they are. [arrived] when one is ready: a video of the library that this
 * phone does not have yet. [takesVideos]: whether the server makes films of them as well. Of any thread.
 */
class FilmShelf(private val server: FilmServer, val takesVideos: StateFlow<Boolean> = MutableStateFlow(false), private val arrived: () -> Unit = {}) {
  private val made = MutableStateFlow(emptyList<MadeFilm>())
  private val supported = MutableStateFlow(false)

  /** What was left unfinished in the film maker, while the app runs: of the same photos and suggestion. */
  private val drafts = ConcurrentHashMap<Route.Film, FilmModel.Kept>()

  internal fun draft(start: Route.Film): FilmModel.Kept? = drafts[start]

  internal fun keep(start: Route.Film, draft: FilmModel.Kept) {
    drafts[start] = draft
  }

  /** Unless it was changed since. */
  internal fun drop(start: Route.Film, draft: FilmModel.Kept) {
    drafts.remove(start, draft)
  }

  /** Films made here so far. An answer from before the last of them does not have it. */
  private var orders = 0

  /** The newest first. */
  val films: StateFlow<List<MadeFilm>> = made.asStateFlow()

  /** Films are offered only once a server has answered for them. */
  val isSupported: StateFlow<Boolean> = supported.asStateFlow()

  /** What is known stays when there is no answer. */
  suspend fun load() {
    val before = synchronized(this) { orders }
    val now = try {
      server.films()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if ((e as? AppException)?.error == AppError.Unsupported) {
        supported.value = false
        made.value = emptyList()
      }
      return
    }
    if (told(now, before)) arrived()
  }

  /** Whether one that was being made is ready. */
  private fun told(now: List<MadeFilm>, before: Int): Boolean = synchronized(this) {
    supported.value = true
    if (before != orders) return false
    val waited = made.value.filter { it.stage == MadeFilm.Stage.Making }.map { it.id }
    made.value = now
    now.any { it.id in waited && it.stage is MadeFilm.Stage.Ready }
  }

  /** Until it is cancelled: asks now, and again while one is being made. */
  suspend fun follow(every: Duration = 3.seconds) {
    while (true) {
      load()
      if (isMaking(made.value)) delay(every) else made.first(::isMaking)
    }
  }

  private fun isMaking(films: List<MadeFilm>) = films.any { it.stage == MadeFilm.Stage.Making }

  internal suspend fun make(order: FilmOrder): MadeFilm {
    val film = server.make(order)
    synchronized(this) {
      orders++
      made.value = listOf(film) + made.value
    }
    return film
  }
}

package de.opennoodle.gallery.feature.create

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedPart
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.MadeFilm
import de.opennoodle.gallery.core.model.isServerAway
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Create's first page: a sentence, today's memories, or photos picked by hand. */
class CreateModel(private val scope: CoroutineScope, val ports: CreatePorts, private val language: () -> String?, kept: Kept = Kept()) {
  /** What outlives the process. */
  @Serializable
  data class Kept(val text: String = "", val found: Described? = null)

  /** [items]: its photos and videos. */
  data class Moment(val id: RemoteId, val title: String, val photos: List<CreatePhoto>, val items: List<CreatePhoto> = photos) {
    val collage: Route.Collage get() = Route.Collage(photos, title)
  }

  /** Where films can be made. */
  var hasFilms by mutableStateOf(false)
    private set
  private var takesVideos by mutableStateOf(false)
  var films by mutableStateOf(emptyList<MadeFilm>())
    private set

  var text by mutableStateOf(kept.text)
  var found by mutableStateOf(kept.found)
    private set
  var isFinding by mutableStateOf(false)
    private set
  var problem by mutableStateOf<StringKey?>(null)
    private set
  var moments by mutableStateOf(emptyList<Moment>())
    private set
  private var finding: Job? = null

  val canFind: Boolean get() = text.isNotBlank()

  /** Names that could be more than one person. */
  val unclear: List<DescribedPart> get() = found?.parts?.filter { it.options.isNotEmpty() }.orEmpty()

  val collage: Route.Collage?
    get() = found?.takeIf { it.photos.size >= Collage.MIN_PHOTOS }?.let { Route.Collage(it.photos, it.title) }

  val film: Route.Film? get() = found?.let { filmOf(it.photos, it.title) }

  fun film(moment: Moment): Route.Film? = filmOf(if (takesVideos) moment.items else moment.photos, moment.title)

  private fun filmOf(photos: List<CreatePhoto>, title: String) =
    if (hasFilms && photos.size >= Film.MIN_PHOTOS) Route.Film(photos.take(Film.MAX_PHOTOS), title) else null

  /** The answer to the last sentence counts, whichever comes last. */
  fun find() {
    if (!canFind) return
    finding?.cancel()
    isFinding = true
    val asked = text
    finding = scope.launch {
      try {
        found = ports.describe(asked, language())
        problem = null
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        found = null
        problem = wordsOf(e)
      }
      isFinding = false
    }
  }

  /** The full name takes the place of the one that was typed. */
  fun choose(name: String, part: DescribedPart) {
    text = text.replaceFirst(part.text, name)
    find()
  }

  /** Until it is cancelled: the films, and today's memories that have enough photos. */
  suspend fun follow(): Unit = coroutineScope {
    launch { ports.films.collectLatest { shelf -> if (shelf == null) forget() else follow(shelf) } }
    launch { moments() }
  }

  private fun forget() {
    hasFilms = false
    takesVideos = false
    films = emptyList()
  }

  private suspend fun follow(shelf: FilmShelf): Unit = coroutineScope {
    launch { shelf.isSupported.collect { hasFilms = it } }
    launch { shelf.takesVideos.collect { takesVideos = it } }
    launch { shelf.films.collect { films = it } }
    launch { shelf.follow() }
  }

  private suspend fun moments() {
    ports.memories.lane.collect { lane ->
      moments = lane.orEmpty().mapNotNull { memory ->
        val photos = memory.photos.mapNotNull { createPhotoOf(it.details) }
        val items = memory.photos.mapNotNull { createPhotoOf(it.details, orVideo = true) }
        if (photos.size < Collage.MIN_PHOTOS) null
        else Moment(memory.id, ports.title(memory), photos.take(CollageMaker.MAX_CANDIDATES), items.take(Film.MAX_PHOTOS))
      }
    }
  }

  companion object {
    internal fun wordsOf(error: Throwable, other: StringKey = S.failed_to_load_assets): StringKey {
      val known = (error as? AppException)?.error
      return when {
        known == AppError.Unsupported -> S.actions_reason_unsupported
        known?.isServerAway == true -> S.backup_say_away
        else -> other
      }
    }

    fun saver(scope: CoroutineScope, ports: CreatePorts, language: () -> String?): Saver<CreateModel, String> = Saver(
      save = { Json.encodeToString(Kept.serializer(), Kept(it.text, it.found)) },
      restore = { CreateModel(scope, ports, language, Json.decodeFromString(Kept.serializer(), it)) },
    )
  }
}

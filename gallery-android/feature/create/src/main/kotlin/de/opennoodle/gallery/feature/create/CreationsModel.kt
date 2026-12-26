package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.ui.design.strings.StringKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * The suggestions of one account, for the row of memories and for their page: what is answered in one has gone from the other. One that
 * was answered stays with what became of it until the page is opened again. Any thread may call it.
 */
class CreationsModel(val ports: CreationPorts, private val now: () -> Instant = Instant::now) {
  sealed interface State {
    data object Open : State
    data object Saving : State
    data object Failed : State

    /** As this [photo]. Null while its file is on this phone only. */
    data class Saved(val photo: RemoteId?, val isStacked: Boolean) : State

    /** The server makes its film. */
    data object Filmed : State

    /** Not for them. The rule behind it can be turned off. */
    data object Dismissed : State
  }

  data class Item(val creation: Creation, val state: State = State.Open) {
    val id: RemoteId get() = creation.id
    internal val isUnanswered get() = state !is State.Saved && state != State.Filmed && state != State.Dismissed
  }

  var items by mutableStateOf(emptyList<Item>())
    private set

  /** The server answered once. */
  var isLoaded by mutableStateOf(false)
    private set
  var problem by mutableStateOf<StringKey?>(null)
    private set

  /** Each creation as it was drawn. */
  val images = mutableStateMapOf<RemoteId, DrawnCreation>()
  private val seen = HashSet<RemoteId>()

  /** For a row of cards: what can still be answered, once it is drawn. Of a flipbook the first: cards that all move are hard to look at. */
  val waiting: List<Pair<Creation, Bitmap>>
    get() = items.filter { it.isUnanswered }.mapNotNull { item -> images[item.id]?.let { item.creation to it.first } }

  /** What is new is added below what is there; what the server no longer suggests goes, unless it was answered here. */
  suspend fun load() {
    ports.saved.settle(ports, now())
    try {
      val creations = ports.creations.creations()
      val told = ports.saved.ids()
      take(creations.filter { it.id !in told }, creations.mapTo(HashSet()) { it.id })
      isLoaded = true
      problem = null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      problem = CreateModel.wordsOf(e)
    }
  }

  @Synchronized
  private fun take(new: List<Creation>, suggested: Set<RemoteId>) {
    val gone = items.filter { it.id !in suggested && it.isUnanswered && it.state != State.Saving }.map { it.id }
    gone.forEach(::remove)
    seen -= gone.toSet()
    items = items + new.filter { seen.add(it.id) }.map { Item(it) }
  }

  /** All that is there, one after the other: each needs up to six photos. */
  suspend fun drawAll() {
    for (item in items) draw(item.creation)
  }

  suspend fun draw(creation: Creation, width: Int = 900) {
    if (creation.id in images) return
    val image = ports.imageOrNull(creation.picture, width) ?: return
    synchronized(this) { if (items.any { it.id == creation.id }) images[creation.id] = image }
  }

  /** The film maker, where everything can still be changed. The suggestion is answered once the film is sent. Null when it is no film. */
  fun film(creation: Creation): Route.Film? = creation.picture.takeIf { it.make == CreationMake.Film }?.let { picture ->
    Route.Film(picture.photos.map { it.forFilm }, picture.place.orEmpty(), creation.id)
  }

  /** Its film was sent. One that was answered elsewhere meanwhile needs no answer. */
  fun filmed(id: RemoteId): Job? {
    begin(id, State.Filmed) ?: return null
    return ports.scope.launch { orNull { ports.creations.saved(id, null) } }
  }

  /** In the app's scope: it goes on when the page is left. */
  fun save(id: RemoteId): Job? {
    if (items.find { it.id == id }?.creation?.picture?.make == CreationMake.Film) return null
    val creation = begin(id, State.Saving) ?: return null
    return ports.scope.launch {
      val (entry, outcome) = try {
        val (file, ending) = ports.file(creation.picture)
        SavedCreations.Entry.of(creation, file, now()) to ports.save(file, CollageModel.fileName(now(), ZoneId.systemDefault(), "creation", ending))
      } catch (e: CancellationException) {
        set(id, State.Failed)
        throw e
      } catch (_: Exception) {
        null
      } catch (_: OutOfMemoryError) {
        null
      } ?: return@launch set(id, State.Failed)
      // It is theirs now, whatever happens to the rest.
      ports.saved.add(entry)
      set(id, State.Saved(photo = null, isStacked = false))
      if (outcome != CollageOutcome.Uploaded) return@launch
      orNull { ports.saved.settle(entry, ports) }?.let { set(id, State.Saved(it.photo, it.isStacked)) }
    }
  }

  fun dismiss(id: RemoteId): Job? {
    val creation = begin(id, State.Dismissed) ?: return null
    return ports.scope.launch {
      try {
        ports.creations.dismiss(id)
        if (creation.rule == null) remove(id)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if ((e as? AppException)?.error == AppError.Gone) remove(id) else set(id, State.Failed)
      }
    }
  }

  /** The answer to "do you want more like this?" is no. False when the rule could not be turned off. */
  suspend fun turnOff(id: RemoteId): Boolean {
    val rule = items.find { it.id == id }?.creation?.rule ?: return false
    orNull { ports.creations.turn(rule.id, false) } ?: return false
    remove(id)
    return true
  }

  /** What is saved, or was not for them, has been seen. */
  @Synchronized
  fun clearAnswered() = items.filter { !it.isUnanswered }.forEach { remove(it.id) }

  @Synchronized
  fun remove(id: RemoteId) {
    items = items.filter { it.id != id }
    images -= id
  }

  /** Null when it is being answered, or was. */
  @Synchronized
  private fun begin(id: RemoteId, state: State): Creation? {
    val item = items.find { it.id == id }?.takeIf { it.state == State.Open || it.state == State.Failed } ?: return null
    set(id, state)
    return item.creation
  }

  @Synchronized
  private fun set(id: RemoteId, state: State) {
    items = items.map { if (it.id == id) it.copy(state = state) else it }
  }
}

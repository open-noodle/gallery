package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.ui.design.strings.StringKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** The suggestions on screen. One that was answered stays with what became of it until the page is left. */
class CreationsModel(private val ports: CreationPorts, private val now: () -> Instant = Instant::now) {
  sealed interface State {
    data object Open : State
    data object Saving : State
    data object Failed : State

    /** As this [photo]. Null while its file is on this phone only. */
    data class Saved(val photo: RemoteId?, val isStacked: Boolean) : State

    /** Not for them. The rule behind it can be turned off. */
    data object Dismissed : State
  }

  data class Item(val creation: Creation, val state: State = State.Open) {
    val id: RemoteId get() = creation.id
  }

  var items by mutableStateOf(emptyList<Item>())
    private set

  /** The server answered once. */
  var isLoaded by mutableStateOf(false)
    private set
  var problem by mutableStateOf<StringKey?>(null)
    private set

  /** Each creation as it was drawn. */
  val images = mutableStateMapOf<RemoteId, Bitmap>()
  private val seen = HashSet<RemoteId>()

  /** What is new is added below what is there. */
  suspend fun load() {
    ports.saved.settle(ports, now())
    try {
      val creations = ports.creations.creations()
      val waiting = ports.saved.ids()
      items = items + creations.filter { it.id !in waiting && seen.add(it.id) }.map { Item(it) }
      isLoaded = true
      problem = null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      problem = CreateModel.wordsOf(e)
    }
  }

  suspend fun draw(creation: Creation, width: Int = 900) {
    if (creation.id !in images) ports.imageOrNull(creation.picture, width)?.let { images[creation.id] = it }
  }

  /** In the app's scope: it goes on when the page is left. */
  fun save(id: RemoteId): Job? {
    val creation = begin(id, State.Saving) ?: return null
    return ports.scope.launch {
      val (entry, outcome) = try {
        val jpeg = ports.jpeg(creation.picture)
        SavedCreations.Entry.of(creation, jpeg, now()) to ports.save(jpeg, CollageModel.fileName(now(), ZoneId.systemDefault(), "creation"))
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

  fun remove(id: RemoteId) {
    items = items.filter { it.id != id }
  }

  /** Null when it is being answered, or was. */
  private fun begin(id: RemoteId, state: State): Creation? {
    val item = items.find { it.id == id }?.takeIf { it.state == State.Open || it.state == State.Failed } ?: return null
    set(id, state)
    return item.creation
  }

  private fun set(id: RemoteId, state: State) {
    items = items.map { if (it.id == id) it.copy(state = state) else it }
  }
}

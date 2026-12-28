package de.opennoodle.gallery.feature.memories

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What may be done with the photo that is seen, and how. [MemoryAction] in the order of the bar. */
interface MemoryActions {
  /** Hidden ones are not in it. */
  fun offered(photo: AssetDetails): Map<MemoryAction, Offer>

  /** Null when the server has accepted it. */
  suspend fun favorite(photo: AssetDetails, on: Boolean): AppError?

  /** Hands it to another app. False when it could not be had. */
  suspend fun share(photo: AssetDetails): Boolean

  /** Goes to where the photo is shown, beneath the player. Null when it is shown nowhere. */
  suspend fun toTimeline(photo: AssetDetails): TimelineVisit?
}

enum class MemoryAction { Favorite, Share, Timeline }

enum class Offer {
  Enabled,

  /** It needs the server. */
  Offline,
}

/** Where the photo is now shown. */
interface TimelineVisit {
  /** Its tile in the window, or null where there is none to fly to. */
  suspend fun tile(): android.graphics.RectF?
  val corner: Float get() = 0f

  /** The tile stays empty until the photo has landed on it. */
  fun hide(hidden: Boolean) = Unit

  object Elsewhere : TimelineVisit {
    override suspend fun tile(): android.graphics.RectF? = null
  }
}

/** Opens the player over everything, and keeps what is open when the window turns or the process is killed. One per session. */
@Stable
class MemoryStage(
  private val scope: CoroutineScope,
  val memories: Memories,
  val pictures: MemoryPictures,
  val clips: ClipSources,
  val actions: MemoryActions,
  val online: StateFlow<Boolean>,
  val recaps: RecapPorts = RecapPorts.None,
  /** Whether photos may share slides in a memory that opens now. */
  private val isCollage: () -> Boolean = { true },
) {
  /** What is open. Null: nothing is. */
  var play by mutableStateOf<MemoryPlay?>(null)
    private set

  /** A link leads to one that is not here. */
  var isMissing by mutableStateOf(false)

  /** The recap that is open. Never together with a memory. */
  var recap by mutableStateOf<OpenRecap?>(null)
    private set

  private var waiting: Saved? = null

  /** Its pages are on screen. Once is enough, and it is said whatever becomes of the player. */
  internal fun saw(one: OpenRecap) {
    if (one.isSeen) return
    one.isSeen = true
    scope.launch { memories.markSeen(one.memory) }
  }

  /** Saved, it stays when its days are over. False when that did not happen. */
  internal fun save(one: OpenRecap, on: Boolean): Deferred<Boolean> {
    one.isSaved = on
    return scope.async {
      val isDone = memories.setSaved(one.memory, on) == null
      if (!isDone && one.isSaved == on) one.isSaved = !on
      isDone
    }
  }

  internal fun closed(one: OpenRecap) {
    if (recap !== one) return
    recap = null
    pictures.playerClosed()
  }

  /** Everything in the lane and in the list opens here. Says whether it did. */
  fun open(list: List<Memory>, k: Int, cards: MemoryCards?): Boolean {
    if (play != null || recap != null || k !in list.indices) return false
    waiting = null
    isMissing = false
    val chosen = list[k]
    val year = chosen.facts.recapYear
    if (recaps === RecapPorts.None) play = MemoryPlay(list, k, 0, cards, pictures, isCollage())
    // A year recap has pages of its own, which open from its card alone: whoever plays the memories passes over it.
    else if (year != null) recap = OpenRecap(chosen.id, year, chosen.isSaved, chosen.isSeen)
    else list.filter { it.facts.recapYear == null }.let { played -> play = MemoryPlay(played, played.indexOf(chosen), 0, cards, pictures, isCollage()) }
    return true
  }

  internal fun closed(one: MemoryPlay) {
    if (play !== one) return
    play = null
    // Held on, they would weigh on the grid underneath, up to 96 MB of the GPU's memory.
    pictures.playerClosed()
  }

  /** The same, whatever becomes of the caller. */
  fun openLink(id: RemoteId?) {
    scope.launch { follow(id) }
  }

  /** What a link or a widget leads to: one that was synced or is in today's lane, or with no [id] today's. */
  internal suspend fun follow(id: RemoteId?) {
    val found = if (id == null) lane() else listOfNotNull(memories.one(id) ?: lane().firstOrNull { it.id == id })
    if (found.isEmpty()) isMissing = true else {
      // Whatever else was open gives way to it.
      play = null
      recap = null
      open(found, found.indexOfFirst { it.facts.recapYear == null }.coerceAtLeast(0), null)
    }
  }

  private suspend fun lane() = withTimeoutOrNull(LINK_MS) { memories.lane.filterNotNull().first() }.orEmpty()

  internal fun preload(memory: Memory) {
    scope.launch { pictures.loadFull(memory.cover.details, PRELOAD) }
  }

  private data class Saved(val ids: List<RemoteId>, val at: Int, val photo: Int)

  internal fun save(): ArrayList<String>? {
    recap?.let { return arrayListOf(RECAP, "${it.memory}", "${it.year}", "${it.page}", "${it.isSaved}", "${it.isSeen}") }
    val (ids, at, photo) = waiting ?: play?.let { Saved(it.memories.map { one -> one.id }, it.at, it.photo) } ?: return null
    // What the system keeps is small: those around the one that is seen.
    val from = (at - KEPT / 2).coerceAtLeast(0)
    val some = ids.drop(from).take(KEPT)
    return ArrayList(listOf("${at - from}", "$photo") + some.map { "$it" })
  }

  internal fun restore(from: List<String>) {
    if (from[0] == RECAP) {
      val memory = RemoteId.parse(from[1])
      val year = from.getOrNull(2)?.toIntOrNull()
      if (play == null && memory != null && year != null) {
        recap = OpenRecap(memory, year, from.getOrNull(4).toBoolean(), from.getOrNull(5).toBoolean(), from.getOrNull(3)?.toIntOrNull() ?: 0)
      }
      return
    }
    val ids = from.drop(2).mapNotNull(RemoteId::parse)
    if (play != null || ids.isEmpty()) return
    waiting = Saved(ids, from[0].toIntOrNull() ?: 0, from[1].toIntOrNull() ?: 0)
  }

  /** What was open when the process ended, where it can still be shown. */
  internal suspend fun reopen() {
    val (ids, at, photo) = waiting ?: return
    val found = memories.those(ids)
    if (waiting == null) return
    waiting = null
    val wanted = ids.getOrNull(at)
    val k = if (wanted == null) found.size else found.indexOfFirst { it.id == wanted }
    if (found.isNotEmpty() && k >= 0 && play == null) play = MemoryPlay(found, k, photo, null, pictures, isCollage())
  }

  private companion object {
    const val LINK_MS = 6_000L
    const val PRELOAD = 1080
    const val KEPT = 100
    const val RECAP = "recap"
  }
}

/** Survives what the activity does not. [make] is of the session. */
@Composable
fun rememberMemoryStage(key: Any, make: (CoroutineScope) -> MemoryStage): MemoryStage {
  val scope = rememberCoroutineScope()
  val stage = remember(key) { make(scope) }
  rememberSaveable(key, saver = Saver<Unit, ArrayList<String>>(save = { stage.save() ?: ArrayList() }, restore = { if (it.size > 2) stage.restore(it) })) { }
  LaunchedEffect(stage) { stage.reopen() }
  return stage
}

/** The stage of whoever is signed in. */
val LocalMemoryStage = staticCompositionLocalOf<MemoryStage?> { null }

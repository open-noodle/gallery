package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.Casting
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.timeline.PhotoPlaces
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.WeakHashMap

/**
 * The viewer of one session: which photo is open and from where, kept across process death as ids, and what was got ready while a
 * finger rested on a tile. The app makes one and shows it with [ViewerOverlay] over everything; pages open a photo with [open].
 */
@Stable
class ViewerStage(
  internal val scope: CoroutineScope,
  private val timelines: TimelinePort,
  internal val pictures: ViewerPictures,
  private val clips: ClipSources,
  internal val actions: ViewerActions,
  internal val isOnline: StateFlow<Boolean>,
  internal val settings: StateFlow<ViewerSettings>,
  /** The shorter side of the screen in pixels, for the size of a preview. */
  internal val screenSide: () -> Int,
  /** Photos on a television; [Casting.None] in a build without it. */
  casting: Casting = Casting.None,
  /** Changes what the user chose, from the slideshow's own settings. */
  internal val changeSettings: ((ViewerSettings) -> ViewerSettings) -> Unit = {},
  /** Spatial Scene and people's moments in videos. */
  internal val extras: ViewerExtras = ViewerExtras.None,
  /** The text the server read in photos, for the overlay that shows it. */
  internal val texts: PhotoTexts = PhotoTexts.None,
  /** Has the video while the window is made again; without one it ends with its window. */
  internal val kept: KeptClip? = null,
  /** The window goes only to be made again: the phone turned, or the theme or the language changed. */
  internal val isMadeAgain: () -> Boolean = { false },
  /** Has the open photo's picture while the window is made again. */
  internal val keptPicture: KeptPicture? = null,
  /** The locked folder is open: its photos are shown while this is true, and not a moment longer. */
  private val lockedFolder: StateFlow<Boolean> = MutableStateFlow(false),
) {
  private val television = casting

  /** Nothing locked goes to a television: it plays here while one is connected. */
  val casting: Casting get() = if (showsLocked) Casting.None else television

  /** The open photo; null when the viewer is closed. */
  var opened by mutableStateOf<OpenPhoto?>(null)
    private set

  /** Where its photos are on screen, as the page that opened it has them now (also after the window turned). */
  internal var places: () -> PhotoPlaces? = { null }
    private set

  /** It opens out of a tile; without one (a link, a widget) it grows from 90%. */
  internal var fromTile by mutableStateOf(false)
    private set

  /** Its parts were composed once already, so that the first opening finds them warm. */
  var isWarm by mutableStateOf(false)
    internal set

  /** Counts openings, so that one photo opened twice is two visits. */
  internal var visit by mutableStateOf(0)
    private set

  /**
   * The opening is one [restore] made, after the window was made again or the process restarted: it shows its own photo or
   * nothing, never another in its place. Not saved: it belongs to this opening.
   */
  internal var isRestored = false
    private set

  /** [person]: opened from somebody's page; a video then shows their moments in it at once. */
  fun open(scope: TimelineScope, row: RowKey, places: () -> PhotoPlaces? = { null }, origin: ViewerOrigin = originOf(scope), person: RemoteId? = null) {
    if (!mayOpen(scope)) return
    showCell()
    this.places = places
    fromTile = places() != null
    isRestored = false
    visit++
    opened = OpenPhoto(scope, row, origin, person)
  }

  /** What [opened] last was, after the process was ended. Its grid, if any, says where it is through [attach]. */
  fun restore(saved: OpenPhoto?) {
    if (saved == null || opened != null) return
    // What the window before left of it goes too.
    if (!mayOpen(saved.scope)) return close()
    fromTile = false
    isRestored = true
    visit++
    opened = saved
  }

  /** The page that shows [scope] is there again, after a turn or a restart. */
  fun attach(scope: TimelineScope, places: () -> PhotoPlaces?) {
    if (opened?.scope == scope) this.places = places
  }

  /** At once, without motion: the session ended, or the app shows something else. */
  fun close() {
    opened = null
    showCell()
    places = { null }
    ready.clear()
    kept?.release()
    keptPicture?.release()
  }

  /** The cell left empty for the photo is drawn again: before [places] changes, as the viewer that emptied it leaves only after that. */
  private fun showCell() {
    places()?.hidden = null
  }

  internal fun closed(visit: Int) {
    if (visit == this.visit) close()
  }

  /** The photo now shown, for whoever saves it. */
  internal fun moved(row: RowKey) {
    val now = opened ?: return
    if (now.row != row) opened = now.copy(row = row)
  }

  // ---- the slideshow, over the viewer and everything else

  /** The slideshow that plays; null when none does. */
  var show by mutableStateOf<OpenShow?>(null)
    private set

  /** Counts slideshows, so that one started twice is two. */
  internal var showVisit by mutableStateOf(0)
    private set

  /** Plays the photos of [scope] one after another, from [from] or from the first. */
  fun play(scope: TimelineScope, from: RowKey? = null) {
    if (!mayOpen(scope)) return
    showVisit++
    show = OpenShow(scope, from, seed = kotlin.random.Random.nextLong())
  }

  /** What [show] last was, after the process was ended. */
  fun restoreShow(saved: OpenShow?) {
    if (saved == null || show != null || !mayOpen(saved.scope)) return
    showVisit++
    show = saved
  }

  /** At once: the user left it, or the session ended. */
  fun stopShow() {
    show = null
  }

  internal fun showMoved(row: RowKey?, round: Int, paused: Boolean) {
    val now = show ?: return
    val next = now.copy(row = row, round = round, paused = paused)
    if (next != now) show = next
  }

  internal fun showEnded(visit: Int) {
    if (visit == showVisit) stopShow()
  }

  // ---- the locked folder

  /** Photos of the locked folder are on the screen: whoever draws this keeps it as secret as the folder. */
  val showsLocked by derivedStateOf { opened?.scope == TimelineScope.Locked || show?.scope == TimelineScope.Locked }

  /** Also after the process died: the folder is closed then. */
  internal fun mayOpen(scope: TimelineScope) = scope != TimelineScope.Locked || lockedFolder.value

  /** To be silent as soon as the folder closes: they go only with the next frame. */
  private val lockedClips = Collections.newSetFromMap(WeakHashMap<Clip, Boolean>())

  /** [given]: the one the window before left. */
  internal fun clip(photo: AssetDetails, original: Boolean, given: Clip? = null): Clip? =
    (given ?: clips.open(photo, original))?.also { if (photo.visibility == AssetVisibility.Locked) lockedClips += it }

  init {
    // Its list does not empty when the folder closes, it begins to load: that alone would leave the photo there.
    this.scope.launch {
      lockedFolder.collect { isOpen ->
        if (isOpen || !showsLocked) return@collect
        lockedClips.forEach { it.play(false) }
        lockedClips.clear()
        stopShow()
        close()
      }
    }
  }

  // ---- what a finger on a tile prepares

  private val ready = LinkedHashMap<RowKey, Bitmap>()
  private var preparing: Job? = null

  /** The tile's picture, as large as the screen, ahead of a tap. Only the last few are kept. */
  fun preload(scope: TimelineScope, row: RowKey) {
    if (row in ready) return
    preparing?.cancel()
    preparing = this.scope.launch {
      val source = timelines.open(scope) ?: return@launch
      try {
        val photo = source.details(listOf(row)).firstOrNull() ?: return@launch
        if (!mayShow(photo.visibility, originOf(scope))) return@launch
        val picture = pictures.load(photo, ImagePurpose.Preview, screenSide())
        synchronized(ready) {
          ready[row] = picture.bitmap
          while (ready.size > KEPT) ready.remove(ready.keys.first())
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
      } finally {
        source.close()
      }
    }
  }

  internal fun prepared(row: RowKey): Bitmap? = synchronized(ready) { ready[row] }

  internal fun openSource(scope: TimelineScope): TimelineSource? = timelines.open(scope)

  private companion object {
    const val KEPT = 3
  }
}

/** One opening of the viewer: the list it pages through and what is known of its photos. Main thread. */
@Stable
internal class ViewerSession(val source: TimelineSource, private val scope: CoroutineScope) {
  var snapshot by mutableStateOf<IndexSnapshot?>(null)
    private set
  var failed by mutableStateOf(false)
    private set

  val details = mutableStateMapOf<RowKey, AssetDetails>()
  val stacks = mutableStateMapOf<RowKey, List<AssetDetails>>()

  /** The picture of a stack that is shown instead of the one its row stands for. */
  val stackShown = mutableStateMapOf<RowKey, AssetDetails>()

  /** The pictures of the photos in [stackShown], by their own rows, and those a page of their own takes over. */
  val members = HashMap<RowKey, PagePicture>()
  val handedOver = HashMap<RowKey, PagePicture>()
  private val asking = HashSet<RowKey>()

  /** Told of another list just before it is there, for what has to change in the same frame. */
  var onList: (IndexSnapshot) -> Unit = {}

  suspend fun follow() {
    source.state.collect { state ->
      when (state) {
        is TimelineState.Ready -> {
          val before = snapshot
          if (before != null) {
            topped(state.snapshot)
            onList(state.snapshot)
          }
          snapshot = state.snapshot
          failed = false
          // Flags changed with the list: what is known of the shown photos is read again.
          if (before != null && before.version != state.snapshot.version) again(state.snapshot.version)
        }
        is TimelineState.Failed -> failed = true
        TimelineState.Loading -> Unit
      }
    }
  }

  /** A photo shown from its stack that is on top now has a row of its own: all that is known of it is there at once, so that nothing blinks. */
  private fun topped(next: IndexSnapshot) {
    for ((row, photo) in stackShown.toMap()) {
      if (next.positionOf(row) >= 0 || next.positionOf(photo.ref.row) < 0) continue
      details[photo.ref.row] = photo
      members[photo.ref.row]?.let { handedOver[photo.ref.row] = it }
      stacks[row]?.let { stacks[photo.ref.row] = it }
    }
  }

  /** The top of a stack changed, which a list without that photo's row does not say. */
  fun readAgain() {
    snapshot?.let { again(it.version) }
  }

  /**
   * Reads all that is known again, for the list of [version]. Until then it stays: without it the open details would go for a moment and come
   * back at their top, and a video would start anew.
   */
  private fun again(version: Long) {
    val known = (details.keys + stackShown.values.map { it.ref.row }).toList()
    asking.clear()
    if (known.isEmpty()) return
    scope.launch {
      val read = source.details(known).associateBy { it.ref.row }
      // A newer list reads them itself.
      if (snapshot?.version != version) return@launch
      for (row in details.keys.toList()) if (row in known) read[row]?.let { details[row] = it } ?: details.remove(row)
      for ((row, photo) in stackShown.toMap()) read[photo.ref.row]?.let { stackShown[row] = it }
      for (row in stacks.keys.toList()) details[row]?.stack?.let { stacks[row] = source.stack(it) }
    }
  }

  /** Reads what is not known of [rows], in one batch. */
  fun need(rows: List<RowKey>) {
    val wanted = rows.filter { it !in details && it !in asking }
    if (wanted.isEmpty()) return
    asking += wanted
    scope.launch {
      try {
        for (photo in source.details(wanted)) details[photo.ref.row] = photo
      } finally {
        asking -= wanted.toSet()
      }
    }
  }

  fun needStack(row: RowKey, photo: AssetDetails) {
    val stack = photo.stack ?: return
    if (row in stacks) return
    stacks[row] = emptyList()
    scope.launch { stacks[row] = source.stack(stack) }
  }
}

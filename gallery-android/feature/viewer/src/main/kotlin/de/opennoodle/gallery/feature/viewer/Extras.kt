package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.isServerAway
import de.opennoodle.gallery.core.rest.extras.MomentBox
import de.opennoodle.gallery.core.rest.extras.MomentPerson
import de.opennoodle.gallery.core.rest.extras.SpatialFacts
import de.opennoodle.gallery.core.rest.extras.VideoMoment
import de.opennoodle.gallery.core.rest.extras.hasLeftMoment
import de.opennoodle.gallery.core.rest.extras.starredMoment
import de.opennoodle.gallery.feature.viewer.spatial.ScenePainter
import de.opennoodle.gallery.feature.viewer.spatial.SceneSpring
import de.opennoodle.gallery.feature.viewer.spatial.depthOfPixels
import de.opennoodle.gallery.feature.viewer.spatial.dilate
import de.opennoodle.gallery.feature.viewer.spatial.pixelsOfDepth
import de.opennoodle.gallery.feature.viewer.spatial.subjectDepth
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sin

/**
 * Spatial Scene and the moments of people in videos: what the app does for the viewer. Calls fail with an [AppException];
 * none of it is synced, so all of it needs the server, except what the image loader kept (depth maps, previews, moments' pictures).
 */
interface ViewerExtras {
  /** This phone draws scenes (Android 13 and later) and the server has them on. Stock Immich and older Gallery have none. */
  fun hasSpatial(): Boolean

  suspend fun spatialFacts(photo: AssetDetails): SpatialFacts

  /** The photo's depth map, as the server made it; from the cache where it was seen before. */
  suspend fun depthMap(photo: AssetDetails, facts: SpatialFacts): Bitmap

  suspend fun refreshDepth(photo: AssetDetails)

  /** True offers it on the photo, false stops offering it, null leaves it to the automatic choice. */
  suspend fun offer(photo: AssetDetails, offered: Boolean?)

  /** The server may list moments: a Gallery, not stock Immich. */
  fun mayHaveMoments(): Boolean

  /** Who has a face in the video; null where the server lists no moments at all. */
  suspend fun peopleInVideo(photo: AssetDetails): List<MomentPerson>?

  suspend fun moments(person: MomentPerson): List<VideoMoment>

  /** The face at the moment, cut from the video by the server; kept like a thumbnail. */
  suspend fun momentPicture(moment: VideoMoment, side: Int): Bitmap

  suspend fun face(person: RemoteId, side: Int): Bitmap

  object None : ViewerExtras {
    override fun hasSpatial() = false
    override suspend fun spatialFacts(photo: AssetDetails) = SpatialFacts.None
    override suspend fun depthMap(photo: AssetDetails, facts: SpatialFacts): Bitmap = throw AppException(AppError.Unsupported)
    override suspend fun refreshDepth(photo: AssetDetails) = throw AppException(AppError.Unsupported)
    override suspend fun offer(photo: AssetDetails, offered: Boolean?) = throw AppException(AppError.Unsupported)
    override fun mayHaveMoments() = false
    override suspend fun peopleInVideo(photo: AssetDetails): List<MomentPerson>? = null
    override suspend fun moments(person: MomentPerson) = emptyList<VideoMoment>()
    override suspend fun momentPicture(moment: VideoMoment, side: Int): Bitmap = throw AppException(AppError.Unsupported)
    override suspend fun face(person: RemoteId, side: Int): Bitmap = throw AppException(AppError.Unsupported)
  }
}

/** Something to say about the extras, once: a new one each time, so that the same words are said again. */
internal class Said(val text: StringKey)

/** What the shader draws: the photo's preview, its depth map grown at near edges, and the plane that stays still. */
internal class DepthScene(val row: RowKey, val image: Bitmap, val depth: Bitmap, val focus: Float) {
  fun recycle() {
    image.recycle()
    depth.recycle()
  }
}

/** Pixels near edges grow by before the shader reads the map (`dilate`). */
private const val DILATE = 3

/** The map read, its subject found and its near edges grown, off the main thread. */
internal suspend fun sceneOf(row: RowKey, image: Bitmap, map: Bitmap): DepthScene = withContext(Dispatchers.Default) {
  val pixels = IntArray(map.width * map.height)
  map.getPixels(pixels, 0, map.width, 0, 0, map.width, map.height)
  val raw = depthOfPixels(pixels)
  val grown = pixelsOfDepth(dilate(raw, map.width, map.height, DILATE))
  val depth = Bitmap.createBitmap(grown, map.width, map.height, Bitmap.Config.ARGB_8888)
  DepthScene(row, image, depth, subjectDepth(raw))
}

/**
 * Spatial Scene in one opening of the viewer: what the server said of each photo seen, which photo is shown in depth ([on]), its
 * scene, and how it moves. Keyed by the photo, so that swiping to another leaves it. Main thread.
 */
@Stable
internal class SpatialState(private val extras: ViewerExtras, private val scope: CoroutineScope) {
  val facts = mutableStateMapOf<RowKey, SpatialFacts>()

  /** The photo shown in depth, or none. */
  var on by mutableStateOf<RowKey?>(null)
    private set
  var scene by mutableStateOf<DepthScene?>(null)
    private set
  var isLoading by mutableStateOf(false)
    private set

  /** An action of the photo's is under way. */
  var isBusy by mutableStateOf(false)
    private set
  var said by mutableStateOf<Said?>(null)

  /** A finger steers it: tilt and the idle sway wait. */
  var isSteered by mutableStateOf(false)

  /** Counts frames, read where the scene is drawn: a new frame draws it again and composes nothing. */
  val frame = mutableLongStateOf(0L)

  val x = SceneSpring()
  val y = SceneSpring()
  private var targetX = 0f
  private var targetY = 0f
  private var lastInput = 0L
  private var last = 0L
  private var looked = 0
  private var loading: Job? = null
  private val watching = HashMap<RowKey, Job>()

  val isAvailable get() = extras.hasSpatial()

  /** Made when a scene is first drawn: one shader for the whole viewer. */
  val painter: ScenePainter? by lazy { if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) ScenePainter() else null }

  fun offered(row: RowKey) = isAvailable && facts[row]?.isOffered == true

  /** What the server says of [photo] now; what it said before stays where it cannot be asked. */
  suspend fun read(row: RowKey, photo: AssetDetails) {
    if (!isAvailable || photo.kind != AssetKind.Image || photo.ref.remote == null) return
    try {
      facts[row] = extras.spatialFacts(photo)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // Offline, or gone: what was known stays.
    }
    if (on == row && facts[row]?.isOffered != true) leave()
  }

  /** In depth or back to the photo. Offline only a scene kept on this phone opens; it says so when there is none. */
  fun toggle(row: RowKey, photo: AssetDetails, preview: suspend () -> Bitmap) {
    if (on == row) return leave()
    val facts = facts[row] ?: return
    leave()
    on = row
    isLoading = true
    loading = scope.launch {
      var image: Bitmap? = null
      try {
        image = preview()
        val map = extras.depthMap(photo, facts)
        val made = try {
          sceneOf(row, image, map)
        } finally {
          map.recycle()
        }
        if (on != row) made.recycle() else scene = made
        restart()
      } catch (e: CancellationException) {
        image?.recycle()
        throw e
      } catch (e: Exception) {
        image?.recycle()
        if (on == row) {
          on = null
          said = Said(if (e.isAway()) S.spatial_scene_needs_server else S.spatial_scene_unavailable)
        }
      } finally {
        if (on == row || on == null) isLoading = false
      }
    }
  }

  /** Back to the photo; what was drawn goes. */
  fun leave() {
    loading?.cancel()
    loading = null
    on = null
    isLoading = false
    isSteered = false
    scene?.recycle()
    scene = null
  }

  /** The phone's tilt, -1 to 1; a hand that holds still is no input, so the sway takes over after a while. */
  fun tilted(x: Float, y: Float, now: Long) {
    if (isSteered) return
    if (kotlin.math.abs(x - lastTiltX) > STILLNESS || kotlin.math.abs(y - lastTiltY) > STILLNESS) {
      lastTiltX = x
      lastTiltY = y
      lastInput = now
    }
    if (now - lastInput <= IDLE_AFTER_NS) {
      targetX = x
      targetY = y
    }
  }

  private var lastTiltX = 0f
  private var lastTiltY = 0f

  /** A finger on the photo, -1 to 1 from its middle. */
  fun steer(x: Float, y: Float, now: Long) {
    targetX = x.coerceIn(-1f, 1f)
    targetY = y.coerceIn(-1f, 1f)
    lastInput = now
  }

  /** Another way than tilting or a finger: each time a little further round. */
  fun lookAround(now: Long) {
    val at = LOOKS[looked++ % LOOKS.size]
    steer(at.first, at.second, now)
  }

  /** One frame at [now] (nanoseconds): the sway when nothing moved it for a while (not with reduced motion), then the springs. */
  fun step(now: Long, reduced: Boolean) {
    val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(MAX_STEP_S)
    last = now
    if (!reduced && !isSteered && now - lastInput > IDLE_AFTER_NS) {
      val seconds = now / 1e9
      targetX = (sin(seconds * .55) * .75).toFloat()
      targetY = (sin(seconds * .8 + 1.2) * .35).toFloat()
    }
    if (reduced) {
      x.snap(targetX)
      y.snap(targetY)
    } else {
      x.step(targetX, dt)
      y.step(targetY, dt)
    }
    frame.longValue++
  }

  private fun restart() {
    last = 0L
    lastInput = 0L
    targetX = 0f
    targetY = 0f
    x.snap(0f)
    y.snap(0f)
  }

  /** Refresh, offer, stop offering or automatic; then what the server says now, and a word about it (the web's). */
  fun act(row: RowKey, photo: AssetDetails, offered: Boolean?, refresh: Boolean) {
    if (isBusy) return
    isBusy = true
    scope.launch {
      try {
        if (refresh) {
          extras.refreshDepth(photo)
          said = Said(S.spatial_scene_refreshing_depth_map)
          if (facts[row]?.isOffered != true) watch(row, photo)
          return@launch
        }
        extras.offer(photo, offered)
        val now = extras.spatialFacts(photo)
        facts[row] = now
        if (!now.isOffered && on == row) leave()
        said = Said(
          when {
            offered == null -> S.spatial_scene_automatic_photo
            !offered -> S.spatial_scene_not_offered_photo
            now.isOffered -> S.spatial_scene_offered_photo
            else -> S.spatial_scene_depth_map_queued
          },
        )
        if (offered == true && !now.isOffered) watch(row, photo)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        said = Said(if (e.isAway()) S.spatial_scene_needs_server else S.spatial_scene_update_failed)
      } finally {
        isBusy = false
      }
    }
  }

  /** A depth map is made by a job, which may wait behind others: asked again for a while, the button comes when it is there. */
  private fun watch(row: RowKey, photo: AssetDetails) {
    watching[row]?.cancel()
    watching[row] = scope.launch {
      repeat(WATCH_TIMES) {
        delay(WATCH_EVERY_MS)
        val now = try {
          extras.spatialFacts(photo)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          return@launch
        }
        if (now.isOffered) {
          facts[row] = now
          return@launch
        }
      }
    }
  }

  fun close() {
    leave()
    watching.values.forEach { it.cancel() }
  }

  companion object {
    /** Seconds without input before the scene sways on its own. */
    const val IDLE_AFTER_NS = 2_500_000_000L
    private const val STILLNESS = .03f
    private const val MAX_STEP_S = .05f
    const val WATCH_EVERY_MS = 3_000L
    const val WATCH_TIMES = 40
    private val LOOKS = listOf(-1f to 0f, 0f to -1f, 1f to 0f, 0f to 1f, 0f to 0f)
  }
}

/** The box over a paused video at the moment it was taken to. */
internal class FaceBox(val row: RowKey, val box: MomentBox, val time: Double)

/**
 * The moments of people in the open video: who has a face in each video seen, whose moments are open, and the face boxed at a moment
 * a tap went to. Opened from somebody's page, their moments are open at once. Main thread.
 */
@Stable
internal class MomentsState(
  private val extras: ViewerExtras, private val scope: CoroutineScope, opened: RowKey?, person: RemoteId?,
  /** Taken to the moment as it opens; not where the video was there already and goes on. */
  private val goes: Boolean = true,
  /** The box the window before had over it. */
  boxed: FaceBox? = null,
) {
  /** Null: the server lists none; absent: not asked yet. */
  val people = mutableStateMapOf<RowKey, List<MomentPerson>?>()
  val moments = mutableStateMapOf<Pair<RowKey, RemoteId>, List<VideoMoment>>()

  /** Whose moments are open, in which video. */
  var open by mutableStateOf(if (opened != null && person != null) opened to person else null)
    private set
  var isPanel by mutableStateOf(open != null)
    private set
  var box by mutableStateOf(boxed)
  var said by mutableStateOf<Said?>(null)
  var failed = mutableStateMapOf<Pair<RowKey, RemoteId>, Boolean>()

  /** The moment a person's page asked to be taken to, once the video plays. */
  var pending by mutableStateOf(if (opened != null && person != null) opened to person else null)

  /** It is not to be taken there any more: it was, or the user went on without. */
  val hasArrived get() = !goes || pending == null

  private var listsNone = false

  /** Who is in [photo]; nothing where the server lists none, which it says once for all videos. */
  suspend fun read(row: RowKey, photo: AssetDetails) {
    if (listsNone || !extras.mayHaveMoments() || photo.kind != AssetKind.Video || photo.ref.remote == null || row in people) return
    try {
      val found = extras.peopleInVideo(photo)
      if (found == null) listsNone = true
      people[row] = found
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // Asked again when the photo is seen again.
    }
  }

  fun peopleOf(row: RowKey): List<MomentPerson> = people[row].orEmpty()

  fun togglePanel(row: RowKey) {
    isPanel = !isPanel
    if (!isPanel) close() else if (open?.first != row) open = null
  }

  /** Their moments, or closes them on a second tap. */
  fun choose(row: RowKey, person: MomentPerson) {
    if (open == row to person.person) return close(keepPanel = true)
    box = null
    open = row to person.person
    load(row, person)
  }

  fun load(row: RowKey, person: MomentPerson) {
    val key = row to person.person
    if (key in moments) return
    failed.remove(key)
    scope.launch {
      try {
        moments[key] = extras.moments(person)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        failed[key] = true
        said = Said(if (e.isAway()) S.video_moments_need_server else S.error_title)
      }
    }
  }

  fun close(keepPanel: Boolean = false) {
    open = null
    box = null
    pending = null
    if (!keepPanel) isPanel = false
  }

  /** The video paused at the moment, the face boxed. The seek goes first. */
  fun show(row: RowKey, moment: VideoMoment, player: Player) {
    player.seek(moment.positionMs)
    if (player.playing) player.toggle()
    box = FaceBox(row, moment.box, moment.time)
  }

  /** Playing again, or moving away from the moment, takes the box away. */
  fun followed(row: RowKey, player: Player) {
    val shown = box ?: return
    if (shown.row != row || !player.hasClip) return
    if (player.playing || hasLeftMoment(player.position, shown.time)) box = null
  }

  /** A person's page opened the video: once their moments and the clip are there, it goes to the starred one. */
  fun arrive(row: RowKey, player: Player) {
    val (at, person) = pending ?: return
    if (at != row || !player.hasClip || !player.isStarted) return
    val list = moments[row to person] ?: return
    pending = null
    if (!goes) return
    val starred = starredMoment(list)
    val moment = list.firstOrNull { it.key == starred } ?: list.firstOrNull() ?: return
    show(row, moment, player)
  }

  /** Swiped to another photo: what was open of the last one closes. */
  fun moved(row: RowKey) {
    if (open != null && open?.first != row) close(keepPanel = isPanel)
    if (box?.row != row) box = null
  }
}

private fun Exception.isAway() = this is AppException && error.isServerAway


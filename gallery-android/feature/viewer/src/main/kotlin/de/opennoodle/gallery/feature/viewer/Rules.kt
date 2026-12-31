package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where the viewer goes when the list under it changed. */
sealed interface Follow {
  /** [isSame]: it is the photo that was open, maybe under another row. */
  data class At(val position: Int, val row: RowKey, val isSame: Boolean) : Follow

  data object Close : Follow
}

/**
 * The open photo where it is now; a device file that turned out to be a server's photo as that photo; the top of a stack that another
 * of its photos has replaced, while that one is [shown], as that one; a photo that is gone by the one in its place ([was]), or the last. An empty list closes the viewer (`asset_viewer.page.dart`, `_onTimelineReloadEvent`).
 */
fun follow(snapshot: IndexSnapshot, row: RowKey, was: Int, shown: RowKey? = null): Follow {
  if (snapshot.size == 0) return Follow.Close
  val at = snapshot.positionOf(row)
  if (at >= 0) return Follow.At(at, row, isSame = true)
  val successor = snapshot.successors.of(row)?.let { next -> snapshot.positionOf(next).takeIf { it >= 0 }?.let { it to next } }
  if (successor != null) return Follow.At(successor.first, successor.second, isSame = true)
  val onTop = shown?.let(snapshot::positionOf) ?: -1
  if (shown != null && onTop >= 0) return Follow.At(onTop, shown, isSame = true)
  val instead = was.coerceIn(0, snapshot.size - 1)
  return Follow.At(instead, snapshot.key(instead), isSame = false)
}

/**
 * Whether the bars over the photo show. A video opens without them, so that it is seen whole; zooming hides them and coming back
 * brings them only if they were there (`asset_page_controls_test.dart`).
 */
class Chrome(isVideo: Boolean) {
  var shown = !isVideo
    private set
  private var beforeZoom: Boolean? = null

  fun toggle() {
    shown = !shown
  }

  fun show(on: Boolean) {
    shown = on
  }

  fun zoomed(on: Boolean) {
    if (on) {
      if (beforeZoom == null) beforeZoom = shown
      shown = false
    } else {
      beforeZoom?.let { shown = it }
      beforeZoom = null
    }
  }
}

enum class TapIs { Previous, Next, Toggle }

/** With "tap to navigate" the outer quarters step, towards the reading direction (`asset_page.widget.dart`). */
fun tapIs(x: Float, width: Float, navigate: Boolean, rtl: Boolean): TapIs {
  if (!navigate || width <= 0f) return TapIs.Toggle
  val start = x < width / 4
  val end = x > width * 3 / 4
  return when {
    start -> if (rtl) TapIs.Next else TapIs.Previous
    end -> if (rtl) TapIs.Previous else TapIs.Next
    else -> TapIs.Toggle
  }
}

/** A drag down that is let go: does it close? On distance or speed, in dp. [dp] is pixels per dp. */
fun dismisses(dragY: Float, speedY: Float, dp: Float): Boolean {
  if (speedY < -UPWARD_KEEPS * dp) return false
  return dragY > DISMISS_DISTANCE * dp || speedY > DISMISS_SPEED * dp
}

/** Past this, a drag down closes; Flutter's 75 px. */
const val DISMISS_DISTANCE = 72f

/** dp/s. */
const val DISMISS_SPEED = 900f
private const val UPWARD_KEEPS = 300f

/**
 * Which pictures of a photo are wanted, sharpest last, for one drawn [drawnSide] pixels on its shorter side. The original only adds
 * pixels beyond what a preview has, or is asked for by the setting; a video's original is no picture.
 */
fun pictures(isVideo: Boolean, drawnSide: Float, loadOriginal: Boolean): List<ImagePurpose> = buildList {
  // The small one whole, not the grid's square: cut, it would show the photo nearer and narrower until the preview came.
  add(ImagePurpose.Whole)
  add(ImagePurpose.Preview)
  if (!isVideo && (loadOriginal || drawnSide > PREVIEW_SIDE)) add(ImagePurpose.Original)
}

/**
 * The picture of the photo at rest. [isKnown]: its preview came or could not be had, so [hasGainmap] will not change by itself. A video has
 * none, whatever its poster says.
 */
data class SettledPicture(val row: RowKey, val isKnown: Boolean, val hasGainmap: Boolean)

/** How bright the window may be: as the rest of the system, as bright as an HDR photo asks for, or as it is now. */
enum class WindowLight { Standard, Full, AsItIs }

/**
 * HDR only while an HDR photo is open, as Android asks for. Between two photos, until the next one's preview is there, and while the viewer
 * opens, the window stays as it is: neither two HDR photos in a row nor one over a turn of the phone flicker.
 */
fun windowLight(on: Boolean, isLanded: Boolean, isClosing: Boolean, inSlideshow: Boolean, picture: SettledPicture?): WindowLight = when {
  !on || isClosing || inSlideshow -> WindowLight.Standard
  !isLanded || picture == null -> WindowLight.AsItIs
  picture.hasGainmap -> WindowLight.Full
  picture.isKnown -> WindowLight.Standard
  else -> WindowLight.AsItIs
}

/** The server's preview is 1440 pixels on its shorter side. */
const val PREVIEW_SIDE = 1440f

fun originOf(scope: TimelineScope): ViewerOrigin = when (scope) {
  is TimelineScope.Main -> ViewerOrigin.Main
  TimelineScope.Trash -> ViewerOrigin.Trash
  TimelineScope.Archive -> ViewerOrigin.Archive
  TimelineScope.Favorites -> ViewerOrigin.Favorites
  is TimelineScope.DeviceAlbum -> ViewerOrigin.DeviceAlbum
  // Only the locked folder lists locked photos, and only there may they be shown.
  TimelineScope.Locked -> ViewerOrigin.Locked
  else -> ViewerOrigin.Other
}

/** Privacy rule: a locked photo is displayed only in the locked folder. */
fun mayShow(visibility: AssetVisibility?, origin: ViewerOrigin): Boolean = visibility != AssetVisibility.Locked || origin == ViewerOrigin.Locked

/** The open photo, as it is kept across process death: ids only. */
@Serializable
data class OpenPhoto(
  val scope: TimelineScope,
  val row: RowKey,
  val origin: ViewerOrigin,
  /** Opened from somebody's page, whose moments a video shows. */
  val person: de.opennoodle.gallery.core.model.RemoteId? = null,
) {
  fun save(): String = Json.encodeToString(this)

  companion object {
    fun restore(saved: String): OpenPhoto? = runCatching { Json.decodeFromString<OpenPhoto>(saved) }.getOrNull()
  }
}

/** Which of the server's files a video plays from. */
enum class VideoPath {
  Playback, Original, DataSaver;

  fun of(id: de.opennoodle.gallery.core.model.RemoteId): List<String> = when (this) {
    Playback -> listOf("assets", "$id", "video", "playback")
    Original -> listOf("assets", "$id", "original")
    DataSaver -> listOf("assets", "$id", "video", "data-saver")
  }
}

/**
 * The server's smaller copy where it has one ([offered]), the switch is [on] and the network costs; the uploaded file where
 * [original] is asked for; else the copy for playing. [unmetered] is read only when it decides, and a network that cannot be read
 * plays the usual copy (`data_saver_video.dart`).
 */
fun videoPath(offered: Boolean, on: Boolean, original: Boolean, unmetered: () -> Boolean): VideoPath {
  if (original) return VideoPath.Original
  if (!offered || !on) return VideoPath.Playback
  val free = try {
    unmetered()
  } catch (_: Exception) {
    true
  }
  return if (free) VideoPath.Playback else VideoPath.DataSaver
}

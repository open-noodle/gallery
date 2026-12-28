package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import android.view.TextureView
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.DepthMap
import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.LensId
import de.opennoodle.gallery.core.rest.editor.PhoneEdits
import de.opennoodle.gallery.core.rest.editor.PortraitAim
import de.opennoodle.gallery.core.rest.editor.ToneChannel
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.editing.MarkupDesk
import de.opennoodle.gallery.ui.editing.MarkupKept
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId

/** A video that plays while it is trimmed: its original, untrimmed. Main thread. */
interface EditorClip {
  fun start(into: TextureView, onReady: () -> Unit)
  fun play(on: Boolean)
  val isPlaying: Boolean

  /** Milliseconds of the original. */
  val position: Long
  fun seek(to: Long)
  fun release()
}

/** What the app does for the editor. */
interface EditorPorts {
  /** The server can be reached. */
  val online: StateFlow<Boolean>

  fun session(photo: RemoteId, tools: EditTools, kept: EditSession.Kept?, scope: CoroutineScope): EditSession

  /** The photo as it was taken, before any edit, at most [longest] pixels on its longer side. Throws where it cannot be had. */
  suspend fun picture(photo: RemoteId, longest: Int): Bitmap

  /** The server makes depth maps (Spatial Scene). A photo with a portrait has its own without it. */
  val makesDepth: Boolean

  /** How near everything on the photo is. The server makes it when first asked, which can take a few seconds. Throws where it cannot be had. */
  suspend fun depth(photo: RemoteId): DepthMap

  /** Null where it cannot be played now. */
  fun clip(photo: RemoteId): EditorClip?

  /** The lines over a crop, as they were last chosen on this device. */
  var cropGuide: CropGuideChoice

  /** The signature and the stickers of this device. */
  val markup: MarkupKept

  /** Everything was saved: the new pictures arrive through the sync. */
  fun saved(photo: RemoteId)

  /** Null edits nothing on this phone. */
  val phone: PhonePhotos? get() = null
}

/** One photo in the editor. Its session lives as long as it is open. It is the server's [photo], or one that is edited [here]. */
@Stable
class OpenEdit internal constructor(
  val photo: RemoteId?,
  val tools: EditTools,
  val session: EditSession,
  internal val scope: CoroutineScope,
  kept: MarkupKept,
  val here: PhotoHere? = null,
  private val copy: PhoneCopy? = null,
) {
  internal suspend fun picture(ports: EditorPorts, longest: Int): Bitmap = copy?.picture(longest) ?: ports.picture(photo!!, longest)

  /** The tool shown; null is the first there is. */
  var tool by mutableStateOf<EditorTool?>(null)

  /** Small copies of the untouched photo, for the looks, Auto and finding a horizon. Null until it is there. */
  internal var samples by mutableStateOf<Samples?>(null)

  /** The next drag over the photo draws the crop. */
  internal var drawing by mutableStateOf(false)

  /** The straighten slider is held, which is when lines to compare with help most. */
  internal var straightening by mutableStateOf(false)
  internal var straightened by mutableStateOf<Straightened?>(null)

  internal val desk = MarkupDesk(PhotoPage(session), kept)

  internal var lensFaces by mutableStateOf<LensFaces>(LensFaces.None)
    private set

  /** The eyes of every face on the photo. */
  internal val faces: List<List<Double>> get() = (lensFaces as? LensFaces.Found)?.eyes.orEmpty()

  /** The lens that was chosen while the faces are still looked for. */
  internal var waitingLens by mutableStateOf<LensId?>(null)
    private set

  /** What a lens with words was made to say; null is when the photo was taken. */
  internal var lensText by mutableStateOf<String?>(null)

  /** Looks for the faces once, and again after that failed. Without any a lens is put on by hand. [text]: what a lens says that waited for them. */
  internal fun findFaces(text: () -> String) {
    if (lensFaces == LensFaces.Looking || lensFaces is LensFaces.Found) return
    lensFaces = LensFaces.Looking
    scope.launch {
      lensFaces = session.eyes()?.let(LensFaces::Found) ?: LensFaces.Failed
      val lens = waitingLens
      waitingLens = null
      if (lens != null && tool == EditorTool.Lenses) desk.choose(lens, faces, text())
    }
  }

  /** One lens on every face; null takes it off. */
  internal fun wear(lens: LensId?, text: String) {
    val waits = lens != null && desk.draft.lenses.isEmpty() && lensFaces == LensFaces.Looking
    waitingLens = lens.takeIf { waits }
    if (!waits) desk.choose(lens, faces, text)
  }

  /** The histogram, and the colours that are taken out of the photo on the screen while it shows. None of it is saved. */
  internal var showsTones by mutableStateOf(false)
  internal var toneView by mutableStateOf(ToneView.Colors)
  internal var hiddenTones by mutableStateOf(emptySet<ToneChannel>())
    private set

  internal fun toggle(channel: ToneChannel) {
    hiddenTones = if (channel in hiddenTones) hiddenTones - channel else hiddenTones + channel
  }

  internal var depth by mutableStateOf<Depth>(Depth.None)
    private set
  internal val depthReady: Depth.Ready? get() = depth as? Depth.Ready
  internal var showsDepth by mutableStateOf(false)
  internal var tapped by mutableStateOf<Tapped?>(null)

  /** Asks for the depth map, which the server makes the first time. The answer is kept when the tool is left meanwhile. */
  internal fun loadDepth(ports: EditorPorts, on: CoroutineDispatcher) {
    if (depth is Depth.Loading || depth is Depth.Ready) return
    depth = Depth.Loading
    scope.launch {
      depth = try {
        val faces = async { session.faces() }
        val map = ports.depth(photo!!)
        withContext(on) { Depth.Ready(map, PortraitAim.of(map, faces.await())) }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        Depth.Failed
      }
    }
  }
}

internal sealed interface Depth {
  data object None : Depth
  data object Loading : Depth
  data object Failed : Depth

  /** [aim]: what stays sharp and is lit until someone chooses. */
  class Ready(val map: DepthMap, val aim: PortraitAim) : Depth
}

internal sealed interface LensFaces {
  data object None : LensFaces
  data object Looking : LensFaces
  data object Failed : LensFaces
  data class Found(val eyes: List<List<Double>>) : LensFaces
}

/** Where the photo was tapped, on it as it is seen, 0 to 1. Each tap is another one. */
internal class Tapped(val x: Float, val y: Float)

/** What Auto-straighten has to say when it moves nothing. */
internal enum class Straightened { Already, Unclear }

enum class EditorTool {
  Looks, Crop, Adjust, Trim, Portrait, Markup, Lenses;

  companion object {
    /** Looks are made of the newer colours, so only a server that has them offers any; the colours stand beside them then. */
    fun of(tools: EditTools, support: AdjustSupport, hasDepth: Boolean = false, canDraw: Boolean = false, canWear: Boolean = false): List<EditorTool> = buildList {
      val hasLooks = tools.adjust && support.looks
      if (hasLooks) addAll(listOf(Looks, Adjust))
      if (tools.adjust && support.portrait && hasDepth) add(Portrait)
      if (canWear && hasLooks) add(Lenses)
      if (canDraw && hasLooks) add(Markup)
      if (tools.transforms) add(Crop)
      if (tools.adjust && !hasLooks) add(Adjust)
      if (canDraw && !hasLooks) add(Markup)
      if (tools.trim) add(Trim)
    }
  }
}

/**
 * The editor of the session: over the viewer, which it leaves open beneath, and kept across process death as the photo's id, its
 * tools and what was shown with its history. The app makes one and shows it with [EditorOverlay].
 */
@Stable
class EditorStage(private val scope: CoroutineScope, internal val ports: EditorPorts) {
  var opened by mutableStateOf<OpenEdit?>(null)
    private set

  /** Where a new photo went, which is said once the editor is closed. */
  internal var added by mutableStateOf<StringKey?>(null)

  fun open(photo: RemoteId, tools: EditTools) = open(photo, tools, null, null)

  /** On this phone, for a photo that is another one once it is saved. */
  fun open(here: PhotoHere) = open(here, null, null)

  private fun open(photo: RemoteId, tools: EditTools, kept: EditSession.Kept?, tool: EditorTool?) {
    val own = begin()
    opened = OpenEdit(photo, tools, ports.session(photo, tools, kept, own), own, ports.markup).also { it.tool = tool }
  }

  private fun open(here: PhotoHere, kept: EditSession.Kept?, tool: EditorTool?) {
    val copy = PhoneCopy(here, ports.phone ?: return)
    val own = begin()
    own.coroutineContext[Job]!!.invokeOnCompletion { copy.close() }
    val taken = Instant.ofEpochMilli(here.takenAt).atZone(ZoneId.systemDefault()).toLocalTime()
    opened = OpenEdit(null, PhoneEdits.TOOLS, PhoneEdits(copy::size, copy::save, taken).session(own, kept), own, ports.markup, here, copy).also { it.tool = tool }
  }

  private fun begin(): CoroutineScope {
    close()
    added = null
    return CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
  }

  /** Without asking: whoever calls has asked. */
  fun close() {
    opened?.scope?.cancel()
    opened = null
  }

  @Serializable
  private class Saved(
    val photo: String?, val transforms: Boolean, val adjust: Boolean, val trim: Boolean, val tool: EditorTool?, val kept: String?, val here: PhotoHere? = null,
    val copies: Boolean = false,
  )

  /** What to keep over a process death; empty while closed. */
  fun save(): String {
    val open = opened ?: return ""
    val kept = open.session.keep()?.let(EditSession::write)
    return ApiCaller.json.encodeToString(Saved.serializer(), Saved(open.photo?.toString(), open.tools.transforms, open.tools.adjust, open.tools.trim, open.tool, kept, open.here, open.tools.copies))
  }

  fun restore(text: String) {
    if (text.isEmpty() || opened != null) return
    val saved = try {
      ApiCaller.json.decodeFromString(Saved.serializer(), text)
    } catch (_: Exception) {
      return
    }
    saved.here?.let { return open(it, saved.kept?.let(EditSession::restore), saved.tool) }
    val photo = saved.photo?.let(RemoteId::parse) ?: return
    // Nobody is signed in any more: there is nothing to edit.
    try {
      open(photo, EditTools(saved.transforms, saved.adjust, saved.trim, saved.copies), saved.kept?.let(EditSession::restore), saved.tool)
    } catch (_: de.opennoodle.gallery.core.model.AppException) {
      close()
    }
  }
}

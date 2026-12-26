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
import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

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

  /** Null where it cannot be played now. */
  fun clip(photo: RemoteId): EditorClip?

  /** The lines over a crop, as they were last chosen on this device. */
  var cropGuide: CropGuideChoice

  /** Everything was saved: the new pictures arrive through the sync. */
  fun saved(photo: RemoteId)
}

/** One photo in the editor. Its session lives as long as it is open. */
@Stable
class OpenEdit internal constructor(val photo: RemoteId, val tools: EditTools, val session: EditSession, internal val scope: CoroutineScope) {
  /** The tool shown; null is the first there is. */
  var tool by mutableStateOf<EditorTool?>(null)

  /** Small copies of the untouched photo, for the looks, Auto and finding a horizon. Null until it is there. */
  internal var samples by mutableStateOf<Samples?>(null)

  /** The next drag over the photo draws the crop. */
  internal var drawing by mutableStateOf(false)

  /** The straighten slider is held, which is when lines to compare with help most. */
  internal var straightening by mutableStateOf(false)
  internal var straightened by mutableStateOf<Straightened?>(null)
}

/** What Auto-straighten has to say when it moves nothing. */
internal enum class Straightened { Already, Unclear }

enum class EditorTool {
  Looks, Crop, Adjust, Trim;

  companion object {
    /** Looks are made of the newer colours, so only a server that has them offers any; the colours stand beside them then. */
    fun of(tools: EditTools, support: AdjustSupport): List<EditorTool> = buildList {
      val hasLooks = tools.adjust && support.looks
      if (hasLooks) addAll(listOf(Looks, Adjust))
      if (tools.transforms) add(Crop)
      if (tools.adjust && !hasLooks) add(Adjust)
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

  fun open(photo: RemoteId, tools: EditTools) = open(photo, tools, null, null)

  private fun open(photo: RemoteId, tools: EditTools, kept: EditSession.Kept?, tool: EditorTool?) {
    close()
    val own = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    opened = OpenEdit(photo, tools, ports.session(photo, tools, kept, own), own).also { it.tool = tool }
  }

  /** Without asking: whoever calls has asked. */
  fun close() {
    opened?.scope?.cancel()
    opened = null
  }

  @Serializable
  private class Saved(val photo: String, val transforms: Boolean, val adjust: Boolean, val trim: Boolean, val tool: EditorTool?, val kept: String?)

  /** What to keep over a process death; empty while closed. */
  fun save(): String {
    val open = opened ?: return ""
    val kept = open.session.keep()?.let(EditSession::write)
    return ApiCaller.json.encodeToString(Saved.serializer(), Saved("${open.photo}", open.tools.transforms, open.tools.adjust, open.tools.trim, open.tool, kept))
  }

  fun restore(text: String) {
    if (text.isEmpty() || opened != null) return
    val saved = try {
      ApiCaller.json.decodeFromString(Saved.serializer(), text)
    } catch (_: Exception) {
      return
    }
    val photo = RemoteId.parse(saved.photo) ?: return
    // Nobody is signed in any more: there is nothing to edit.
    try {
      open(photo, EditTools(saved.transforms, saved.adjust, saved.trim), saved.kept?.let(EditSession::restore), saved.tool)
    } catch (_: de.opennoodle.gallery.core.model.AppException) {
      close()
    }
  }
}

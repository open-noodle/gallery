package de.opennoodle.gallery.app

import android.content.Context
import android.graphics.Bitmap
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.editor.EditServer
import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorServer
import de.opennoodle.gallery.feature.editor.EditorClip
import de.opennoodle.gallery.feature.editor.EditorPorts
import de.opennoodle.gallery.feature.editor.EditorStage
import de.opennoodle.gallery.feature.editor.editorPicture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.Call
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes

/** The editor of this session, over the viewer; it comes back after the process was ended, with what it showed. */
@Composable
fun rememberEditor(core: AppCore, context: Context): EditorStage {
  val scope = rememberCoroutineScope()
  val stage = remember(core) { EditorStage(scope, AppEditorPorts(core, context.applicationContext, scope)) }
  rememberSaveable(saver = Saver<Unit, String>(save = { stage.save() }, restore = { stage.restore(it) })) { }
  DisposableEffect(stage) {
    core.editor = stage
    onDispose { if (core.editor === stage) core.editor = null }
  }
  return stage
}

/** Which tools [photo] has in the editor here and now; null: none, and no Edit button. One of somebody else's may get it once the server said so. */
fun AppCore.editTools(photo: AssetDetails): EditTools? = editRights.tools(photo, viewer(), EditorServer.of(facts.state.value))

/**
 * Which photos of others the viewer may edit, a space's owners and editors those of its members. The server is asked about each photo
 * when it is looked at, and until it said yes the answer is no. The answers are read while composing, which then runs again.
 */
internal class EditRights(
  private val scope: CoroutineScope,
  /** Whose the answers are; null while they cannot be asked for. */
  private val account: () -> AccountKey?,
  private val ask: suspend (RemoteId) -> Boolean,
) {
  private val known = mutableStateMapOf<Pair<AccountKey, RemoteId>, Boolean>()

  /** Those being asked about, and for a while those the server said no to. */
  private val asking = ConcurrentHashMap.newKeySet<Pair<AccountKey, RemoteId>>()

  fun tools(photo: AssetDetails, viewer: RemoteId?, server: EditorServer): EditTools? =
    EditTools.of(photo, viewer, server) { mayEdit(photo.ref.remote!!) }

  fun mayEdit(photo: RemoteId): Boolean {
    val key = (account() ?: return false) to photo
    known[key]?.let { return it }
    if (asking.add(key)) scope.launch {
      try {
        // A role can change while the app is open, so a no is asked again after a while. A yes the server checks when it is used.
        if (ask(photo)) known[key] = true else delay(ASK_AGAIN)
      } catch (_: AppException) {
        // Asked again when it is looked at again.
      } finally {
        asking.remove(key)
      }
    }
    return false
  }

  private companion object {
    val ASK_AGAIN = 1.minutes
  }
}

private class AppEditorPorts(private val core: AppCore, private val context: Context, scope: CoroutineScope) : EditorPorts {
  override val online: StateFlow<Boolean> =
    core.connection.link.map { it?.isAvailable == true }.stateIn(scope, SharingStarted.Eagerly, core.connection.link.value?.isAvailable == true)

  private val session get() = (core.sessions.state.value as? SessionState.Active)?.session ?: throw AppException(AppError.Unauthorized)

  override fun session(photo: RemoteId, tools: EditTools, kept: EditSession.Kept?, scope: CoroutineScope): EditSession {
    val transport = core.connection.transport(session)
    return EditSession(photo, tools, EditServer(transport), core.sync.edited, scope, kept)
  }

  /** The server's preview without the edits, which the editor applies itself. Kept nowhere: the editor is open only online. */
  override suspend fun picture(photo: RemoteId, longest: Int): Bitmap {
    val bytes = core.connection.picture(session, listOf("assets", "$photo", "thumbnail"), listOf("size" to "preview", "edited" to "false"), PICTURE_LIMIT)
    return editorPicture(bytes, longest)
  }

  @OptIn(UnstableApi::class)
  override fun clip(photo: RemoteId): EditorClip? {
    val active = (core.sessions.state.value as? SessionState.Active)?.session ?: return null
    // The original, untrimmed: the server plays the trimmed one everywhere else.
    val path = listOf("assets", "$photo", "original")
    val address = core.connection.media(active, path).build().url
    val calls = Call.Factory { asked -> core.connection.client.newCall(core.connection.media(active, path).headers(asked.headers).build()) }
    val source = ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(calls)).createMediaSource(MediaItem.fromUri("$address".toUri()))
    return ExoEditorClip(context, source)
  }

  override fun saved(photo: RemoteId) {
    // The new pictures came with the edit's event, which the sync stored: the viewer and the grids follow on their own.
    core.sync.request()
  }

  private companion object {
    const val PICTURE_LIMIT = 40 * 1024 * 1024
  }
}

@OptIn(UnstableApi::class)
private class ExoEditorClip(context: Context, private val source: androidx.media3.exoplayer.source.MediaSource) : EditorClip {
  private val player = ExoPlayer.Builder(context).build()

  override fun start(into: TextureView, onReady: () -> Unit) {
    player.setVideoTextureView(into)
    player.addListener(object : Player.Listener {
      override fun onRenderedFirstFrame() = onReady()
    })
    player.setMediaSource(source)
    player.prepare()
  }

  override fun play(on: Boolean) {
    player.playWhenReady = on
  }

  override val isPlaying: Boolean get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED

  override val position: Long get() = player.currentPosition.coerceAtLeast(0)

  override fun seek(to: Long) = player.seekTo(to.coerceAtLeast(0))

  override fun release() = player.release()
}

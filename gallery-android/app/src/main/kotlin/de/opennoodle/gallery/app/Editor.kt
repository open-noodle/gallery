package de.opennoodle.gallery.app

import android.content.Context
import android.graphics.Bitmap
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.DepthMap
import de.opennoodle.gallery.core.rest.editor.EditServer
import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorServer
import de.opennoodle.gallery.feature.editor.EditorClip
import de.opennoodle.gallery.feature.editor.EditorPorts
import de.opennoodle.gallery.feature.editor.EditorStage
import de.opennoodle.gallery.feature.editor.editorDepth
import de.opennoodle.gallery.feature.editor.editorPicture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import okhttp3.Call
import java.time.Duration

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

/** Which tools [photo] has in the editor here and now; null: none, and no Edit button. */
fun AppCore.editTools(photo: AssetDetails): EditTools? = EditTools.of(photo, viewer(), EditorServer.of(facts.state.value))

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

  override val makesDepth: Boolean get() = Capability.SpatialScene in core.facts.state.value.capabilities()

  override suspend fun depth(photo: RemoteId): DepthMap {
    val bytes = core.connection.picture(session, listOf("assets", "$photo", "adjust", "depth"), emptyList(), PICTURE_LIMIT, Duration.ofSeconds(60))
    return editorDepth(bytes)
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

  override var cropGuide: CropGuideChoice
    get() = CropGuideChoice.of(core.appSettings.state.value.cropGuide)
    set(value) = core.appSettings.change { it.copy(cropGuide = value.text) }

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

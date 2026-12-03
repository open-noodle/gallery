package de.opennoodle.gallery.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import de.opennoodle.gallery.app.platform.shareIntent
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.LinkedPhoto
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerContext
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.eligibility
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.api.webAddressOf
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.LinkSource
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.viewer.ActOutcome
import de.opennoodle.gallery.feature.viewer.ClipSources
import de.opennoodle.gallery.feature.viewer.ExoClips
import de.opennoodle.gallery.feature.viewer.OpenPhoto
import de.opennoodle.gallery.feature.viewer.OpenShow
import de.opennoodle.gallery.feature.viewer.ViewerAct
import de.opennoodle.gallery.feature.viewer.ViewerActions
import de.opennoodle.gallery.feature.viewer.ViewerPicture
import de.opennoodle.gallery.feature.viewer.ViewerPictures
import de.opennoodle.gallery.feature.viewer.ViewerStage
import de.opennoodle.gallery.feature.viewer.VideoPath
import de.opennoodle.gallery.feature.viewer.videoPath
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import okhttp3.Call
import kotlin.math.min

/** The viewer of this session, over everything; it comes back after the process was ended. */
@Composable
fun rememberViewer(core: AppCore, model: MainViewModel, activity: Activity): ViewerStage {
  val scope = rememberCoroutineScope()
  val strings by rememberUpdatedState(LocalStrings.current)
  val stage = remember(core) {
    val online = core.connection.link.map { it?.isAvailable == true }.stateIn(scope, SharingStarted.Eagerly, core.connection.link.value?.isAvailable == true)
    val settings = core.appSettings.state.map { it.viewer }.stateIn(scope, SharingStarted.Eagerly, core.appSettings.state.value.viewer)
    val metrics = activity.resources.displayMetrics
    ViewerStage(
      scope, core.timelines, AppViewerPictures(core), ExoClips(activity.applicationContext, SessionClips(activity.applicationContext, core)::sourceOf),
      AppViewerActions(core, model, activity) { strings }, online, settings, { min(metrics.widthPixels, metrics.heightPixels) },
      core.casting, { edit -> core.appSettings.change { it.copy(viewer = edit(it.viewer)) } },
    )
  }
  // The slideshow too: where it was, and whether it was paused.
  rememberSaveable(
    saver = Saver<Unit, String>(
      save = { stage.show?.save().orEmpty() },
      restore = { saved -> if (saved.isNotEmpty()) stage.restoreShow(OpenShow.restore(saved)) },
    ),
  ) { }
  rememberSaveable(
    saver = Saver<Unit, String>(
      save = { stage.opened?.save().orEmpty() },
      restore = { saved -> if (saved.isNotEmpty()) stage.restore(OpenPhoto.restore(saved)?.also { stage.attach(it.scope, placesOf(core, it.scope)) }) },
    ),
  ) { }
  DisposableEffect(stage) {
    core.viewer = stage
    onDispose { if (core.viewer === stage) core.viewer = null }
  }
  // Somebody else has the phone now: only Photos, and its photos.
  LaunchedEffect(stage) {
    core.appSettings.state.collect {
      if (it.readOnly && stage.opened?.scope !is TimelineScope.Main) stage.close()
      if (it.readOnly && stage.show?.scope?.let { scope -> scope !is TimelineScope.Main } == true) stage.stopShow()
    }
  }
  return stage
}

/** Where the photos of [scope] are drawn now: the Photos tab's grid, until other grids say so. */
internal fun placesOf(core: AppCore, scope: TimelineScope) = if (scope is TimelineScope.Main) ({ core.photoPlaces() }) else ({ null })

/**
 * A link to a photo opens it over whatever there is: alone, or among those of its album; one in the viewer's trash as trash. A locked
 * one does not open, and what does not open says so, without saying why (`deep_link.service.dart`).
 */
@Composable
fun AssetDestination(route: Route.Asset, core: AppCore, model: MainViewModel, leave: () -> Unit) {
  LaunchedEffect(route) {
    val viewer = core.viewer
    when (val found = core.timelines.linked(route.id)) {
      is LinkedPhoto.Shown -> {
        // Among the album's photos only where it is one of them.
        val album = route.album?.takeIf { found.row in core.collections.rowsOf(it) }
        viewer?.open(album?.let { TimelineScope.Album(it) } ?: TimelineScope.RemoteAssets(listOf(route.id)), found.row, origin = ViewerOrigin.DeepLink)
      }
      is LinkedPhoto.Trashed -> viewer?.open(TimelineScope.Trash, found.row, origin = ViewerOrigin.Trash)
      LinkedPhoto.NotHere -> model.tell(LinkNotice.NotHere)
    }
    leave()
  }
}

private class AppViewerPictures(private val core: AppCore) : ViewerPictures {
  override suspend fun load(photo: AssetDetails, purpose: de.opennoodle.gallery.core.image.ImagePurpose, side: Int): ViewerPicture {
    val loaded = core.images.loader.load(ImageRequest(ImageSubject.Photo.of(photo), purpose, side))
    return ViewerPicture(loaded.picture, loaded.isExact)
  }
}

/**
 * Where a photo's moving pictures are: on this phone, or on the server while it answers, with the session like everything else
 * for the viewer and for memories alike. [original]: the uploaded file instead of the server's copy for playing.
 */
@OptIn(UnstableApi::class)
class SessionClips(private val context: Context, private val core: AppCore) {
  /** A memory plays what the viewer would. */
  val memories: (AssetDetails) -> MediaSource? = { sourceOf(it, original = false) }

  fun sourceOf(photo: AssetDetails, original: Boolean): MediaSource? {
    if (photo.kind == AssetKind.Video) onDevice(photo)?.let { return source(DefaultDataSource.Factory(context), it) }
    val id = (if (photo.kind == AssetKind.Video) photo.ref.remote else photo.motionVideo) ?: return null
    val session = (core.sessions.state.value as? SessionState.Active)?.session
    if (session == null || core.connection.link.value?.isAvailable != true) return null
    val path = if (photo.kind != AssetKind.Video) VideoPath.Playback.of(id) else videoPath(
      Capability.DataSaverVideo in core.facts.state.value.capabilities(), core.appSettings.state.value.viewer.dataSaver, original,
    ) { unmetered(context) }.of(id)
    val address = core.connection.media(session, path).build().url
    return source(OkHttpDataSource.Factory(callsOf(core.connection, session, path)), "$address".toUri())
  }

  /** Not where the server's version is an edited one, which this is not. */
  private fun onDevice(photo: AssetDetails): Uri? = photo.ref.device?.takeIf { !photo.isEdited }?.let {
    ContentUris.withAppendedId(MediaStore.Video.Media.getContentUri(it.volume), it.id)
  }

  private fun source(data: DataSource.Factory, uri: Uri) = ProgressiveMediaSource.Factory(data).createMediaSource(MediaItem.fromUri(uri))
}

private fun unmetered(context: Context): Boolean {
  val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
  val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return true
  return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}

/** The player asks for parts of a file; where it is and with what credentials is the connection's. */
private fun callsOf(connection: ServerConnection, session: Session, path: List<String>) = Call.Factory { asked ->
  connection.client.newCall(connection.media(session, path).headers(asked.headers).build())
}

/** What the viewer's buttons do, with the rights of appendix B. What a later slice builds says false in [handles]. */
private class AppViewerActions(
  private val core: AppCore,
  private val model: MainViewModel,
  private val activity: Activity,
  private val strings: () -> Strings,
) : ViewerActions {
  private val online get() = core.connection.link.value?.isAvailable == true
  private val viewer get() = (core.sessions.state.value as? SessionState.Active)?.session?.account?.userId

  override fun context(photo: AssetDetails, origin: ViewerOrigin): ViewerContext {
    val settings = core.appSettings.state.value
    return ViewerContext(
      photo.facts(), viewer, origin, isCasting = core.casting.state.value.isConnected, troubleshooting = settings.troubleshooting, isOnline = online,
      readOnly = settings.readOnly, deviceDeletion = false,
    )
  }

  override fun handles(action: ViewerAction) = action in HANDLED || action == ViewerAction.Cast && core.casting.isAvailable

  override fun handles(button: ViewerButton) = button in BUTTONS

  override fun mayEdit(photo: AssetDetails): Boolean = core.editTools(photo) != null

  override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin): Boolean {
    val settings = core.appSettings.state.value
    val context = ActionContext(viewer, core.facts.state.value.capabilities(), Policy(readOnly = settings.readOnly), isOnline = online)
    return eligibility(AssetAction.Favorite, listOf(photo.facts()), Surface.Photos(Surface.Origin.Other), context) != Eligibility.Hidden
  }

  override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome {
    val id = photo.ref.remote
    return when (act) {
      is ViewerAct.Favorite -> mutate(Mutation.SetFavorite(listOfNotNull(id), act.on), null)
      is ViewerAct.Bar -> when (act.button) {
        ViewerButton.Share -> share(photo)
        ViewerButton.Delete -> delete(photo, origin)
        ViewerButton.Restore -> mutate(Mutation.Restore(listOfNotNull(id)), null)
        ViewerButton.Edit -> edit(photo)
        ViewerButton.Upload, ViewerButton.Add -> ActOutcome.Done
      }
      is ViewerAct.Menu -> when (act.action) {
        ViewerAction.Share -> share(photo)
        ViewerAction.Delete -> delete(photo, origin)
        ViewerAction.RestoreFromTrash -> mutate(Mutation.Restore(listOfNotNull(id)), null)
        ViewerAction.Archive -> mutate(Mutation.Archive(listOfNotNull(id)), S.added_to_archive)
        ViewerAction.Unarchive -> mutate(Mutation.Unarchive(listOfNotNull(id)), S.removed_from_archive)
        ViewerAction.Unstack -> photo.stack?.let { mutate(Mutation.Unstack(listOfNotNull(id), setOf(it)), null) } ?: ActOutcome.Done
        ViewerAction.Download -> download(photo)
        ViewerAction.OpenInBrowser -> {
          val server = core.connection.link.value?.address
          if (id != null && server != null) activity.view(webAddressOf(server, id, origin))
          ActOutcome.Done
        }
        ViewerAction.ViewInTimeline -> {
          core.viewer?.close()
          model.navigate { it.copy(tab = Tab.Photos, searching = false, pages = emptyList()) }
          core.shownInTimeline.tryEmit(photo.ref.row)
          ActOutcome.Done
        }
        // Pages lie beneath the viewer: it makes way for them.
        ViewerAction.ShareLink -> page(id?.let { Route.NewLink(LinkSource.Photos(listOf(it))) })
        ViewerAction.Troubleshoot -> page(Route.Troubleshoot(photo.ref.row))
        else -> ActOutcome.Done
      }
    }
  }

  /** Over the viewer, which stays. Offline it does not open, and says why (4.12). */
  private fun edit(photo: AssetDetails): ActOutcome {
    val id = photo.ref.remote ?: return ActOutcome.Done
    val tools = core.editTools(photo) ?: return ActOutcome.Done
    if (!online) return ActOutcome.Told(strings().get(S.editor_needs_server))
    core.editor?.open(id, tools)
    return ActOutcome.Done
  }

  private fun page(route: Route?): ActOutcome {
    if (route == null || !Registry.canOpen(route)) return ActOutcome.Done
    core.viewer?.close()
    model.navigate { it.push(route) }
    return ActOutcome.Done
  }

  /** Into the trash, which takes it back; from the trash for good (asked before). The phone's copy stays (slice 11). */
  private suspend fun delete(photo: AssetDetails, origin: ViewerOrigin): ActOutcome {
    val id = photo.ref.remote ?: return ActOutcome.Done
    return if (origin == ViewerOrigin.Trash || photo.deletedAt != null) mutate(Mutation.DeleteForever(listOf(id)), null) else mutate(Mutation.Trash(listOf(id)), S.moved_to_trash)
  }

  private suspend fun mutate(mutation: Mutation, told: de.opennoodle.gallery.ui.design.strings.StringKey?): ActOutcome {
    if (mutation.assets.isEmpty()) return ActOutcome.Done
    val result: MutationResult = core.mutations.start(mutation).await()
    result.error?.let { return ActOutcome.Failed(it) }
    if (told == null) return ActOutcome.Done
    val undo = result.undo
    return ActOutcome.Told(strings().get(told), undo?.let { back -> { core.mutations.start(back).await().error } })
  }

  private suspend fun share(photo: AssetDetails): ActOutcome {
    val prepared = try {
      core.shares.prepare(listOf(photo), ShareQuality.Original).await()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return ActOutcome.Failed(AppError.Unreachable)
    }
    if (prepared.files.isEmpty()) return ActOutcome.Failed(prepared.error ?: AppError.Unreachable)
    return try {
      activity.startActivity(Intent.createChooser(shareIntent(activity, prepared.files), null))
      ActOutcome.Done
    } catch (_: ActivityNotFoundException) {
      prepared.release()
      ActOutcome.Done
    }
  }

  private suspend fun download(photo: AssetDetails): ActOutcome {
    val result = core.downloads.start(listOf(photo)).await()
    return result.failed.values.firstOrNull()?.let { ActOutcome.Failed(it) } ?: ActOutcome.Done
  }

  private companion object {
    val HANDLED = setOf(
      ViewerAction.OpenInfo, ViewerAction.Share, ViewerAction.ShareLink, ViewerAction.Download, ViewerAction.OpenInBrowser, ViewerAction.ViewInTimeline,
      ViewerAction.Archive, ViewerAction.Unarchive, ViewerAction.Unstack, ViewerAction.RestoreFromTrash, ViewerAction.Delete, ViewerAction.Troubleshoot,
      ViewerAction.Slideshow,
    )
    val BUTTONS = setOf(ViewerButton.Share, ViewerButton.Delete, ViewerButton.Restore, ViewerButton.Add, ViewerButton.Edit)
  }
}

/** The clip sources of no server, for a viewer without one. */
internal val NoClips = ClipSources.None

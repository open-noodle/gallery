package de.opennoodle.gallery.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.core.content.FileProvider
import de.opennoodle.gallery.app.platform.shareIntent
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.eligibility
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.feature.memories.ExoClips
import de.opennoodle.gallery.feature.memories.ExoRecapMusic
import de.opennoodle.gallery.feature.memories.LocalMemoryStage
import de.opennoodle.gallery.feature.memories.MemoryAction
import de.opennoodle.gallery.feature.memories.MemoryActions
import de.opennoodle.gallery.feature.memories.MemoryListPage
import de.opennoodle.gallery.feature.memories.MemoryStage
import de.opennoodle.gallery.feature.memories.Offer
import de.opennoodle.gallery.feature.memories.RecapPorts
import de.opennoodle.gallery.feature.memories.TimelineVisit
import de.opennoodle.gallery.feature.memories.rememberMemoryStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Memories. Of the session: whoever signs in next has another. */
@Composable
fun rememberMemories(core: AppCore, session: Session, model: MainViewModel, activity: Activity): MemoryStage =
  rememberMemoryStage(core to session) { scope ->
    MemoryStage(
      scope, core.collections.memories, core.memoryPictures, ExoClips(activity.applicationContext, SessionClips(activity.applicationContext, core).memories),
      AppMemoryActions(core, model, activity),
      core.connection.link.map { it?.isAvailable == true }.stateIn(scope, SharingStarted.Eagerly, core.connection.link.value?.isAvailable == true),
      AppRecaps(core, activity), { core.appSettings.state.value.viewer.memoryCollages },
    )
  }

@Composable
fun MemoryDestination(route: Route, core: AppCore, leave: () -> Unit) {
  val stage = LocalMemoryStage.current ?: return
  when (route) {
    Route.Memories -> MemoryListPage(core.collections.memories, stage, leave, search = core.listSearch)
    // It opens over whatever there is, and is no page of its own.
    is Route.Memory -> LaunchedEffect(route) {
      stage.openLink(route.id)
      leave()
    }
    else -> Unit
  }
}

private class AppMemoryActions(private val core: AppCore, private val model: MainViewModel, private val activity: Activity) : MemoryActions {
  private fun context() = ActionContext(
    (core.sessions.state.value as? SessionState.Active)?.session?.account?.userId, core.facts.state.value.capabilities(),
    Policy(readOnly = core.appSettings.state.value.readOnly), isOnline = core.connection.link.value?.isAvailable == true,
  )

  override fun offered(photo: AssetDetails): Map<MemoryAction, Offer> = buildMap {
    val context = context()
    for ((action, rule) in listOf(MemoryAction.Favorite to AssetAction.Favorite, MemoryAction.Share to AssetAction.Share)) {
      when (eligibility(rule, listOf(photo.facts()), Surface.Photos(Surface.Origin.Other), context)) {
        is Eligibility.Enabled -> put(action, Offer.Enabled)
        is Eligibility.Disabled -> put(action, Offer.Offline)
        Eligibility.Hidden -> Unit
      }
    }
    put(MemoryAction.Timeline, Offer.Enabled)
  }

  override suspend fun favorite(photo: AssetDetails, on: Boolean): AppError? {
    val id = photo.ref.remote ?: return AppError.Gone
    val error = core.mutations.start(Mutation.SetFavorite(listOf(id), on)).await().error
    // One that was not synced is only in what the server says.
    if (error == null) core.collections.memories.again()
    return error
  }

  override suspend fun share(photo: AssetDetails): Boolean {
    val prepared = try {
      core.shares.prepare(listOf(photo), ShareQuality.Original).await()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return false
    }
    if (prepared.files.isEmpty()) return false
    return try {
      activity.startActivity(Intent.createChooser(shareIntent(activity, prepared.files), null))
      true
    } catch (_: ActivityNotFoundException) {
      prepared.release()
      false
    }
  }

  override suspend fun toTimeline(photo: AssetDetails): TimelineVisit? {
    val id = photo.ref.remote ?: return null
    val context = context()
    // Somebody else's, reached through a space, is shown there (#1047).
    val space = if (photo.owner == context.viewer || context.policy.readOnly) null else core.collections.spaceOf(id)
    if (space != null && Registry.canOpen(Route.Space(space))) {
      model.navigate { it.push(Route.Space(space)) }
      return TimelineVisit.Elsewhere
    }
    val row = core.timelines.rowOf(id) ?: return null
    model.navigate { it.copy(tab = Tab.Photos, search = null, pages = emptyList()) }
    core.shownInTimeline.tryEmit(row)
    return InGrid(core, row)
  }
}

/** The last pages that were handed to another app. They go with the session. */
internal fun sharedRecaps(cache: File) = cache.resolve("shared/recaps")

private class AppRecaps(private val core: AppCore, private val activity: Activity) : RecapPorts {
  override val recaps get() = core.recaps
  override fun music() = ExoRecapMusic(activity.applicationContext)
  override fun memoryMusic() = ExoRecapMusic(activity.applicationContext, "memory-music", picks = true)

  override suspend fun face(person: RemoteId, side: Int): Bitmap? = try {
    core.images.loader.load(ImageRequest(ImageSubject.Face(person), ImagePurpose.Cell, side)).picture
  } catch (_: ImageError) {
    null
  }

  override suspend fun share(poster: Bitmap, name: String): Boolean {
    val file = sharedRecaps(activity.cacheDir).resolve(name)
    return try {
      withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        file.outputStream().use { poster.compress(Bitmap.CompressFormat.JPEG, 92, it) }
      }
      val uri = FileProvider.getUriForFile(activity, "${BuildConfig.APPLICATION_ID}.files", file)
      val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      // A grant goes with the clip, not with the extra.
      send.clipData = ClipData.newUri(activity.contentResolver, name, uri)
      activity.startActivity(Intent.createChooser(send, null))
      true
    } catch (_: IOException) {
      false
    } catch (_: ActivityNotFoundException) {
      false
    }
  }
}

/** The tile of a photo in the Photos tab's grid, once it was scrolled there. */
private class InGrid(private val core: AppCore, private val row: RowKey) : TimelineVisit {
  override suspend fun tile(): RectF? {
    // The grid draws where it is now before it says where a photo lies.
    repeat(FRAMES) {
      withFrameNanos { }
      core.photoPlaces()?.rectOf(row)?.let { return it }
    }
    return null
  }

  override val corner get() = core.photoPlaces()?.corner ?: 0f

  override fun hide(hidden: Boolean) {
    core.photoPlaces()?.hidden = row.takeIf { hidden }
  }

  private companion object {
    const val FRAMES = 6
  }
}

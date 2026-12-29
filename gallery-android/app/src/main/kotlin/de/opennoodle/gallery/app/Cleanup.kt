package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.rest.search.SearchSpaces

import de.opennoodle.gallery.core.model.Policy

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.decodeThumbHash
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.cleanup.CleanupActions
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.ServerKind
import de.opennoodle.gallery.core.rest.cleanup.SessionKey
import de.opennoodle.gallery.core.rest.cleanup.monthDayOf
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.feature.cleanup.CardClip
import de.opennoodle.gallery.feature.cleanup.CleanupPictures
import de.opennoodle.gallery.feature.cleanup.OverviewActions
import de.opennoodle.gallery.feature.cleanup.OverviewPage
import de.opennoodle.gallery.feature.cleanup.SeriesPage
import de.opennoodle.gallery.feature.cleanup.SessionNav
import de.opennoodle.gallery.feature.cleanup.SessionPage
import de.opennoodle.gallery.feature.cleanup.YearPage
import de.opennoodle.gallery.feature.cleanup.filtersOf
import de.opennoodle.gallery.feature.cleanup.withFilters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64

/** As cleanup's probe decides: declared sync types first, else a fork version above 5.0.0, and wait while there is none. */
internal fun cleanupKind(facts: ServerFacts): ServerKind =
  ServerKind.of(facts.version?.let { Triple(it.major, it.minor, it.patch) }, facts.features?.syncRequestTypes)

/** Today in the phone's zone, as the server keys a date. Read when asked, so that a new day or a trip is picked up. */
internal fun cleanupToday(zone: ZoneId): Int = monthDayOf(LocalDate.now(zone))

/**
 * What a cleanup asks of the rest of the app, through the app's mutations: the trash's undo restores exactly what the server trashed,
 * and a burst is stacked as the selection bar stacks. Neither touches a file of this phone. A commit changed photos behind sync's back,
 * so sync is asked.
 */
class MutationCleanupActions(private val mutations: AssetMutationsPort, private val synced: () -> Unit) : CleanupActions {
  override suspend fun restore(ids: List<RemoteId>): AppError? = mutations.start(Mutation.Restore(ids)).await().error

  override suspend fun stack(ids: List<RemoteId>): AppError? = mutations.start(Mutation.Stack(ids)).await().error

  override fun changed() = synced()
}

/** Pictures of cleanup photos, named by their id alone: they may not have been synced. A few previews are kept for the deck. */
class AppCleanupPictures(
  private val loader: ImageLoader<Bitmap>,
  /** While the locked folder is open, the server hands its photos to whoever asks in this session. */
  private val isLocked: suspend (RemoteId) -> Boolean,
  private val clip: (RemoteId) -> CardClip?,
) : CleanupPictures {
  private val previews = object : LruCache<RemoteId, ImageBitmap>(PREVIEW_BYTES) {
    override fun sizeOf(key: RemoteId, value: ImageBitmap) = value.width * value.height * 4
  }
  private val hashes = LruCache<RemoteId, ImageBitmap>(HASHES)

  private fun subject(photo: CleanupPhoto) = ImageSubject.Photo(AssetRef(RowKey(photo.id.high, photo.id.low), photo.id), version = 0, isVideo = photo.isVideo)

  private suspend fun load(photo: CleanupPhoto, purpose: ImagePurpose, side: Int): ImageBitmap? = try {
    if (isLocked(photo.id)) null else loader.load(ImageRequest(subject(photo), purpose, side)).picture.asImageBitmap()
  } catch (_: ImageError) {
    null
  }

  override suspend fun cell(photo: CleanupPhoto, side: Int) = previews[photo.id] ?: load(photo, ImagePurpose.Cell, side)

  override suspend fun preview(photo: CleanupPhoto, side: Int): ImageBitmap? =
    previews[photo.id] ?: withContext(Dispatchers.Default) { load(photo, ImagePurpose.Preview, side)?.also { it.prepareToDraw(); previews.put(photo.id, it) } }

  override fun hash(photo: CleanupPhoto): ImageBitmap? = hashes[photo.id] ?: photo.let {
    val bytes = it.thumbhash?.let { text -> runCatching { Base64.getDecoder().decode(text) }.getOrNull() } ?: return null
    decodeThumbHash(bytes)?.let(BitmapGraphics::hash)?.asImageBitmap()?.also { hashes.put(photo.id, it) }
  }

  override fun known(photo: CleanupPhoto): ImageBitmap? = previews[photo.id]

  override suspend fun video(photo: CleanupPhoto): CardClip? = if (isLocked(photo.id)) null else clip(photo.id)

  private companion object {
    const val PREVIEW_BYTES = 64 shl 20
    const val HASHES = 256
  }
}


/** The overview, a rewind, a queue, Your year. A photo opens in the viewer once there is one. */
@Composable
fun CleanupDestination(route: Route, core: AppCore, model: MainViewModel, leave: () -> Unit) {
  val hub by core.cleanup.collectAsStateWithLifecycle()
  val settings by core.appSettings.state.collectAsStateWithLifecycle()
  val h = hub ?: return
  val pictures = core.cleanupPictures
  val change: ((de.opennoodle.gallery.core.api.CleanupSettings) -> de.opennoodle.gallery.core.api.CleanupSettings) -> Unit =
    remember(core) { { edit -> core.appSettings.change { it.copy(cleanup = edit(it.cleanup)) } } }
  val openPhoto = { id: RemoteId -> model.navigate { it.push(Route.Asset(id)) } }.takeIf { Registry.canOpen(Route.Asset(RemoteId(0, 0))) }
  // A photo's details: "Show that day".
  // Read-only mode opens no search: the row is not offered.
  val showDay = remember(core, model, settings.readOnly) {
    if (settings.readOnly) null
    else showDayOf(model::navigate) { now, start -> searchLibrary(core, now, Policy(readOnly = core.appSettings.state.value.readOnly), start, SearchSpaces()) }
  }
  val today = { cleanupToday(ZoneId.systemDefault()) }
  val scope = rememberCoroutineScope()
  when (route) {
    Route.Cleanup -> {
      val overview = remember(h) { h.overview(today) }
      OverviewPage(
        overview, h, pictures,
        OverviewActions(
          { md -> model.navigate { it.push(Route.CleanupRewind(md)) } },
          { q -> model.navigate { it.push(Route.CleanupQueue(q.wire)) } },
          { model.navigate { it.push(Route.CleanupYear()) } },
          { core.mutations.start(Mutation.EmptyTrash).await().isSuccess },
        ),
        leave,
      )
    }
    is Route.CleanupRewind -> {
      val session = remember(h, route) { h.session(SessionKey(CleanupQueue.Rewind, route.monthDay), core.cleanupActions, null, {}, on = scope) }
      // "Next day" replaces the session, so back never walks through a chain of days.
      SessionPage(session, h, settings.cleanup, change, pictures, SessionNav(leave, { md -> model.navigate { leaveAndPush(it, route, Route.CleanupRewind(md)) } }, openPhoto, showDay))
    }
    is Route.CleanupQueue -> {
      val queue = CleanupQueue.of(route.queue)?.takeIf { it != CleanupQueue.Rewind }
      if (queue == null) {
        androidx.compose.runtime.LaunchedEffect(route) { leave() }
      } else if (queue.isSeries) {
        val session = remember(h, queue) { h.series(queue, core.cleanupActions, on = scope) }
        SeriesPage(session, h, settings.cleanup, change, pictures, SessionNav(leave, {}, openPhoto, showDay))
      } else {
        val session = remember(h, queue) {
          h.session(SessionKey(queue), core.cleanupActions, core.appSettings.state.value.cleanup.filtersOf(queue), { f -> change { it.withFilters(queue, f) } }, on = scope)
        }
        SessionPage(session, h, settings.cleanup, change, pictures, SessionNav(leave, {}, openPhoto, showDay))
      }
    }
    is Route.CleanupYear -> YearPage(
      h, today(), route.month, pictures, { m -> model.navigate { it.push(Route.CleanupYear(m)) } }, { md -> model.navigate { it.push(Route.CleanupRewind(md)) } }, leave,
    )
    else -> androidx.compose.runtime.LaunchedEffect(route) { leave() }
  }
}

/** [from] goes, [to] takes its place on top. */
internal fun leaveAndPush(navigation: de.opennoodle.gallery.core.model.Navigation, from: Route, to: Route): de.opennoodle.gallery.core.model.Navigation {
  val page = navigation.pages.lastOrNull { it.route == from } ?: return navigation.push(to)
  return navigation.leave(page.id).push(to)
}

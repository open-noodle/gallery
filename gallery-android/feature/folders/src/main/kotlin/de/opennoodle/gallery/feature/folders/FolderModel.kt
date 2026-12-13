package de.opennoodle.gallery.feature.folders

import androidx.compose.runtime.Immutable
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.Folder
import de.opennoodle.gallery.core.api.FolderLists
import de.opennoodle.gallery.core.api.FolderOrder
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.folderTree
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What a page shows of the folders. */
sealed interface FolderContent {
  data object Loading : FolderContent

  /** Nothing was ever read, and it cannot be now. */
  data class Missing(val error: AppError) : FolderContent

  /** The folders are known, and this one is not among them, or no more. */
  data object Gone : FolderContent

  /** [staleSince]: when it was read, where it could not be read since or the server cannot be reached now. */
  data class Shown(val folder: Folder, val staleSince: Long?) : FolderContent
}

/** The photos lying in the folder itself. */
sealed interface FolderPhotos {
  /** It holds none of its own: there is nothing to ask. */
  data object None : FolderPhotos

  data object Loading : FolderPhotos

  data class Missing(val error: AppError) : FolderPhotos

  /** [notHere]: listed by the server and not on this phone yet, so not shown. */
  class Shown(val source: TimelineSource, val snapshot: IndexSnapshot, val notHere: Int, val staleSince: Long?) : FolderPhotos
}

@Immutable
class FolderState(val path: String, val order: FolderOrder, val content: FolderContent = FolderContent.Loading, val photos: FolderPhotos = FolderPhotos.None)

/**
 * One folder of the server and the photos in it (`folder.page.dart`). [path] is the [Folder.path], so a page that comes back after the
 * process ended finds it again. The order is the user's, kept on this phone; Flutter forgets it.
 */
class FolderModel(
  private val scope: CoroutineScope,
  private val lists: FolderLists,
  private val timelines: TimelinePort,
  private val settings: AppSettingsPort,
  isOnline: Flow<Boolean>,
  synced: Flow<Long?>,
  val path: String,
  worker: CoroutineDispatcher = Dispatchers.Default,
) {
  private val order: Flow<FolderOrder> = settings.state.map { it.folderOrder }.distinctUntilChanged()
  private val online: Flow<Boolean> = isOnline.distinctUntilChanged()

  /** The tree is made again only when the paths or the order change, off the main thread: there may be many thousands. */
  private val content: Flow<FolderContent> = combine(lists.paths.state, order, ::Pair).distinctUntilChanged().conflate()
    .map { (said, order) -> said.value?.let { paths -> Read(folderTree(paths, order).find(path), said.readAt, said.error) } ?: Read(said) }.flowOn(worker)
    .combine(online) { read, isOnline ->
      val error = read.error
      when {
        read.isListed -> read.folder?.let { FolderContent.Shown(it, read.readAt.takeIf { error != null || !isOnline }) } ?: FolderContent.Gone
        error != null && !read.isRefreshing -> FolderContent.Missing(error)
        else -> FolderContent.Loading
      }
    }

  @OptIn(ExperimentalCoroutinesApi::class)
  private val photos: Flow<FolderPhotos> = content.map { (it as? FolderContent.Shown)?.folder?.takeIf(Folder::hasPhotos)?.serverPath }.distinctUntilChanged()
    .flatMapLatest { asked -> if (asked == null) flowOf(FolderPhotos.None) else photosOf(lists.photos(asked)) }

  /**
   * The photos of [list] in the order. Another order or list is read while the photos shown stay, and their source is closed only once the
   * next one is ready, so the grid is not taken away in between.
   */
  private fun photosOf(list: ServerList<List<RemoteId>>): Flow<FolderPhotos> = channelFlow {
    var kept: TimelineSource? = null
    try {
      combine(list.state.map { it.value }.distinctUntilChanged(), order, ::Pair).distinctUntilChanged().collectLatest { (ids, order) ->
        if (ids == null) {
          kept?.close()
          kept = null
          list.state.collect { said -> send(said.error?.takeIf { !said.isRefreshing }?.let(FolderPhotos::Missing) ?: FolderPhotos.Loading) }
          return@collectLatest
        }
        val source = timelines.open(TimelineScope.RemoteAssets(ids, oldestFirst = order == FolderOrder.Ascending))
        if (source == null) {
          send(FolderPhotos.Missing(AppError.Unsupported))
          return@collectLatest
        }
        try {
          combine(source.state, list.state, online, ::Triple).collect { (shown, said, isOnline) ->
            when (shown) {
              // What is shown stays until this is there.
              TimelineState.Loading -> if (kept == null || kept === source) send(FolderPhotos.Loading)
              is TimelineState.Failed -> send(FolderPhotos.Missing(AppError.Bug(shown.cause)))
              is TimelineState.Ready -> {
                if (kept !== source) kept?.close()
                kept = source
                send(FolderPhotos.Shown(source, shown.snapshot, (ids.size - shown.snapshot.size).coerceAtLeast(0), said.readAt.takeIf { said.error != null || !isOnline }))
              }
            }
          }
        } finally {
          if (kept !== source) source.close()
        }
      }
    } finally {
      kept?.close()
    }
  }

  val state: StateFlow<FolderState> = combine(content, photos, order) { content, photos, order -> FolderState(path, order, content, photos) }
    .stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), FolderState(path, settings.state.value.folderOrder))

  init {
    // folder_provider_test.dart: what sync brought may have moved photos into or out of folders.
    scope.launch { synced.distinctUntilChanged().drop(1).collect { lists.again() } }
  }

  fun toggleOrder() = settings.change { it.copy(folderOrder = if (it.folderOrder == FolderOrder.Ascending) FolderOrder.Descending else FolderOrder.Ascending) }

  /** The user asks. */
  fun retry() {
    scope.launch { lists.paths.refresh() }
    val folder = (state.value.content as? FolderContent.Shown)?.folder?.takeIf(Folder::hasPhotos) ?: return
    scope.launch { lists.photos(folder.serverPath).refresh() }
  }

  /** The folder and how the paths were read, before it is known whether the server can be reached. */
  private class Read(val folder: Folder?, val readAt: Long?, val error: AppError?, val isListed: Boolean = true, val isRefreshing: Boolean = false) {
    constructor(said: ServerListState<*>) : this(null, null, said.error, isListed = false, isRefreshing = said.isRefreshing)
  }

  private companion object {
    /** Through a turn of the window, and a viewer opened over it. */
    const val KEPT_MS = 5_000L
  }
}

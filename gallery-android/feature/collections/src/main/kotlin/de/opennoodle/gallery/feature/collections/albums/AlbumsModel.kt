package de.opennoodle.gallery.feature.collections.albums

import androidx.compose.runtime.Immutable
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumFilter
import de.opennoodle.gallery.core.api.AlbumListSettings
import de.opennoodle.gallery.core.api.AlbumOperation
import de.opennoodle.gallery.core.api.AlbumSortMode
import de.opennoodle.gallery.core.api.AlbumTags
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.albumAccess
import de.opennoodle.gallery.core.api.filterAlbums
import de.opennoodle.gallery.core.api.sortAlbums
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.searchAlbums
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.collections.CardDensity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

/** The viewer's tags on albums; null while they have tags turned off, and where the server knows none. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun CollectionsPort.albumTags(context: Flow<CollectionContext>): Flow<AlbumTags?> = context.map { it.hasTags }.distinctUntilChanged()
  .flatMapLatest { on -> if (on) lists.albumTags.state.map { it.value }.distinctUntilChanged().map { all -> all?.let(::AlbumTags) } else flowOf(null) }
  .onStart { emit(null) }

@Immutable
class AlbumsState(
  /** Null while nothing is read. */
  val albums: List<Album>? = null,
  val list: AlbumListSettings = AlbumListSettings(),
  val context: CollectionContext = CollectionContext(null),
  /** The first sync has not finished: no album may only mean none has arrived. */
  val isFirstSync: Boolean = false,
  /** How big the cards are, as last pinched or chosen. */
  val density: CardDensity = CardDensity.Medium,
  /** Null where none are shown: turned off, or unknown to the server. */
  val tags: AlbumTags? = null,
  /** The tag the list is narrowed to, see [tagChoices]. */
  private val chosen: RemoteId? = null,
) {
  /** The tags there are albums for. */
  val tagChoices: List<Tag> = tags?.choices(albums.orEmpty().mapTo(HashSet()) { it.id }).orEmpty()

  /** Null when none is chosen: one that is on no album any more narrows nothing. */
  val tag: RemoteId? = chosen?.takeIf { one -> tagChoices.any { it.id == one } }

  /**
   * Whose [filter] says, in the list's sort, then what the list's search keeps of them: matching never re-sorts,
   * and the filter row and the tag apply before it.
   */
  fun shown(query: ListQuery, filter: AlbumFilter): List<Album> {
    val tagged = if (tag == null) albums.orEmpty() else albums.orEmpty().filter { tags?.finds(tag, it.id) == true }
    return searchAlbums(sortAlbums(filterAlbums(tagged, "", filter, context.viewer), list.sort, list.reverse), query, tags)
  }

  fun access(operation: AlbumOperation, album: Album): CollectionAccess = albumAccess(operation, album.role, context)

  /** Making one needs the server, and a viewer of somebody else's phone may not. */
  val create: CollectionAccess
    get() = when {
      context.policy.readOnly || context.viewer == null -> CollectionAccess.Hidden
      !context.isOnline -> CollectionAccess.Disabled(de.opennoodle.gallery.core.api.DisabledReason.Offline)
      else -> CollectionAccess.Allowed
    }

  val hasSpaces: Boolean get() = Capability.SharedSpaces in context.capabilities
}

/** Tapping the sort that is chosen turns it round; another one starts the right way round (`album_selector.widget.dart`). */
fun AlbumListSettings.choose(mode: AlbumSortMode): AlbumListSettings = if (mode == sort) copy(reverse = !reverse) else copy(sort = mode, reverse = false)

/** The Albums tab: what was synced, and the user's way of looking at it. */
class AlbumsModel(
  scope: CoroutineScope,
  private val collections: CollectionsPort,
  private val settings: AppSettingsPort,
  context: Flow<CollectionContext>,
  status: Flow<SyncStatus>,
  private val sync: suspend () -> Unit,
) {
  /** Kept while an album is open, and shown when its page leads here. */
  private val chosen = MutableStateFlow<RemoteId?>(null)

  /** Rises when the list is to begin anew: all albums, nothing typed, but for the tag. */
  val shows: StateFlow<Int> get() = showing
  private val showing = MutableStateFlow(0)

  /** Narrows the list to [tag]; null is every album again. */
  fun choose(tag: RemoteId?) {
    chosen.value = tag
  }

  /** A tag was tapped on an album's page: the list, narrowed to nothing but it. */
  fun show(tag: RemoteId) {
    chosen.value = tag
    showing.value++
  }

  val state: StateFlow<AlbumsState> = combine(
    collections.albums.map<List<Album>, List<Album>?> { it }.onStart { emit(null) },
    settings.state.map { it.albums to it.cards.albums }.distinctUntilChanged(),
    context,
    status.map { it.completedAt == null && (it.isRunning || it.error == null) }.distinctUntilChanged(),
    combine(collections.albumTags(context), chosen, ::Pair),
  ) { albums, (list, density), context, first, (tags, tag) -> AlbumsState(albums, list, context, first, density, tags, tag) }
    .stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), AlbumsState())

  /** The album as the list has it now, for its page to open on. */
  /** The list kept since the last look may be another viewer's. */
  fun known(album: RemoteId, viewer: RemoteId?): Album? = state.value.takeIf { viewer != null && it.context.viewer == viewer }?.albums?.firstOrNull { it.id == album }

  fun sort(mode: AlbumSortMode) = settings.change { it.copy(albums = it.albums.choose(mode)) }

  /** Pinched, or chosen in the sort sheet. */
  fun density(to: CardDensity) = settings.change { it.copy(cards = it.cards.copy(albums = to)) }

  fun toggleView() = settings.change { it.copy(albums = it.albums.copy(grid = !it.albums.grid)) }

  /** Pulled down: what the server has now. */
  suspend fun refresh() = sync()

  fun create(name: String, description: String): Deferred<CollectionResult> =
    collections.start(CollectionChange.CreateAlbum(name.trim(), description.trim()))

  fun delete(album: RemoteId): Deferred<CollectionResult> = collections.start(CollectionChange.DeleteAlbum(album))

  private companion object {
    const val KEPT_MS = 5_000L
  }
}

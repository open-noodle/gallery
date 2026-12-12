package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.runtime.Immutable
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.sortSpaces
import de.opennoodle.gallery.core.api.spaceCardActions
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.SpaceFilter
import de.opennoodle.gallery.core.rest.search.searchSpaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

@Immutable
class SpacesState(
  /** Null while nothing is read. What was synced, with what the server has said of each since (`CollectionsPort.spaces`). */
  val spaces: List<Space>? = null,
  val sort: SpaceSortMode = SpaceSortMode.RecentActivity,
  val reverse: Boolean = false,
  val context: CollectionContext = CollectionContext(null),
  val isFirstSync: Boolean = false,
  /** Why the server's part could not be read, when it could not. */
  val serverError: AppError? = null,
  /** How big the cards are, as last pinched or chosen. */
  val density: CardDensity = CardDensity.Large,
) {
  /** In the list's sort, then what the list's search keeps (search spec 4.7): matching never re-sorts. */
  fun shown(query: ListQuery = ListQuery(), filter: SpaceFilter = SpaceFilter.All): List<Space> =
    searchSpaces(sortSpaces(spaces.orEmpty(), "", sort, reverse), query, filter)

  /** A viewer gets no menu on a card: it would be empty (`spaces.page.dart`). */
  fun cardActions(space: Space): List<SpaceOperation> = spaceCardActions(space.role, context)

  val create: CollectionAccess
    get() = when {
      context.policy.readOnly || context.viewer == null || Capability.SharedSpaces !in context.capabilities -> CollectionAccess.Hidden
      !context.isOnline -> CollectionAccess.Disabled(DisabledReason.Offline)
      else -> CollectionAccess.Allowed
    }

  val isStale: Boolean get() = serverError != null || !context.isOnline
}

/** The Spaces tab. Server lists are not reactive: a tap on the tab reads them again (`gallery_bottom_nav.widget.dart`). */
class SpacesModel(
  scope: CoroutineScope,
  private val collections: CollectionsPort,
  private val settings: AppSettingsPort,
  context: Flow<CollectionContext>,
  status: Flow<SyncStatus>,
  private val sync: suspend () -> Unit,
) {
  val state: StateFlow<SpacesState> = combine(
    collections.spaces.map<List<Space>, List<Space>?> { it }.onStart { emit(null) },
    collections.lists.spaces.state,
    settings.state.map { Triple(it.spaceSort, it.spaceSortReverse, it.cards.spaces) }.distinctUntilChanged(),
    context,
    status.map { it.completedAt == null && (it.isRunning || it.error == null) }.distinctUntilChanged(),
  ) { synced, server, (sort, reverse, density), context, first ->
    SpacesState(synced, sort, reverse, context, first, server.error, density)
  }.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), SpacesState())

  /** The one that is chosen turns round; another starts the right way round. */
  /** The space as the list has it now, for its page to open on. The list kept since the last look may be another viewer's. */
  fun known(space: RemoteId, viewer: RemoteId?): Space? = state.value.takeIf { viewer != null && it.context.viewer == viewer }?.spaces?.firstOrNull { it.id == space }

  fun sort(mode: SpaceSortMode) = settings.change {
    if (it.spaceSort == mode) it.copy(spaceSortReverse = !it.spaceSortReverse) else it.copy(spaceSort = mode, spaceSortReverse = false)
  }

  /** Pinched, or chosen in the sort sheet. */
  fun density(to: CardDensity) = settings.change { it.copy(cards = it.cards.copy(spaces = to)) }

  /** Tab tapped, page pulled down. */
  suspend fun refresh() {
    collections.lists.spaces.refresh()
    sync()
  }

  fun create(name: String, description: String): Deferred<CollectionResult> =
    collections.start(CollectionChange.CreateSpace(name.trim(), description.trim().ifEmpty { null }))

  fun edit(space: RemoteId, name: String, description: String, color: String?): Deferred<CollectionResult> =
    collections.start(CollectionChange.EditSpace(space, name.trim(), description.trim(), color))

  fun delete(space: RemoteId): Deferred<CollectionResult> = collections.start(CollectionChange.DeleteSpace(space))

  private companion object {
    const val KEPT_MS = 5_000L
  }
}

package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.api.TagLists
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.tags.TagList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/** What Collections and the Tags page show. */
class TagsState(val phase: Phase, val tags: TagList = NONE, private val covers: Map<RemoteId, AssetDetails> = emptyMap()) {
  enum class Phase { Loading, Ready, Failed }

  /** On this phone, or null. */
  fun cover(tag: TagEntry): AssetDetails? = tag.cover?.let(covers::get)

  /** Where a tag leads: to the tags under it, or to its photos. */
  fun route(tag: TagEntry): Route = if (tags.level(tag.value).isEmpty()) Route.Tag(tag.value, tag.ids) else Route.Tags(tag.value)

  private companion object {
    val NONE = TagList(emptyList())
  }
}

/** The viewer's tags, while somebody looks: the last list at once, then what the server says now. None while tags are off ([isOn]). */
@OptIn(ExperimentalCoroutinesApi::class)
class TagsModel(
  private val scope: CoroutineScope, private val lists: TagLists, private val timelines: TimelinePort, isOn: Flow<Boolean>, worker: CoroutineDispatcher = Dispatchers.Default,
) {
  /** Those shown last, until the ones of a new list are read. */
  @Volatile private var covers: Map<RemoteId, AssetDetails> = emptyMap()

  /** Made again only when the list changes, off the main thread: there may be many hundreds. The covers come after the names. */
  private val known: Flow<Pair<TagList, Map<RemoteId, AssetDetails>>?> = lists.all.state.map { it.value }.distinctUntilChanged()
    .transformLatest { said ->
      val list = said?.let(::TagList) ?: return@transformLatest emit(null)
      emit(list to covers)
      covers = coversOf(said)
      emit(list to covers)
    }.flowOn(worker)

  val state: StateFlow<TagsState> = isOn.distinctUntilChanged().flatMapLatest { on ->
    if (!on) return@flatMapLatest flowOf(TagsState(TagsState.Phase.Ready))
    combine(known, lists.all.state.map { it.isMissing }.distinctUntilChanged()) { known, isMissing ->
      when {
        known != null -> TagsState(TagsState.Phase.Ready, known.first, known.second)
        isMissing -> TagsState(TagsState.Phase.Failed)
        else -> TagsState(TagsState.Phase.Loading)
      }
    }
  }.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), TagsState(TagsState.Phase.Loading))

  /** The user asks. */
  fun retry() {
    scope.launch { lists.all.refresh() }
  }

  private suspend fun coversOf(tags: List<TagEntry>): Map<RemoteId, AssetDetails> {
    val ids = tags.mapNotNull { it.cover }.distinct()
    if (ids.isEmpty()) return emptyMap()
    return timelines.open(TimelineScope.RemoteAssets(ids))?.use { source ->
      val shown = (source.state.first { it != TimelineState.Loading } as? TimelineState.Ready)?.snapshot ?: return@use null
      (0 until shown.size).map(shown::key).chunked(READ_AT_ONCE).flatMap { source.details(it) }.mapNotNull { photo -> photo.ref.remote?.let { it to photo } }.toMap()
    }.orEmpty()
  }

  private companion object {
    const val KEPT_MS = 5_000L
    const val READ_AT_ONCE = 500
  }
}

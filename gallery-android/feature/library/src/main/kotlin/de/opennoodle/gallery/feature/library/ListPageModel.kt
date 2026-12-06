package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.PageTimeline
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.api.SavedSelection
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.model.AccountKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

/** What a list's page shows. */
sealed interface ListContent {
  data object Loading : ListContent

  data class Photos(val snapshot: IndexSnapshot) : ListContent

  data object Empty : ListContent

  /** The index cannot be read. */
  data object Failed : ListContent
}

/**
 * The photos of one list of Library, from the database: all of it is there without the server (4.12). Opens its timeline while
 * the page is there and closes it with [close].
 */
class ListPageModel(
  private val timelines: TimelinePort,
  val scope: TimelineScope,
  /** Where a selection does its work; none, and nothing can be selected. */
  work: CoroutineScope? = null,
  account: AccountKey? = null,
  files: SelectionFiles? = null,
  /** What was selected before the process ended. */
  restored: SavedSelection? = null,
) : AutoCloseable {
  private val own: TimelineSource? = timelines.open(scope)

  /** The grid draws the list's photos, or a search of them in their place (slice 21b). */
  private val page: PageTimeline? = own?.let { o -> work?.let { PageTimeline(o, it) } }
  private val source: TimelineSource? = page ?: own
  private val opened = MutableStateFlow(source)

  /** Shows [other], a search of this list, in place of its photos; null shows them again. Its opener closes it. */
  fun show(other: TimelineSource?) {
    page?.show(other)
  }

  /** What is selected of these photos. Null where nothing can be. */
  val selection: Selection? = if (work == null || own == null) null else Selection(work, own, account, files, restored = restored?.takeIf { it.scope == scope })

  /** Null source: nothing shows this list in this build, which is empty. */
  val state: StateFlow<TimelineState> = source?.state ?: MutableStateFlow(TimelineState.Ready(noPhotos)).asStateFlow()

  suspend fun details(rows: List<RowKey>): List<AssetDetails> = source?.details(rows).orEmpty()

  fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = flow { emitAll(opened.filterNotNull().first().marks(rows)) }

  fun retry() {
    source?.refresh()
  }

  override fun close() {
    source?.close()
    opened.value = null
  }

  companion object {
    fun content(state: TimelineState): ListContent = when (state) {
      TimelineState.Loading -> ListContent.Loading
      is TimelineState.Failed -> ListContent.Failed
      is TimelineState.Ready -> if (state.snapshot.size == 0) ListContent.Empty else ListContent.Photos(state.snapshot)
    }
  }
}

/** Empty the trash, or bring all of it back: the server does it, and nothing is kept for later (D13). */
class TrashActions(private val mutations: AssetMutationsPort) {
  suspend fun empty(): MutationResult = mutations.start(Mutation.EmptyTrash).await()

  suspend fun restoreAll(): MutationResult = mutations.start(Mutation.RestoreTrash).await()
}


internal val noPhotos = IndexSnapshot(0, 0, null, LongArray(0), IntArray(0), IntArray(0), IntArray(0), IntArray(0))

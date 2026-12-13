package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Inspected
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.SnapshotDiff
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.LinkedPhoto
import de.opennoodle.gallery.core.api.TimelineProvider
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.plus
import java.time.ZoneId
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Every timeline of the database, and through [providers], by the kind of a [TimelineScope.Other], what is elsewhere. Two screens
 * of one scope share what is read. Locked photos are there while [lockedFolder] is true, and gone at once when it is not: no screen
 * has to see to that. After a 401 the account's choices still say which photos of the phone show.
 */
class DatabaseTimelines internal constructor(
  private val scope: CoroutineScope,
  private val db: CoreDatabase,
  session: Flow<SessionState>,
  private val zone: StateFlow<ZoneId>,
  private val providers: Map<String, TimelineProvider>,
  private val onFailure: (Throwable) -> Unit,
  private val pace: Pace,
  private val lockedFolder: StateFlow<Boolean> = CLOSED,
) : TimelinePort {
  constructor(
    scope: CoroutineScope,
    db: CoreDatabase,
    session: Flow<SessionState>,
    zone: StateFlow<ZoneId>,
    providers: Map<String, TimelineProvider> = emptyMap(),
    onFailure: (Throwable) -> Unit = {},
    lockedFolder: StateFlow<Boolean> = CLOSED,
  ) : this(scope, db, session, zone, providers, onFailure, Pace(), lockedFolder)

  private val account: Flow<AccountKey?> = session.map { it.account }.distinctUntilChanged()
  private val opened = HashMap<TimelineScope, Source>()

  override fun open(scope: TimelineScope): TimelineSource? {
    if (scope is TimelineScope.Other) return providers[scope.kind]?.open(scope)
    return synchronized(opened) { Handle(opened.getOrPut(scope) { Source(scope) }.also { it.users++ }) }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  override val hasTimelineSpace: Flow<Boolean> = account.flatMapLatest { now ->
    if (now == null) flowOf(false) else db.observe(TIMELINE_SPACE) { single(TIMELINE_SPACE, now.userId) { it.boolean(0) } ?: false }
  }.distinctUntilChanged()

  override suspend fun rowOf(asset: RemoteId): RowKey? = db.read {
    single("SELECT row_key FROM remote_asset WHERE id = ?1 AND visibility <> 'locked'", asset) { RowKey(0, it.long(0)) }
  }

  /** What [TimelineScope.RemoteAssets] shows, or what [TimelineScope.Trash] does. */
  override suspend fun linked(asset: RemoteId): LinkedPhoto = account.first()?.let { viewer ->
    db.read {
      single("SELECT row_key, deleted_at IS NOT NULL FROM remote_asset WHERE id = ?1 AND visibility IN ('timeline', 'archive') AND (deleted_at IS NULL OR owner_id = ?2)", asset, viewer.userId) {
        if (it.boolean(1)) LinkedPhoto.Trashed(RowKey(0, it.long(0))) else LinkedPhoto.Shown(RowKey(0, it.long(0)))
      }
    }
  } ?: LinkedPhoto.NotHere

  override suspend fun inspect(row: RowKey): Inspected? = db.read { inspect(row.low) }

  private inner class Handle(private val source: Source) : TimelineSource by source {
    private var isOpen = true

    override fun close() {
      synchronized(opened) {
        if (!isOpen) return
        isOpen = false
        if (--source.users > 0) return
        opened.remove(source.scope)
      }
      source.close()
    }
  }

  private inner class Source(override val scope: TimelineScope) : TimelineSource {
    /** Guarded by [opened]. */
    var users = 0
    private val job = SupervisorJob(this@DatabaseTimelines.scope.coroutineContext[Job])
    private var basis: Basis? = null

    @Volatile private var feed: IndexFeed? = null

    /** Whose rows the snapshots hold. */
    @Volatile private var shownTo: AccountKey? = null

    private val bases = when (scope) {
      TimelineScope.RecentlyAdded, TimelineScope.Trash -> combine(account, zone, ::Basis)
      TimelineScope.Locked -> combine(account, lockedFolder) { account, isOpen -> Basis(account.takeIf { isOpen }, null) }
      else -> account.map { Basis(it, null) }
    }

    override val capabilities = buildSet {
      add(TimelineCapability.Days)
      if (scope is TimelineScope.Main || scope is TimelineScope.DeviceAlbum) add(TimelineCapability.DevicePhotos)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override val state: StateFlow<TimelineState> = bases.distinctUntilChanged().transformLatest { now ->
      // Somebody else's photos are not shown a moment longer.
      if (basis?.account != now.account) emit(TimelineState.Loading)
      val current = feed.takeIf { basis == now } ?: indexQuery(scope, now.account, now.zone ?: zone.value)?.let { IndexFeed(db, it, pace) }
      basis = now
      shownTo = now.account
      feed = current
      if (current != null) emitAll(read(current))
    }.stateIn(
      this@DatabaseTimelines.scope + job,
      // What was shown is kept for a screen that comes back, and nothing of the locked folder is.
      if (scope == TimelineScope.Locked) SharingStarted.Eagerly else SharingStarted.WhileSubscribed(KEPT_OPEN.inWholeMilliseconds),
      TimelineState.Loading,
    )

    override fun close() = job.cancel()

    private fun read(feed: IndexFeed): Flow<TimelineState> = flow {
      while (true) {
        try {
          emitAll(feed.snapshots.map { TimelineState.Ready(it) })
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          onFailure(e)
          emit(TimelineState.Failed(e))
          delay(RETRY)
        }
      }
    }

    override val changes: Flow<RowChange> = flow {
      var before: TimelineState.Ready? = null
      state.filterIsInstance<TimelineState.Ready>().collect { now ->
        val earlier = before?.snapshot
        before = now
        if (earlier == null) return@collect
        val diff = SnapshotDiff.between(earlier, now.snapshot)
        for (rows in diff.merged.map(now.snapshot::key).chunked(BATCH)) details(rows).forEach { emit(RowChange.Merged(it.ref)) }
        for (pairs in diff.continued.entries.chunked(BATCH)) {
          val refs = details(pairs.map { it.value }).associate { it.ref.row to it.ref }
          for ((from, to) in pairs) refs[to]?.let { emit(RowChange.Continued(from, it)) }
        }
        for (position in diff.removed) earlier.key(position).let { if (it !in diff.continued) emit(RowChange.Gone(it)) }
      }
    }

    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> {
      if (scope == TimelineScope.Locked) {
        val found = db.read { shownTo?.let { lockedDetails(rows, it) } }.orEmpty()
        return if (lockedFolder.value) found else emptyList()
      }
      return db.read { assetDetails(rows, shownTo, deviceFirst = scope is TimelineScope.DeviceAlbum) }
    }

    override suspend fun stack(stack: RemoteId): List<AssetDetails> = db.read {
      assetDetails(query(STACK, stack) { RowKey(0, it.long(0)) }, shownTo)
    }

    // A sync writes often, and a badge can wait.
    override fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = db.observe(MARKS) { tileMarks(rows, shownTo) }.conflate().transform {
      emit(it)
      delay(MARKS_PACE)
    }

    override fun refresh() {
      feed?.refresh()
    }
  }

  private data class Basis(val account: AccountKey?, val zone: ZoneId?)

  private companion object {
    /** A screen that turns, or is left for a moment, finds its index as it was. */
    val KEPT_OPEN = 5.seconds
    val RETRY = 5.seconds
    val MARKS_PACE = 500.milliseconds
    const val BATCH = 500
    const val STACK = "SELECT a.row_key FROM remote_asset a LEFT JOIN stack s ON s.id = a.stack_id " +
      "WHERE a.stack_id = ?1 AND a.visibility <> 'locked' AND a.deleted_at IS NULL " +
      "ORDER BY a.id IS s.primary_asset_id DESC, a.created_at, a.row_key"
    val CLOSED = MutableStateFlow(false)
    const val TIMELINE_SPACE = "SELECT EXISTS (SELECT 1 FROM shared_space_member WHERE user_id = ?1 AND show_in_timeline = 1)"

    val SessionState.account: AccountKey?
      get() = when (this) {
        is SessionState.Active -> session.account
        is SessionState.Expired -> account
        SessionState.SignedOut -> null
      }
  }
}

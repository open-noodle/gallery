package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Inspected
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.SnapshotDiff
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.plus
import java.time.ZoneId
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

  override suspend fun rowOf(asset: RemoteId): RowKey? = db.read {
    single("SELECT row_key FROM remote_asset WHERE id = ?1 AND visibility <> 'locked'", asset) { RowKey(0, it.long(0)) }
  }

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
      TimelineScope.RecentlyAdded -> combine(account, zone, ::Basis)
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

    override fun refresh() {
      feed?.refresh()
    }
  }

  private data class Basis(val account: AccountKey?, val zone: ZoneId?)

  private companion object {
    /** A screen that turns, or is left for a moment, finds its index as it was. */
    val KEPT_OPEN = 5.seconds
    val RETRY = 5.seconds
    const val BATCH = 500
    val CLOSED = MutableStateFlow(false)

    val SessionState.account: AccountKey?
      get() = when (this) {
        is SessionState.Active -> session.account
        is SessionState.Expired -> account
        SessionState.SignedOut -> null
      }
  }
}

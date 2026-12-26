package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.KnownPhotos
import de.opennoodle.gallery.core.api.LaneSource
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryLists
import de.opennoodle.gallery.core.api.MemoryPage
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerMemory
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.api.laneOf
import de.opennoodle.gallery.core.api.midnight
import de.opennoodle.gallery.core.api.newRecapFirst
import de.opennoodle.gallery.core.db.DatabaseCollections
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

/** Memories: the server's lists, with what was synced where [laneOf] says so. Photos are as they are known here, where they are. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveMemories internal constructor(
  scope: CoroutineScope,
  private val account: Flow<AccountKey?>,
  private val read: DatabaseCollections,
  private val lists: MemoryLists,
  private val registry: ServerLists,
  sync: SyncStatusPort,
  private val clock: () -> Clock = Clock::systemDefaultZone,
  private val rest: suspend (Duration) -> Unit = { delay(it.toMillis()) },
) : Memories {
  /** The day, until a few seconds after it ended: the server's clock may be behind. */
  private val day: Flow<LocalDate> = flow {
    var told: LocalDate? = null
    while (true) {
      val now = clock().instant().atZone(clock().zone)
      val today = now.toLocalDate()
      if (told != null && told != today) registry.invalidate(MemoryLists.TOPIC)
      if (told != today) emit(today)
      told = today
      val wait = Duration.between(now, today.plusDays(1).atStartOfDay(now.zone)) + AFTER_MIDNIGHT
      // Not in one piece: a clock that is set, another zone, and a sleep of the phone's are not told.
      rest(wait.coerceIn(Duration.ofMillis(1), LOOK_AGAIN))
    }
  }

  override val isOn: Flow<Boolean> = sync.preferences.map { (it ?: UserPreferences()).memories }.distinctUntilChanged()

  private class Shown(val account: AccountKey?, val memories: List<Memory>?)

  /** Read once for all who look. Kept for whoever looks again, so that a lane which is there does not go and come back. */
  private val shown: StateFlow<Shown> = combine(account, isOn, ::Pair).distinctUntilChanged().flatMapLatest { (account, isOn) ->
    if (account == null || !isOn) flowOf(Shown(account, emptyList())) else lane(account).map { Shown(account, it) }
  }.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), Shown(null, null))

  /** Never what another account saw. */
  override val lane: Flow<List<Memory>?> = combine(shown, account) { shown, account -> shown.memories.takeIf { shown.account == account } }
    .distinctUntilChanged { a, b -> a === b }

  init {
    scope.launch {
      var seen = read.memoriesChangedSince(null).first
      sync.status.map { it.completedAt }.distinctUntilChanged().drop(1).collect {
        val (now, changed) = read.memoriesChangedSince(seen)
        seen = now
        if (changed) again()
      }
    }
  }

  private fun lane(account: AccountKey): Flow<List<Memory>?> = day.flatMapLatest { today ->
    combine(
      registry.stateOf(lists.lane, account).map { it.value to (it.error != null && !it.isRefreshing) }.distinctUntilChanged(), read.lane(account, midnight(today)),
    ) { (said, hasFailed), synced -> laneOf(said, hasFailed, today, synced) }
      // Photos change all the time while a sync runs; which memories there are does not.
      .distinctUntilChanged(::isSame)
      .flatMapLatest { source -> if (source == null) flowOf(null) else read.memoryPhotos(account, source.photos).map { source.memories(it).newRecapFirst(today) } }
      .distinctUntilChanged { a, b -> a === b || a != null && b != null && areSame(a, b) }
  }

  private fun isSame(one: LaneSource?, other: LaneSource?) = one === other || one != null && other != null && one.said == other.said &&
    one.synced.map { it.id } == other.synced.map { it.id } && one.photos == other.photos &&
    one.synced.map { listOf(it.facts, it.isSaved, it.showAt, it.isSeen) } == other.synced.map { listOf(it.facts, it.isSaved, it.showAt, it.isSeen) }

  private fun areSame(one: List<Memory>, other: List<Memory>) = one.size == other.size && one.indices.all { one[it].isSame(other[it]) }

  override fun all(saved: Boolean): Flow<MemoryPage> = combine(account, isOn, ::Pair).distinctUntilChanged().flatMapLatest { (account, isOn) ->
    if (account == null || !isOn) flowOf(MemoryPage(emptyList())) else registry.stateOf(lists.all(saved), account).flatMapLatest { said ->
      val value = said.value
      when {
        value != null -> read.memoryPhotos(account, value.memories.flatMap { one -> one.photos.map { it.id } }).map { known ->
          MemoryPage(value.memories.mapNotNull(known::memory), isLocal = false, said.isRefreshing, said.error, said.hasMore)
        }
        said.error != null && !said.isRefreshing -> day.flatMapLatest { today -> read.memories(account, midnight(today), saved).map { today to it } }.flatMapLatest { (today, synced) ->
          read.memoryPhotos(account, synced.flatMap { it.photos }).map { known ->
            MemoryPage(synced.mapNotNull(known::memory).newRecapFirst(today), isLocal = true, error = said.error)
          }
        }
        else -> flowOf(MemoryPage(isRefreshing = said.isRefreshing))
      }
    }
  }

  override suspend fun loadMore(saved: Boolean): AppError? = lists.all(saved).loadMore()

  override suspend fun refresh(saved: Boolean): AppError? = lists.all(saved).refresh()

  override suspend fun one(id: RemoteId): Memory? {
    val account = account.first() ?: return null
    val memory = read.memory(account, id) ?: return null
    return read.memoryPhotosNow(account, memory.photos).memory(memory)
  }

  override suspend fun those(ids: List<RemoteId>): List<Memory> {
    val account = account.first() ?: return emptyList()
    if (!isOn.first()) return emptyList()
    val said = if (!registry.isOf(account)) emptyMap() else
      (lists.lane.state.value.value?.memories.orEmpty() + listOf(true, false).flatMap { lists.all(it).state.value.value?.memories.orEmpty() }).associateBy { it.id }
    return ids.mapNotNull { id -> said[id]?.let { known(account, it) } ?: one(id) }
  }

  private suspend fun known(account: AccountKey, memory: ServerMemory): Memory? {
    val known: KnownPhotos = read.memoryPhotosNow(account, memory.photos.map { it.id })
    return known.memory(memory)
  }

  override suspend fun markSeen(id: RemoteId) {
    if (lists.change(id, seenAt = clock().instant()) == null) again()
  }

  override suspend fun setSaved(id: RemoteId, on: Boolean): AppError? = lists.change(id, isSaved = on).also { if (it == null) again() }

  override fun again() = registry.invalidate(MemoryLists.TOPIC)

  private companion object {
    const val KEPT_MS = 5_000L
    val AFTER_MIDNIGHT: Duration = Duration.ofSeconds(5)
    val LOOK_AGAIN: Duration = Duration.ofMinutes(1)
  }
}

package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceIndexStore
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.DeviceSignals
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.HashCounts
import de.opennoodle.gallery.core.api.HashJob
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaSource
import de.opennoodle.gallery.core.api.RowQuery
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps the index and the checksums true: looks when the app comes to the front, when it returns from a dialog, and while it is
 * in front whenever the store says something changed. Nothing is asked on a timer.
 *
 * A scan needs neither a server nor an account. Hashing needs an account, because the account says which albums show.
 */
class DeviceIndex(
  private val scope: CoroutineScope,
  private val source: MediaSource,
  private val store: DeviceIndexStore,
  originals: DeviceOriginals,
  private val session: StateFlow<SessionState>,
  private val signals: DeviceSignals,
  private val clock: () -> Long = System::currentTimeMillis,
  private val onProblem: (what: String, e: Throwable?) -> Unit = { _, _ -> },
  /** Where files are read for their checksums. Tests give their own clock's. */
  hashing: CoroutineDispatcher = FileReader.threads(),
) : DeviceCatalogPort {
  private val requests = Channel<Unit>(Channel.CONFLATED)
  private val outdated = Channel<HashJob>(Channel.UNLIMITED)
  private val currentAccess = MutableStateFlow(source.access())
  override val access: StateFlow<DeviceAccess> = currentAccess
  private val status = MutableStateFlow(IndexStatus(currentAccess.value, IndexPhase.Unknown, null, 0, emptySet()))
  override val index: StateFlow<IndexStatus> = status

  private val scanner = DeviceScanner(source, store) { volume, seen -> status.update { it.copy(phase = IndexPhase.Scanning(volume, seen)) } }
  private val parallel = signals.screenOn.map { if (it) SCREEN_ON else SCREEN_OFF }
    .stateIn(scope, SharingStarted.Eagerly, if (signals.screenOn.value) SCREEN_ON else SCREEN_OFF)
  private val hasher = DeviceHasher(store, originals, parallel, clock, hashing, onOutdated = { outdated.trySend(it) })
  private val account: Flow<AccountKey?> = session.map { (it as? SessionState.Active)?.session?.account }.distinctUntilChanged()
  private val blocked = MutableStateFlow<HashPhase?>(HashPhase.SignedOut)

  @OptIn(ExperimentalCoroutinesApi::class)
  private val counts = account.flatMapLatest { if (it == null) flowOf(HashCounts.None) else store.hashCounts(it) }

  override val hashing: Flow<HashStatus> = combine(blocked, hasher.phase, counts) { blocked, phase, counts -> HashStatus(blocked ?: phase, counts) }

  fun start() {
    scope.launch { signals.resumes.collect { requests.trySend(Unit) } }
    scope.launch {
      signals.foreground.collectLatest { front ->
        // Looks once it watches: what came before that is seen then, and what comes after is heard of.
        if (front) signals.changes.collect { requests.trySend(Unit) }
      }
    }
    scope.launch { scanOnRequest() }
    scope.launch { lookAtOutdated() }
    scope.launch { hash() }
  }

  private suspend fun scanOnRequest() {
    var failures = 0
    for (request in requests) {
      if (scan().failed.isEmpty()) {
        failures = 0
      } else {
        // The store may be starting. After a few tries the next change or the next return to the app asks again.
        RETRIES.getOrNull(failures++)?.let { wait ->
          scope.launch {
            delay(wait)
            if (signals.foreground.value) requests.trySend(Unit)
          }
        }
      }
      // A burst of changes is one more scan, not one each.
      delay(BETWEEN_SCANS)
    }
  }

  private suspend fun scan(): ScanResult {
    currentAccess.value = source.access()
    val result = scanner.scan()
    result.failed.forEach { (volume, why) -> onProblem("the media store of $volume: $why", null) }
    status.update {
      IndexStatus(
        result.access,
        when {
          result.access.media == MediaAccess.None -> IndexPhase.NoAccess
          result.failed.isNotEmpty() -> IndexPhase.Failed(result.failed)
          else -> IndexPhase.UpToDate
        },
        if (result.isComplete) clock() else it.completedAt,
        if (result.access.media == MediaAccess.None) it.skipped else result.skipped,
        if (result.access.media == MediaAccess.None || WHOLE in result.failed) it.missingVolumes else result.missing,
      )
    }
    return result
  }

  private suspend fun lookAtOutdated() {
    for (first in outdated) {
      val jobs = generateSequence(first) { outdated.tryReceive().getOrNull() }.toList()
      for ((volume, files) in jobs.groupBy { it.key.volume }) {
        try {
          scanner.look(volume, files.map { it.key.id }.distinct())
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          onProblem("files of $volume", e)
        }
      }
    }
  }

  private suspend fun hash() = combine(account, currentAccess) { account, access -> account to access }.distinctUntilChanged().collectLatest { (account, access) ->
    blocked.value = when {
      account == null -> HashPhase.SignedOut
      access.media == MediaAccess.None -> HashPhase.NoAccess
      !access.originals -> HashPhase.NeedsMediaLocation
      else -> null
    }
    while (account != null && blocked.value == null) {
      try {
        hasher.run(account)
        // The system said no although the permission is there: ask it again, and not at once.
        currentAccess.value = source.access()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onProblem("hashing", e)
      }
      delay(REFUSED)
    }
  }

  override fun albums(account: AccountKey?): Flow<List<DeviceAlbum>> = store.albums(account)

  override suspend fun choose(account: AccountKey, choices: Map<DeviceAlbumId, AlbumSelection>) = store.choose(account, choices)

  override suspend fun refresh() {
    scan()
  }

  override suspend fun retryFailed() = store.retryFailed()

  override suspend fun currentVersion(key: DeviceKey): FileVersion? {
    val row = source.rows(key.volume, RowQuery.Ids(listOf(key.id))).firstOrNull()
    // After the row: in a store that was rebuilt meanwhile the id is another file's.
    if (source.head(key.volume).version != key.storeVersion) return null
    return row?.settle()?.takeIf { it.isPresent }?.version
  }

  override suspend fun storeChecksum(key: DeviceKey, version: FileVersion, sha1: ByteArray) = store.storeChecksum(key, version, sha1)

  override suspend fun rememberUploaded(key: DeviceKey, sha1: ByteArray) = store.rememberUploaded(key, sha1)

  private companion object {
    const val SCREEN_ON = 4
    const val SCREEN_OFF = 1
    val BETWEEN_SCANS = 250.milliseconds
    val RETRIES = listOf(2.seconds, 10.seconds, 60.seconds)
    val REFUSED = 30.seconds
  }
}

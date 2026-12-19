package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/** Gathers what decides about all uploads at once, as it is now. */
internal class Gates(
  private val sessions: SessionPort,
  private val connection: ServerConnection,
  private val device: DeviceCatalogPort,
  private val sync: SyncStatusPort,
  private val journal: Journal,
  private val conditions: BackupConditions,
  private val clock: () -> Long,
) {
  val trouble = MutableStateFlow(false)
  val quotaFull = MutableStateFlow(false)
  val journalWritable = MutableStateFlow(true)

  /** Only jobs want the uploader to run, so no screen of the app and nobody who asked for it is why it does. Null: nothing wants it. */
  val inBackground = MutableStateFlow<Boolean?>(null)

  /** At once, and when a pause is over. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val pauses: Flow<Unit> = journal.changes.transformLatest {
    emit(Unit)
    val until = (sessions.state.value as? SessionState.Active)?.let { settings(it.session.account).pausedUntil } ?: return@transformLatest
    delay((until - clock()).coerceIn(0, MAX_PAUSE))
    emit(Unit)
  }

  /** Emits at once and whenever one of them may have changed. */
  val facts: Flow<GateFacts> = combine(
    combine(sessions.state, device.access, connection.link, sync.status) { _, _, _, _ -> },
    combine(conditions.network, conditions.batteryLow, conditions.charging, conditions.foreground, conditions.localNetworkAllowed) { _, _, _, _, _ -> },
    combine(trouble, quotaFull, journalWritable, inBackground) { _, _, _, _ -> },
    pauses,
  ) { _, _, _, _ -> }.conflate().map { now() }.distinctUntilChanged()

  private class Cached(val account: AccountKey, val version: Long, val settings: BackupSettings)

  @Volatile private var cached: Cached? = null

  private suspend fun settings(account: AccountKey): BackupSettings {
    val version = journal.version
    cached?.takeIf { it.account == account && it.version == version }?.let { return it.settings }
    return journal.settingsNow(account).also { cached = Cached(account, version, it) }
  }

  suspend fun now(): GateFacts {
    val state = sessions.state.value
    val account = when (state) {
      is SessionState.Active -> state.session.account
      // Backup stays on for it.
      is SessionState.Expired -> state.account
      SessionState.SignedOut -> null
    }
    val settings = account?.let { settings(it) } ?: BackupSettings()
    val synced = sync.status.value
    val hidden = inBackground.value ?: !conditions.foreground.value
    return GateFacts(
      signedIn = when (state) {
        is SessionState.Active -> SignedIn.Yes
        is SessionState.Expired -> SignedIn.EndedByServer
        SessionState.SignedOut -> SignedIn.No
      },
      enabled = settings.enabled,
      access = device.access.value,
      journalWritable = journalWritable.value,
      // A server that answers is reached some other way, by a VPN for one.
      localNetworkAllowed = conditions.localNetworkAllowed.value || connection.link.value?.state == ServerState.Reachable,
      link = connection.link.value,
      network = conditions.network.value,
      rules = settings.rules,
      checking = synced.completedAt == null,
      held = synced.holdsBackup,
      serverTrouble = trouble.value,
      quotaFull = quotaFull.value,
      batteryLow = conditions.batteryLow.value && hidden,
      paused = isPaused(settings.pausedUntil, clock()),
      notCharging = settings.chargingOnly && !conditions.charging.value && hidden,
    )
  }

  suspend fun reason(kind: UploadKind, type: DeviceFileType): GlobalReason? = globalReason(now(), kind, type)

  companion object {
    /** A clock that was set back does not make a pause longer than the longest one there is. */
    const val MAX_PAUSE = 24 * 3_600_000L

    fun isPaused(until: Long?, now: Long) = until != null && until > now && until - now <= MAX_PAUSE
  }
}

package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Gathers what decides about all uploads at once, as it is now. */
internal class Gates(
  private val sessions: SessionPort,
  private val connection: ServerConnection,
  private val device: DeviceCatalogPort,
  private val sync: SyncStatusPort,
  private val journal: Journal,
  private val conditions: BackupConditions,
) {
  val trouble = MutableStateFlow(false)
  val quotaFull = MutableStateFlow(false)
  val journalWritable = MutableStateFlow(true)

  /** Only jobs want the uploader to run, so no screen of the app is why it does. */
  val inBackground = MutableStateFlow(false)

  /** Emits at once and whenever one of them may have changed. */
  val facts: Flow<GateFacts> = combine(
    combine(sessions.state, device.access, connection.link, sync.status) { _, _, _, _ -> },
    combine(conditions.network, conditions.batteryLow, conditions.foreground, conditions.localNetworkAllowed) { _, _, _, _ -> },
    combine(trouble, quotaFull, journalWritable, inBackground) { _, _, _, _ -> },
    journal.changes,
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
    val settings = (state as? SessionState.Active)?.let { settings(it.session.account) } ?: BackupSettings()
    val synced = sync.status.value
    return GateFacts(
      signedIn = when (state) {
        is SessionState.Active -> SignedIn.Yes
        is SessionState.Expired -> SignedIn.EndedByServer
        SessionState.SignedOut -> SignedIn.No
      },
      enabled = settings.enabled,
      access = device.access.value,
      journalWritable = journalWritable.value,
      localNetworkAllowed = conditions.localNetworkAllowed.value,
      link = connection.link.value,
      network = conditions.network.value,
      rules = settings.rules,
      checking = synced.completedAt == null,
      held = synced.holdsBackup,
      serverTrouble = trouble.value,
      quotaFull = quotaFull.value,
      batteryLow = conditions.batteryLow.value && (inBackground.value || !conditions.foreground.value),
    )
  }

  suspend fun reason(kind: UploadKind, type: DeviceFileType): GlobalReason? = globalReason(now(), kind, type)
}

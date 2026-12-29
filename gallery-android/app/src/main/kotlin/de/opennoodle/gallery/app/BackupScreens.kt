package de.opennoodle.gallery.app

import android.app.NotificationManager
import android.content.Context
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.backup.BackgroundBackup
import de.opennoodle.gallery.core.backup.BackgroundHealth
import de.opennoodle.gallery.core.backup.BackupEngine
import de.opennoodle.gallery.core.backup.BackupSettings
import de.opennoodle.gallery.core.backup.InterruptedBy
import de.opennoodle.gallery.core.backup.NotificationAccess
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.backup.Background
import de.opennoodle.gallery.feature.backup.NoticeChannel
import de.opennoodle.gallery.feature.backup.Situation
import de.opennoodle.gallery.feature.backup.steadyBetweenUploads
import de.opennoodle.gallery.feature.backup.Speed
import de.opennoodle.gallery.feature.backup.SystemFacts
import de.opennoodle.gallery.feature.backup.OrganizeRun
import de.opennoodle.gallery.feature.backup.VerifyRun
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** What the screens of backup are told, gathered from everywhere. Nothing is read while nobody looks. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackupScreens(
  scope: CoroutineScope,
  private val sessions: SessionPort,
  private val engine: BackupEngine,
  private val background: BackgroundBackup,
  private val device: DeviceCatalogPort,
  private val sync: SyncStatusPort,
  private val link: Flow<ServerLink?>,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  val account: Flow<AccountKey?> = sessions.state.map { (it as? SessionState.Active)?.session?.account }.distinctUntilChanged()

  /** Null while nobody is signed in. */
  val settings: StateFlow<BackupSettings?> =
    account.flatMapLatest { if (it == null) flowOf(null) else engine.settings(it) }.stateIn(scope, SharingStarted.WhileSubscribed(STAY), null)

  /** Whether photos others share are left out. Null while nobody is signed in, or it is not read yet. */
  val skipShared: StateFlow<Boolean?> =
    account.flatMapLatest { if (it == null) flowOf(null) else engine.skipsShared(it) }.stateIn(scope, SharingStarted.WhileSubscribed(STAY), null)

  private val albums = account.flatMapLatest { device.albums(it) }

  private val unseen: Flow<Background> = combine(background.changes.onStart { emit(Unit) }, settings) { _, settings ->
    val report = background.report()
    val interruption = report.interruption
    Background(
      carriesOn = true, report.goodAt, report.armedAt, settings?.pausedUntil, interruption?.at, interruption?.by == InterruptedBy.ForceStop,
      report.runs,
    )
  }.distinctUntilChanged()

  /** Time passes: "4 minutes ago" is not for ever. */
  private val ticks = flow {
    while (true) {
      emit(clock())
      delay(TICK)
    }
  }

  private val situations: Flow<Situation> = combine(
    combine(engine.statuses(REST).steadyBetweenUploads(clock), albums, device.index, device.hashing) { status, albums, index, hashing -> Situation.Unknown.copy(status = status, albums = albums, index = index, hashing = hashing) },
    combine(link, sync.status, unseen) { link, sync, unseen -> Triple(link, sync, unseen) },
    ticks,
  ) { known, (link, sync, unseen), _ -> known.copy(link = link, sync = sync, background = unseen, now = clock()) }.conflate()

  val situation: StateFlow<Situation> = situations.stateIn(scope, SharingStarted.WhileSubscribed(STAY), Situation.Unknown)

  /** As it is now, for who has no screen. */
  suspend fun now(): Situation = situations.first()

  /** Of the uploads on their way, in bytes per second. */
  val speed: Flow<Long?> = engine.uploading.map { it.isNotEmpty() }.distinctUntilChanged().transformLatest { busy ->
    emit(null)
    val speed = Speed()
    while (busy) {
      emit(speed.update(engine.uploading.value.values.toList(), System.nanoTime() / 1_000_000))
      delay(1_000)
    }
  }.distinctUntilChanged()

  val verify = VerifyRun(scope, account) { engine.verify(it) }

  /** "Organize into albums", and what choosing albums or turning it on starts. */
  val organize = OrganizeRun(scope, account) { engine.organize(it) }

  private companion object {
    const val STAY = 5_000L
    const val TICK = 30_000L

    /** Of the numbers on the screen and in the header. What moves between two of them follows with a spring. */
    const val REST = 1_000L
  }
}

fun BackgroundHealth.facts(context: Context) = SystemFacts(
  backgroundRestricted = restricted, batteryOptimized = !batteryExempt, bucket = bucket, hibernates = hibernates, notifications = notifications == NotificationAccess.Granted,
  problemNotices = context.getSystemService(NotificationManager::class.java).getNotificationChannel(NoticeChannel.Problems.id)?.importance != NotificationManager.IMPORTANCE_NONE,
)

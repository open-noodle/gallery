package de.opennoodle.gallery.core.backup

import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** What a job needs of the network to be worth starting. Never "validated": a server at home needs no internet (4.5). */
enum class NetworkNeed { None, Any, Unmetered }

/** [delayMillis] after the last new photo, and at most [longestMillis] after the first. */
data class PhotoTrigger(val delayMillis: Long, val longestMillis: Long)

/** A job as Android is asked for it. [at] is when it may begin, at the earliest. */
data class JobSpec(
  val kind: RunKind,
  val network: NetworkNeed = NetworkNeed.None,
  val charging: Boolean = false,
  val batteryNotLow: Boolean = false,
  val at: Long = 0,
  /** Neither sooner nor later. Otherwise one that is there already begins when it was to begin. */
  val isExact: Boolean = false,
  val periodMillis: Long? = null,
  val persisted: Boolean = false,
  val photos: PhotoTrigger? = null,
  val owner: String = "",
) {
  /** All but when: two with the same terms are the same job. */
  val terms: String = "$network $charging $batteryNotLow $periodMillis $persisted ${photos?.delayMillis} ${photos?.longestMillis} $owner"
}

/** A job Android has, running or not. */
data class ScheduledJob(val kind: RunKind, val terms: String, val at: Long)

/** What decides about the job that uploads. [waiting] photos are to be uploaded, [unhashed] may be, [confirming] are not seen in a sync yet. */
data class Outlook(
  val settings: BackupSettings,
  /** What the last run came to; null when it was cut short, or there was none. */
  val stop: Stop?,
  val nextAt: Long?,
  val waiting: Int,
  val unhashed: Int,
  val confirming: Int,
  /** Uploads the user asked for. */
  val manual: Int,
  /** How many runs in a row found nothing they could do. */
  val fruitless: Int,
  val network: NetworkKind,
  val now: Long,
)

object Schedule {
  val PERIOD = 6.hours.inWholeMilliseconds
  val CHARGING_PERIOD = 1.hours.inWholeMilliseconds

  /** What failed is tried again by a job of its own only so often: every separate run costs one of a few a day. */
  val RETRY = 15.minutes.inWholeMilliseconds
  private val FRUITLESS = listOf(1.minutes, 5.minutes, 15.minutes, 1.hours).map { it.inWholeMilliseconds }

  /** Null: there is nothing a job could do before something else happens, which the triggers notice. */
  fun upload(outlook: Outlook, owner: String): JobSpec? {
    val settings = outlook.settings
    if (outlook.manual > 0) {
      val at = due(outlook.stop, outlook, UploadKind.Manual) ?: return null
      // The user's own doing: whatever the network costs, charging or not.
      return JobSpec(RunKind.Upload, NetworkNeed.Any, at = at, owner = owner)
    }
    if (!settings.enabled || outlook.waiting + outlook.unhashed + outlook.confirming == 0) return null
    val at = due(outlook.stop, outlook, UploadKind.Automatic) ?: return null
    val someOnMobileData = settings.rules.photosOnMobileData || settings.rules.videosOnMobileData
    // What went over a network that costs is done: the rest may not.
    val restWaits = outlook.network == NetworkKind.Metered && outlook.stop == Stop.Done && outlook.nextAt == null && outlook.unhashed == 0 &&
      !(settings.rules.photosOnMobileData && settings.rules.videosOnMobileData)
    val network = if (someOnMobileData && !restWaits) NetworkNeed.Any else NetworkNeed.Unmetered
    return JobSpec(
      RunKind.Upload, network, settings.chargingOnly, batteryNotLow = true, at = if (restWaits) outlook.now else at,
      isExact = Gates.isPaused(settings.pausedUntil, outlook.now), owner = owner,
    )
  }

  private fun due(stop: Stop?, outlook: Outlook, kind: UploadKind): Long? {
    val now = outlook.now
    val pause = outlook.settings.pausedUntil
    if (kind == UploadKind.Automatic && Gates.isPaused(pause, now)) return pause
    return when (stop) {
      null, Stop.Budget -> now
      Stop.SessionOver -> null
      Stop.Done -> when {
        kind == UploadKind.Automatic && outlook.unhashed > 0 -> now
        outlook.nextAt != null -> maxOf(outlook.nextAt, now + RETRY)
        else -> now + RETRY
      }
      is Stop.Blocked -> when (stop.reason) {
        // A constraint of the job stands for them, so it begins when they are over. Unless it was no help.
        GlobalReason.Offline, GlobalReason.NoUnmeteredNetwork, GlobalReason.BatteryLow, GlobalReason.NotCharging ->
          if (outlook.fruitless <= 1) now else now + fruitless(outlook.fruitless - 1)
        GlobalReason.ServerUnreachable, GlobalReason.NotThisServer, GlobalReason.ServerTrouble, GlobalReason.NetworkNotApproved,
        GlobalReason.Checking,
        -> now + fruitless(outlook.fruitless)
        GlobalReason.Paused -> now
        // They are for the user to put right, or for the next trigger to find gone.
        GlobalReason.SignedOut, GlobalReason.SignedOutByServer, GlobalReason.Off, GlobalReason.NoPhotoAccess, GlobalReason.NeedsLocation,
        GlobalReason.DeviceFull, GlobalReason.LocalNetworkNotAllowed, GlobalReason.CannotReadServer, GlobalReason.QuotaFull,
        -> null
      }
    }
  }

  private fun fruitless(times: Int) = FRUITLESS[(times - 1).coerceIn(FRUITLESS.indices)]

  /**
   * All jobs there should be. With backup off the synced data and the checksums are kept up to date, and nothing is watched for;
   * signed out there is nothing. [owner] tells the jobs of one account from those of the next.
   */
  fun plan(owner: String?, settings: BackupSettings, upload: JobSpec?): List<JobSpec> {
    if (owner == null) return emptyList()
    return listOfNotNull(
      newPhotos(owner, settings),
      JobSpec(RunKind.Periodic, batteryNotLow = true, periodMillis = PERIOD, persisted = true, owner = owner),
      JobSpec(RunKind.Charging, NetworkNeed.Any, charging = true, periodMillis = CHARGING_PERIOD, persisted = true, owner = owner),
      upload,
    )
  }

  fun newPhotos(owner: String, settings: BackupSettings): JobSpec? {
    if (!settings.enabled) return null
    val delay = settings.delaySeconds * 1_000L
    // It needs none itself, and Android 16 lets a job without one wait for two others, or half an hour (measured).
    return JobSpec(RunKind.NewPhotos, NetworkNeed.Any, photos = PhotoTrigger(delay, delay * 4), owner = owner)
  }

  /** "Back up now". */
  fun transfer(owner: String, settings: BackupSettings): JobSpec {
    val someOnMobileData = settings.rules.photosOnMobileData || settings.rules.videosOnMobileData
    return JobSpec(RunKind.Transfer, if (someOnMobileData) NetworkNeed.Any else NetworkNeed.Unmetered, owner = owner)
  }

  sealed interface Change {
    data class Put(val spec: JobSpec) : Change

    data class Cancel(val kind: RunKind) : Change
  }

  /**
   * What to tell Android so that it has [wanted]. Putting a job that runs ends it, and putting a periodic one again begins its
   * period anew: so what is there with the same terms stays, and what runs is left alone until it has ended.
   */
  fun changes(wanted: List<JobSpec>, scheduled: List<ScheduledJob>, running: Set<RunKind>, keepTransfer: Boolean): List<Change> = buildList {
    val uploads = running.any { it in UPLOADS } || scheduled.any { it.kind == RunKind.Transfer } && keepTransfer
    for (job in scheduled) {
      val stays = if (job.kind == RunKind.Transfer) keepTransfer else wanted.any { it.kind == job.kind } || job.kind in running && wanted.isNotEmpty()
      if (!stays) add(Change.Cancel(job.kind))
    }
    for (spec in wanted) {
      val there = scheduled.firstOrNull { it.kind == spec.kind }
      val isUpload = spec.kind == RunKind.Upload
      when {
        spec.kind in running -> Unit
        // Whatever runs does what it would do, and says afterwards whether it is still needed.
        isUpload && uploads -> Unit
        there == null || there.terms != spec.terms || isUpload && (there.at > spec.at || spec.isExact && there.at != spec.at) -> add(Change.Put(spec))
      }
    }
  }

  private val UPLOADS = setOf(RunKind.Upload, RunKind.Transfer, RunKind.Service, RunKind.Periodic, RunKind.Charging)
}

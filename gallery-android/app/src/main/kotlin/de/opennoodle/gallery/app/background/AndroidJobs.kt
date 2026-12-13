package de.opennoodle.gallery.app.background

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import android.os.PersistableBundle
import android.os.PowerManager
import android.provider.MediaStore
import de.opennoodle.gallery.core.backup.BackgroundJobs
import de.opennoodle.gallery.core.backup.Exit
import de.opennoodle.gallery.core.backup.ExitReason
import de.opennoodle.gallery.core.backup.JobSpec
import de.opennoodle.gallery.core.backup.NetworkNeed
import de.opennoodle.gallery.core.backup.RunKind
import de.opennoodle.gallery.core.backup.ScheduledJob
import de.opennoodle.gallery.core.backup.StandbyBucket

/** [BackgroundJobs] by Android's own scheduler: WorkManager has no transfers, and its network constraint asks for the internet. */
class AndroidJobs(private val context: Context, private val problem: (String, Throwable?) -> Unit) : BackgroundJobs {
  private val scheduler = context.getSystemService(JobScheduler::class.java)

  override val transfers = if (Build.VERSION.SDK_INT >= 34) BackgroundJobs.Transfers.Jobs else BackgroundJobs.Transfers.Service

  override fun scheduled(): List<ScheduledJob> = scheduler.allPendingJobs.mapNotNull { job ->
    kindOf(job.id)?.let { ScheduledJob(it, job.extras.getString(TERMS).orEmpty(), job.extras.getLong(AT)) }
  }

  override fun put(spec: JobSpec): Boolean = try {
    scheduler.schedule(info(spec)) == JobScheduler.RESULT_SUCCESS
  } catch (e: RuntimeException) {
    // What a manufacturer's scheduler refuses by throwing is refused all the same.
    problem("a job of kind ${spec.kind}", e)
    false
  }

  private fun info(spec: JobSpec): JobInfo {
    val job = JobInfo.Builder(idOf(spec.kind), ComponentName(context, BackupJobService::class.java))
      .setExtras(PersistableBundle().apply { putString(TERMS, spec.terms); putLong(AT, spec.at) })
    network(spec.network)?.let { job.setRequiredNetwork(it) }
    if (spec.charging) job.setRequiresCharging(true)
    if (spec.batteryNotLow) job.setRequiresBatteryNotLow(true)
    if (spec.persisted) job.setPersisted(true)
    // Not in its first half: otherwise it would run at once each time it is put.
    spec.periodMillis?.let { job.setPeriodic(it, it / 2) }
    val wait = spec.at - System.currentTimeMillis()
    if (wait > 0) job.setMinimumLatency(wait)
    spec.photos?.let { photos ->
      for (uri in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
        job.addTriggerContentUri(JobInfo.TriggerContentUri(uri, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
      }
      job.setTriggerContentUpdateDelay(photos.delayMillis).setTriggerContentMaxDelay(photos.longestMillis)
    }
    if (spec.kind == RunKind.Transfer && Build.VERSION.SDK_INT >= 34) {
      job.setUserInitiated(true).setEstimatedNetworkBytes(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), JobInfo.NETWORK_BYTES_UNKNOWN.toLong())
    }
    return job.build()
  }

  /**
   * Not "validated", which the types of networks stand for: a server at home is reached over a Wi-Fi without internet. And over
   * a VPN too, which a request excludes unless it is said.
   */
  private fun network(need: NetworkNeed): NetworkRequest? {
    if (need == NetworkNeed.None) return null
    val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    if (need == NetworkNeed.Unmetered) request.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    return request.build()
  }

  override fun cancel(kind: RunKind) = scheduler.cancel(idOf(kind))

  override fun startService(): Boolean = try {
    context.startForegroundService(Intent(context, BackupService::class.java))
    true
  } catch (e: RuntimeException) {
    // Android 12 and later, when the app is not visible any more.
    problem("the service", e)
    false
  }

  override fun alarm(at: Long?) {
    val alarms = context.getSystemService(AlarmManager::class.java)
    val intent = PendingIntent.getBroadcast(
      context, 0, Intent(context, BackupReceiver::class.java).setAction(BackupReceiver.STALE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    // Inexact, and nobody is woken for it.
    if (at == null) alarms.cancel(intent) else alarms.set(AlarmManager.RTC, at, intent)
  }

  override fun conditions(): String {
    val power = context.getSystemService(PowerManager::class.java)
    val battery = context.getSystemService(BatteryManager::class.java)
    val networks = context.getSystemService(ConnectivityManager::class.java)
    val has = networks.getNetworkCapabilities(networks.activeNetwork)
    return listOfNotNull(
      StandbyBucket.of(context.getSystemService(UsageStatsManager::class.java).appStandbyBucket).name,
      when {
        has == null -> "no network"
        has.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> "unmetered"
        else -> "metered"
      },
      "not validated".takeIf { has?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == false },
      "vpn".takeIf { has?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true },
      if (battery.isCharging) "charging" else "battery",
      "${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%",
      "idle".takeIf { power.isDeviceIdleMode },
      "saver".takeIf { power.isPowerSaveMode },
      if (power.isInteractive) "screen on" else "screen off",
    ).joinToString(" ")
  }

  override fun exits(): List<Exit> = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 16).map {
    Exit(it.timestamp, ExitReason.of(it.reason, it.description.orEmpty()), "reason ${it.reason} ${it.description.orEmpty()}")
  }

  companion object {
    private const val TERMS = "terms"
    private const val AT = "at"

    /** Never reused: a job that an older version put may still be there. */
    private val ids = mapOf(
      RunKind.Upload to 9_001, RunKind.Transfer to 9_002, RunKind.NewPhotos to 9_003, RunKind.Periodic to 9_004, RunKind.Charging to 9_005,
    )

    fun idOf(kind: RunKind): Int = ids.getValue(kind)

    fun kindOf(id: Int): RunKind? = ids.entries.firstOrNull { it.value == id }?.key
  }
}

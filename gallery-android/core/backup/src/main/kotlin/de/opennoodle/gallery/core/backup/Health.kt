package de.opennoodle.gallery.core.backup

import kotlinx.coroutines.flow.StateFlow

/** How Android rates an app by how it is used: the less, the less it may run unseen. */
enum class StandbyBucket {
  Active, WorkingSet, Frequent, Rare, Restricted,

  /** Not opened since it was installed: no job runs. */
  Never, Unknown,
  ;

  companion object {
    fun of(value: Int) = when {
      value <= 0 -> Unknown
      value <= 10 -> Active
      value <= 20 -> WorkingSet
      value <= 30 -> Frequent
      value <= 40 -> Rare
      value <= 45 -> Restricted
      value <= 50 -> Never
      else -> Unknown
    }
  }
}

enum class NotificationAccess { Granted, CanAsk, OnlyInSettings }

/**
 * What of the phone's settings stands in the way of running unseen. Read only: each has a page in Android's settings, which
 * the backup screen links to.
 */
data class BackgroundHealth(
  val notifications: NotificationAccess,
  /** Not subject to battery optimization. */
  val batteryExempt: Boolean,
  /** The user chose "Restricted" for the app's battery use: no job runs. */
  val restricted: Boolean,
  val bucket: StandbyBucket,
  /** After months without being opened Android takes the app's permissions and ends its jobs. */
  val hibernates: Boolean,
  val localNetworkAllowed: Boolean,
  val dataSaver: Boolean,
)

interface BackgroundHealthPort {
  val state: StateFlow<BackgroundHealth>

  fun refresh()
}

/** Asked once, then again only if Android would still show the question; then only its settings help. */
fun notificationAccess(sdk: Int, enabled: Boolean, granted: Boolean, asked: Boolean, mayExplain: Boolean): NotificationAccess = when {
  enabled && (sdk < 33 || granted) -> NotificationAccess.Granted
  sdk < 33 -> NotificationAccess.OnlyInSettings
  granted -> NotificationAccess.OnlyInSettings
  !asked || mayExplain -> NotificationAccess.CanAsk
  else -> NotificationAccess.OnlyInSettings
}

/**
 * Android 17 keeps an app from the local network until the user allows it. One that targets less is let through only while its
 * manifest does not name the permission, and ours does, so what we target does not matter (#1456).
 */
fun needsLocalNetworkPermission(sdk: Int, serverIsLocal: Boolean) = sdk >= 37 && serverIsLocal

/** What a notification says about progress: as much as is known, and never more than there was to do. */
class ProgressCounter {
  private var most = 0

  /** [left] is null while nobody knows. */
  fun of(left: Int?): Progress {
    if (left == null) return Progress(null, 0)
    most = maxOf(most, left)
    return Progress(left, if (most == 0) 0 else ((most - left) * 100L / most).toInt())
  }

  data class Progress(val left: Int?, val percent: Int)
}

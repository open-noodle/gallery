package de.opennoodle.gallery.app.background

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.edit
import de.opennoodle.gallery.core.backup.BackgroundHealth
import de.opennoodle.gallery.core.backup.BackgroundHealthPort
import de.opennoodle.gallery.core.backup.NotificationAccess
import de.opennoodle.gallery.core.backup.StandbyBucket
import de.opennoodle.gallery.core.backup.needsLocalNetworkPermission
import de.opennoodle.gallery.core.backup.notificationAccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

class AndroidHealth(private val context: Context, private val localNetworkAllowed: StateFlow<Boolean>) : BackgroundHealthPort {
  private val flags = context.getSharedPreferences("background", Context.MODE_PRIVATE)
  private val current = MutableStateFlow(read())
  override val state: StateFlow<BackgroundHealth> = current

  override fun refresh() {
    current.update { read() }
  }

  /** The question is put by the screen that has it; whether Android would still show it is known only to an activity. */
  fun notificationsAsked() {
    flags.edit { putBoolean(ASKED, true) }
    refresh()
  }

  private val localAsked = MutableStateFlow(flags.getBoolean(LOCAL_ASKED, false))

  /** Once by itself; whoever said no is asked again only for something new that needs it. */
  val localNetworkAsked: StateFlow<Boolean> = localAsked

  fun localNetworkAsked(yes: Boolean) {
    flags.edit { putBoolean(LOCAL_ASKED, yes) }
    localAsked.value = yes
  }

  @Volatile private var mayExplain = false

  fun shownBy(activity: Activity) {
    mayExplain = Build.VERSION.SDK_INT >= 33 && activity.shouldShowRequestPermissionRationale(NOTIFICATIONS)
    refresh()
  }

  private fun read() = BackgroundHealth(
    notifications(),
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
    context.getSystemService(ActivityManager::class.java).isBackgroundRestricted,
    StandbyBucket.of(context.getSystemService(UsageStatsManager::class.java).appStandbyBucket),
    !context.packageManager.isAutoRevokeWhitelisted,
    localNetworkAllowed.value,
    context.getSystemService(ConnectivityManager::class.java).restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
  )

  private fun notifications(): NotificationAccess {
    val granted = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val enabled = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    return notificationAccess(Build.VERSION.SDK_INT, enabled, granted, flags.getBoolean(ASKED, false), mayExplain)
  }

  companion object {
    private const val ASKED = "notifications asked"
    private const val LOCAL_ASKED = "local network asked"

    /** Asked for from Android 13 on. */
    const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

    /** Not in the SDK this compiles against. */
    const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    fun mayReachLocalNetwork(context: Context): Boolean =
      !needsLocalNetworkPermission(Build.VERSION.SDK_INT, serverIsLocal = true) || context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
  }
}

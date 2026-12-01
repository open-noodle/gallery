package de.opennoodle.gallery.app.platform

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.core.content.IntentCompat
import de.opennoodle.gallery.feature.backup.NoticeChannel

/** Pages of Android's settings. Each has another one to fall back on: not every phone has every page. */
object SettingsLinks {
  fun app(packageName: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

  fun battery() = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

  fun hibernation(activity: Activity) = IntentCompat.createManageUnusedAppRestrictionsIntent(activity, activity.packageName)

  fun storage() = Intent(StorageManager.ACTION_MANAGE_STORAGE)

  fun notifications(packageName: String) = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)

  fun channel(packageName: String, channel: NoticeChannel) =
    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channel.id)
}

/** The app's own page where Android has no other. */
fun Activity.openSettings(intent: Intent) {
  try {
    startActivity(intent)
  } catch (_: ActivityNotFoundException) {
    try {
      startActivity(SettingsLinks.app(packageName))
    } catch (_: ActivityNotFoundException) {
    }
  } catch (_: SecurityException) {
    startActivity(SettingsLinks.app(packageName))
  }
}

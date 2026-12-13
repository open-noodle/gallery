package de.opennoodle.gallery.app.platform

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import de.opennoodle.gallery.app.BuildConfig
import java.time.Instant

/** What someone reading a log needs to know first: app, device, and why the app last ended. */
fun aboutDevice(context: Context): List<String> = listOf(
  "app ${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
  "device ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
) + context.getSystemService(ActivityManager::class.java)
  .getHistoricalProcessExitReasons(context.packageName, 0, 10)
  .map { "exit ${Instant.ofEpochMilli(it.timestamp)} reason ${it.reason} status ${it.status} importance ${it.importance} ${it.description.orEmpty()}" }

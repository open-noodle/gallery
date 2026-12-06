package de.opennoodle.gallery.app.platform

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.MirrorConditions
import kotlinx.coroutines.flow.StateFlow

/**
 * What device trash mirroring needs of Android (slice 33): Android 12, the user's setting, media management access (`MANAGE_MEDIA`,
 * allowed on Android's own page), and a screen in front, from which the trash requests are taken.
 */
class MediaManagement(private val context: Context, private val settings: AppSettingsPort, private val foreground: StateFlow<Boolean>, private val questions: SystemQuestions) : MirrorConditions {
  override val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

  override fun isOn() = settings.state.value.mirrorServerTrash

  override fun mayManageMedia(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && runCatching { MediaStore.canManageMedia(context) }.getOrDefault(false)

  override fun canAsk() = foreground.value && questions.canAsk

  /** Android's page where this app is allowed to manage media; null where there is none. */
  fun settingsPage(): Intent? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) null else Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, "package:${context.packageName}".toUri())
}

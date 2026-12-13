package de.opennoodle.gallery.app.platform

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri

/**
 * The app's links (`immich://`, `noodle-gallery://`, the web hosts) go to `.Links`, which is on only where no other app answers
 * them: the Flutter app's widgets open them without naming a package, and two apps that both claim them would put a chooser in
 * front of every tap. Looked at with every start, so that the claim follows the other app's coming and going.
 */
object LinkClaim {
  private val probes = listOf("immich://asset", "noodle-gallery://asset")

  fun claims(own: String, answering: Collection<String>): Boolean = answering.all { it == own }

  /** Off the main thread: it asks the package manager. */
  fun settle(context: Context) {
    val packages = context.packageManager
    val answering = probes.flatMap { link ->
      packages.queryIntentActivities(Intent(Intent.ACTION_VIEW, link.toUri()).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_ALL)
        .map { it.activityInfo.packageName }
    }
    val wanted = if (claims(context.packageName, answering)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    val alias = ComponentName(context, "de.opennoodle.gallery.app.Links")
    if (packages.getComponentEnabledSetting(alias) != wanted) packages.setComponentEnabledSetting(alias, wanted, PackageManager.DONT_KILL_APP)
  }
}

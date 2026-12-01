package de.opennoodle.gallery.app.platform

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import de.opennoodle.gallery.app.BuildConfig
import de.opennoodle.gallery.app.R
import java.io.FileNotFoundException

/**
 * Locked photos for the one app they are shared with. The system's own list of apps, which would show them to whoever looks at the
 * screen, gets neither picture nor kind nor name.
 */
class LockedShareProvider : FileProvider(R.xml.locked_files) {
  private val isPreview: Boolean get() = Binder.getCallingUid().let { it != Process.myUid() && it in previewers(requireNotNull(context)) }

  override fun getType(uri: Uri): String? = if (isPreview) "application/octet-stream" else super.getType(uri)

  override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
    if (isPreview) MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME), 0) else super.query(uri, projection, selection, selectionArgs, sortOrder)

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
    if (isPreview) throw FileNotFoundException()
    return super.openFile(uri, mode)
  }

  override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor? = openFile(uri, mode)

  companion object {
    const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.locked"

    /** Who draws the list of apps: the system itself, or the app it has for that. */
    internal fun previewers(context: Context): Set<Int> {
      val packages = context.packageManager
      fun uid(name: String) = try {
        packages.getApplicationInfo(name, 0).uid
      } catch (_: PackageManager.NameNotFoundException) {
        null
      }
      val chooser = packages.resolveActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*"), null), 0)?.activityInfo?.packageName
      return setOfNotNull(Process.SYSTEM_UID, uid("com.android.intentresolver"), chooser?.let(::uid))
    }
  }
}

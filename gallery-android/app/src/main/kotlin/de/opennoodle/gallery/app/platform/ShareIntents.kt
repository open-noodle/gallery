package de.opennoodle.gallery.app.platform

import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import de.opennoodle.gallery.app.BuildConfig
import de.opennoodle.gallery.core.api.SharedFile

/**
 * Hands [files] to another app: each may be read by it, and nothing else. [isLocked]: copies of locked photos, which nobody but that app
 * is to see ([LockedShareProvider]).
 */
fun shareIntent(context: Context, files: List<SharedFile>, isLocked: Boolean = false): Intent {
  val uris = ArrayList(files.map { uriOf(context, it, isLocked) })
  val types = files.map { typeOf(context, it, isLocked) }
  val intent = if (uris.size == 1) {
    Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
  } else {
    Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
  }
  intent.type = commonType(types)
  // A grant goes with the clip, not with the extra.
  intent.clipData = uris.drop(1).fold(first(context, files, uris.first(), isLocked)) { clip, uri ->
    clip.apply { addItem(ClipData.Item(uri)) }
  }
  return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

/** Opens one file for editing and lets Android ask the user which app should handle it. */
fun editIntent(uri: Uri, type: String): Intent =
  Intent(Intent.ACTION_EDIT).setDataAndType(uri, type.takeUnless { it == "*/*" } ?: "image/*")
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
private fun first(context: Context, files: List<SharedFile>, uri: Uri, isLocked: Boolean): ClipData =
  if (isLocked) ClipData.newRawUri(null, uri) else ClipData.newUri(context.contentResolver, files.firstOrNull()?.name.orEmpty(), uri)

private fun uriOf(context: Context, file: SharedFile, isLocked: Boolean): Uri = when (file) {
  is SharedFile.Copy -> FileProvider.getUriForFile(context, if (isLocked) LockedShareProvider.AUTHORITY else "${BuildConfig.APPLICATION_ID}.files", file.file)
  is SharedFile.OnDevice -> ContentUris.withAppendedId(
    if (file.isVideo) MediaStore.Video.Media.getContentUri(file.key.volume) else MediaStore.Images.Media.getContentUri(file.key.volume), file.key.id,
  )
}

private fun typeOf(context: Context, file: SharedFile, isLocked: Boolean): String = when (file) {
  is SharedFile.Copy -> file.type?.takeIf { it != "application/octet-stream" }
  is SharedFile.OnDevice -> context.contentResolver.getType(uriOf(context, file, isLocked)) ?: if (file.isVideo) "video/*" else "image/*"
} ?: "*/*"

/** The narrowest type that holds for all of [types]. */
internal fun commonType(types: List<String>): String {
  val distinct = types.distinct()
  if (distinct.size == 1) return distinct.single()
  val kinds = types.map { it.substringBefore('/') }.distinct()
  return if (kinds.size == 1) "${kinds.single()}/*" else "*/*"
}

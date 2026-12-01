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

/** Hands [files] to another app: each may be read by it, and nothing else. */
fun shareIntent(context: Context, files: List<SharedFile>): Intent {
  val uris = ArrayList(files.map { uriOf(context, it) })
  val types = files.map { typeOf(context, it) }
  val intent = if (uris.size == 1) {
    Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
  } else {
    Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
  }
  intent.type = commonType(types)
  // A grant goes with the clip, not with the extra.
  intent.clipData = uris.drop(1).fold(ClipData.newUri(context.contentResolver, files.firstOrNull()?.name.orEmpty(), uris.first())) { clip, uri ->
    clip.apply { addItem(ClipData.Item(uri)) }
  }
  return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

private fun uriOf(context: Context, file: SharedFile): Uri = when (file) {
  is SharedFile.Copy -> FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", file.file)
  is SharedFile.OnDevice -> ContentUris.withAppendedId(
    if (file.isVideo) MediaStore.Video.Media.getContentUri(file.key.volume) else MediaStore.Images.Media.getContentUri(file.key.volume), file.key.id,
  )
}

private fun typeOf(context: Context, file: SharedFile): String = when (file) {
  is SharedFile.Copy -> file.type?.takeIf { it != "application/octet-stream" }
  is SharedFile.OnDevice -> context.contentResolver.getType(uriOf(context, file)) ?: if (file.isVideo) "video/*" else "image/*"
} ?: "*/*"

/** The narrowest type that holds for all of [types]. */
internal fun commonType(types: List<String>): String {
  val distinct = types.distinct()
  if (distinct.size == 1) return distinct.single()
  val kinds = types.map { it.substringBefore('/') }.distinct()
  return if (kinds.size == 1) "${kinds.single()}/*" else "*/*"
}

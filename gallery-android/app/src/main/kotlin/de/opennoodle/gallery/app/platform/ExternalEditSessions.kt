package de.opennoodle.gallery.app.platform

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import android.util.Log

/** A staged MediaStore image or video, waiting for an external editor to save a copy or modify it. */
class ExternalEditSessions(private val context: Context) {
  private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

  fun begin(uri: android.net.Uri, isVideo: Boolean, launchedAt: Long = System.currentTimeMillis()) {
    val id = ContentUris.parseId(uri)
    val modified = mediaModified(id, isVideo)
    val session = "${if (isVideo) "video" else "image"}|$id|$launchedAt|$modified"
    preferences.edit()
      .putStringSet(SESSIONS, (preferences.getStringSet(SESSIONS, emptySet())?.toSet().orEmpty() + session))
      .apply()
  }

  fun pending(): Boolean = !preferences.getStringSet(SESSIONS, emptySet()).orEmpty().isEmpty()

  /** Returns without deleting uncertain sessions until [GRACE_MS] has elapsed. */
  fun reconcile(now: Long = System.currentTimeMillis()) {
    val sessions = preferences.getStringSet(SESSIONS, emptySet())?.toSet().orEmpty()
    val remaining = LinkedHashSet<String>()
    val resolver = context.contentResolver
    for (session in sessions) {
      val fields = session.split('|')
      if (fields.size != 4) continue
      val isVideo = fields[0] == "video"
      val id = fields[1].toLongOrNull() ?: continue
      val launchedAt = fields[2].toLongOrNull() ?: continue
      val baselineModified = fields[3].toLongOrNull() ?: continue
      val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
      val uri = ContentUris.withAppendedId(collection, id)
      val savedCopy = recentSavedCopy(id, launchedAt, isVideo)
      val modified = mediaModified(id, isVideo) > baselineModified
      Log.i(LOG_TAG, "reconcile stagedId=$id savedCopy=$savedCopy modified=$modified")
      if (savedCopy != null) {
        deleteSafely(resolver, uri)
        continue
      }
      if (modified) continue
      if (now - launchedAt < GRACE_MS) {
        remaining += session
        continue
      }
      deleteSafely(resolver, uri)
    }
    preferences.edit().putStringSet(SESSIONS, remaining).apply()
  }

  private fun deleteSafely(resolver: android.content.ContentResolver, uri: android.net.Uri) {
    try {
      resolver.delete(uri, null, null)
    } catch (_: SecurityException) {
      // MediaStore can deny deletion for a row owned by another app; never crash reconciliation.
    } catch (_: RuntimeException) {
      // A provider/editor can reject deletion asynchronously or after a row moves.
    }
  }

  private fun recentSavedCopy(stagedId: Long, launchedAt: Long, isVideo: Boolean): Long? {
    val projection = arrayOf(MediaStore.MediaColumns._ID)
    val stagingPath = if (isVideo) VIDEO_STAGING_PATH else IMAGE_STAGING_PATH
    val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.IS_PENDING}=0 AND ${MediaStore.MediaColumns.DATE_ADDED}>=?"
    val args = arrayOf(stagingPath, (launchedAt / 1000).toString())
    val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val cursor = try {
      context.contentResolver.query(
        collection,
        projection,
        selection,
        args,
        "${MediaStore.MediaColumns.DATE_ADDED} DESC",
      )
    } catch (_: Exception) {
      null
    } ?: return null
    cursor.use {
      val idColumn = it.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
      while (it.moveToNext()) {
        val id = it.getLong(idColumn)
        if (id != stagedId) return id
      }
    }
    return null
  }

  private fun mediaModified(id: Long, isVideo: Boolean): Long {
    val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val uri = ContentUris.withAppendedId(collection, id)
    val cursor = try {
      context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)
    } catch (_: Exception) {
      null
    } ?: return 0
    cursor.use {
      if (!it.moveToFirst()) return 0
      val column = it.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
      return if (column >= 0) it.getLong(column) else 0
    }
  }

  companion object {
    private const val LOG_TAG = "ExternalEditSessions"
    private const val PREFERENCES = "external edit sessions"
    private const val SESSIONS = "sessions"
    private const val IMAGE_STAGING_PATH = "Pictures/Noodle Gallery/Edit/"
    private const val VIDEO_STAGING_PATH = "Movies/Noodle Gallery/Edit/"
    private const val GRACE_MS = 60_000L
  }
}

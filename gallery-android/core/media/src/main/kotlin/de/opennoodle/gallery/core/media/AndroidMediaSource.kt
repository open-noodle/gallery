package de.opennoodle.gallery.core.media

import android.Manifest.permission.ACCESS_MEDIA_LOCATION
import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import de.opennoodle.gallery.core.api.Checkpoint
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.MediaRow
import de.opennoodle.gallery.core.api.MediaSource
import de.opennoodle.gallery.core.api.RowQuery
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** What the app has to ask for, all in one request: the location of photos is a permission of its own. */
@SuppressLint("InlinedApi") // The names are constants, and only those that [sdk] knows are used.
fun mediaPermissions(sdk: Int = Build.VERSION.SDK_INT): List<String> = when {
  sdk >= 34 -> listOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED, ACCESS_MEDIA_LOCATION)
  sdk >= 33 -> listOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, ACCESS_MEDIA_LOCATION)
  else -> listOf(READ_EXTERNAL_STORAGE, ACCESS_MEDIA_LOCATION)
}

@SuppressLint("InlinedApi")
internal fun mediaAccess(sdk: Int, granted: (String) -> Boolean): DeviceAccess {
  val media = when {
    sdk < 33 -> if (granted(READ_EXTERNAL_STORAGE)) MediaAccess.Full else MediaAccess.None
    granted(READ_MEDIA_IMAGES) && granted(READ_MEDIA_VIDEO) -> MediaAccess.Full
    granted(READ_MEDIA_IMAGES) || granted(READ_MEDIA_VIDEO) -> MediaAccess.Partial
    sdk >= 34 && granted(READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.Partial
    else -> MediaAccess.None
  }
  return DeviceAccess(media, granted(ACCESS_MEDIA_LOCATION))
}

class AndroidMediaSource(private val context: Context, private val io: CoroutineDispatcher = Dispatchers.IO) : MediaSource {
  private val resolver get() = context.contentResolver

  override fun access() = mediaAccess(Build.VERSION.SDK_INT) { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

  override suspend fun volumes(): Set<String> = reading { MediaStore.getExternalVolumeNames(context) }

  override suspend fun head(volume: String): Checkpoint = reading {
    Checkpoint(MediaStore.getVersion(context, volume), MediaStore.getGeneration(context, volume))
  }

  override suspend fun rows(volume: String, query: RowQuery): List<MediaRow> = reading {
    val where = when (query) {
      is RowQuery.Before -> "${FileColumns._ID} < ${query.id}"
      is RowQuery.ChangedSince -> "${FileColumns._ID} < ${query.before} AND " +
        "(${FileColumns.GENERATION_MODIFIED} > ${query.generation} OR ${FileColumns.GENERATION_ADDED} > ${query.generation})"
      is RowQuery.Ids -> "${FileColumns._ID} IN (${query.ids.joinToString(",")})"
    }
    val limit = when (query) {
      is RowQuery.Before -> query.limit
      is RowQuery.ChangedSince -> query.limit
      is RowQuery.Ids -> null
    }
    val uri = MediaStore.Files.getContentUri(volume)
    query(uri, PROJECTION, where, "${FileColumns._ID} DESC", limit) { Columns(it).row(uri) }
  }

  override suspend fun ids(volume: String): LongArray = reading {
    val uri = MediaStore.Files.getContentUri(volume)
    query(uri, arrayOf(FileColumns._ID), null, "${FileColumns._ID} ASC", null) { cursor -> { cursor.getLong(0) } }.toLongArray()
  }

  /** [reader] makes, for one cursor, what reads its current row. */
  private fun <T> query(uri: Uri, columns: Array<String>, where: String?, order: String, limit: Int?, reader: (Cursor) -> () -> T): List<T> {
    val arguments = Bundle().apply {
      putString(ContentResolver.QUERY_ARG_SQL_SELECTION, if (where == null) MEDIA else "$MEDIA AND $where")
      putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
      putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
      putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE)
      if (limit != null) putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
    }
    val cursor = resolver.query(uri, columns, arguments, null) ?: throw MediaReadException("no answer from the media store")
    return cursor.use { whole(it.count, limit, it::moveToNext, reader(it)) }
  }

  private suspend fun <T> reading(block: () -> T): T = withContext(io) {
    try {
      block()
    } catch (e: MediaReadException) {
      throw e
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // IllegalArgumentException for a volume that went, SecurityException, a dead provider, a cursor window that did not arrive.
      throw MediaReadException("${e.javaClass.simpleName}: ${e.message}", e)
    }
  }

  private class Columns(private val cursor: Cursor) {
    private val at = PROJECTION.withIndex().associate { (i, name) -> name to i }

    private fun <T> value(column: String, read: (Int) -> T): T? = at[column]?.takeIf { !cursor.isNull(it) }?.let(read)
    private fun text(column: String) = value(column, cursor::getString)
    private fun long(column: String) = value(column, cursor::getLong)
    private fun int(column: String) = value(column, cursor::getInt)

    fun row(uri: Uri): () -> MediaRow = { row(uri, checkNotNull(long(FileColumns._ID))) }

    private fun row(uri: Uri, id: Long): MediaRow {
      val path = text(FileColumns.DATA)
      val isVideo = int(FileColumns.MEDIA_TYPE) == FileColumns.MEDIA_TYPE_VIDEO
      return MediaRow(
        id = id, path = path, name = text(FileColumns.DISPLAY_NAME), relativePath = text(FileColumns.RELATIVE_PATH),
        bucketId = text(FileColumns.BUCKET_ID), bucketName = text(FileColumns.BUCKET_DISPLAY_NAME), isVideo = isVideo,
        style = playbackStyle(
          isVideo, if (SPECIAL_FORMAT in at) int(SPECIAL_FORMAT) ?: 0 else null, text(FileColumns.MIME_TYPE),
          { value(FileColumns.XMP, cursor::getBlob) }, { path?.let(::header) },
        ),
        size = long(FileColumns.SIZE), dateTaken = long(FileColumns.DATE_TAKEN), dateAdded = long(FileColumns.DATE_ADDED),
        dateModified = long(FileColumns.DATE_MODIFIED), generation = maxOf(long(FileColumns.GENERATION_MODIFIED) ?: 0, long(FileColumns.GENERATION_ADDED) ?: 0),
        width = int(FileColumns.WIDTH), height = int(FileColumns.HEIGHT), durationMs = long(FileColumns.DURATION),
        orientation = int(FileColumns.ORIENTATION), isFavorite = int(FileColumns.IS_FAVORITE) == 1, exists = path != null && File(path).exists(),
        owner = text(FileColumns.OWNER_PACKAGE_NAME),
      )
    }

    private fun header(path: String): ByteArray? = try {
      File(path).inputStream().use { input -> ByteArray(HEADER_BYTES).let { it.copyOf(input.read(it).coerceAtLeast(0)) } }
    } catch (_: java.io.IOException) {
      null
    }
  }

  private companion object {
    const val MEDIA = "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"

    /** MediaStore's own from API 37, in the store earlier. */
    const val SPECIAL_FORMAT = "_special_format"

    @SuppressLint("NewApi")
    val hasSpecialFormat = Build.VERSION.SDK_INT >= 37 || Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 21

    val PROJECTION = listOfNotNull(
      FileColumns._ID, FileColumns.DATA, FileColumns.DISPLAY_NAME, FileColumns.RELATIVE_PATH, FileColumns.BUCKET_ID, FileColumns.BUCKET_DISPLAY_NAME,
      FileColumns.MEDIA_TYPE, FileColumns.MIME_TYPE, FileColumns.SIZE, FileColumns.DATE_TAKEN, FileColumns.DATE_ADDED, FileColumns.DATE_MODIFIED,
      FileColumns.GENERATION_ADDED, FileColumns.GENERATION_MODIFIED, FileColumns.WIDTH, FileColumns.HEIGHT, FileColumns.DURATION,
      FileColumns.ORIENTATION, FileColumns.IS_FAVORITE, FileColumns.OWNER_PACKAGE_NAME, if (hasSpecialFormat) SPECIAL_FORMAT else FileColumns.XMP,
    ).toTypedArray()
  }
}

/** All rows of a cursor. One that ends before its [count], or goes on beyond the [limit] that was asked for, was not read. */
internal fun <T> whole(count: Int, limit: Int?, next: () -> Boolean, row: () -> T): List<T> {
  if (limit != null && count > limit) throw MediaReadException("the limit is ignored: $count rows instead of $limit")
  val rows = ArrayList<T>(count)
  while (next()) rows += row()
  if (rows.size != count) throw MediaReadException("${rows.size} of $count rows")
  return rows
}

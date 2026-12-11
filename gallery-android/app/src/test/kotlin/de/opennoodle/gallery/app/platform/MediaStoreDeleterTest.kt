package de.opennoodle.gallery.app.platform

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/**
 * Whether a file is still on the phone after the system's question. A Samsung A52 (Android 14) still answers a query of one photo's
 * own address after the photo went to the phone's trash, with `is_trashed` set; the deleter took that for "still here", and the
 * deleted-on-server page said "1 stays on this phone" of a photo it had just moved to the trash (owner's phone, 2026-12-06).
 */
@RunWith(AndroidJUnit4::class)
class MediaStoreDeleterTest {
  /** As that phone answers: the row of one address, trashed or not, until it is deleted for good. */
  class Store : ContentProvider() {
    val rows = mutableMapOf<Long, Int>()

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, queryArgs: Bundle?, cancellationSignal: CancellationSignal?): Cursor {
      val columns = projection ?: arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED)
      val cursor = MatrixCursor(columns)
      val id = ContentUris.parseId(uri)
      val trashed = rows[id] ?: return cursor
      cursor.addRow(columns.map<String, Any> { if (it == MediaStore.MediaColumns.IS_TRASHED) trashed else id }.toTypedArray())
      return cursor
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?) =
      query(uri, projection, null, null)

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
  }

  private lateinit var store: Store
  private lateinit var deleter: MediaStoreDeleter
  private fun photo(id: Long) = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), id)

  @Before
  fun setUp() {
    store = Robolectric.setupContentProvider(Store::class.java, MediaStore.AUTHORITY)
    deleter = MediaStoreDeleter(ApplicationProvider.getApplicationContext(), SystemQuestions())
  }

  @Test
  fun `a photo in the phone's trash is no longer on the phone`() {
    store.rows[7] = 1
    assertFalse(deleter.isOnPhone(photo(7)))
  }

  @Test
  fun `a photo that is not trashed is on the phone, and one deleted for good is not`() {
    store.rows[8] = 0
    assertTrue(deleter.isOnPhone(photo(8)))
    assertFalse(deleter.isOnPhone(photo(9)))
  }

  /** Slice 33: what the trash mirror brings back is looked for in the phone's trash, read by the same mark. */
  @Test
  fun `only a trashed photo is in the phone's trash`() {
    store.rows[7] = 1
    store.rows[8] = 0
    assertTrue(deleter.isInTrash(photo(7)))
    assertFalse(deleter.isInTrash(photo(8)))
    assertFalse(deleter.isInTrash(photo(9)))
  }
}

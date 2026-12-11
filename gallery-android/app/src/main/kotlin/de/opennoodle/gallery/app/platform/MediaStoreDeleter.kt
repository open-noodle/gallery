package de.opennoodle.gallery.app.platform

import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.api.Untrashed
import de.opennoodle.gallery.core.device.DeletedOnServerAllowance
import de.opennoodle.gallery.core.device.DeletedOnServerRemover
import de.opennoodle.gallery.core.device.PhotoRemover
import de.opennoodle.gallery.core.device.PhotoRestorer
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The one file of the app that may delete from the media store (`DeviceDeletionRuleTest`). It does nothing while
 * [DeviceDeletionSwitch] is off, whoever calls it, except for photos the server deleted that passed `DeletedOnServerCopies`' checks
 * after the user asked for them (an allowance, which only that file makes). Android asks the user every time (Android 11 and later),
 * except where the app has media management access, which device trash mirroring needs (slice 33); what goes to the phone's trash
 * is kept there for 30 days, and the mirror takes it out again when the server does.
 */
class MediaStoreDeleter(private val context: Context, private val questions: SystemQuestions) : PhotoRemover, PhotoRestorer, DeletedOnServerRemover {
  override suspend fun remove(files: List<DeviceKey>, trash: Boolean): Set<DeviceKey> {
    if (!DeviceDeletionSwitch.isOn) return emptySet()
    return delete(files, trash)
  }

  override suspend fun remove(allowance: DeletedOnServerAllowance): Set<DeviceKey> = delete(allowance.photos, trash = true)

  /**
   * Out of the phone's trash again (slice 33, mirroring): `createTrashRequest(…, false)`. Only what the trash has now, of the store
   * version of the key; the rest is [Untrashed.gone].
   */
  override suspend fun restore(files: List<DeviceKey>): Untrashed {
    if (!DeviceDeletionSwitch.isOn) return Untrashed()
    return withContext(Dispatchers.IO) {
      val trashed = files.distinct().filter { runCatching { MediaStore.getVersion(context, it.volume) }.getOrNull() == it.storeVersion }
        .mapNotNull { key -> trashedUriOf(key)?.let { key to it } }
      val gone = files.toSet() - trashed.mapTo(HashSet()) { it.first }
      if (trashed.isEmpty()) return@withContext Untrashed(gone = gone)
      val request = MediaStore.createTrashRequest(context.contentResolver, trashed.map { it.second }, false)
      if (!questions.ask(request.intentSender)) return@withContext Untrashed(gone = gone)
      Untrashed(trashed.filter { isOnPhone(it.second) }.mapTo(HashSet()) { it.first }, gone)
    }
  }

  private suspend fun delete(files: List<DeviceKey>, trash: Boolean): Set<DeviceKey> = withContext(Dispatchers.IO) {
    // Only what the store has now, of the version of the store the key is of: in one that was rebuilt the id is another file's.
    val here = files.distinct().filter { runCatching { MediaStore.getVersion(context, it.volume) }.getOrNull() == it.storeVersion }
      .mapNotNull { key -> uriOf(key)?.let { key to it } }
    if (here.isEmpty()) return@withContext emptySet()
    val uris = here.map { it.second }
    val request = if (trash) MediaStore.createTrashRequest(context.contentResolver, uris, true) else MediaStore.createDeleteRequest(context.contentResolver, uris)
    if (!questions.ask(request.intentSender)) return@withContext emptySet()
    here.filterNot { isOnPhone(it.second) }.mapTo(HashSet()) { it.first }
  }

  /** Of its own collection, as the media store's requests want it; null when it is in neither. */
  private fun uriOf(key: DeviceKey): Uri? = listOf(MediaStore.Images.Media.getContentUri(key.volume), MediaStore.Video.Media.getContentUri(key.volume))
    .map { ContentUris.withAppendedId(it, key.id) }.firstOrNull(::isOnPhone)

  /** Of its own collection, while it is in the phone's trash; null when it is in neither or out of the trash. */
  private fun trashedUriOf(key: DeviceKey): Uri? = listOf(MediaStore.Images.Media.getContentUri(key.volume), MediaStore.Video.Media.getContentUri(key.volume))
    .map { ContentUris.withAppendedId(it, key.id) }.firstOrNull(::isInTrash)

  internal fun isInTrash(uri: Uri): Boolean = runCatching {
    val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED), args, null)
      ?.use { it.moveToFirst() && it.getInt(1) == 1 } ?: false
  }.getOrDefault(false)

  /**
   * Whether the file is still on the phone, out of its trash. A query of one photo's own address can still find it after it went to
   * the phone's trash (a Samsung A52 on Android 14 does), so the trashed mark is read rather than trusted to hide the row.
   */
  internal fun isOnPhone(uri: Uri): Boolean = runCatching {
    val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED), args, null)
      ?.use { it.moveToFirst() && it.getInt(1) == 0 } ?: false
  }.getOrDefault(false)
}

/**
 * The system's own questions, shown over the app's screen. One at a time; without a screen nothing is asked, which is a no. The
 * activity registers its launcher when it is created and hands the answers here.
 */
class SystemQuestions {
  private val turn = Mutex()

  @Volatile private var launcher: ActivityResultLauncher<IntentSenderRequest>? = null

  @Volatile private var waiting: CompletableDeferred<Boolean>? = null

  /** A screen is shown: a question asked now is shown, not taken for a no. */
  val canAsk: Boolean get() = launcher != null

  fun attach(launcher: ActivityResultLauncher<IntentSenderRequest>) {
    this.launcher = launcher
  }

  fun detach(launcher: ActivityResultLauncher<IntentSenderRequest>) {
    if (this.launcher === launcher) this.launcher = null
  }

  /** [yes] is the result of the question that was shown. */
  fun answered(yes: Boolean) {
    waiting?.complete(yes)
  }

  suspend fun ask(sender: IntentSender): Boolean = turn.withLock {
    val answer = CompletableDeferred<Boolean>()
    waiting = answer
    try {
      val shown = withContext(Dispatchers.Main) {
        val now = launcher ?: return@withContext false
        now.launch(IntentSenderRequest.Builder(sender).build())
        true
      }
      shown && answer.await()
    } finally {
      waiting = null
    }
  }
}

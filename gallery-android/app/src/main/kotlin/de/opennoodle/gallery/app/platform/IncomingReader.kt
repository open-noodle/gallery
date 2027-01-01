package de.opennoodle.gallery.app.platform

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.IntentCompat
import de.opennoodle.gallery.core.image.formatOf
import de.opennoodle.gallery.feature.incoming.Batch
import de.opennoodle.gallery.feature.incoming.BatchStore
import de.opennoodle.gallery.feature.incoming.Extensions
import de.opennoodle.gallery.feature.incoming.IncomingFile
import de.opennoodle.gallery.feature.incoming.IncomingRules
import de.opennoodle.gallery.feature.incoming.Problem
import de.opennoodle.gallery.feature.incoming.Purpose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** What an intent handed over, taken out of it at once: the addresses, and the type its sender gave. */
class Received(val purpose: Purpose, val addresses: List<Uri>, val declared: String?, val leftOut: Int)

/**
 * Reads what another app hands over: `content:` addresses only, never one of this app's own providers, never more than
 * [IncomingRules.MOST_FILES], each copied at once while the sender still allows it, and no larger than the phone has room for.
 * Nothing an intent carries is trusted: a bad parcel, a provider that throws or lies about a size is a file that could not be read.
 */
class IncomingReader(private val context: Context, private val store: BatchStore) {
  private val resolver: ContentResolver get() = context.contentResolver
  private val extensions = Extensions(
    { type -> if (type == "image/jxl") "jxl" else MimeTypeMap.getSingleton().getExtensionFromMimeType(type) },
    { extension -> if (extension.equals("jxl", ignoreCase = true)) "image/jxl" else MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) },
  )

  /** The authorities of this app's own providers, which no other app may make it read. */
  private val own: Set<String> by lazy {
    @Suppress("DEPRECATION")
    val providers = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty()
    providers.flatMap { it.authority.orEmpty().split(';') }.filter { it.isNotEmpty() }.toSet() + "${context.packageName}.files"
  }

  /** Null where the intent asks for nothing this app does. */
  fun received(intent: Intent): Received? = try {
    when (intent.action) {
      Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)).ifEmpty { clipped(intent) }
        .let { taken(Purpose.Upload, it, intent.type) }
      Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
        .ifEmpty { clipped(intent) }.let { taken(Purpose.Upload, it, intent.type) }
      Intent.ACTION_VIEW -> intent.data?.takeIf { it.scheme.equals("content", ignoreCase = true) }?.let { taken(Purpose.View, listOf(it), intent.type) }
      else -> null
    }
  } catch (_: RuntimeException) {
    // A parcel another app made, which does not unpack.
    null
  }

  private fun clipped(intent: Intent): List<Uri> = intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()

  private fun taken(purpose: Purpose, all: List<Uri>, declared: String?): Received? {
    val distinct = all.distinct()
    if (distinct.isEmpty()) return null
    val most = if (purpose == Purpose.View) 1 else IncomingRules.MOST_FILES
    return Received(purpose, distinct.take(most), declared, (distinct.size - most).coerceAtLeast(0))
  }

  /** Copies one after another into [batch], which says how far it got; ready at the end. */
  suspend fun copy(batch: Batch, received: Received): Batch {
    var now = batch.copy(leftOut = received.leftOut)
    store.save(now)
    for ((index, address) in received.addresses.withIndex()) {
      coroutineContext.ensureActive()
      now = now.copy(files = now.files + copy(batch.id, index, address, received.declared))
      store.save(now)
    }
    return now.copy(ready = true).also(store::save)
  }

  private suspend fun copy(batch: String, index: Int, address: Uri, declared: String?): IncomingFile {
    val target = store.fileOf(batch, index) ?: return IncomingFile(index, "shared-$index", "", null, Problem.Unreadable)
    if (!IncomingRules.mayRead(address.scheme, address.authority, own)) return IncomingFile(index, "shared-$index", "", null, Problem.Unreadable)
    val about = about(address)
    val provided = try {
      resolver.getType(address)
    } catch (_: RuntimeException) {
      null
    }
    val declaredType = IncomingRules.typeOf(provided, declared)
    val sniffed = if (declaredType == null || declaredType == "image/*") sniffedType(address) else null
    val type = sniffed ?: declaredType
      ?: return IncomingFile(index, IncomingRules.nameOf(about.name, "", index, extensions), "", about.size, Problem.NotMedia, modifiedAt = about.modifiedAt)
    val name = IncomingRules.nameOf(about.name, type, index, extensions)
    val file = IncomingFile(index, name, type, about.size, modifiedAt = about.modifiedAt)
    val limit = IncomingRules.limit(free(target.parentFile ?: target))
    if (about.size != null && about.size > limit) return file.copy(problem = Problem.TooLarge)
    return try {
      val copied = copy(address, target, limit)
      if (copied == null) {
        target.delete()
        file.copy(problem = Problem.TooLarge)
      } else {
        file.copy(size = copied)
      }
    } catch (e: CancellationException) {
      target.delete()
      throw e
    } catch (_: IOException) {
      target.delete()
      file.copy(problem = Problem.Unreadable)
    } catch (_: RuntimeException) {
      // SecurityException where nothing was granted, IllegalArgumentException and the like from a provider.
      target.delete()
      file.copy(problem = Problem.Unreadable)
    }
  }

  /** The bytes copied, or null when there were more than [limit]. */
  private suspend fun copy(address: Uri, target: File, limit: Long): Long? {
    val input = resolver.openInputStream(address) ?: throw IOException("nothing to read")
    input.use { from ->
      target.outputStream().use { to ->
        val buffer = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
          coroutineContext.ensureActive()
          val count = from.read(buffer)
          if (count < 0) return total
          total += count
          if (total > limit) return null
          to.write(buffer, 0, count)
        }
      }
    }
  }

  /** What may be written there, cleared caches included. */
  private fun free(folder: File): Long = try {
    val storage = context.getSystemService(StorageManager::class.java)
    storage.getAllocatableBytes(storage.getUuidForPath(folder))
  } catch (_: IOException) {
    0
  }

  /** JPEG XL by its first bytes, where neither the provider nor the sender said more than a wildcard. */
  private fun sniffedType(address: Uri): String? = try {
    resolver.openInputStream(address)?.use { if (formatOf(it) == "image/jxl") "image/jxl" else null }
  } catch (_: IOException) {
    null
  } catch (_: RuntimeException) {
    null
  }

  private class About(val name: String?, val size: Long?, val modifiedAt: Long?)

  /** What the provider says of the file; each may be missing, or wrong. */
  private fun about(address: Uri): About = try {
    resolver.query(address, null, null, null, null)?.use { row ->
      if (!row.moveToFirst()) return@use null
      fun text(column: String) = row.getColumnIndex(column).takeIf { it >= 0 && !row.isNull(it) }?.let(row::getString)
      fun number(column: String) = row.getColumnIndex(column).takeIf { it >= 0 && !row.isNull(it) }?.let(row::getLong)
      About(
        text(OpenableColumns.DISPLAY_NAME),
        number(OpenableColumns.SIZE)?.takeIf { it >= 0 },
        number(DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.takeIf { it > 0 } ?: number(MediaStore.MediaColumns.DATE_MODIFIED)?.takeIf { it > 0 }?.times(1000),
      )
    } ?: About(null, null, null)
  } catch (_: RuntimeException) {
    About(null, null, null)
  }
}

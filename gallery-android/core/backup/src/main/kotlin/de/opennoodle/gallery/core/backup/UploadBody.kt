package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.OriginalsNotAllowedException
import de.opennoodle.gallery.core.http.RequestWithdrawn
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** Why a body gave up before it was whole. Nothing of it is on the server then: the last boundary was not sent. */
enum class GaveUp {
  /** The file is not what was hashed. */
  Changed,
  Gone,
  Unreadable,

  /** Reading photos is not allowed any more. */
  NotAllowed,

  /** Nobody wants it now. */
  Withdrawn,
}

/** [actual] are the bytes of a file that did not change while it was read, and are not those it was hashed with. */
class UploadGaveUp(val why: GaveUp, cause: Throwable? = null, val actual: Sha1? = null) : RequestWithdrawn("the upload gave up: $why", cause)

/** An open file that is uploaded. */
interface UploadFile : AutoCloseable {
  val input: InputStream

  /** Null where there is nothing to compare. */
  fun stat(): FileStat?
}

/**
 * The form of `POST /assets`, with the file streamed from disk. Its length is known, its bytes are digested on the way, and the
 * last boundary goes out only if they were the [size] bytes of [sha1], the file was the same before the first and after the last,
 * and [isStillThere].
 */
internal class UploadBody(
  private val fields: List<Pair<String, String>>,
  fileName: String,
  private val size: Long,
  private val sha1: Sha1,
  private val open: () -> UploadFile,
  private val isStillThere: () -> Boolean,
  private val isWithdrawn: () -> Boolean,
  private val onProgress: (Long) -> Unit,
) : RequestBody() {
  private val boundary = "gallery-${UUID.randomUUID()}"
  private val head = buildString {
    for ((name, value) in fields) append("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
    append("--$boundary\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"${quoted(fileName)}\"\r\nContent-Type: application/octet-stream\r\n\r\n")
  }.encodeToByteArray()
  private val tail = "\r\n--$boundary--\r\n".encodeToByteArray()

  /** Something of it went out, so that the server may have an opinion. */
  @Volatile var started = false
    private set

  override fun contentType() = "multipart/form-data; boundary=$boundary".toMediaType()

  /** Whatever happened to the connection, the server may have it: it is asked before anything is sent again. */
  override fun isOneShot() = true

  override fun contentLength() = head.size + size + tail.size

  override fun writeTo(sink: BufferedSink) {
    val file = try {
      open()
    } catch (e: OriginalsNotAllowedException) {
      throw UploadGaveUp(GaveUp.NotAllowed, e)
    } catch (e: FileNotFoundException) {
      throw UploadGaveUp(GaveUp.Gone, e)
    } catch (e: IOException) {
      throw UploadGaveUp(GaveUp.Unreadable, e)
    }
    file.use { send(it, sink) }
  }

  private fun send(file: UploadFile, sink: BufferedSink) {
    val before = local { file.stat() }
    if (before != null && before.size != size) throw UploadGaveUp(GaveUp.Changed)
    // The server refuses an empty file, which would count as its trouble.
    if (size == 0L) throw UploadGaveUp(GaveUp.Unreadable)
    val digest = Sha1.digest()
    val buffer = ByteArray(BUFFER)
    var sent = 0L
    started = true
    sink.write(head)
    while (true) {
      if (isWithdrawn()) throw UploadGaveUp(GaveUp.Withdrawn)
      val count = local { file.input.read(buffer) }
      if (count < 0) break
      sent += count
      if (sent > size) throw UploadGaveUp(GaveUp.Changed)
      digest.update(buffer, 0, count)
      sink.write(buffer, 0, count)
      onProgress(sent)
    }
    if (sent != size || local { file.stat() } != before) throw UploadGaveUp(GaveUp.Changed)
    val actual = Sha1(digest.digest())
    if (actual != sha1) throw UploadGaveUp(GaveUp.Changed, actual = actual)
    if (!stillThere()) throw UploadGaveUp(GaveUp.Gone)
    if (isWithdrawn()) throw UploadGaveUp(GaveUp.Withdrawn)
    sink.write(tail)
  }

  /**
   * This runs on the client's own thread, which ends the process with anything but an IOException: a media store that cannot say is a
   * file that cannot be read.
   */
  private fun stillThere(): Boolean = try {
    isStillThere()
  } catch (e: Exception) {
    throw UploadGaveUp(GaveUp.Unreadable, e)
  }

  /** A failure to read is not a failure to send. */
  private inline fun <T> local(block: () -> T): T = try {
    block()
  } catch (e: IOException) {
    throw UploadGaveUp(GaveUp.Unreadable, e)
  }

  companion object {
    const val BUFFER = 64 * 1024

    /** As browsers do it. */
    internal fun quoted(name: String) = name.replace("\r\n", "%0D%0A").replace("\r", "%0D").replace("\n", "%0A").replace("\"", "%22")
  }
}

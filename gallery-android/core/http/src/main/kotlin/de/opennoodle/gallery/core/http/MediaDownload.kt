package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What came with a file: its type, and how long the server said it is, if it did. */
class MediaHead(val contentType: String?, val length: Long?)

/**
 * Writes what the server keeps at [path] to [to], which is asked for once the answer has begun. Fails with an [AppException], and
 * with what [to] throws. [onProgress] is told bytes so far. A file that ends before its length is a failure.
 */
suspend fun ServerConnection.downloadMedia(
  session: Session,
  path: List<String>,
  query: List<Pair<String, String>> = emptyList(),
  onProgress: (read: Long, length: Long?) -> Unit = { _, _ -> },
  to: (MediaHead) -> OutputStream,
): MediaHead {
  // A large file takes as long as it takes, as long as bytes come.
  val call = client.newBuilder().readTimeout(Duration.ofSeconds(60)).build().newCall(media(session, path, query).build())
  val ended = CompletableDeferred<Unit>()
  try {
    return suspendCancellableCoroutine { continuation ->
      continuation.invokeOnCancellation { call.cancel() }
      call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          ended.complete(Unit)
          continuation.resumeWithException(AppException((e as? ServerUnavailable)?.error ?: AppError.Unreachable, e))
        }

        override fun onResponse(call: Call, response: Response) {
          val result = runCatching { response.use { it.write(onProgress, to) } }
          ended.complete(Unit)
          result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
        }
      })
    }
  } finally {
    // Whoever cancels may throw away what was written so far.
    withContext(NonCancellable) { ended.await() }
  }
}

private fun Response.write(onProgress: (Long, Long?) -> Unit, to: (MediaHead) -> OutputStream): MediaHead {
  if (code !in 200..299) throw AppException(HttpTransport.errorFor(code, peekBody(ERROR_BODY).string()))
  val type = body.contentType()
  // A page where a file belongs.
  if (type?.type == "text" || type?.subtype == "json") throw AppException(AppError.Unreachable)
  val head = MediaHead(type?.let { "${it.type}/${it.subtype}" }, body.contentLength().takeIf { it >= 0 })
  to(head).use { out ->
    val buffer = ByteArray(CHUNK)
    var read = 0L
    while (true) {
      val count = try {
        body.byteStream().read(buffer)
      } catch (e: IOException) {
        throw AppException(AppError.Unreachable, e)
      }
      if (count < 0) break
      out.write(buffer, 0, count)
      read += count
      onProgress(read, head.length)
    }
    if (head.length != null && read != head.length) throw AppException(AppError.Unreachable)
  }
  return head
}

/** Sends [bytes] as the only file of a form, and returns the answer. */
suspend fun ServerConnection.sendFile(session: Session, path: List<String>, field: String, name: String, type: String, bytes: ByteArray): String {
  val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart(field, name, bytes.toRequestBody(type.toMediaType())).build()
  val answer = try {
    client.newCall(request(session, path).post(form).build()).answer()
  } catch (e: ServerUnavailable) {
    throw AppException(e.error, e)
  } catch (e: IOException) {
    throw AppException(AppError.Unreachable, e)
  }
  if (answer.foreign || answer.redirect != null) throw AppException(AppError.Unreachable)
  if (answer.code !in 200..299) throw AppException(HttpTransport.errorFor(answer.code, answer.body))
  return answer.body
}

private const val ERROR_BODY = 64 * 1024L
private const val CHUNK = 64 * 1024

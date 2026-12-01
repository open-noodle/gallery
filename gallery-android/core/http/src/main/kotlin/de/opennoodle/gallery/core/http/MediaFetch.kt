package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * All bytes of a picture the server keeps at [path], which cancelling stops fetching. Fails with an [AppException], like a JSON
 * call; an answer that is no picture, or larger than [most], is none.
 */
suspend fun ServerConnection.fetchMedia(
  session: Session,
  path: List<String>,
  query: List<Pair<String, String>> = emptyList(),
  most: Long = 256L shl 20,
): ByteArray = suspendCancellableCoroutine { continuation ->
  val call = client.newCall(media(session, path, query).build())
  continuation.invokeOnCancellation { call.cancel() }
  call.enqueue(object : Callback {
    override fun onFailure(call: Call, e: IOException) =
      continuation.resumeWithException(AppException((e as? ServerUnavailable)?.error ?: AppError.Unreachable, e))

    override fun onResponse(call: Call, response: Response) {
      val bytes = try {
        response.use { it.picture(most) }
      } catch (e: AppException) {
        return continuation.resumeWithException(e)
      } catch (e: IOException) {
        return continuation.resumeWithException(AppException(AppError.Unreachable, e))
      }
      continuation.resume(bytes)
    }
  })
}

private fun Response.picture(most: Long): ByteArray {
  if (code !in 200..299) throw AppException(HttpTransport.errorFor(code, peekBody(ERROR_BODY).string()))
  val type = body.contentType()?.type
  // The server sends what it has no type for as plain bytes.
  if (type == "text" || body.contentType()?.subtype == "json") throw AppException(AppError.Unreachable)
  if (body.contentLength() > most) throw AppException(AppError.Validation("too large"))
  val buffer = Buffer()
  while (body.source().read(buffer, CHUNK) != -1L) if (buffer.size > most) throw AppException(AppError.Validation("too large"))
  return buffer.readByteArray()
}

private const val ERROR_BODY = 64 * 1024L
private const val CHUNK = 64 * 1024L

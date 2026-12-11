package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException

/** Why there is no picture. */
sealed class ImageError(message: String, cause: Throwable? = null) : Exception(message, cause) {
  /** It may be there later: the server did not answer, or the disk failed. [standIn]: another size of it may be shown meanwhile. */
  class Unavailable(cause: Throwable?, internal val standIn: Boolean = true) : ImageError("not now: ${cause?.message}", cause)

  /** It is not there, and not worth asking again until the photo changes. */
  class Missing(cause: Throwable? = null) : ImageError("not there", cause)

  /** The bytes are there and this phone cannot show them. */
  class Undecodable(val format: String?, cause: Throwable? = null) : ImageError("cannot decode ${format ?: "it"}", cause)

  companion object {
    internal fun of(e: Throwable): ImageError = when (e) {
      is ImageError -> e
      is AppException -> when (e.error) {
        AppError.Gone, AppError.Forbidden, AppError.Unsupported, is AppError.Validation -> Missing(e)
        else -> Unavailable(e)
      }
      else -> Unavailable(e)
    }
  }
}

/**
 * When something that failed may be tried again. What is [ImageError.Missing] or cannot be decoded is not, as long as its key is
 * the same; the rest waits longer each time, until the server is back ([recovered]). Any thread.
 */
internal class Retries<K : Any>(private val now: () -> Long, private val limit: Int = 4_096) {
  private class Failure(val attempts: Int, val at: Long)

  private val failed = object : LinkedHashMap<K, Failure>(16, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Failure>) = size > limit
  }

  /** Milliseconds until it may be tried, 0 for now, [NEVER]. */
  fun wait(key: K): Long = synchronized(failed) {
    val failure = failed[key] ?: return 0
    if (failure.at == NEVER) NEVER else maxOf(0, failure.at - now())
  }

  fun failed(key: K, error: ImageError) = synchronized(failed) {
    val attempts = (failed[key]?.attempts ?: 0) + 1
    val at = if (error is ImageError.Unavailable) now() + (FIRST shl minOf(attempts - 1, 5)).coerceAtMost(LONGEST) else NEVER
    failed[key] = Failure(attempts, at)
  }

  fun succeeded(key: K) {
    synchronized(failed) { failed.remove(key) }
  }

  fun recovered() = synchronized(failed) {
    failed.values.removeIf { it.at != NEVER }
    Unit
  }

  fun clear() = synchronized(failed) { failed.clear() }

  companion object {
    const val NEVER = Long.MAX_VALUE
    const val FIRST = 2_000L
    const val LONGEST = 60_000L
  }
}

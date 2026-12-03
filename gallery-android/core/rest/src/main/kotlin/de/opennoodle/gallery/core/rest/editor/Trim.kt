package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.Serializable

/**
 * The kept part of a video, in milliseconds of the original ([lengthMs]). Gallery's alone (`asset_video_trim`, `PUT /assets/{id}/trim`):
 * the original file stays, and the whole length is no trim at all.
 */
@Serializable
data class Trim(val startMs: Long, val endMs: Long, val lengthMs: Long) {
  val isWhole: Boolean get() = startMs <= 0 && endMs >= lengthMs
  val keptMs: Long get() = endMs - startMs

  /** The start moved to [ms], keeping at least [MIN_KEPT_MS] before the end (`TrimManager.setStart`). */
  fun startingAt(ms: Long) = copy(startMs = ms.coerceAtMost(endMs - MIN_KEPT_MS).coerceAtLeast(0))

  /** The end moved to [ms], keeping at least [MIN_KEPT_MS] after the start. */
  fun endingAt(ms: Long) = copy(endMs = ms.coerceAtLeast(startMs + MIN_KEPT_MS).coerceAtMost(lengthMs))

  fun whole() = copy(startMs = 0, endMs = lengthMs)

  companion object {
    const val MIN_KEPT_MS = 1_000L

    /** The server trims nothing shorter (`Video is too short to trim`). */
    const val MIN_LENGTH_MS = 2_000L

    fun whole(lengthMs: Long) = Trim(0, lengthMs, lengthMs)
  }
}

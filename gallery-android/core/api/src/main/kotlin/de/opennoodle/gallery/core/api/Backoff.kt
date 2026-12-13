package de.opennoodle.gallery.core.api

/** When something that failed may be tried again. */
object Backoff {
  const val FIRST = 5_000L
  const val LONGEST = 86_400_000L

  /** What the server rejected it will reject again, unless it was updated. */
  const val REJECTED = 6 * 3_600_000L

  /** 5 s, 20 s, 80 s, … to a day. [tries] are those that failed, this one included. */
  fun wait(tries: Int, first: Long = FIRST): Long = (first shl ((tries - 1).coerceIn(0, 10) * 2)).coerceIn(first, LONGEST)

  /** A clock that was set back is no reason to wait: not before the failure, nor longer than the longest pause. */
  fun isDue(now: Long, failedAt: Long, nextAt: Long) = now >= nextAt || now < failedAt || nextAt - now > LONGEST
}

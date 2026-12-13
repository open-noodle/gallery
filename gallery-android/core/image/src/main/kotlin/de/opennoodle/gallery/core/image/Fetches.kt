package de.opennoodle.gallery.core.image

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.max
import kotlin.math.min

/**
 * How many requests for thumbnails are under way at once, and whose turn is next.
 *
 * One number does not fit: eight at a time get fifty pictures a second from a server that takes 160 ms for each and could answer
 * thirty at once, and are more than a Raspberry Pi works on. So it begins with [least], and grows while the server takes no longer for
 * a picture than with fewer: what grows then is only what is on the way. Where it takes half as long again, requests wait there
 * for each other, and it goes back to what keeps that within bounds. A server that fails is asked half as much.
 *
 * [least] is what browsers and the Flutter app open to a server without HTTP/2. [most] is half of what the client runs for one
 * host, so that calls, sync and uploads always have room. Any thread.
 */
internal class Fetches(private val least: Int = LEAST, private val most: Int = MOST, private val now: () -> Long) {
  private class Turn(val isLater: () -> Boolean) {
    val come = CompletableDeferred<Unit>()
  }

  private val waiting = ArrayList<Turn>()
  private var open = 0
  private var isStarting = true

  /** Milliseconds a picture takes when nothing of ours waits at the server; 0 while that is not known. */
  private var base = 0.0

  // One round.
  private var skip = 0
  private var answers = 0
  private var failures = 0
  private var took = 0L
  private var wasFull = false

  var limit = least
    private set

  /** Those whose [isLater] is true at their turn come after all others, and leave some room for what is wanted next. */
  suspend fun <T> run(isLater: () -> Boolean = { false }, block: suspend () -> T): T {
    enter(isLater)
    val from = now()
    try {
      return block().also { synchronized(this) { ended(now() - from) } }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // That there is no such picture is an answer, but says nothing about how long one takes.
      if (ImageError.of(e) is ImageError.Unavailable) synchronized(this) { ended(null) }
      throw e
    } finally {
      synchronized(this) {
        open--
        next()
      }
    }
  }

  /** Somebody's `isLater` is no longer true. */
  fun changed() = synchronized(this) { next() }

  private suspend fun enter(isLater: () -> Boolean) {
    val turn = Turn(isLater)
    synchronized(this) {
      waiting += turn
      next()
      if (waiting.isNotEmpty()) wasFull = true
    }
    try {
      turn.come.await()
    } catch (e: CancellationException) {
      synchronized(this) {
        // It may have come at the same moment.
        if (!waiting.remove(turn)) {
          open--
          next()
        }
      }
      throw e
    }
  }

  private fun next() {
    while (open < limit && waiting.isNotEmpty()) {
      var at = waiting.indexOfFirst { !it.isLater() }
      if (at < 0) at = if (open < limit - limit / ROOM) 0 else return
      open++
      waiting.removeAt(at).come.complete(Unit)
    }
  }

  /** With the lock. [ms] is null when there was no answer. */
  private fun ended(ms: Long?) {
    if (least == most) return
    // Those asked before the limit changed, and those for whom a connection was made.
    if (skip > 0) {
      skip--
      return
    }
    if (ms == null) failures++ else {
      answers++
      took += ms
    }
    if (answers + failures < limit) return
    val before = limit
    if (failures * 4 >= answers + failures) {
      limit = max(least, limit / 2)
      isStarting = false
    } else {
      val mean = max(1.0, took.toDouble() / answers)
      // With so few nothing waits because of us: the server, or the way to it, is another now.
      if (base == 0.0 || mean < base || limit == least) base = mean
      if (mean > base * SLOWER) {
        limit = max(least, (limit * max(.5, base * SLOWER / mean)).toInt())
        isStarting = false
      } else if (wasFull) {
        limit = min(most, limit + if (isStarting) limit / 2 else max(1, limit / 8))
      }
    }
    if (limit != before) skip = limit
    answers = 0
    failures = 0
    took = 0
    wasFull = false
  }

  companion object {
    const val LEAST = 6
    const val MOST = 32
    private const val SLOWER = 1.5

    /** Of so many places one is kept free of what is for later. */
    private const val ROOM = 4
  }
}

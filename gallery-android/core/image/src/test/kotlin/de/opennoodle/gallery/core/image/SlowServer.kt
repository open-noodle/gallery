package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * A server in virtual time. A request travels [travel] ms, then one of [capacity] requests at a time is worked on for [work] ms, then
 * the answer goes down one line of [bandwidth] bytes per second. Every [failsEvery]th is refused after all that.
 */
internal class SlowServer(
  private val travel: Long,
  private val work: Long = 5,
  capacity: Int = 1_000,
  private val bandwidth: Long = Long.MAX_VALUE,
  private val bytes: Int = 12_000,
  private val failsEvery: Int = 0,
) : ServerImages {
  private val working = Semaphore(capacity)
  private val line = Mutex()
  var open = 0
  var most = 0
  var sent = 0
  var answered = 0
  var cancelled = 0
  val order = ArrayList<String>()

  override suspend fun fetch(location: ImageLocation.Server): ByteArray {
    val number = ++sent
    order += location.path[1]
    most = maxOf(most, ++open)
    try {
      delay(travel)
      working.withPermit { delay(work) }
      line.withLock { delay(bytes * 1_000L / bandwidth) }
      if (failsEvery > 0 && number % failsEvery == 0) throw AppException(AppError.Unreachable)
      answered++
      return ByteArray(bytes)
    } catch (e: CancellationException) {
      cancelled++
      throw e
    } finally {
      open--
    }
  }
}

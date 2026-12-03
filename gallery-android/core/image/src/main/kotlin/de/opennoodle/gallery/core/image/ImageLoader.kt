package de.opennoodle.gallery.core.image

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Bytes of the server's pictures. Fails with an `AppException`, at once while the server is known not to answer. */
fun interface ServerImages {
  suspend fun fetch(location: ImageLocation.Server): ByteArray
}

/** Pictures of this phone's files. Fails with an [ImageError]. Cancelling ends the work. */
fun interface DeviceImages<B : Any> {
  suspend fun load(location: ImageLocation.Device, side: Int, isSquare: Boolean): B
}

/** Blocking. Fails with [ImageError.Undecodable]. Never larger than the picture is; [isSquare] takes the middle of it. */
fun interface ImageDecode<B : Any> {
  fun decode(bytes: ByteArray, side: Int, isSquare: Boolean): B
}

/** [isExact] is false for another size than asked for, shown because the server cannot be asked. */
class Loaded<B : Any>(val picture: B, val isExact: Boolean)

/**
 * Gets pictures: from the phone, the disk cache or the server, whichever [locations] puts first and has it. Any number of callers
 * at a time; cancelling one cancels what only it waited for, a request under way included.
 *
 * A picture that cannot be decoded is dropped from the cache, so a damaged file heals itself. [B] is a bitmap.
 */
class ImageLoader<B : Any>(
  scope: CoroutineScope,
  private val server: ServerImages,
  private val device: DeviceImages<B>,
  private val decode: ImageDecode<B>,
  private val thumbnails: DiskCache,
  private val previews: DiskCache,
  private val preferRemote: () -> Boolean,
  private val io: CoroutineDispatcher,
  private val cpu: CoroutineDispatcher,
  decodes: Int = 2,
  now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
  private val fetching = Fetches(now = now)

  /** Previews and originals, which are large: these neither wait for thumbnails nor say how long one takes. */
  private val fetchingLarge = Fetches(LARGE, LARGE, now)
  private val decoding = Semaphore(decodes)

  private class Flight {
    lateinit var bytes: Deferred<ByteArray>

    /** Of each who waits, whether it is for later. */
    val waiting = ArrayList<() -> Boolean>()
    @Volatile var isSent = false

    val isLater get() = waiting.all { it() }
  }

  private val flights = HashMap<String, Flight>()

  /** What needs no server: null where that would have to be asked, and where [load] says what is wrong. */
  suspend fun near(request: ImageRequest): Loaded<B>? {
    for (location in locations(request, preferRemote())) {
      try {
        val picture = when (location) {
          is ImageLocation.Device -> device.load(location, request.side, request.isSquare)
          is ImageLocation.Server -> decoded(location, cached(location) ?: return null, request)
        }
        return Loaded(picture, isExact = true)
      } catch (e: Exception) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        if (location is ImageLocation.Server) return null
      }
    }
    return null
  }

  /** Fails with an [ImageError]. While [isLater] is true others are asked for first; it may be asked on any thread. */
  suspend fun load(request: ImageRequest, isLater: () -> Boolean = { false }): Loaded<B> {
    var error: ImageError? = null
    for (location in locations(request, preferRemote())) {
      try {
        return Loaded(load(location, request, isLater), isExact = true)
      } catch (e: Exception) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        error = preferred(error, ImageError.of(e))
      }
    }
    // Offline, another size is better than none.
    val photo = request.subject as? ImageSubject.Photo
    if (photo != null && error is ImageError.Unavailable && error.standIn) {
      val asked = locations(request, preferRemote()).filterIsInstance<ImageLocation.Server>().firstOrNull()
      for (other in asked?.let { otherSizes(photo, it) }.orEmpty()) {
        val bytes = cached(other) ?: continue
        return Loaded(runCatching { decoded(other, bytes, request) }.getOrNull() ?: continue, isExact = false)
      }
    }
    throw error ?: ImageError.Missing()
  }

  /** Puts a picture of the server's on the disk, for later. False when it is there already, or has no place there. */
  suspend fun keep(request: ImageRequest): Boolean {
    val location = locations(request, preferRemote = true).filterIsInstance<ImageLocation.Server>().firstOrNull() ?: return false
    val cache = cacheOf(location) ?: return false
    if (withContext(io) { location.cacheKey!! in cache }) return false
    fetched(location) { true }
    return true
  }

  /** Nothing of [photos] is kept any longer, whatever they were asked for by, and nothing that is under way is. */
  suspend fun forget(photos: Collection<ImageSubject.Photo>) {
    for (location in photos.flatMap(::keptAs)) {
      val key = location.cacheKey!!
      synchronized(flights) { flights.remove(key) }?.bytes?.cancelAndJoin()
      withContext(io) { cacheOf(location)?.remove(key) }
    }
  }

  /** Everything kept, and everything under way that would be. Returns when nothing more can come. */
  suspend fun clear() {
    val running = synchronized(flights) { flights.values.toList().also { flights.clear() } }
    running.forEach { it.bytes.cancelAndJoin() }
    withContext(io) {
      thumbnails.clear()
      previews.clear()
    }
  }

  private suspend fun load(location: ImageLocation, request: ImageRequest, isLater: () -> Boolean): B = when (location) {
    is ImageLocation.Device -> device.load(location, request.side, request.isSquare)
    is ImageLocation.Server -> {
      val kept = cached(location)
      val fromCache = if (kept == null) null else try {
        decoded(location, kept, request)
      } catch (_: ImageError.Undecodable) {
        null
      }
      fromCache ?: decoded(location, fetched(location, isLater), request)
    }
  }

  private suspend fun cached(location: ImageLocation.Server): ByteArray? {
    val cache = cacheOf(location) ?: return null
    return withContext(io) { cache.get(location.cacheKey!!) }
  }

  private suspend fun decoded(location: ImageLocation.Server, bytes: ByteArray, request: ImageRequest): B = decoding.withPermit {
    withContext(cpu) {
      try {
        decode.decode(bytes, request.side, request.isSquare)
      } catch (e: ImageError.Undecodable) {
        // What cannot be decoded is not kept, whoever sent it.
        cacheOf(location)?.let { cache -> withContext(io) { cache.remove(location.cacheKey!!) } }
        throw e
      }
    }
  }

  private fun cacheOf(location: ImageLocation.Server): DiskCache? = when {
    location.cacheKey == null -> null
    location.size == ServerSize.Thumbnail -> thumbnails
    location.size == ServerSize.Preview -> previews
    else -> null
  }

  /**
   * Those who want the same bytes share one request. It ends with the last of them: at once while it waits for its turn, and
   * [LINGER] later when it was sent. Ending it costs the connection and the answer, and while photos are added the page it was for
   * is another page a moment later, with the same photos to ask for.
   */
  private suspend fun fetched(location: ImageLocation.Server, isLater: () -> Boolean): ByteArray {
    val key = location.cacheKey ?: return fetch(location, isLater)
    val flight = synchronized(flights) {
      flights.getOrPut(key) {
        Flight().also { flight ->
          flight.bytes = scope.async(start = CoroutineStart.LAZY) {
            fetch(location, { synchronized(flights) { flight.isLater } }) { flight.isSent = true }
              .also { bytes -> cacheOf(location)?.let { withContext(io) { it.put(key, bytes) } } }
          }
        }
      }.also { it.waiting += isLater }
    }
    try {
      fetchesOf(location).changed()
      return flight.bytes.await()
    } catch (e: CancellationException) {
      currentCoroutineContext().ensureActive()
      // The caches were cleared under it: whoever it was for, nothing of theirs is shown any more.
      throw ImageError.Unavailable(e, standIn = false)
    } finally {
      val last = synchronized(flights) {
        flight.waiting -= isLater
        flight.waiting.isEmpty()
      }
      if (last && flight.isSent && !flight.bytes.isCompleted) scope.launch {
        withTimeoutOrNull(LINGER) { flight.bytes.join() }
        leave(key, flight)
      } else if (last) leave(key, flight)
    }
  }

  private fun leave(key: String, flight: Flight) {
    synchronized(flights) {
      // Somebody has come meanwhile.
      if (flight.waiting.isNotEmpty()) return
      if (flights[key] === flight) flights.remove(key)
    }
    flight.bytes.cancel()
  }

  private suspend fun fetch(location: ImageLocation.Server, isLater: () -> Boolean, onSent: () -> Unit = {}): ByteArray =
    fetchesOf(location).run(isLater) {
      onSent()
      server.fetch(location).also { if (it.isEmpty()) throw ImageError.Unavailable(null) }
    }

  private fun fetchesOf(location: ImageLocation.Server) = if (location.size == ServerSize.Thumbnail) fetching else fetchingLarge

  private val ImageRequest.isSquare get() = purpose == ImagePurpose.Cell

  /** What may yet work says more than what will not. */
  private fun preferred(one: ImageError?, other: ImageError) = if (one is ImageError.Unavailable) one else other

  companion object {
    private const val LARGE = 8

    /** As long as a request is not doubted by `Reachability`. */
    const val LINGER = 1_500L
  }
}

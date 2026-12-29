package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue

/** How sharp a tile is: its thumbhash, or a picture with at least [side] pixels on its shorter side. */
enum class TileTier(val side: Int) { Blur(0), Small(96), Medium(320), Large(720) }

/** A picture for one photo, drawn by the screen. [drawer] is whatever the screen hangs on it, such as a paint with its shader. */
class Tile<B : Any> internal constructor(val picture: B, val tier: TileTier, val born: Long, internal val version: Long) {
  var drawer: Any? = null
}

/**
 * A picture per photo, for levels with few of them. The screen asks every frame for what it draws; what nobody asked for lately is
 * not loaded to the end, and is recycled when there is no room. All of it on the main thread, but for the loading.
 *
 * A frame: [best] and [request] for each photo, then [endFrame], which takes a bounded number of finished pictures, so that a
 * burst never lands in one frame.
 *
 * What [near] has does not wait for what only [load] gets: [reach] pictures at a time are on their way from a server, beside the
 * workers, and what is drawn comes before what will be.
 */
class Tiles<B : Any>(
  scope: CoroutineScope,
  private val graphics: PageGraphics<B>,
  private val photos: suspend (List<RowKey>) -> List<ImageSubject.Photo>,
  private val load: suspend (ImageSubject.Photo, side: Int, isLater: () -> Boolean) -> Loaded<B>,
  /** Pictures of thumbhashes. Any thread. */
  private val blur: (HashPixels) -> B,
  private val squares: Squares<B>,
  dispatcher: CoroutineDispatcher,
  private val now: () -> Long,
  workers: Int = 8,
  private val reach: Int = Fetches.MOST,
  /** Null where the server would have to be asked. */
  private val near: suspend (ImageSubject.Photo, side: Int) -> Loaded<B>? = { _, _ -> null },
  /** Any thread: there is something for the next [endFrame]. */
  private val onReady: () -> Unit,
) {
  private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job) + dispatcher)
  private inner class Entry(val row: RowKey) {
    val tiles = arrayOfNulls<Tile<B>>(TileTier.entries.size)
    val busy = BooleanArray(TileTier.entries.size)
    val jobs = arrayOfNulls<Job>(TileTier.entries.size)
    val attempts = IntArray(TileTier.entries.size)
    val retryAt = LongArray(TileTier.entries.size)
    var photo: ImageSubject.Photo? = null
    var isResolved = false
    var isAsking = false

    /** The index [isAsking] asked under: an answer from before the index changed is asked again. */
    var askedIndex = 0
    var asked = 0L

    /** The frame that drew it last. */
    @Volatile var seen = NEVER_SEEN

    /** Tiers wanted before it was known what the photo is. */
    var waiting = 0
  }

  // Main thread.
  private val entries = LongMap<Entry>()
  private val toResolve = ArrayList<Entry>()
  private val loaded = ArrayDeque<Entry>()
  @Volatile private var frame = 0L
  private var used = 0L

  var budget = 224L shl 20

  /** Bytes of the pictures held. */
  val bytes get() = used

  private inner class Work(val entry: Entry, val photo: ImageSubject.Photo, val tier: TileTier) {
    @Volatile var isMissed = false

    /** A frame was drawn without it, as far as is known here. */
    val isLater get() = frame - entry.seen > 1
  }

  private sealed interface Done<E, B> {
    class Found<E, B>(val entries: List<E>, val photos: Map<RowKey, ImageSubject.Photo>?) : Done<E, B>
    class Picture<E, B>(val entry: E, val photo: ImageSubject.Photo, val tier: TileTier, val picture: B?, val error: ImageError?) : Done<E, B>
  }

  private val done = ConcurrentLinkedQueue<Done<Entry, B>>()
  // Both guarded by the first.
  private val queue = ArrayDeque<Work>()
  private val far = ArrayDeque<Work>()
  private var reaching = 0

  private val working = ArrayList<Entry>()
  private val tick = MutableStateFlow(0L)

  init {
    repeat(workers) { this.scope.launch { work() } }
  }

  /** The sharpest picture there is. */
  fun best(snapshot: IndexSnapshot, position: Int): Tile<B>? {
    val entry = entries[id(snapshot, position)] ?: return null
    entry.asked = frame
    for (i in SHARPEST_FIRST) entry.tiles[i]?.let { return it }
    return null
  }

  fun tile(snapshot: IndexSnapshot, position: Int, tier: TileTier): Tile<B>? = entries[id(snapshot, position)]?.tiles?.get(tier.ordinal)

  /** Loads [tier], unless it is there or on its way. [isAhead]: it is not drawn yet, so what is comes first. */
  fun request(snapshot: IndexSnapshot, position: Int, tier: TileTier, isAhead: Boolean = false) {
    val id = id(snapshot, position)
    val entry = entries[id] ?: Entry(snapshot.key(position)).also { entries[id] = it }
    entry.asked = frame
    if (!isAhead) entry.seen = frame
    val at = tier.ordinal
    if (!entry.isResolved) {
      entry.waiting = entry.waiting or (1 shl at)
      if (!entry.isAsking) {
        entry.isAsking = true
        entry.askedIndex = index
        toResolve += entry
      }
    }
    if (entry.photo != null && entry.isResolved) start(entry, tier)
  }

  /** The index changed: what is drawn is asked for anew, and replaced where the picture is another one. */
  fun indexChanged() {
    index++
    entries.forEach { _, entry -> entry.isResolved = false }
  }

  /** How often the index changed. */
  private var index = 0

  /** Takes at most [most] finished pictures. True when another frame is needed: there are more, or those taken now are still to be drawn. */
  fun endFrame(most: Int): Boolean {
    frame++
    if (toResolve.isNotEmpty()) resolve(toResolve.toList()).also { toResolve.clear() }
    var taken = 0
    while (true) {
      val next = done.peek() ?: break
      if (next is Done.Picture && taken >= most) break
      done.poll()
      when (next) {
        is Done.Found -> found(next.entries, next.photos)
        is Done.Picture -> if (take(next)) taken++
      }
    }
    // What is found only says what the photos are, and starts their loads: it never waits behind pictures still to be taken.
    if (taken >= most) {
      val rest = done.iterator()
      while (rest.hasNext()) {
        val next = rest.next()
        if (next !is Done.Found) continue
        rest.remove()
        found(next.entries, next.photos)
      }
    }
    dropForgotten()
    cancelForgotten()
    if (taken > 0) trim()
    if (entries.size > MOST_ENTRIES) dropEntries()
    return taken > 0 || done.isNotEmpty()
  }

  /** The server is back: what failed is tried again as it is asked for. */
  fun recovered() = entries.forEach { _, entry ->
    for (i in entry.retryAt.indices) if (entry.retryAt[i] != Retries.NEVER) {
      entry.retryAt[i] = 0
      entry.attempts[i] = 0
    }
  }

  /** Lets go of what is not on screen, down to [to] bytes, or [most] photos of it. */
  fun trim(to: Long = budget, most: Int = Int.MAX_VALUE) {
    var tries = loaded.size
    var left = most
    while (used > to && tries-- > 0 && left > 0) {
      val entry = loaded.removeFirst()
      if (frame - entry.asked <= 1) {
        loaded.addLast(entry)
        continue
      }
      release(entry)
      entries.remove(id(entry.row))
      left--
    }
  }

  /** Lets every picture go. */
  fun clear() {
    entries.forEach { _, entry ->
      entry.jobs.forEach { it?.cancel() }
      release(entry)
    }
    entries.clear()
    loaded.clear()
    toResolve.clear()
    synchronized(queue) {
      queue.clear()
      far.clear()
    }
    drain()
  }

  @Volatile private var isClosed = false

  fun close() {
    isClosed = true
    scope.cancel()
    clear()
    closed()
  }

  private var closed: () -> Unit = {}

  internal fun onClose(block: () -> Unit) {
    closed = block
  }

  private fun start(entry: Entry, tier: TileTier) {
    val photo = entry.photo ?: return
    val at = tier.ordinal
    val there = entry.tiles[at]
    if (entry.busy[at] || there != null && there.version == photo.version) return
    if (tier == TileTier.Blur && photo.thumbHash == null) return
    if (entry.retryAt[at] > now()) return
    entry.busy[at] = true
    synchronized(queue) { queue.addFirst(Work(entry, photo, tier)) }
    tick.value++
  }

  private fun resolve(batch: List<Entry>) {
    scope.launch {
      val found = try {
        photos(batch.map { it.row }).associateBy { it.ref.row }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        null
      }
      done += Done.Found(batch, found)
      onReady()
    }
  }

  private fun found(batch: List<Entry>, photos: Map<RowKey, ImageSubject.Photo>?) {
    for (entry in batch) {
      entry.isAsking = false
      // The database failed: asked again with the next request.
      if (photos == null) continue
      // Asked before the index changed: the photo may be another one now, and is asked again with the next request.
      if (entry.askedIndex != index) continue
      entry.isResolved = true
      val photo = photos[entry.row]
      if (photo?.version != entry.photo?.version) entry.retryAt.fill(0)
      entry.photo = photo
      val waiting = entry.waiting
      entry.waiting = 0
      for (tier in TileTier.entries) if (waiting and (1 shl tier.ordinal) != 0) start(entry, tier)
    }
  }

  private fun take(next: Done.Picture<Entry, B>): Boolean {
    val entry = next.entry
    val at = next.tier.ordinal
    entry.busy[at] = false
    entry.jobs[at] = null
    if (next.error == null) entry.attempts[at] = 0 else {
      val wait = (Retries.FIRST shl minOf(entry.attempts[at]++, 5)).coerceAtMost(Retries.LONGEST)
      entry.retryAt[at] = if (next.error is ImageError.Unavailable) now() + wait else Retries.NEVER
    }
    val picture = next.picture ?: return false
    if (entries[id(entry.row)] !== entry || entry.photo?.version != next.photo.version) {
      graphics.recycle(picture)
      return false
    }
    if (entry.tiles.all { it == null }) loaded.addLast(entry)
    entry.tiles[at]?.let(::discard)
    // A stand-in has no version, so that the next request is one for the real picture.
    val version = if (next.error == null) next.photo.version else STAND_IN
    entry.tiles[at] = Tile(picture, next.tier, if (next.tier == TileTier.Blur) 0 else now(), version)
    used += graphics.bytes(picture)
    // Pictures of another version are no longer the photo's, however sharp.
    for (i in entry.tiles.indices) entry.tiles[i]?.let {
      if (it.version != next.photo.version && it.version != STAND_IN) {
        entry.tiles[i] = null
        discard(it)
      }
    }
    return true
  }

  /** Loads that have not begun. Those under way are found through their entries. */
  private fun dropForgotten() = synchronized(queue) {
    dropForgotten(queue)
    dropForgotten(far)
  }

  private fun dropForgotten(queue: ArrayDeque<Work>) {
    var i = 0
    while (i < queue.size) {
      val work = queue[i]
      if (frame - work.entry.asked > FORGOTTEN) {
        work.entry.busy[work.tier.ordinal] = false
        queue.removeAt(i)
      } else i++
    }
  }

  private fun cancelForgotten() {
    var i = 0
    synchronized(working) {
      while (i < working.size) {
        val entry = working[i++]
        if (frame - entry.asked > FORGOTTEN) entry.jobs.forEach { it?.cancel() }
      }
    }
  }

  /** Those that came to nothing and are not asked for. */
  private fun dropEntries() {
    val old = ArrayList<Entry>()
    entries.forEach { _, entry -> if (frame - entry.asked > FORGOTTEN && entry.tiles.all { it == null } && entry.busy.none { it } && !entry.isAsking) old += entry }
    old.forEach { entries.remove(id(it.row)) }
  }

  private fun release(entry: Entry) {
    for (i in entry.tiles.indices) entry.tiles[i]?.let {
      entry.tiles[i] = null
      discard(it)
    }
  }

  private fun discard(tile: Tile<B>) {
    used -= graphics.bytes(tile.picture)
    graphics.recycle(tile.picture)
  }

  private suspend fun work() {
    while (true) {
      currentCoroutineContext().ensureActive()
      val seen = tick.value
      val work = synchronized(queue) { take(queue) }
      if (work == null) {
        tick.first { it != seen }
        continue
      }
      perform(work, isFar = false)
      if (work.isMissed) {
        synchronized(queue) { far.addFirst(work) }
        reachOut()
      }
    }
  }

  /** What is drawn first, and of that what was asked for last. */
  private fun take(queue: ArrayDeque<Work>): Work? {
    if (queue.isEmpty()) return null
    val at = queue.indexOfFirst { !it.isLater }
    return queue.removeAt(maxOf(0, at))
  }

  /** Asks the server for what only it has, as far as there is room. */
  private fun reachOut() {
    while (true) {
      val work = synchronized(queue) { (if (reaching < reach) take(far) else null)?.also { reaching++ } } ?: return
      scope.launch {
        try {
          perform(work, isFar = true)
        } finally {
          synchronized(queue) { reaching-- }
        }
        reachOut()
      }
    }
  }

  private suspend fun perform(work: Work, isFar: Boolean) {
    val job = scope.launch { run(work, isFar) }
    synchronized(working) {
      work.entry.jobs[work.tier.ordinal] = job
      working += work.entry
    }
    job.join()
    synchronized(working) { working -= work.entry }
    if (job.isCancelled) {
      work.isMissed = false
      done += Done.Picture(work.entry, work.photo, work.tier, null, null)
      onReady()
    }
  }

  private suspend fun run(work: Work, isFar: Boolean) {
    val photo = work.photo
    var picture: B? = null
    var error: ImageError? = null
    try {
      if (work.tier == TileTier.Blur) {
        picture = photo.thumbHash?.let(Base64Text::decode)?.let { decodeThumbHash(it) }?.let(blur) ?: throw ImageError.Undecodable("thumbhash")
      } else {
        val result = if (isFar) load(photo, work.tier.side) { work.isLater } else near(photo, work.tier.side)
        work.isMissed = result == null
        if (result == null) return
        picture = result.picture
        if (!result.isExact) error = ImageError.Unavailable(null)
        else if (!photo.isLocked && photo.key !in squares) squares.put(photo, graphics.square(picture, Squares.SIDE))
        currentCoroutineContext().ensureActive()
        picture = graphics.toScreen(picture)
      }
      currentCoroutineContext().ensureActive()
    } catch (e: CancellationException) {
      picture?.let(graphics::recycle)
      throw e
    } catch (e: Exception) {
      picture?.let(graphics::recycle)
      picture = null
      error = ImageError.of(e)
    }
    done += Done.Picture(work.entry, photo, work.tier, picture, error)
    // Nobody takes it any more.
    if (isClosed) drain()
    onReady()
  }

  private fun drain() {
    while (true) (done.poll() ?: break).let { if (it is Done.Picture) it.picture?.let(graphics::recycle) }
  }

  private fun id(snapshot: IndexSnapshot, position: Int) = id(snapshot.keyHigh(position), snapshot.keyLow(position))
  private fun id(row: RowKey) = id(row.high, row.low)

  // The database's keys have no high half, and a server's are random: two never meet.
  private fun id(high: Long, low: Long) = if (high == 0L) low else (high * -0x61c8864680b583ebL) xor low or Long.MIN_VALUE

  companion object {
    /** Frames after which a picture nobody asked for is not worth loading. */
    const val FORGOTTEN = 40L
    private const val MOST_ENTRIES = 8_192
    private const val STAND_IN = Long.MIN_VALUE
    private const val NEVER_SEEN = Long.MIN_VALUE / 2
    private val SHARPEST_FIRST = intArrayOf(TileTier.Large.ordinal, TileTier.Medium.ordinal, TileTier.Small.ordinal, TileTier.Blur.ordinal)
  }
}

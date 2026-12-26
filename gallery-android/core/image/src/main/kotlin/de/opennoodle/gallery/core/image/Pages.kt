package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The pages of one screen. The screen asks for what it draws ([get], [want]) on the main thread and is answered at once;
 * [workers] fill what it wants, the page furthest behind first, so the whole screen advances together, and tell it through
 * [onReady]. Nothing is ever keyed by a position: a page is the photos on it, so one that was pushed down by a new photo is still
 * the same page. One index at a time: [indexChanged] says that there is another.
 *
 * What [near] has does not wait for what only [load] gets: workers never wait for a server, and what has to be asked for is on its
 * way beside them, [reach] pictures at a time.
 */
class Pages<B : Any>(
  scope: CoroutineScope,
  private val graphics: PageGraphics<B>,
  /** Of those rows that are there; the others stay a color. */
  private val photos: suspend (List<RowKey>) -> List<ImageSubject.Photo>,
  private val load: suspend (ImageSubject.Photo, side: Int, isLater: () -> Boolean) -> Loaded<B>,
  private val squares: Squares<B>,
  dispatcher: CoroutineDispatcher,
  private val now: () -> Long,
  private val workers: Int = 8,
  private val reach: Int = Fetches.MOST,
  /** Null where the server would have to be asked. */
  private val near: suspend (ImageSubject.Photo, side: Int) -> Loaded<B>? = { _, _ -> null },
  /** Any thread. */
  private val onReady: () -> Unit,
) {
  private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job) + dispatcher)
  private val lock = Any()
  private val retries = Retries<PictureKey>(now)
  private val tick = MutableStateFlow(0L)

  // Main thread.
  private val bySlot = LongMap<Page<B>>()
  private val byContent = HashMap<PageContent, Page<B>>()
  private val all = ArrayList<Page<B>>()
  private var frame = 0L
  private var isWorking = false

  // Guarded by lock.
  private val wanted = ArrayList<Page<B>>()
  private var onScreen = 0
  private var isFast = false
  private var ahead: List<RowKey> = emptyList()
  private var aheadPhotos: List<ImageSubject.Photo>? = null
  private var aheadNext = 0
  private val aheadFar = ArrayDeque<ImageSubject.Photo>()

  /** Pictures on their way from the server. */
  private var reaching = 0

  /** Opaque, between the photos. Another one starts everything anew. Main thread. */
  var background = 0
    set(value) {
      if (field == value) return
      field = value
      clear()
    }

  /** What a photo has whose color is not known. Another one starts everything anew. Main thread. */
  var placeholder = 0
    set(value) {
      if (field == value) return
      field = value
      clear()
    }

  /** While a page flies in nothing is decoded. */
  var hold = false
    set(value) {
      if (field == value) return
      synchronized(lock) { field = value }
      if (!value) wake()
    }

  // Main thread

  /** Always at once; the page fills in later. Slots from [first] on, which may be below 0: cells that stay empty. */
  fun get(geometry: PageGeometry, snapshot: IndexSnapshot, first: Int, until: Int): Page<B> {
    val slot = first * 64L + geometry.id
    bySlot[slot]?.let { if (it.geometry === geometry && it.size == until - first) return it }
    val content = PageContent(geometry, snapshot, first, until)
    val page = byContent[content] ?: Page(content, colors(geometry, snapshot, first, until), graphics, background).also {
      byContent[content] = it
      all += it
    }
    bySlot[slot] = page
    page.slot = slot
    return page
  }

  /** The page when it is there already. */
  fun peek(geometry: PageGeometry, first: Int): Page<B>? = bySlot[first * 64L + geometry.id]?.takeIf { it.geometry === geometry }

  /** Another index: pages go where their photos are now, and what changed on them is drawn anew. */
  fun indexChanged() {
    bySlot.clear()
    synchronized(lock) { for (page in all) page.stale = true }
    wake()
  }

  /**
   * Once per frame: what is on screen first, then the margin. [isFast] means nobody can read it yet. Pages that are not among them
   * go, the ones wanted last first, until all of them together are within [budget] bytes.
   */
  fun want(pages: List<Page<B>>, visible: Int, isFast: Boolean, budget: Long) {
    start()
    frame++
    var same = isFast == this.isFast && visible == onScreen && pages.size == wanted.size
    for (i in pages.indices) {
      pages[i].lastWanted = frame
      if (same && pages[i] !== wanted[i]) same = false
    }
    if (!same) {
      synchronized(lock) {
        for (i in wanted.indices) if (wanted[i].lastWanted != frame) wanted[i].loading.values.forEach { it.cancel() }
        wanted.clear()
        wanted.addAll(pages)
        for (i in wanted.indices) wanted[i].isSeen = i < visible
        onScreen = visible
        this.isFast = isFast
      }
      wake()
    }
    trim(budget)
  }

  /** Rows to make small copies of when there is nothing else to do, the first ones first. Replaces what was asked for before. */
  fun prepare(rows: List<RowKey>) {
    if (rows.isEmpty() && ahead.isEmpty()) return
    start()
    synchronized(lock) {
      ahead = rows
      aheadPhotos = null
      aheadNext = 0
      aheadFar.clear()
    }
    wake()
  }

  /** Takes a newly published picture and starts its fade. */
  fun refresh(page: Page<B>, time: Long) {
    if (page.before != null && time - page.born >= FADE) {
      page.before?.let(graphics::recycle)
      page.before = null
    }
    if (page.shown != null && time - page.born < FADE) return
    val fresh = synchronized(lock) { page.fresh.also { page.fresh = null } } ?: return
    page.before = page.shown
    page.shown = fresh
    page.born = time
  }

  /** For a page that is not on screen yet: it starts complete instead of fading in. */
  fun warm(page: Page<B>, time: Long) {
    refresh(page, time)
    page.born = min(page.born, time - FADE)
  }

  /** Takes a page out of the cache alive, for a fade that outlasts it. [drop] ends it. */
  fun keep(page: Page<B>) {
    forget(page)
    all.remove(page)
  }

  fun drop(page: Page<B>) = synchronized(lock) { kill(page) }

  /** There is a picture of it, if not yet taken. */
  fun isThere(page: Page<B>): Boolean = page.shown != null || synchronized(lock) { page.fresh != null }

  /** [refresh] would take a new picture. */
  fun isFresh(page: Page<B>): Boolean = synchronized(lock) { page.fresh != null }

  /** It fades, or is about to. */
  fun isArriving(page: Page<B>): Boolean = page.before != null || synchronized(lock) { page.fresh != null }

  /** Whether everything that is wanted is there. */
  val isReady: Boolean get() = synchronized(lock) { wanted.all { it.left == 0 && !it.dirty && !it.publishing } }

  /** The server is back: what failed is tried again now. */
  fun recovered() {
    retries.recovered()
    wake()
  }

  /** Lets every picture go. What is wanted then starts anew. */
  fun clear() {
    synchronized(lock) {
      wanted.clear()
      for (page in all) kill(page)
    }
    bySlot.clear()
    byContent.clear()
    all.clear()
  }

  fun close() {
    scope.cancel()
    clear()
    closed()
  }

  private var closed: () -> Unit = {}

  internal fun onClose(block: () -> Unit) {
    closed = block
  }

  private fun colors(geometry: PageGeometry, snapshot: IndexSnapshot, first: Int, until: Int): IntArray {
    val rows = (until - first + geometry.cols - 1) / geometry.cols
    return IntArray(geometry.cols * rows) { cell ->
      val slot = if (geometry.rtl) cell - cell % geometry.cols + geometry.cols - 1 - cell % geometry.cols else cell
      if (first + slot in 0 until until) snapshot.colors[first + slot].let { if (it == 0) placeholder else it } else 0
    }
  }

  private fun trim(budget: Long) {
    var used = 0L
    for (i in all.indices) used += bytes(all[i])
    // A few at a time: the GPU lets go of them in the frame they are recycled in.
    var most = MOST_RECYCLED
    while (used > budget && most-- > 0) {
      var oldest: Page<B>? = null
      for (i in all.indices) all[i].let { if (it.lastWanted != frame && bytes(it) > 0 && it.lastWanted < (oldest?.lastWanted ?: Long.MAX_VALUE)) oldest = it }
      val page = oldest ?: return
      used -= bytes(page)
      forget(page)
      all.remove(page)
      drop(page)
    }
    // Pages without pictures cost a little too.
    if (all.size > MOST_PAGES) for (i in all.indices.reversed()) if (frame - all[i].lastWanted > MOST_PAGES) {
      forget(all[i])
      drop(all.removeAt(i))
    }
  }

  private fun bytes(page: Page<B>): Long {
    val pictures = (if (page.shown != null) 1 else 0) + (if (page.before != null) 1 else 0) + (if (page.canvas != null) 1 else 0) + (if (page.fresh != null) 1 else 0)
    return page.width * page.height * 4L * pictures
  }

  private fun forget(page: Page<B>) {
    byContent.remove(page.content, page)
    // Only this one's: the others are those the frame that is planned now will draw.
    if (bySlot[page.slot] === page) bySlot.remove(page.slot)
  }

  /** With the lock. */
  private fun kill(page: Page<B>) {
    if (page.dead) return
    page.dead = true
    page.loading.values.forEach { it.cancel() }
    for (picture in listOfNotNull(page.shown, page.before, page.fresh, page.tiny)) graphics.recycle(picture)
    page.shown = null
    page.before = null
    page.drawn = null
    page.fresh = null
    releaseCanvas(page)
  }

  /** With the lock. A canvas somebody draws into goes when they are done. */
  private fun releaseCanvas(page: Page<B>) {
    if (page.drawing > 0 || page.publishing) return
    page.canvas?.recycle()
    page.canvas = null
  }

  // Workers

  private fun start() {
    if (isWorking) return
    isWorking = true
    repeat(workers) { scope.launch { work() } }
  }

  private fun wake() {
    tick.value++
  }

  private sealed interface Task<B : Any> {
    class Publish<B : Any>(val page: Page<B>) : Task<B>
    class Base<B : Any>(val page: Page<B>) : Task<B>
    class Check<B : Any>(val page: Page<B>) : Task<B>
    class Cell<B : Any>(val page: Page<B>, val slot: Int, val photo: ImageSubject.Photo, val epoch: Int) : Task<B>
    class LookAhead<B : Any>(val rows: List<RowKey>) : Task<B>
    class Square<B : Any>(val photo: ImageSubject.Photo, val rows: List<RowKey>) : Task<B>
  }

  private suspend fun work() {
    while (true) {
      currentCoroutineContext().ensureActive()
      val seen = tick.value
      reachOut()
      val task = synchronized(lock) { pick() }
      if (task == null) {
        val due = synchronized(lock) { due() }
        if (due == null) tick.first { it != seen } else withTimeoutOrNull(due) { tick.first { it != seen } }
        continue
      }
      when (task) {
        is Task.Publish -> publish(task.page)
        is Task.Base -> base(task.page)
        is Task.Check -> check(task.page)
        is Task.Cell -> cell(task.page, task.slot, task.photo, task.epoch)
        is Task.LookAhead -> lookAhead(task.rows)
        is Task.Square -> square(task.photo, task.rows)
      }
    }
  }

  private fun waitOf(page: Page<B>): (Int) -> Long = { slot -> page.photos?.get(slot)?.let { retries.wait(it.key) } ?: Retries.NEVER }

  private fun isDue(page: Page<B>, time: Long) = page.dirty && !page.publishing && page.based &&
    (page.left == 0 || !page.quiet && time - page.published > FADE)

  /** What nobody sees yet is drawn once early and once whole: every picture in between is one more for the GPU. */
  private fun waits(index: Int) = index >= onScreen && wanted[index].left > 0 && wanted[index].hasPublished

  /** With the lock. */
  private fun pick(): Task<B>? {
    val time = now()
    for (i in wanted.indices) {
      val page = wanted[i]
      if (!isDue(page, time) || waits(i)) continue
      page.publishing = true
      page.dirty = false
      return Task.Publish(page)
    }
    if (isFast || hold) return null
    for (page in wanted) if (!page.based && !page.basing) {
      page.basing = true
      return Task.Base(page)
    }
    for (page in wanted) if (page.stale && page.based && !page.checking) {
      page.checking = true
      page.stale = false
      return Task.Check(page)
    }
    // What is on screen, and only then the margin.
    for (from in 0..1) {
      var best: Page<B>? = null
      for (i in (if (from == 0) 0 until min(onScreen, wanted.size) else min(onScreen, wanted.size) until wanted.size)) {
        val page = wanted[i]
        if (page.based && page.hasMore(waitOf(page)) && page.untried() > (best?.untried() ?: -2f)) best = page
      }
      while (best != null) {
        val slot = best.take(waitOf(best))
        if (slot < 0) break
        val photo = best.photos!![slot]
        if (photo != null) {
          best.drawing++
          return Task.Cell(best, slot, photo, best.epoch)
        }
      }
    }
    for (page in wanted) if (!page.based) return null
    val rows = ahead
    val ready = aheadPhotos
    if (rows.isNotEmpty() && ready == null) {
      aheadPhotos = emptyList()
      return Task.LookAhead(rows)
    }
    while (ready != null && aheadNext < ready.size) {
      val photo = ready[aheadNext++]
      if (!photo.isLocked && !squares.has(photo) && retries.wait(photo.key) == 0L) return Task.Square(photo, rows)
    }
    return null
  }

  /** With the lock: in how long there may be something to do without anything happening. */
  private fun due(): Long? {
    val time = now()
    var least = Long.MAX_VALUE
    for (i in wanted.indices) {
      val page = wanted[i]
      if (page.dirty && !page.publishing && page.based && !waits(i)) least = min(least, max(1, page.published + FADE + 1 - time))
      if (!isFast && !hold) for (slot in page.failed) waitOf(page)(slot).let { if (it != Retries.NEVER) least = min(least, max(1, it)) }
    }
    return least.takeIf { it != Long.MAX_VALUE }
  }

  /** Asks the server for what only it has, as far as there is room: what is on screen, the margin, small copies for later. */
  private fun reachOut() {
    while (true) {
      val task = synchronized(lock) { (if (reaching < reach) pickFar() else null)?.also { reaching++ } } ?: return
      scope.launch {
        try {
          when (task) {
            is Task.Cell -> {
              synchronized(lock) { task.page.drawing++ }
              cell(task.page, task.slot, task.photo, task.epoch, isFar = true)
            }
            is Task.Square -> square(task.photo, task.rows, isFar = true)
            else -> Unit
          }
        } finally {
          synchronized(lock) { reaching-- }
        }
        wake()
      }
    }
  }

  /** With the lock. */
  private fun pickFar(): Task<B>? {
    if (isFast || hold) return null
    for (from in 0..1) {
      var best: Page<B>? = null
      for (i in (if (from == 0) 0 until min(onScreen, wanted.size) else min(onScreen, wanted.size) until wanted.size)) {
        val page = wanted[i]
        if (page.based && page.unasked() > (best?.unasked() ?: 0f)) best = page
      }
      val photos = best?.photos ?: continue
      val slot = best.far.removeFirst()
      return Task.Cell(best, slot, photos[slot] ?: continue, best.epoch)
    }
    if (wanted.any { it.left > it.loading.size || !it.based }) return null
    return aheadFar.removeFirstOrNull()?.let { Task.Square(it, ahead) }
  }

  private suspend fun base(page: Page<B>) {
    val slots = page.content
    val found = try {
      val rows = (0 until page.size).mapNotNull(slots::key)
      photos(rows).associateBy { it.ref.row }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // The database failed. The page stays its colors for now.
      delay(Retries.FIRST)
      return synchronized(lock) { page.basing = false }
    }
    val list = Array(page.size) { slots.key(it)?.let(found::get) }
    val made = if (page.canvas == null) graphics.canvas(page.width, page.height, page.background) else null
    val canvas = synchronized(lock) {
      if (!page.dead) {
        if (page.canvas == null) page.canvas = made
        page.drawing++
        page.canvas
      } else null
    } ?: return made?.recycle() ?: Unit
    // It covers the colors that are drawn under a page that has none of its pictures, so it has them itself.
    val isNew = canvas === made
    var seen = 0
    for (slot in 0 until page.size) {
      val left = page.geometry.left(slot)
      val top = page.geometry.top(slot)
      val side = page.geometry.cell
      val tall = page.tall(slot)
      if (isNew) page.color(slot).let { if (it != 0) canvas.fill(left, top, side, tall, it) }
      val photo = list[slot] ?: continue
      val known = squares.use(photo) {
        canvas.photo(left, top, side, tall, it)
        graphics.shorterSide(it)
      }
      if (known != null) {
        seen++
        if (known >= side - 4) page.done[slot] = true
        continue
      }
      val hash = if (side > HASH_FROM) photo.thumbHash?.let(Base64Text::decode)?.let { decodeThumbHash(it, 16) } else null
      if (hash != null) canvas.hash(left, top, side, tall, hash)
    }
    synchronized(lock) {
      page.drawing--
      page.basing = false
      if (page.dead) return releaseCanvas(page)
      page.photos = list
      page.based = true
      // What is not there needs nothing more.
      for (slot in list.indices) {
        if (list[slot] == null) page.done[slot] = true
        if (page.done[slot]) page.left--
      }
      if (page.left == 0) page.dirty = true
      // Flat cells look exactly like the placeholder, so the first thing worth showing is a first batch of photos.
      if (page.geometry.cell > HASH_FROM || seen > 0) page.dirty = true else page.published = now() - FADE / 2
    }
    wake()
  }

  /** Whether the photos on the page are still those drawn. */
  private suspend fun check(page: Page<B>) {
    val before = synchronized(lock) { page.photos }
    val found = try {
      photos((0 until page.size).mapNotNull(page.content::key)).associateBy { it.ref.row }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      delay(Retries.FIRST)
      null
    }
    synchronized(lock) {
      page.checking = false
      // Not looked at is not the same.
      if (found == null) page.stale = true
      if (found == null || before == null || page.dead) return
      val now = Array(page.size) { slot -> page.content.key(slot)?.let(found::get) }
      if (now.indices.any { now[it]?.version != before[it]?.version }) {
        page.loading.values.forEach { it.cancel() }
        page.restart()
      } else {
        // The same pictures, perhaps from elsewhere now.
        page.photos = now
      }
    }
    wake()
  }

  private suspend fun cell(page: Page<B>, slot: Int, photo: ImageSubject.Photo, epoch: Int, isFar: Boolean = false) {
    // Through a holder: what a cancelled coroutine returns is lost, and it is a bitmap.
    val arrived = AtomicReference<Loaded<B>>()
    val failure = AtomicReference<ImageError>()
    val isMissed = AtomicBoolean()
    val loading = scope.launch(start = CoroutineStart.LAZY) {
      try {
        // Its square is kept for every level, so it never has less than that holds: the nearer ones would show it enlarged.
        val side = maxOf(Squares.SIDE, ceil(page.geometry.cell).toInt())
        val picture = if (isFar) load(photo, side) { !page.isSeen } else near(photo, side)
        arrived.set(picture)
        isMissed.set(picture == null)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        failure.set(ImageError.of(e))
      }
    }
    synchronized(lock) { if (page.dead) loading.cancel() else page.loading[slot] = loading }
    var loaded: Loaded<B>? = null
    var error: ImageError? = null
    var wasCancelled = false
    try {
      loading.join()
      loaded = arrived.getAndSet(null)
      if (loaded == null && !isMissed.get()) throw failure.get() ?: CancellationException("cancelled")
      val canvas = synchronized(lock) { page.canvas.takeIf { !page.dead } }
      if (loaded != null) canvas?.photo(page.geometry.left(slot), page.geometry.top(slot), page.geometry.cell, page.tall(slot), loaded.picture)
      if (loaded == null) Unit
      else if (!loaded.isExact) error = ImageError.Unavailable(null)
      else if (!photo.isLocked && photo.key !in squares) squares.put(photo, graphics.square(loaded.picture, Squares.SIDE))
    } catch (e: CancellationException) {
      currentCoroutineContext().ensureActive()
      wasCancelled = true
    } catch (e: Exception) {
      error = ImageError.of(e)
    } finally {
      loaded?.let { graphics.recycle(it.picture) }
      loading.cancel()
      loading.invokeOnCompletion { arrived.getAndSet(null)?.let { graphics.recycle(it.picture) } }
      synchronized(lock) {
        page.drawing--
        page.loading.remove(slot)
        if (page.dead) releaseCanvas(page)
      }
    }
    if (error != null) retries.failed(photo.key, error) else if (loaded != null) retries.succeeded(photo.key)
    synchronized(lock) {
      // A page that was started anew meanwhile counts for itself.
      if (page.dead || page.epoch != epoch) return@synchronized
      if (wasCancelled) page.putBack(slot)
      else if (loaded == null && error == null) page.far.addLast(slot)
      else {
        page.left--
        if (error == null) page.done[slot] = true else page.failed += slot
        page.dirty = true
      }
    }
    wake()
  }

  private fun publish(page: Page<B>) {
    val (canvas, isLast) = synchronized(lock) { page.canvas to (page.left == 0) }
    val picture = canvas?.snapshot()
    synchronized(lock) {
      page.publishing = false
      page.published = now()
      if (page.dead) {
        picture?.let(graphics::recycle)
        return releaseCanvas(page)
      }
      if (picture == null) return
      page.fresh?.let(graphics::recycle)
      page.fresh = picture
      page.hasPublished = true
      if (isLast && page.left == 0) {
        page.quiet = false
        page.isComplete = true
        // What may still come needs the rest of the page.
        if (page.failed.none { waitOf(page)(it) != Retries.NEVER }) releaseCanvas(page)
      }
    }
    onReady()
  }

  private suspend fun lookAhead(rows: List<RowKey>) {
    val found = try {
      photos(rows)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return
    }
    synchronized(lock) { if (ahead === rows) aheadPhotos = found }
    wake()
  }

  private suspend fun square(photo: ImageSubject.Photo, rows: List<RowKey>, isFar: Boolean = false) {
    try {
      val loaded = if (isFar) load(photo, Squares.SIDE) { true } else near(photo, Squares.SIDE)
      if (loaded == null) return synchronized(lock) { if (ahead === rows) aheadFar.addLast(photo) }
      if (loaded.isExact) squares.put(photo, graphics.square(loaded.picture, Squares.SIDE))
      graphics.recycle(loaded.picture)
    } catch (e: CancellationException) {
      currentCoroutineContext().ensureActive()
    } catch (e: Exception) {
      retries.failed(photo.key, ImageError.of(e))
    }
  }

  companion object {
    const val FADE = 320L

    /** Smaller cells are too small for a blur to say more than their color: one step from color to photo. */
    const val HASH_FROM = 90
    private const val MOST_PAGES = 256
    private const val MOST_RECYCLED = 2
  }
}

/**
 * 64 px squares of photos seen lately, so another density starts from pictures and not from colors. Two bytes a pixel: 64 MB are
 * 8,192 of them, several screens of the densest level. Those seen before are in [disk], also after a restart. Any thread; [write]
 * runs what takes longer.
 */
class Squares<B : Any>(
  private val graphics: PageGraphics<B>,
  budget: Long = 64L shl 20,
  private val disk: SquareStore? = null,
  private val write: (() -> Unit) -> Unit = { it() },
) {
  private val cache = MemoryCache<PictureKey, B>(budget, graphics::bytes, graphics::recycle)
  private val pending = AtomicInteger()

  /** Moves when everything is let go, so nothing of before is written after. */
  private val epoch = AtomicInteger()

  val bytes: Long get() = cache.used

  operator fun contains(key: PictureKey) = key in cache

  /** In memory or on the disk. The first time it reads the disk's list. */
  fun has(photo: ImageSubject.Photo): Boolean = photo.key in cache || disk != null && SquareId.of(photo)?.let { it in disk } == true

  fun <T> use(key: PictureKey, block: (B) -> T): T? = cache.use(key, block)

  /** From memory, else from the disk. Blocking. */
  fun <T> use(photo: ImageSubject.Photo, block: (B) -> T): T? {
    cache.use(photo.key, block)?.let { return it }
    val store = disk ?: return null
    val id = SquareId.of(photo) ?: return null
    val pixels = ByteArray(BYTES)
    if (!store.get(id, pixels)) return null
    val square = graphics.unpack(pixels) ?: return null
    if (!cache.put(photo.key, square)) graphics.recycle(square)
    return cache.use(photo.key, block)
  }

  fun put(photo: ImageSubject.Photo, square: B) {
    val store = disk
    if (store != null) SquareId.of(photo)?.let { id -> keep(store, id, square) }
    if (!cache.put(photo.key, square)) graphics.recycle(square)
  }

  private fun keep(store: SquareStore, id: SquareId, square: B) {
    // A fast scroll makes more of them than a disk takes; those are made again when they are seen again.
    if (pending.get() >= MOST_PENDING) return
    val pixels = graphics.pack(square) ?: return
    val now = epoch.get()
    pending.incrementAndGet()
    write {
      try {
        if (epoch.get() == now) store.put(id, pixels)
      } finally {
        pending.decrementAndGet()
      }
    }
  }

  fun trim(to: Long) = cache.trim(to)

  /** Out of memory; they are still on the disk. */
  fun clear() = cache.clear()

  /** Of [photos], whatever they were kept under: neither in memory nor on the disk, nor written later. Blocking. */
  fun forget(photos: Collection<ImageSubject.Photo>) {
    epoch.incrementAndGet()
    cache.clear()
    val store = disk ?: return
    for (photo in photos) SquareId.of(photo.copy(isLocked = false))?.let(store::remove)
  }

  /** The disk too. Blocking. */
  fun wipe() {
    epoch.incrementAndGet()
    cache.clear()
    disk?.clear()
  }

  companion object {
    const val SIDE = 64
    const val BYTES = SIDE * SIDE * 2
    private const val MOST_PENDING = 256
  }
}

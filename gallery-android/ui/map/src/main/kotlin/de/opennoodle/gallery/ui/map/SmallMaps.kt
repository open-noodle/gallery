package de.opennoodle.gallery.ui.map

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** A small map to draw, [width] times [height] dp. */
internal data class SmallMap(val style: String, val position: MapPosition, val width: Int, val height: Int, val density: Float)

/** What draws small maps, for one density. */
internal interface MapDrawer {
  /** One at a time: the next only once this one is [done]. Null: it could not. Never told before this returns. */
  fun draw(map: SmallMap, done: (ImageBitmap?) -> Unit)

  /** It draws no more, and tells of nothing. */
  fun end()
}

/**
 * Draws the small maps one after the other, all with one drawer. Each drawer has a thread of its own, and once it is garbage the main thread
 * takes it down and waits for that thread: 9 ms for each on a Pixel 11, for all that have piled up, and whenever memory is collected. That is
 * often in the swipe that opens the details of a photo, as making them is what fills it (#1532). Main thread.
 */
internal class SmallMaps(private val make: (density: Float) -> MapDrawer?) {
  private val turn = Mutex()
  private var drawer: MapDrawer? = null
  private var density = 0f

  /** What the drawer is at, also when nobody waits for it any more. */
  private var drawn: CompletableDeferred<ImageBitmap?>? = null

  /** How many wait for their turn. */
  private val behind = MutableStateFlow(0)

  suspend fun picture(map: SmallMap): ImageBitmap? {
    var most = TURN_MS
    while (true) {
      myTurn {
        val result = begin(map) ?: return null
        if (isDone(result, most)) {
          val picture = result.await()
          // One that failed would fail again: it keeps the error of its style.
          if (picture == null) drop() else drawn = null
          return picture
        }
        // Without the server it may never end, while those behind it are in the cache. After them it is tried again, for a little longer.
        drop()
        most = 2 * TURN_MS
      }
    }
  }

  private suspend inline fun myTurn(act: () -> Unit) {
    behind.value++
    var isWaiting = true
    try {
      turn.withLock {
        behind.value--
        isWaiting = false
        act()
      }
    } finally {
      if (isWaiting) behind.value--
    }
  }

  /** Null where no map can be drawn at all. */
  private suspend fun begin(map: SmallMap): CompletableDeferred<ImageBitmap?>? {
    // It can't be stopped half way, only be left.
    drawn?.let { left -> if (withTimeoutOrNull(PATIENCE_MS) { left.await() } == null) drop() }
    if (density != map.density) drop()
    val one = drawer ?: make(map.density)?.also {
      drawer = it
      density = map.density
    } ?: return null
    val result = CompletableDeferred<ImageBitmap?>()
    drawn = result
    one.draw(map) { result.complete(it) }
    return result
  }

  /** False: it had its time, and others wait. With nobody behind it, it takes as long as it needs. */
  private suspend fun isDone(result: Job, most: Long): Boolean = coroutineScope {
    val others = launch {
      delay(most)
      behind.first { it > 0 }
    }
    select {
      result.onJoin { true }
      others.onJoin { false }
    }.also { others.cancel() }
  }

  /** Nothing is kept of the places that were drawn. */
  fun clear() = drop()

  private fun drop() {
    drawer?.end()
    drawer = null
    drawn?.complete(null)
    drawn = null
  }

  private companion object {
    /** For one that nobody waits for any more. */
    const val PATIENCE_MS = 300L

    /** For one that others wait behind. */
    const val TURN_MS = 3_000L
  }
}

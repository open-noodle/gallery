package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The video of a window that is being made again (a turn), until the next window takes it: it plays on in between. One nobody
 * takes is released soon, so that nothing plays unseen. It outlives the window, and holds nothing of it. Main thread.
 */
class KeptClip(private val scope: CoroutineScope) {
  /** [waits]: paused only because the app was away or something held it; it is to play. */
  class Kept(val clip: Clip, val photo: AssetRef, val original: Boolean, val muted: Boolean, val waits: Boolean)

  private var kept: Kept? = null
  private var limit: Job? = null

  /** From the window that goes. */
  fun put(kept: Kept) {
    release()
    kept.clip.detach()
    this.kept = kept
    limit = scope.launch {
      delay(LIMIT_MS)
      release()
    }
  }

  /** For the window that shows [photo] now, from the same file; anything else kept is released. */
  fun take(photo: AssetRef, original: Boolean): Kept? {
    val now = kept ?: return null
    if (now.photo != photo || now.original != original) {
      release()
      return null
    }
    forget()
    return now
  }

  fun isFor(row: RowKey): Boolean = kept?.photo?.row == row

  /** [photo] is the one open: another's video goes. */
  fun only(photo: AssetRef) {
    if (kept != null && kept?.photo != photo) release()
  }

  fun release() {
    val now = kept ?: return
    forget()
    now.clip.release()
  }

  private fun forget() {
    kept = null
    limit?.cancel()
    limit = null
  }

  private companion object {
    const val LIMIT_MS = 5_000L
  }
}

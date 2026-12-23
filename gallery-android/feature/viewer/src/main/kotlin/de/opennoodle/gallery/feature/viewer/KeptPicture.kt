package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.RowKey

/** What a loaded picture is: as sharp as [purpose], made for [side] pixels on its shorter side, of the photo's content [version]. */
data class PictureMade(val purpose: ImagePurpose, val side: Int, val version: Long)

/**
 * The picture of the open photo while its window is made again (a turn): the next window shows it from its first frame. It outlives the
 * window, and holds nothing of it. Main thread.
 */
class KeptPicture {
  /** [color]: the photo's own, as its list has it. [made]: what the bitmap is, for the next window not to load it again. */
  class Kept(val row: RowKey, val bitmap: Bitmap, val color: Int, val made: PictureMade? = null)

  private var kept: Kept? = null

  /** From the window that goes, which leaves the bitmap alone from now on. */
  fun put(kept: Kept) {
    release()
    this.kept = kept
  }

  /** For the window that opens on [row], whose it is from now on; another photo's goes. */
  fun take(row: RowKey): Kept? {
    val now = kept?.takeIf { it.row == row }
    if (now == null) release()
    kept = null
    return now
  }

  fun release() {
    kept?.bitmap?.recycle()
    kept = null
  }
}

package de.opennoodle.gallery.core.image

import android.app.ActivityManager
import android.content.Context

/**
 * How much memory pictures take while they are looked at, by how much the phone has: it is mostly the GPU's. Only one kind is
 * shown at a time, so the other one gives way: pages keep [screens] screens, or one while photos are drawn one by one.
 */
class ImageBudgets(val tiles: Long, val squares: Long, private val screens: Int) {
  /** [inUse]: pages are what is shown, or about to be. */
  fun pages(width: Int, height: Int, inUse: Boolean): Long = (if (inUse) screens else 1) * width * height * 4L

  /** What tiles keep while pages are shown. */
  val idleTiles: Long get() = tiles / 4

  companion object {
    /** 4 GB phones say they have less, some of it being the system's. */
    private const val SMALL = 4_500L shl 20

    fun of(totalBytes: Long, isLowMemory: Boolean): ImageBudgets = when {
      isLowMemory -> ImageBudgets(tiles = 48L shl 20, squares = 8L shl 20, screens = 3)
      totalBytes <= SMALL -> ImageBudgets(tiles = 80L shl 20, squares = 12L shl 20, screens = 4)
      else -> ImageBudgets(tiles = 128L shl 20, squares = 24L shl 20, screens = 5)
    }

    internal fun of(context: Context): ImageBudgets {
      val manager = context.getSystemService(ActivityManager::class.java)
      val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
      return of(info.totalMem, manager.isLowRamDevice)
    }
  }
}

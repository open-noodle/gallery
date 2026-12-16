package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap

/** What the Cleanup widget tests draw: the mockup's numbers (`specs/mockups/2026-12-15-native-widgets-ideas.html`, `#w-cleanup`). */
internal object CleanupData {
  /** Tuesday 15 December 2026, 11:00 UTC. */
  const val NOW = 1_797_332_400_000L

  const val HOUR = 3_600_000L
  const val DAY = 24 * HOUR

  /** Two hours before [NOW]. */
  const val FETCHED = NOW - 2 * HOUR

  val hogs = ShelfWriter.fileOf(id(70))
  val shots = ShelfWriter.fileOf(id(71))
  val blurry = ShelfWriter.fileOf(id(72))

  /** 1.8 GiB in all: large videos the most, then duplicates and bursts; screenshots and blurry ones smaller. */
  val full = ShelfCleanup(
    FETCHED, 1_949_093_069,
    listOf(
      ShelfCleanupQueue("space_hogs", 6, 1_288_490_189, picture = hogs),
      ShelfCleanupQueue("bursts", 14, 157_286_400),
      ShelfCleanupQueue("screenshots", 52, 83_886_080, picture = shots),
      ShelfCleanupQueue("duplicates", 12, 314_572_800),
      ShelfCleanupQueue("blurry", 38, 104_857_600, picture = blurry),
    ),
  )

  /** Every queue answered, none with anything in it. */
  val nothing = ShelfCleanup(FETCHED, 0, ShelfCleanup.known.map { ShelfCleanupQueue(it, 0) })

  fun contents(cleanup: ShelfCleanup?) = ShelfContents.Ready(Shelf(NOW - 60_000, anna.local, cleanup = cleanup))

  fun plan(family: String, cleanup: ShelfCleanup? = full, now: Long = NOW) = CleanupPlanner.plan(contents(cleanup), family, now)

  /** A picture for each queue's first photo. */
  fun pictures(): Map<String, Bitmap> = mapOf(
    hogs to bitmap(120, 90, 0xFFE07A3A.toInt()),
    shots to bitmap(90, 120, 0xFF5A8FD8.toInt()),
    blurry to bitmap(120, 90, 0xFF7FB069.toInt()),
  )
}

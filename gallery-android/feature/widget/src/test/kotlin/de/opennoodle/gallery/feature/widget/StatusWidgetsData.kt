package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import de.opennoodle.gallery.core.model.RemoteId

/** What the pulse and backup tests draw: the mockup's Spaces and backup (`specs/mockups/2026-12-15-native-widgets-ideas.html`). */
internal object StatusData {
  /** 2027-01-15 08:00 UTC. */
  const val NOW = 1_800_000_000_000L
  const val HOUR = 3_600_000L

  private fun cell(n: Int, space: Int) = ShelfPhoto(id(n), "$n.jpg", "asset?id=${id(n)}&in=space:${id(space)}")

  private fun space(n: Int, name: String, facts: ShelfFacts) = Triple(ShelfCollection("space:${id(n)}", name, "space", "spaces"), "space:${id(n)}", facts)

  val family = space(
    60, "Family",
    ShelfFacts(
      "Family", "blue", 412, cell(9, 60), newCount = 23, lastContributor = ShelfContributor(id(1002), "Ana", "red"), lastActivityAt = NOW - 2 * HOUR,
      recent = listOf(cell(10, 60), cell(11, 60), cell(12, 60), cell(13, 60)),
    ),
  )
  val climbing = space(
    61, "Climbing crew",
    ShelfFacts("Climbing crew", "green", 90, cell(20, 61), newCount = 8, lastContributor = ShelfContributor(id(1003), "Tom"), lastActivityAt = NOW - 24 * HOUR, recent = listOf(cell(21, 61))),
  )
  val wedding = space(62, "Wedding 2026", ShelfFacts("Wedding 2026", "purple", 300, cell(30, 62), newCount = 41, lastActivityAt = NOW - 3 * 24 * HOUR))
  val garden = space(63, "Garden", ShelfFacts("Garden", "yellow", 50, cell(40, 63), newCount = 0, lastActivityAt = NOW - 5 * HOUR))
  val trip = space(64, "Trip", ShelfFacts("Trip", "orange", 612, cell(50, 64), newCount = 612, neverOpened = true, lastActivityAt = NOW - 4 * 24 * HOUR))
  val books = space(65, "Book club", ShelfFacts("Book club", "red", 12, cell(60, 65), newCount = 0, lastActivityAt = NOW - 12 * 24 * HOUR))

  fun shelf(vararg spaces: Triple<ShelfCollection, String, ShelfFacts>, backup: ShelfBackup? = null) = ShelfContents.Ready(
    Shelf(NOW - 60_000, anna.local, collections = spaces.map { it.first }, facts = spaces.associate { it.second to it.third }, backup = backup),
  )

  val spaces = shelf(family, climbing, wedding, garden, trip, books)

  fun pulse(source: WidgetSource, family: String, contents: ShelfContents = spaces) = PulsePlanner.plan(source, contents, family, NOW)

  val Triple<ShelfCollection, String, ShelfFacts>.source get() = first.source

  /** A picture of every photo of the shelf, each its own colours. */
  fun pictures(): Map<RemoteId, Bitmap> = (listOf(9, 10, 11, 12, 13, 20, 21, 30, 40, 50, 60)).associate { n -> id(n) to gradient(n) }

  private fun gradient(n: Int): Bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { out ->
    val colors = PALETTE[(n / 10 + n) % PALETTE.size]
    Canvas(out).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 160f, 160f, colors, null, Shader.TileMode.CLAMP) })
  }

  private val PALETTE = arrayOf(
    intArrayOf(Color.rgb(230, 240, 250), Color.rgb(140, 170, 200)), intArrayOf(Color.rgb(250, 200, 120), Color.rgb(120, 60, 40)),
    intArrayOf(Color.rgb(250, 220, 230), Color.rgb(200, 110, 140)), intArrayOf(Color.rgb(170, 220, 230), Color.rgb(30, 90, 120)),
    intArrayOf(Color.rgb(200, 230, 180), Color.rgb(60, 110, 60)),
  )

  val idle = ShelfBackup(2353, 2341, 12, "idle", lastUploadAt = NOW - 4 * 60_000)
  val running = idle.copy(state = "running")
  val done = ShelfBackup(2353, 2353, 0, "idle", lastUploadAt = NOW - 4 * 60_000)
  val paused = ShelfBackup(2353, 1930, 423, "paused", "Waiting for Wi-Fi", NOW - 3 * HOUR)
  val failed = ShelfBackup(2353, 2341, 12, "failed", "Server unreachable", NOW - 24 * HOUR)
  val off = ShelfBackup(2353, 2000, 353, "off", lastUploadAt = NOW - 20 * 24 * HOUR)

  fun backup(backup: ShelfBackup?, family: String) = BackupPlanner.plan(shelf(backup = backup), family)
}

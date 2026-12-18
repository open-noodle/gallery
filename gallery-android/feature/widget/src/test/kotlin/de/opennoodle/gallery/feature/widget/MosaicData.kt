package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import de.opennoodle.gallery.core.model.RemoteId

/** What the mosaic tests draw: the mockup's album and Spaces (`specs/mockups/2026-12-15-native-widgets-ideas.html`, `#w-mosaic`). */
internal object MosaicData {
  const val NOW = StatusData.NOW
  private const val DAY = 24 * StatusData.HOUR

  val lisbon = WidgetSource.Album(id(70))
  val wedding = WidgetSource.Space(id(71))
  val garden = WidgetSource.Space(id(72))
  val empty = WidgetSource.Album(id(73))

  private fun cell(n: Int, source: WidgetSource) = ShelfPhoto(id(n), "$n.jpg", ShelfWriter.linkOf(source, id(n)))

  val contents = ShelfContents.Ready(
    Shelf(
      NOW - 60_000, anna.local,
      collections = listOf(
        ShelfCollection(lisbon.identity, "Lisbon 2024", "album", "albums"), ShelfCollection(empty.identity, "Empty", "album", "albums"),
        ShelfCollection(wedding.identity, "Wedding 2026", "space", "spaces"), ShelfCollection(garden.identity, "Garden", "space", "spaces"),
      ),
      facts = mapOf(
        lisbon.identity to ShelfFacts("Lisbon 2024", count = 214, newest = (101..110).map { cell(it, lisbon) }),
        empty.identity to ShelfFacts("Empty", count = 0, newest = emptyList()),
        wedding.identity to ShelfFacts(
          "Wedding 2026", "purple", 612, lastContributor = ShelfContributor(id(1002), "Ana", "red"), lastActivityAt = NOW - 5 * DAY,
          recent = (201..204).map { cell(it, wedding) }, newest = (211..219).map { cell(it, wedding) },
        ),
        garden.identity to ShelfFacts("Garden", "green", 3, lastActivityAt = NOW - 3 * StatusData.HOUR, newest = (301..303).map { cell(it, garden) }),
      ),
    ),
  )

  fun plan(source: WidgetSource?, family: String, shown: ShelfContents = contents) = MosaicPlanner.plan(source, shown, family, NOW)

  /** A picture of every photo, each its own colours. */
  fun pictures(): Map<RemoteId, Bitmap> = ((101..110) + (201..204) + (211..219) + (301..303)).associate { n -> id(n) to gradient(n) }

  private fun gradient(n: Int): Bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { out ->
    val colors = PALETTE[n % PALETTE.size]
    Canvas(out).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 160f, 160f, colors, null, Shader.TileMode.CLAMP) })
  }

  private val PALETTE = arrayOf(
    intArrayOf(Color.rgb(250, 200, 120), Color.rgb(200, 90, 60)), intArrayOf(Color.rgb(170, 220, 230), Color.rgb(30, 90, 120)),
    intArrayOf(Color.rgb(250, 220, 230), Color.rgb(200, 110, 140)), intArrayOf(Color.rgb(200, 230, 180), Color.rgb(60, 110, 60)),
    intArrayOf(Color.rgb(230, 210, 170), Color.rgb(150, 110, 60)), intArrayOf(Color.rgb(200, 200, 240), Color.rgb(80, 70, 150)),
    intArrayOf(Color.rgb(240, 240, 210), Color.rgb(130, 140, 90)),
  )
}

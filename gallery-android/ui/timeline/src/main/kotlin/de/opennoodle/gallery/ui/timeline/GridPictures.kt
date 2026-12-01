package de.opennoodle.gallery.ui.timeline

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.image.ImageBudgets
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.Pages
import de.opennoodle.gallery.core.image.Tile
import de.opennoodle.gallery.core.image.TileTier
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.core.model.RowKey
import kotlin.math.min

/** The pictures of one grid. Outlives the view, which comes and goes with the window; whoever made it closes it. Main thread. */
class GridPictures(makePages: (onReady: () -> Unit) -> Pages<Bitmap>, makeTiles: (onReady: () -> Unit) -> Tiles<Bitmap>, internal val budgets: ImageBudgets) : AutoCloseable {
  constructor(images: Images, details: suspend (List<RowKey>) -> List<AssetDetails>) : this({ images.pages(details, it) }, { images.tiles(details, it) }, images.budgets)

  /** Any thread. */
  @Volatile internal var onReady: () -> Unit = {}

  internal val pages: Pages<Bitmap> = makePages { onReady() }
  internal val tiles: Tiles<Bitmap> = makeTiles { onReady() }

  override fun close() {
    pages.close()
    tiles.close()
  }
}

/** How a tile is drawn: its picture as a paint, so that corners need no clip. */
internal class TilePaint(bitmap: Bitmap) {
  val side = min(bitmap.width, bitmap.height).toFloat()
  val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
    shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
      // The middle of what is not square.
      if (bitmap.width != bitmap.height) setLocalMatrix(Matrix().apply { setTranslate(-(bitmap.width - side) / 2, -(bitmap.height - side) / 2) })
    }
  }
}

internal fun Tile<Bitmap>.prepare() {
  if (drawer == null) drawer = TilePaint(picture)
}

internal fun tierOf(cell: Float): TileTier = when {
  cell <= 120 -> TileTier.Small
  cell <= 480 -> TileTier.Medium
  else -> TileTier.Large
}

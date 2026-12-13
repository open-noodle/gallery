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
import de.opennoodle.gallery.core.image.TileTier
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.core.model.RowKey

/** The pictures of one grid. Outlives the view, which comes and goes with the window; whoever made it closes it. Main thread. */
class GridPictures(
  makePages: (onReady: () -> Unit) -> Pages<Bitmap>,
  makeTiles: (onReady: () -> Unit) -> Tiles<Bitmap>,
  internal val budgets: ImageBudgets,
  /** Photos whole, at their own shape, for one photo a row. Without them the cells' squares stand in. */
  private val makeWholes: ((onReady: () -> Unit) -> Tiles<Bitmap>)? = null,
) : AutoCloseable {
  constructor(images: Images, details: suspend (List<RowKey>) -> List<AssetDetails>) :
    this({ images.pages(details, it) }, { images.tiles(details, it) }, images.budgets, { images.wholes(details, it) })

  /** Any thread. */
  @Volatile internal var onReady: () -> Unit = {}

  internal val pages: Pages<Bitmap> = makePages { onReady() }
  internal val tiles: Tiles<Bitmap> = makeTiles { onReady() }

  private var made: Tiles<Bitmap>? = null

  /** Made when a grid first shows photos whole: a list that knows no shapes never needs them. */
  internal val wholes: Tiles<Bitmap> get() = made ?: (makeWholes?.invoke { onReady() } ?: tiles).also { made = it }

  /** The whole pictures, if they were ever asked for. */
  internal val wholesMade: Tiles<Bitmap>? get() = made?.takeIf { it !== tiles }

  override fun close() {
    pages.close()
    tiles.close()
    wholesMade?.close()
  }
}

/**
 * How a tile is drawn: its picture as a paint, so that corners need no clip. The picture's middle is at the paint's origin: drawn
 * into any frame it fills it and keeps its middle, a square cell its middle square.
 */
internal class TilePaint(bitmap: Bitmap) {
  val width = bitmap.width.toFloat()
  val height = bitmap.height.toFloat()
  val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
    shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
      setLocalMatrix(Matrix().apply { setTranslate(-width / 2, -height / 2) })
    }
  }
}

internal fun tierOf(cell: Float): TileTier = when {
  cell <= 120 -> TileTier.Small
  cell <= 480 -> TileTier.Medium
  else -> TileTier.Large
}

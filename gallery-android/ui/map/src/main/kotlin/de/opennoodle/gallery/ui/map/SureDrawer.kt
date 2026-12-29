package de.opennoodle.gallery.ui.map

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap

/**
 * Makes sure that a picture is of the map that was asked for. MapLibre answers with whatever frame is finished next (13.8.0,
 * `Map::Impl::onDidFinishRenderingFrame`), and one more of the map before may still be on its way: that would show another photo's place. There
 * is at most one, and it looks the same as the picture before. So whatever may be it is not taken, and the map is drawn once more.
 */
internal class SureDrawer(private val drawer: MapDrawer) : MapDrawer {
  private var before: SmallMap? = null
  private var picture: ImageBitmap? = null
  private var hasEnded = false

  override fun draw(map: SmallMap, done: (ImageBitmap?) -> Unit) = drawer.draw(map) { first ->
    when {
      hasEnded -> Unit
      first != null && mayBeOld(map, first) -> drawer.draw(map) { tell(map, it, done) }
      else -> tell(map, first, done)
    }
  }

  private fun mayBeOld(map: SmallMap, now: ImageBitmap): Boolean {
    val before = before ?: return false
    if (before == map) return false
    // In another style it would have other credits, and in another size it might be cut to it: these can't be told by their looks.
    if (before.style != map.style || before.width != map.width || before.height != map.height) return true
    return picture?.asAndroidBitmap()?.sameAs(now.asAndroidBitmap()) == true
  }

  private fun tell(map: SmallMap, now: ImageBitmap?, done: (ImageBitmap?) -> Unit) {
    if (hasEnded) return
    before = map
    picture = now
    done(now)
  }

  override fun end() {
    hasEnded = true
    before = null
    picture = null
    drawer.end()
  }
}

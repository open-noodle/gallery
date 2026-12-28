package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import de.opennoodle.gallery.core.rest.editor.Straighten
import de.opennoodle.gallery.ui.editing.PixelSample

internal class Samples(source: Bitmap) {
  /** For the pictures of the lenses, which show one face of it. */
  val photo: Bitmap = source

  /** For the pictures of the looks, and for Auto. */
  val small = PixelSample(source, 200)
  private val level = PixelSample(source, Straighten.SAMPLE)

  /** The degrees that make the photo straight, or null when nothing in it says so. Off the main thread. */
  fun findStraight(): Double? = Straighten.find(level.pixels, level.width, level.height)
}

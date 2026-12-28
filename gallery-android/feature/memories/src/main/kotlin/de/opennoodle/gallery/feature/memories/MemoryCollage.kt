package de.opennoodle.gallery.feature.memories

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import kotlin.math.abs
import kotlin.math.min

// Which photos of a memory share a slide. The web and iOS have the same rules and run the same cases: fixtures/memory_collage.

/** What the rules know of a photo. [at] is the wall clock where it was taken, in milliseconds. */
internal class CollagePhoto(width: Int?, height: Int?, val isVideo: Boolean, val at: Long) {
  constructor(photo: AssetDetails) : this(photo.width, photo.height, photo.kind == AssetKind.Video, photo.localDateTime ?: photo.createdAt)

  /** Width by height. 0 where it is not known. */
  val ratio: Double = if ((width ?: 0) > 0 && (height ?: 0) > 0) width!!.toDouble() / height!! else 0.0
}

/** A photo by its number, or parts beside or below each other. */
private sealed interface CollageLayout {
  /** The shape (width by height) in which it shows all of its photos. */
  fun shape(ratios: List<Double>): Double

  fun put(ratios: List<Double>, place: CollagePlace, places: Array<CollagePlace>)

  class Photo(private val k: Int) : CollageLayout {
    override fun shape(ratios: List<Double>) = ratios[k]
    override fun put(ratios: List<Double>, place: CollagePlace, places: Array<CollagePlace>) {
      places[k] = place
    }
  }

  class Across(private vararg val parts: CollageLayout) : CollageLayout {
    override fun shape(ratios: List<Double>) = parts.sumOf { it.shape(ratios) }
    override fun put(ratios: List<Double>, place: CollagePlace, places: Array<CollagePlace>) {
      var x = place.x
      for (part in parts) {
        val width = place.width * part.shape(ratios) / shape(ratios)
        part.put(ratios, place.copy(x = x, width = width), places)
        x += width
      }
    }
  }

  class Down(private vararg val parts: CollageLayout) : CollageLayout {
    override fun shape(ratios: List<Double>) = 1 / parts.sumOf { 1 / it.shape(ratios) }
    override fun put(ratios: List<Double>, place: CollagePlace, places: Array<CollagePlace>) {
      var y = place.y
      for (part in parts) {
        val height = place.height * shape(ratios) / part.shape(ratios)
        part.put(ratios, place.copy(y = y, height = height), places)
        y += height
      }
    }
  }

  companion object {
    /** How much of every photo a collage shows at least. */
    private const val LEAST_KEPT = .8

    private val all = Array(3, ::Photo).let { (a, b, c) ->
      mapOf(
        2 to listOf(Down(a, b), Across(a, b)),
        3 to listOf(Down(a, Across(b, c)), Down(Across(a, b), c), Across(a, Down(b, c)), Across(Down(a, b), c), Down(a, b, c), Across(a, b, c)),
      )
    }

    /** The one that cuts the least, and none if that is too much. Stretched to the slide, it cuts the same share off every photo. */
    fun best(ratios: List<Double>, shape: Double): CollageLayout? {
      var best: CollageLayout? = null
      var most = LEAST_KEPT
      for (layout in all[ratios.size].orEmpty()) {
        val own = layout.shape(ratios)
        val kept = min(own / shape, shape / own)
        // A little better is not better, so rounding does not decide.
        if (kept > most + .001) {
          best = layout
          most = kept
        }
      }
      return best
    }
  }
}

/** One slide: a photo, or two or three that are seen together. */
internal data class CollagePage(val start: Int, val count: Int) {
  val photos get() = start until start + count

  companion object {
    /** So many photos come one at a time before the next collage, the one of the card among them. */
    private const val ALONE_BETWEEN = 3

    /** Photos taken this close to each other look alike, and are not put beside each other. */
    private const val MOMENT_MS = 20_000L

    /** Wider or taller than this, a photo has a slide of its own. */
    private const val WIDEST = 2.4

    /** The slides of a memory on a screen of this [shape] (width by height). Every photo is on exactly one, in its order. */
    fun pages(photos: List<CollagePhoto>, shape: Double): List<CollagePage> {
      val pages = ArrayList<CollagePage>()
      var alone = 0
      var start = 0
      fun fits(count: Int): Boolean {
        if (start + count > photos.size) return false
        val some = photos.subList(start, start + count)
        return some.all { !it.isVideo && it.ratio >= 1 / WIDEST && it.ratio <= WIDEST } &&
          some.zipWithNext().all { (a, b) -> abs(b.at - a.at) > MOMENT_MS } && CollageLayout.best(some.map { it.ratio }, shape) != null
      }
      while (start < photos.size) {
        val count = if (alone < ALONE_BETWEEN || shape <= 0) 1 else if (fits(3)) 3 else if (fits(2)) 2 else 1
        pages += CollagePage(start, count)
        alone = if (count == 1) alone + 1 else 0
        start += count
      }
      return pages
    }
  }
}

/** A photo's place on its slide, in shares of it, from where reading begins. */
internal data class CollagePlace(val x: Double, val y: Double, val width: Double, val height: Double) {
  companion object {
    val Whole = CollagePlace(0.0, 0.0, 1.0, 1.0)

    fun places(photos: List<CollagePhoto>, shape: Double): List<CollagePlace> {
      val ratios = photos.map { it.ratio }
      val places = Array(photos.size) { Whole }
      CollageLayout.best(ratios, shape)?.put(ratios, Whole, places)
      return places.toList()
    }
  }
}

/** What is seen at once: a photo, or those that share the slide, each at its place. */
internal class Slide(val page: CollagePage, val shots: List<Shot>, val places: List<CollagePlace>) {
  /** The first, whose time is the slide's. */
  val shot: Shot get() = shots.first()
  val isShared: Boolean get() = shots.size > 1

  /** Nothing more of it is waited for. */
  val isSettled: Boolean get() = shots.all { it.sharp != null || it.failed }
}

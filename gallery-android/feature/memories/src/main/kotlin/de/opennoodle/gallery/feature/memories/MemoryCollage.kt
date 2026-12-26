package de.opennoodle.gallery.feature.memories

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import kotlin.math.abs
import kotlin.math.min

// How a memory's photos share pages. The web and iOS have the same rules and run the same cases: fixtures/memory_collage.

/** What the rules know of a photo. [at] is the wall clock where it was taken, in milliseconds. */
internal class CollagePhoto(width: Int?, height: Int?, private val isVideo: Boolean, private val at: Long) {
  constructor(photo: AssetDetails) : this(photo.width, photo.height, photo.kind == AssetKind.Video, photo.localDateTime ?: photo.createdAt)

  /** Width by height. 0 where it is not known. */
  val ratio: Double = if ((width ?: 0) > 0 && (height ?: 0) > 0) width!!.toDouble() / height!! else 0.0
  val canShare get() = !isVideo && ratio >= 1 / 2.4 && ratio <= 2.4

  /** Of the same moment. */
  fun isAlike(other: CollagePhoto) = abs(other.at - at) <= 20_000 && (ratio >= 1) == (other.ratio >= 1)
}

internal data class CollagePage(val kind: Kind, val start: Int, val count: Int) {
  enum class Kind { Single, Collage, Pile }

  val photos get() = start until start + count

  /** The share of a photo's time it takes: those that are joined by another on their page are quick. */
  fun stay(photo: Int): Float = if (photo < start + count - 1) .5f else 1f

  companion object {
    /** Every photo is on exactly one page, in its order. The first is alone: it is the one the card shows. */
    fun pages(photos: List<CollagePhoto>): List<CollagePage> {
      val pages = ArrayList<CollagePage>()
      var at = 0
      var turn = 0

      /** How many photos of one moment begin here. */
      fun alike(start: Int): Int {
        var count = 1
        while (count < 4 && start + count < photos.size && photos[start + count].canShare && photos[start + count - 1].isAlike(photos[start + count])) count++
        return count
      }
      while (at < photos.size) {
        var count = 1
        var kind = Kind.Single
        if (at > 0 && photos[at].canShare) {
          val pile = alike(at)
          if (pile > 1) {
            kind = Kind.Pile
            count = pile
          } else {
            val wanted = 3 - turn++ % 3
            while (count < wanted && at + count < photos.size && photos[at + count].canShare && alike(at + count) == 1) count++
            if (count > 1) kind = Kind.Collage
          }
        }
        pages += CollagePage(kind, at, count)
        at += count
      }
      return pages
    }
  }
}

/** A photo's place on its page, in shares of it, from where reading begins. [turn] is in degrees. */
internal data class CollagePlace(val x: Double, val y: Double, val width: Double, val height: Double, val turn: Double = 0.0) {
  companion object {
    private const val BIG = .56
    private const val REST = 1 - BIG
    private const val THIRD = 1.0 / 3

    /** How much of the page one of a pile takes. */
    private const val PILE = .72
    private val turns = doubleArrayOf(-5.0, 4.0, -2.0, 6.0)
    private val whole = listOf(CollagePlace(0.0, 0.0, 1.0, 1.0))

    private val layouts = mapOf(
      2 to listOf(
        listOf(CollagePlace(0.0, 0.0, 1.0, .5), CollagePlace(0.0, .5, 1.0, .5)),
        listOf(CollagePlace(0.0, 0.0, .5, 1.0), CollagePlace(.5, 0.0, .5, 1.0)),
      ),
      3 to listOf(
        listOf(CollagePlace(0.0, 0.0, 1.0, BIG), CollagePlace(0.0, BIG, .5, REST), CollagePlace(.5, BIG, .5, REST)),
        listOf(CollagePlace(0.0, 0.0, .5, REST), CollagePlace(.5, 0.0, .5, REST), CollagePlace(0.0, REST, 1.0, BIG)),
        listOf(CollagePlace(0.0, 0.0, BIG, 1.0), CollagePlace(BIG, 0.0, REST, .5), CollagePlace(BIG, .5, REST, .5)),
        List(3) { CollagePlace(0.0, it * THIRD, 1.0, THIRD) },
        List(3) { CollagePlace(it * THIRD, 0.0, THIRD, 1.0) },
      ),
    )

    /** Where the photos of a page go on a page of this [shape] (width by height): the layout that cuts the least off the photo it cuts the most. */
    fun places(kind: CollagePage.Kind, photos: List<CollagePhoto>, shape: Double): List<CollagePlace> {
      val ratios = photos.map { if (it.ratio > 0) it.ratio else shape }
      if (kind == CollagePage.Kind.Pile) {
        val middle = (ratios.size - 1) / 2.0
        return ratios.mapIndexed { k, ratio ->
          val width = min(PILE, PILE * ratio / shape)
          val height = min(PILE, PILE * shape / ratio)
          CollagePlace((1 - width) / 2 + if (k % 2 == 0) -.03 else .03, (1 - height) / 2 + (k - middle) * .07, width, height, turns[k % 4])
        }
      }
      var best = whole
      var most = 0.0
      for (places in layouts[photos.size].orEmpty()) {
        val kept = places.indices.minOf { k ->
          val cell = places[k].width / places[k].height * shape
          min(cell / ratios[k], ratios[k] / cell)
        }
        // A little better is not better, so rounding does not decide.
        if (kept > most + .001) {
          best = places
          most = kept
        }
      }
      return best
    }
  }
}

/** The photos that share a page, with their pictures. */
internal class Sheet(val page: CollagePage, val shots: List<Shot>) {
  private val photos = shots.map { CollagePhoto(it.details) }
  private var shape = 0f
  private var places = emptyList<CollagePlace>()
  val isShared get() = page.kind != CollagePage.Kind.Single

  fun places(shape: Float): List<CollagePlace> {
    if (shape != this.shape) {
      this.shape = shape
      places = CollagePlace.places(page.kind, photos, shape.toDouble())
    }
    return places
  }
}

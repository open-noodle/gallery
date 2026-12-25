package de.opennoodle.gallery.core.model.create

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.Serializable

/** What a rule waits for. */
enum class CreationWhen(val id: String) {
  Trip("trip"),
  Person("person"),
  Pet("pet"),
  Favorite("favorite"),
  Words("words"),
  Burst("burst"),
  Place("place"),
}

enum class CreationMake(val id: String) {
  Collage("collage"),
  Strip("strip"),
  Styled("styled"),
  ThenAndNow("then_and_now"),
  Flipbook("flipbook"),
  Film("film"),
  ;

  companion object {
    /** A then and now compares one person, or one place. A flipbook needs photos of one moment, and a film more than that. */
    fun of(kind: CreationWhen): List<CreationMake> = entries.filter { make ->
      when (make) {
        ThenAndNow -> kind == CreationWhen.Person || kind == CreationWhen.Place
        Flipbook -> kind == CreationWhen.Burst
        Film -> kind != CreationWhen.Burst
        else -> true
      }
    }
  }
}

enum class CreationOften(val id: String) {
  Day("day"),
  Week("week"),
  Month("month"),
}

/**
 * [year] is the one on the clock where the photo was taken. A server that makes no films does not say the size. [seconds] is how long a
 * video is, and null for a photo.
 */
data class CreationPhoto(
  val id: RemoteId, val year: Int, val thumbHash: String? = null, val width: Int? = null, val height: Int? = null, val seconds: Double? = null,
) {
  /** For the film maker. */
  val forFilm: CreatePhoto get() = CreatePhoto(id, width, height, thumbHash, seconds)
}

/** What is needed to draw one, or the preview of a rule. [place] is a city or country. */
data class CreationPicture(
  val make: CreationMake,
  val look: CreationLook,
  val photos: List<CreationPhoto>,
  val place: String? = null,
) {
  /** What a drawing shows: of a film only the first. */
  val drawn: List<CreationPhoto> get() = if (make == CreationMake.Film) photos.take(1) else photos

  /**
   * How the photos are laid out once their sizes are known, and the photos in the order of the frames. Null for a single photo, a
   * [Flipbook] and a film, which have no page.
   */
  fun design(sizes: List<CollageSize>): Pair<CollageDesign, List<Int>>? = when (make) {
    CreationMake.Styled, CreationMake.Flipbook, CreationMake.Film -> null
    CreationMake.Strip -> CollageDesign(layout = CollageLayout.Booth, background = STRIP) to sizes.indices.toList()
    CreationMake.ThenAndNow -> {
      // Wide photos above each other, others side by side: the page stays about square.
      val isStacked = sizes.all { it.width > it.height }
      val design = if (isStacked) CollageDesign(layout = CollageLayout.Grid2, ratio = 4.0 / 5) else CollageDesign(ratio = 6.0 / 5)
      design to sizes.indices.toList()
    }
    CreationMake.Collage -> {
      val design = CollageDesign(title = place.orEmpty())
      val (layout, order) = Collage.suggest(sizes, design.page)
      design.copy(layout = layout) to order
    }
  }

  private companion object {
    const val STRIP = 0xF6C9C4
  }
}

/** The photos of a burst one after the other, saved as an animated GIF. */
object Flipbook {
  /** Pixels on the longer side: a GIF is a large file for what it shows. */
  private const val SIDE = 800

  /** Hundredths of a second one of its photos stands. */
  const val DELAY = 14

  /** Width and height. It has the shape of its [first] photo; the others are cut to it. */
  fun size(first: CollageSize): Pair<Int, Int> {
    val scale = SIDE / maxOf(first.width, first.height)
    return maxOf(1, Math.round(first.width * scale).toInt()) to maxOf(1, Math.round(first.height * scale).toInt())
  }

  /** There and back again, so nothing jumps where it starts over. */
  fun order(count: Int): List<Int> = (0 until count) + (count - 2 downTo 1)
}

/**
 * A suggestion the server made of new photos, by a rule. It is a recipe: the app draws it, and it becomes a photo only when it is
 * saved. The web's is `web/src/lib/gallery/creations`, and all clients replay `fixtures/creations`.
 * Design: `specs/2026-12-24-creations-design.md`.
 */
data class Creation(
  val id: RemoteId,
  /** Null when it was deleted since. */
  val rule: CreationRule?,
  val kind: CreationWhen,
  val picture: CreationPicture,
)

/** What a rule finds and makes. */
@Serializable
data class CreationRecipe(
  val kind: CreationWhen,
  /** For [CreationWhen.Person]: one of the user's own people or pets. */
  val person: RemoteId? = null,
  /** For [CreationWhen.Words]: what the photos show. */
  val words: String? = null,
  val make: CreationMake = CreationMake.Collage,
  val look: CreationLook = CreationLook.None,
) {
  /** It says all that its kind needs. */
  val isComplete: Boolean
    get() = when (kind) {
      CreationWhen.Person -> person != null
      CreationWhen.Words -> !words.isNullOrBlank()
      else -> true
    }

  /** Another kind of photos can rule out what was to be made of them. */
  fun waitingFor(kind: CreationWhen): CreationRecipe =
    copy(kind = kind, make = if (make in CreationMake.of(kind)) make else CreationMake.Collage)
}

/** "When there is this, make that, with this look, at most this often." */
@Serializable
data class CreationRule(
  val id: RemoteId,
  val recipe: CreationRecipe,
  /** Empty for a rule everybody has. */
  val name: String = "",
  val often: CreationOften = CreationOften.Week,
  val isOn: Boolean = true,
  /** Which of the rules everybody has. Of those only the switch changes. Null for one the user wrote. */
  val fixedKey: String? = null,
) {
  companion object {
    const val LONGEST_NAME = 60
    const val LONGEST_WORDS = 100
  }
}

/**
 * The suggestions and the rules behind them, on the server. The lists fail with [de.opennoodle.gallery.core.model.AppError.Unsupported]
 * on one without them.
 */
interface Creations {
  suspend fun creations(): List<Creation>

  /** It became this [photo], so that nothing is made of it again. Null for a film: the server knows its own. */
  suspend fun saved(creation: RemoteId, photo: RemoteId?)

  suspend fun dismiss(creation: RemoteId)

  /** The user's photo with this SHA-1. Null when the server has none, or only in the trash. */
  suspend fun photo(checksum: ByteArray): RemoteId?

  suspend fun rules(): List<CreationRule>

  /** What a rule would make now of the last year's photos. No photos when nothing fits. */
  suspend fun preview(recipe: CreationRecipe): CreationPicture

  suspend fun add(name: String, recipe: CreationRecipe, often: CreationOften): CreationRule

  /** Everything but the switch of a rule the user wrote. */
  suspend fun change(rule: CreationRule): CreationRule

  suspend fun turn(rule: RemoteId, isOn: Boolean): CreationRule

  suspend fun delete(rule: RemoteId)
}

/** The looks as plain arithmetic on the pixels, the same on every client: what is saved is what was seen. */
enum class CreationLook(val id: String, private val values: Values?) {
  None("none", null),
  Golden("golden", Values(1.15, 1.02, doubleArrayOf(1.08, 1.01, 0.82), doubleArrayOf(8.0, 3.0, 0.0))),
  Film("film", Values(0.8, 0.88, doubleArrayOf(1.02, 1.0, 0.94), doubleArrayOf(10.0, 9.0, 12.0))),
  Noir("noir", Values(0.0, 1.22, doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(0.0, 0.0, 0.0))),
  Lively("lively", Values(1.4, 1.06, doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(2.0, 2.0, 2.0))),
  Candy("candy", Values(1.3, 0.97, doubleArrayOf(1.05, 0.98, 1.07), doubleArrayOf(14.0, 6.0, 14.0))),
  ;

  /** A [saturation] of 1 leaves the colours, 0 is black and white. The [contrast] is around the middle grey. */
  private class Values(val saturation: Double, val contrast: Double, val gain: DoubleArray, val lift: DoubleArray) {
    fun shade(value: Int, gray: Double, channel: Int): Int {
      val colored = gray + (value - gray) * saturation
      // A half goes to the even number, as in a browser's pixels.
      return Math.rint((((colored - 128) * contrast + 128) * gain[channel] + lift[channel]).coerceIn(0.0, 255.0)).toInt()
    }
  }

  /** Changes [pixels], packed as Android's bitmaps give them (alpha, red, green, blue), in place. The alpha stays. */
  fun apply(pixels: IntArray) {
    val values = values ?: return
    for (at in pixels.indices) {
      val pixel = pixels[at]
      val red = pixel shr 16 and 0xFF
      val green = pixel shr 8 and 0xFF
      val blue = pixel and 0xFF
      val gray = red * 0.299 + green * 0.587 + blue * 0.114
      pixels[at] = (pixel and ALPHA) or (values.shade(red, gray, 0) shl 16) or (values.shade(green, gray, 1) shl 8) or values.shade(blue, gray, 2)
    }
  }

  private companion object {
    const val ALPHA = 0xFF shl 24
  }
}

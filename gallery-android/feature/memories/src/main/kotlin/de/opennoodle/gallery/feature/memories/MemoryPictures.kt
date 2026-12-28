package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import android.util.LruCache
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Loaded
import de.opennoodle.gallery.core.image.PictureKey
import de.opennoodle.gallery.core.image.decodeThumbHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Pictures of memories' photos. A screen holds no address. */
interface MemoryPictures {
  /** One in memory, as large as a card or larger. */
  fun card(photo: AssetDetails): Bitmap?

  /** [side]: the shorter one of what is drawn, in pixels. Null where there is none now. */
  suspend fun loadCard(photo: AssetDetails, side: Int): Bitmap?

  /** One in memory, as large as the screen. */
  fun full(photo: AssetDetails): Bitmap?

  suspend fun loadFull(photo: AssetDetails, side: Int): Bitmap?

  /** One in memory. */
  fun hash(photo: AssetDetails): Bitmap?

  suspend fun loadHash(photo: AssetDetails): Bitmap?

  /** What the photo looks like from far away. Opaque, and never a fetch. */
  fun color(photo: AssetDetails): Int

  /** The player closed: what is as large as the screen goes, and the lane's cards stay. */
  fun playerClosed() = Unit
}

/**
 * [load] gets pictures. What is drawn lies with the GPU before anybody sees it, so nothing is uploaded while something flies. Out of
 * sight nothing is held: [clear]. Any thread.
 */
class LoadedMemoryPictures(
  private val load: suspend (ImageRequest) -> Loaded<Bitmap>,
  private val toScreen: (Bitmap) -> Bitmap = BitmapGraphics::toScreen,
  private val work: CoroutineDispatcher = Dispatchers.Default,
) : MemoryPictures {
  constructor(loader: ImageLoader<Bitmap>) : this({ loader.load(it) })

  private class Cache<K : Any>(bytes: Int) : LruCache<K, Bitmap>(bytes) {
    override fun sizeOf(key: K, value: Bitmap) = value.width * value.height * 4
  }

  private val cards = Cache<PictureKey>(CARD_BYTES)
  private val fulls = Cache<PictureKey>(FULL_BYTES)
  private val hashes = Cache<PictureKey>(HASH_BYTES)
  private val colors = LruCache<PictureKey, Int>(COLORS)

  private fun key(photo: AssetDetails) = PictureKey(photo.ref.row, photo.contentVersion)

  override fun card(photo: AssetDetails): Bitmap? = key(photo).let { cards[it] ?: fulls[it] }

  override fun full(photo: AssetDetails): Bitmap? = fulls[key(photo)]

  override fun hash(photo: AssetDetails): Bitmap? = hashes[key(photo)]

  override suspend fun loadCard(photo: AssetDetails, side: Int): Bitmap? = card(photo) ?: load(photo, side, cards)

  override suspend fun loadFull(photo: AssetDetails, side: Int): Bitmap? = full(photo) ?: load(photo, side, fulls)

  private suspend fun load(photo: AssetDetails, side: Int, into: Cache<PictureKey>): Bitmap? = try {
    val found = load(ImageRequest(ImageSubject.Photo.of(photo), ImagePurpose.Preview, side))
    val picture = withContext(work) { toScreen(found.picture) }
    // A smaller one stands in while the server is away, and is asked for again.
    if (found.isExact) into.put(key(photo), picture)
    picture
  } catch (e: CancellationException) {
    throw e
  } catch (_: ImageError) {
    null
  }

  override suspend fun loadHash(photo: AssetDetails): Bitmap? = hash(photo) ?: withContext(work) {
    photo.thumbHash?.let { decodeThumbHash(it) }?.let { BitmapGraphics.hash(it) }?.also { hashes.put(key(photo), it) }
  }

  override fun color(photo: AssetDetails): Int = key(photo).let { key ->
    colors[key] ?: (photo.thumbHash?.let { averageOf(it) } ?: GREY).also { colors.put(key, it) }
  }

  override fun playerClosed() = fulls.evictAll()

  fun clear() {
    cards.evictAll()
    fulls.evictAll()
    hashes.evictAll()
  }

  private companion object {
    const val CARD_BYTES = 24 shl 20

    /** Those of the page that is seen, up to four, the one it fades from, two ahead, one behind, and the first of both neighbours. */
    const val FULL_BYTES = 96 shl 20
    const val HASH_BYTES = 2 shl 20
    const val COLORS = 512
    const val GREY = 0xFF8A8F98.toInt()

    private fun averageOf(hash: ByteArray): Int? {
      val pixels = decodeThumbHash(hash, side = 8) ?: return null
      var r = 0
      var g = 0
      var b = 0
      for (p in pixels.argb) {
        r += p shr 16 and 255
        g += p shr 8 and 255
        b += p and 255
      }
      val n = pixels.argb.size.coerceAtLeast(1)
      return (255 shl 24) or (r / n shl 16) or (g / n shl 8) or (b / n)
    }
  }
}

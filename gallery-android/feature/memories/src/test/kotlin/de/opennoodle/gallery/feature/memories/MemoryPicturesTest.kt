package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ServerMemoryPhoto
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Loaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class MemoryPicturesTest {
  private val asked = ArrayList<ImageRequest>()
  private var isExact = true
  private var error: Exception? = null
  private var side = 200
  private val pictures = LoadedMemoryPictures({
    asked += it
    error?.let { e -> throw e }
    Loaded(Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888), isExact)
  }, { it }, Dispatchers.Unconfined)
  private val photo = ServerMemoryPhoto(id("a"), id("me"), thumbHash = "1QcSHQRnh493V4dIh4eXh1h4kJUI").details()

  @Test
  fun `a picture is got once, whole, and is there from then on`() = runBlocking {
    assertNull(pictures.card(photo))
    val got = pictures.loadCard(photo, 500)
    assertSame(got, pictures.loadCard(photo, 500))
    assertSame(got, pictures.card(photo))
    assertNull("a card's is not the screen's", pictures.full(photo))
    assertEquals(listOf(ImagePurpose.Preview to 500), asked.map { it.purpose to it.side })
    assertEquals(id("a"), (asked.single().subject as ImageSubject.Photo).ref.remote)
  }

  @Test
  fun `the screen's does for a card`() = runBlocking {
    val got = pictures.loadFull(photo, 1080)
    assertSame(got, pictures.card(photo))
    assertSame(got, pictures.loadCard(photo, 500))
    assertEquals(1, asked.size)
  }

  @Test
  fun `one that stands in is shown and asked for again`() = runBlocking {
    isExact = false
    assertNotNull(pictures.loadFull(photo, 1080))
    assertNull(pictures.full(photo))
    isExact = true
    assertNotNull(pictures.loadFull(photo, 1080))
    assertNotNull(pictures.full(photo))
  }

  @Test
  fun `what cannot be had is none, and what was given up is not called that`() = runBlocking {
    error = ImageError.Missing()
    assertNull(pictures.loadFull(photo, 1080))
    error = CancellationException()
    try {
      pictures.loadFull(photo, 1080)
      fail()
    } catch (_: CancellationException) {
    }
  }

  @Test
  fun `another content is another picture`() = runBlocking {
    val first = pictures.loadCard(photo, 500)
    val edited = ServerMemoryPhoto(id("a"), id("me"), thumbHash = "2QcSHQRnh493V4dIh4eXh1h4kJUI", isEdited = true).details()
    assertNull(pictures.card(edited))
    assertNotSame(first, pictures.loadCard(edited, 500))
  }

  @Test
  fun `only a few are held, and none once nobody looks`() = runBlocking {
    side = 2000
    val all = (0 until 12).map { ServerMemoryPhoto(id("p$it"), id("me")).details() }
    all.forEach { pictures.loadFull(it, 1440) }
    assertNull(pictures.full(all.first()))
    assertNotNull(pictures.full(all.last()))
    pictures.clear()
    assertTrue(all.all { pictures.full(it) == null })
  }

  @Test
  fun `when the player closes its large ones go and the lane's cards stay`() = runBlocking {
    val other = ServerMemoryPhoto(id("c"), id("me")).details()
    val card = pictures.loadCard(photo, 500)
    pictures.loadFull(other, 1440)
    pictures.playerClosed()
    assertNull(pictures.full(other))
    assertNull(pictures.card(other))
    assertSame(card, pictures.card(photo))
  }

  @Test
  fun `far away it is its color, and that of a hash nobody can read is grey`() = runBlocking {
    assertEquals(255, Color.alpha(pictures.color(photo)))
    assertNotNull(pictures.loadHash(photo))
    assertSame(pictures.hash(photo), pictures.loadHash(photo))
    val none = ServerMemoryPhoto(id("b"), id("me"), thumbHash = Base64.getEncoder().encodeToString(ByteArray(3))).details()
    assertNull(pictures.loadHash(none))
    assertEquals(0xFF8A8F98.toInt(), pictures.color(none))
    for (color in listOf(Color.WHITE, Color.YELLOW, pictures.color(photo))) {
      val hsv = FloatArray(3)
      Color.colorToHSV(shade(color), hsv)
      assertTrue(hsv[2] <= .21f)
    }
  }
}

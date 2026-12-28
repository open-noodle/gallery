package de.opennoodle.gallery.feature.people

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.image.ImageSubject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** A picture just chosen for somebody, until the server has cut its own. */
@RunWith(AndroidJUnit4::class)
class LoadedFacesTest {
  private val asked = ArrayList<ImageSubject>()
  private val forgotten = ArrayList<ImageSubject.Face>()
  private val faces = LoadedFaces({ forgotten += it }) { request ->
    asked += request.subject
    Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
  }
  private val ann = PersonRef(id("ann"))

  @Test
  fun `it is drawn for every version up to the answer's, and not for a later one`() = runBlocking {
    faces.choose(ann, id("face"), 10)
    for (version in listOf(null, 7L, 10L)) assertEquals("$version", id("face"), faces.chosen(FaceKey(ann, version, 9)))
    assertNull("the server's own picture", faces.chosen(FaceKey(ann, 11, 9)))
    assertNull("a space has its own", faces.chosen(FaceKey(PersonRef(ann.id, id("space")), null, 9)))
    faces.load(FaceKey(ann, 7, 9))
    faces.load(FaceKey(ann, 11, 9))
    assertEquals(listOf(ImageSubject.FaceCrop(id("face"), ann.id), ImageSubject.Face(ann.id, null, 11)), asked)
    assertEquals("search's, which names no version, is not kept for the next start", listOf(ImageSubject.Face(ann.id)), forgotten)
  }
}

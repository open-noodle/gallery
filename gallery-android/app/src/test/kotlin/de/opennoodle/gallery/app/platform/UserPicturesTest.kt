package de.opennoodle.gallery.app.platform

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UserPicturesTest {
  @get:Rule val folder = TemporaryFolder()

  private val ben = RemoteId(1, 1)
  private val eve = RemoteId(1, 2)
  private var signedIn = true
  private var asked = 0
  private var answer: suspend (RemoteId, Long) -> ByteArray = { user, version -> "$user $version".toByteArray() }
  private val pictures = UserPictures(
    { if (signedIn) PictureFile(folder.root.resolve("$it")) else null },
    { user, version ->
      asked++
      answer(user, version)
    },
    Dispatchers.Unconfined,
  )

  private fun of(user: RemoteId, version: Long) = runBlocking { pictures.of(user, version)?.decodeToString() }

  @Test
  fun `each person's own, asked for once for each version`() {
    assertEquals(listOf("$ben 1", "$eve 1", "$ben 1"), listOf(of(ben, 1), of(eve, 1), of(ben, 1)))
    assertEquals(2, asked)
    assertEquals("$ben 2", of(ben, 2))
    assertEquals(3, asked)
  }

  @Test
  fun `without the server it is the last one, or none`() {
    of(ben, 1)
    answer = { _, _ -> throw AppException(AppError.Unreachable) }
    assertEquals("$ben 1", of(ben, 2))
    assertNull(of(eve, 1))
  }

  @Test
  fun `nothing is no picture, and nobody sees one`() {
    answer = { _, _ -> ByteArray(0) }
    assertNull(of(ben, 1))
    signedIn = false
    asked = 0
    assertNull(of(ben, 1))
    assertEquals(0, asked)
  }
}

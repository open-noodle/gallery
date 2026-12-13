package de.opennoodle.gallery.app.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PictureFileTest {
  @get:Rule val folder = TemporaryFolder()

  private val own get() = File(folder.root, "account")
  private fun open() = PictureFile(own)
  private fun ByteArray?.text() = this?.decodeToString()

  @Test
  fun `one picture is kept, by its version, across restarts`() {
    assertNull(open().newest())
    open().write("2026-12-01T10:00:00.000Z", "one".encodeToByteArray())
    assertEquals("one", open().read("2026-12-01T10:00:00.000Z").text())
    assertNull(open().read("2026-12-02T10:00:00.000Z"))
    open().write("../../2026", "two".encodeToByteArray())
    assertEquals("two", open().newest().text())
    assertNull(open().read("2026-12-01T10:00:00.000Z"))
    assertEquals(1, own.listFiles()!!.size)
  }

  @Test
  fun `nothing is left of it when the account goes`() {
    open().write("1", byteArrayOf(1))
    open().clear()
    assertEquals(false, own.exists())
    open().clear()
  }

  @Test
  fun `a full disk costs the picture only its next start`() {
    own.writeText("a file where the folder belongs")
    open().write("1", byteArrayOf(1))
    assertNull(open().newest())
  }
}

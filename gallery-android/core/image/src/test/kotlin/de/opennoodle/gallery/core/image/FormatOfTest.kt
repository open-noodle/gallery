package de.opennoodle.gallery.core.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class FormatOfTest {
  private class OneByteAtATime(private val bytes: ByteArray) : InputStream() {
    private var at = 0

    override fun read(): Int = if (at >= bytes.size) -1 else bytes[at++].toInt() and 0xff

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      if (at >= bytes.size) return -1
      buffer[offset] = bytes[at++]
      return 1
    }
  }

  @Test
  fun `formats by the first bytes of a stream`() {
    assertEquals("image/jxl", formatOf(ByteArrayInputStream(byteArrayOf(-1, 10, 0))))
    assertEquals("image/jxl", formatOf(ByteArrayInputStream(byteArrayOf(0, 0, 0, 12) + "JXL ".toByteArray())))
    assertEquals("image/jpeg", formatOf(OneByteAtATime(byteArrayOf(-1, -40, -1, 0))))
    assertEquals("image/png", formatOf(OneByteAtATime(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))))
    assertEquals("image/heic", formatOf(ByteArrayInputStream(byteArrayOf(0, 0, 0, 24) + "ftypheic".toByteArray())))
    assertNull(formatOf(ByteArrayInputStream(ByteArray(0))))
    assertNull(formatOf(ByteArrayInputStream("text".toByteArray())))
  }

  @Test
  fun `a stream is read only as far as the format needs`() {
    val input = ByteArrayInputStream(byteArrayOf(-1, 10) + ByteArray(20) { it.toByte() })
    assertEquals("image/jxl", formatOf(input))
    assertEquals(10, input.read())
  }
}

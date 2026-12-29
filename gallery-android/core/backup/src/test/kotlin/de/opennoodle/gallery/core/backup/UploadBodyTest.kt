package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.OriginalsNotAllowedException
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** Digest while sending: a body that is not the file it was said to be has no end. */
class UploadBodyTest {
  private val bytes = ByteArray(200_000) { (it * 31).toByte() }

  private class FileOf(private val bytes: ByteArray, private val stats: ArrayDeque<FileStat?> = ArrayDeque()) : UploadFile {
    override val input: InputStream = bytes.inputStream()
    var closed = false
    override fun stat() = if (stats.isEmpty()) FileStat(bytes.size.toLong(), 1, 1) else stats.removeFirst()
    override fun close() {
      closed = true
    }
  }

  private fun body(
    file: () -> UploadFile = { FileOf(bytes) }, size: Long = bytes.size.toLong(), sha1: Sha1 = Sha1(Sha1.digest().digest(bytes)), there: () -> Boolean = { true },
    withdrawn: () -> Boolean = { false }, name: String = "a.jpg", progress: (Long) -> Unit = {},
  ) = UploadBody(listOf("deviceId" to "d", "duration" to "0"), name, size, sha1, file, there, withdrawn, progress)

  private fun write(body: UploadBody): Pair<String, GaveUp?> {
    val out = Buffer()
    val why = try {
      body.writeTo(out)
      null
    } catch (e: UploadGaveUp) {
      e.why
    }
    return String(out.readByteArray(), Charsets.ISO_8859_1) to why
  }

  private fun assertGivesUp(expected: GaveUp, body: UploadBody) {
    val (text, why) = write(body)
    assertEquals(expected, why)
    assertFalse("the last boundary went out", "--\r\n" in text.takeLast(8))
    assertTrue(text.length < body.contentLength())
  }

  @Test
  fun `the form has the fields, the file and its end, and the length it said`() {
    val progress = ArrayList<Long>()
    val body = body(progress = progress::add)
    val (text, why) = write(body)
    assertEquals(null, why)
    assertEquals(body.contentLength(), text.length.toLong())
    val boundary = body.contentType().toString().substringAfter("boundary=")
    assertTrue(text.startsWith("--$boundary\r\nContent-Disposition: form-data; name=\"deviceId\"\r\n\r\nd\r\n--$boundary\r\n"))
    assertTrue(text.endsWith("\r\n--$boundary--\r\n"))
    assertTrue("name=\"assetData\"; filename=\"a.jpg\"\r\nContent-Type: application/octet-stream\r\n\r\n" + String(bytes, Charsets.ISO_8859_1) in text)
    assertEquals(bytes.size.toLong(), progress.last())
    assertEquals(progress.sorted(), progress)
  }

  /** It would not ask first whether the server has it by now. */
  @Test
  fun `the client never sends it again by itself`() = assertTrue(body().isOneShot())

  @Test
  fun `names with quotes, line breaks and other scripts`() {
    val (text, _) = write(body(name = "a\"b\r\nc ü🙂.jpg"))
    assertTrue(text, "filename=\"a%22b%0D%0Ac ${String("ü🙂".encodeToByteArray(), Charsets.ISO_8859_1)}.jpg\"" in text)
  }

  @Test
  fun `other bytes of the same size are noticed`() = assertGivesUp(GaveUp.Changed, body(file = { FileOf(bytes.clone().also { it[bytes.size - 1]++ }) }))

  @Test
  fun `what the bytes are is known then, unless they changed on the way`() {
    val others = bytes.clone().also { it[0]++ }
    fun actual(stats: ArrayDeque<FileStat?>) = runCatching { body(file = { FileOf(others, stats) }).writeTo(Buffer()) }.exceptionOrNull().let { it as UploadGaveUp }.actual
    assertEquals(Sha1(Sha1.digest().digest(others)), actual(ArrayDeque()))
    assertEquals(null, actual(ArrayDeque(listOf(FileStat(bytes.size.toLong(), 1, 1), FileStat(bytes.size.toLong(), 2, 1)))))
  }

  @Test
  fun `a file that is shorter or longer than it was`() {
    assertGivesUp(GaveUp.Changed, body(file = { FileOf(bytes.copyOf(bytes.size - 1)) }))
    assertGivesUp(GaveUp.Changed, body(file = { FileOf(bytes + 1) }))
    // It grew while it was read: no more than what was said goes out.
    val growing = { FileOf(bytes + ByteArray(100_000), ArrayDeque(listOf(FileStat(bytes.size.toLong(), 1, 1)))) }
    assertGivesUp(GaveUp.Changed, body(file = growing))
    val shrinking = { FileOf(bytes.copyOf(100_000), ArrayDeque(listOf(FileStat(bytes.size.toLong(), 1, 1)))) }
    assertGivesUp(GaveUp.Changed, body(file = shrinking))
  }

  @Test
  fun `an empty file cannot be read, and nothing of it goes out`() {
    val empty = ByteArray(0)
    val body = body(file = { FileOf(empty) }, size = 0, sha1 = Sha1(Sha1.digest().digest(empty)))
    assertGivesUp(GaveUp.Unreadable, body)
    assertFalse(body.started)
    assertGivesUp(GaveUp.Changed, body(size = 0))
  }

  @Test
  fun `a file whose own time moved, even if its bytes are the same`() {
    val stats = ArrayDeque<FileStat?>(listOf(FileStat(bytes.size.toLong(), 1, 1), FileStat(bytes.size.toLong(), 2, 1)))
    assertGivesUp(GaveUp.Changed, body(file = { FileOf(bytes, stats) }))
  }

  @Test
  fun `a file that is gone, at the start or at the end`() {
    assertGivesUp(GaveUp.Gone, body(file = { throw FileNotFoundException() }))
    assertGivesUp(GaveUp.Gone, body(there = { false }))
  }

  /** It runs on the client's own thread, where anything it throws but an IOException ends the process. */
  @Test
  fun `a media store that fails when asked whether the file is still there is a file that cannot be read`() {
    assertGivesUp(GaveUp.Unreadable, body(there = { throw MediaReadException("the store is gone") }))
    assertGivesUp(GaveUp.Unreadable, body(there = { throw IllegalStateException("a dead provider") }))
  }

  @Test
  fun `what cannot be read is no failure of the connection`() {
    assertGivesUp(GaveUp.Unreadable, body(file = { throw IOException() }))
    assertGivesUp(GaveUp.NotAllowed, body(file = { throw OriginalsNotAllowedException() }))
    val breaking = object : UploadFile by FileOf(bytes) {
      override val input = object : InputStream() {
        private var left = 100_000
        override fun read() = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int = if (left > 0) minOf(len, left).also { left -= it } else throw IOException("gone bad")
      }
    }
    val body = body(file = { breaking })
    assertGivesUp(GaveUp.Unreadable, body)
    assertTrue(body.started)
  }

  @Test
  fun `one that nobody wants any more stops at once, and at the last moment`() {
    assertGivesUp(GaveUp.Withdrawn, body(withdrawn = { true }))
    var asked = 0
    // Nothing after the last byte.
    assertGivesUp(GaveUp.Withdrawn, body(withdrawn = { ++asked > 5 }))
    assertEquals(6, asked)
  }

  @Test
  fun `nothing has gone out before the file is open`() {
    val body = body(file = { throw FileNotFoundException() })
    write(body)
    assertFalse(body.started)
  }

  @Test
  fun `the name it uploads with`() {
    for ((name, extension, expected) in listOf(
      Triple("IMG_1.JPG", ".jpg", "IMG_1.JPG"), Triple("DJI_0001", ".dng", "DJI_0001.dng"), Triple("scan", "", "scan"), Triple("a.b.HEIC", ".heic", "a.b.HEIC"),
      Triple(".nomedia", ".jpg", ".nomedia.jpg"), Triple("dot.", ".jpg", "dot.jpg"), Triple("photo.dng", ".dng", "photo.dng"),
    )) assertEquals(expected, uploadName(name, extension))
  }
}

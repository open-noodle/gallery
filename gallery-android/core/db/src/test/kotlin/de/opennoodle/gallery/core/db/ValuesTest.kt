package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.thumbhashColor
import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64

class ValuesTest {
  @Test
  fun `an id is its sixteen bytes, in the order of its text`() {
    val id = RemoteId.parse("00112233-4455-6677-8899-aabbccddeeff")!!
    assertArrayEquals(ByteArray(16) { (it * 0x11).toByte() }, id.toBytes())
    assertEquals(id, remoteId(id.toBytes()))
    assertThrows(IllegalArgumentException::class.java) { remoteId(ByteArray(15)) }
  }

  private fun millis(text: String) = Instant.parse(text).toEpochMilli()

  @Test
  fun `times outside the years 1 to 9999 are clamped, as in the Flutter app`() {
    assertEquals(millis("0001-01-01T00:00:00Z"), clampTime(millis("-0500-01-01T00:00:00Z")))
    assertEquals(millis("9999-12-31T00:00:00Z"), clampTime(millis("+12000-01-01T00:00:00Z")))
    assertEquals(millis("9999-12-31T00:00:00Z"), clampTime(millis("9999-12-31T18:00:00Z")))
    assertEquals(millis("2024-02-29T12:34:56.789Z"), clampTime(millis("2024-02-29T12:34:56.789Z")))
  }

  @Test
  fun `the day of a wall clock does not depend on any zone`() {
    assertEquals(LocalDate.of(2024, 2, 29).toEpochDay(), wallDay(millis("2024-02-29T23:59:59.999Z")))
    assertEquals(LocalDate.of(1969, 12, 31).toEpochDay(), wallDay(-1))
    assertEquals(LocalDate.of(9999, 12, 31).toEpochDay(), wallDay(millis("+12000-01-01T00:00:00Z")))
  }

  @Test
  fun `the day of an instant is the local one, also across a change of the clocks`() {
    val berlin = ZoneId.of("Europe/Berlin")
    assertEquals(LocalDate.of(2024, 1, 2).toEpochDay(), localDay(millis("2024-01-01T23:00:00Z"), berlin))
    assertEquals(LocalDate.of(2024, 1, 1).toEpochDay(), localDay(millis("2024-01-01T22:59:59Z"), berlin))
    assertEquals(LocalDate.of(2024, 7, 2).toEpochDay(), localDay(millis("2024-07-01T22:00:00Z"), berlin))
    assertEquals(LocalDate.of(1, 1, 1).toEpochDay(), localDay(Long.MIN_VALUE, berlin).coerceAtLeast(LocalDate.of(1, 1, 1).toEpochDay()))
  }

  /** The reference values are thumbHashToAverageRGBA of the reference JavaScript implementation. */
  @Test
  fun `the color is the average the thumbhash carries`() {
    fun color(hash: String) = "%08X".format(thumbhashColor(Base64.getDecoder().decode(hash)))
    assertEquals("FF565258", color("1QcSHQRnh493V4dIh4eXh1h4kJUI"))
    assertEquals(0, thumbhashColor(null))
    assertEquals(0, thumbhashColor(ByteArray(4)))
    // Black is a color.
    assertEquals(0xFF, thumbhashColor(ByteArray(25)) ushr 24)
  }

  /** On Android `androidx.sqlite.SQLiteException` is an alias, not a class: compiled against the JVM's it is not found there. */
  @Test
  fun `nothing here refers to the exception that only the JVM library has`() {
    val location = java.io.File(CoreDatabase::class.java.protectionDomain.codeSource.location.toURI())
    val classes: Map<String, ByteArray> = if (location.isDirectory) {
      location.walk().filter { it.extension == "class" }.associate { it.name to it.readBytes() }
    } else {
      java.util.zip.ZipFile(location).use { zip ->
        zip.entries().asSequence().filter { it.name.endsWith(".class") }.associate { it.name to zip.getInputStream(it).readBytes() }
      }
    }
    assertEquals(true, classes.size > 20)
    assertEquals(emptyList<String>(), classes.filterValues { "androidx/sqlite/SQLiteException" in String(it, Charsets.ISO_8859_1) }.keys.toList())
  }
}

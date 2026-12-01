package de.opennoodle.gallery.buildlogic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class TranslationsTest {
  @Test
  fun `the Flutter list gives file names and BCP-47 tags`() {
    val dart = """
      const Map<String, Locale> locales = {
        // Default locale
        'English (en)': Locale('en'),
        'Brazilian': Locale('pt', 'BR'),
        'Cantonese': Locale.fromSubtags(languageCode: 'yue', scriptCode: 'Hant'),
      };
      const List<Locale> other = [Locale('el', 'GR')];
    """
    assertEquals(listOf("en" to "en", "pt_BR" to "pt-BR", "yue_Hant" to "yue-Hant"), Translations.locales(dart))
  }

  @Test
  fun `groups are flattened and the administration pages left out`() {
    assertEquals(
      mapOf("a" to "A", "errors.x.y" to "Y"),
      Translations.flatten("""{"errors": {"x": {"y": "Y"}}, "a": "A", "admin": {"z": "Z"}}"""),
    )
    assertThrows(IllegalStateException::class.java) { Translations.flatten("""{"a": ["no"]}""") }
  }

  @Test
  fun `a catalog holds values by position, and -1 for a missing one`() {
    val bytes = ByteBuffer.wrap(Translations.catalog(listOf("a", "b", "c"), mapOf("a" to "é", "c" to "")))
    assertEquals(listOf(3, 2, -1, 0), List(4) { bytes.getInt() })
    assertArrayEquals("é".toByteArray(), ByteArray(2).also { bytes.get(it) })
    assertEquals(0, bytes.remaining())
  }

  @Test
  fun `keys become identifiers, and two that would become one are refused`() {
    val source = Translations.keysSource("p", listOf("a.b", "class", "9x"))
    for (line in listOf("val `a_b` get() = StringKey(0)", "val `class` get() = StringKey(1)", "val `_9x` get() = StringKey(2)")) {
      assertTrue(line, line in source)
    }
    assertThrows(IllegalArgumentException::class.java) { Translations.keysSource("p", listOf("a.b", "a_b")) }
  }
}

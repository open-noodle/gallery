package de.opennoodle.gallery.ui.design.strings

import com.ibm.icu.text.MessageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StringsTest {
  private val folder = File(System.getProperty("gallery.strings")!!)
  private val shipped = folder.resolve("locales.txt").readLines().map(::AppLocale)
  private val english = StringCatalog(folder.resolve("en.bin").readBytes())
  private val formats = MessageFormats { pattern, locale ->
    val format = MessageFormat(pattern, locale)
    MessageFormats.Message { format.format(it) }
  }

  private fun strings(tag: String) = Strings(AppLocale(tag), StringCatalog(folder.resolve("$tag.bin").readBytes()), english, formats)

  /** Strings made up here, to test what no translation happens to contain. */
  private fun made(translated: String?, english: String = "English", tag: String = "de") = Strings(
    AppLocale(tag),
    translated?.let { StringCatalog(catalog(it)) },
    StringCatalog(catalog(english)),
    formats,
  )

  private fun catalog(text: String): ByteArray {
    val bytes = text.toByteArray()
    return java.nio.ByteBuffer.allocate(8 + bytes.size).putInt(1).putInt(bytes.size).put(bytes).array()
  }

  private val only = StringKey(0)

  /** Upstream translations that are no ICU message. They show in English until they are fixed there. */
  private val knownBroken = setOf(
    AppLocale("el") to S.add_to_album_item_count,
    AppLocale("eu") to S.assets_added_to_album_partial_count,
  )

  @Test
  fun `every key of every shipped locale parses`() {
    val details = StringBuilder()
    val broken = shipped.flatMap { locale ->
      val catalog = StringCatalog(folder.resolve("${locale.tag}.bin").readBytes())
      assertEquals(locale.tag, S.COUNT, catalog.size)
      (0 until S.COUNT).map(::StringKey).filter { key ->
        try {
          catalog[key]?.let { formats.compile(it, locale.locale) }
          false
        } catch (e: IllegalArgumentException) {
          details.append("${locale.tag} ${catalog[key]}: ${e.message}\n")
          true
        }
      }.map { locale to it }
    }
    assertEquals(details.toString(), knownBroken, broken.toSet())
    for ((locale, key) in knownBroken) assertTrue(strings(locale.tag).get(key).contains("album"))
  }

  @Test
  fun `all locales of the Flutter app are here, the eleven fork ones complete`() {
    assertTrue("${shipped.size}", shipped.size >= 57)
    assertEquals(shipped.size, shipped.toSet().size)
    val overlay = Regex("\"([^\"]+)\": \"").findAll(File(System.getProperty("gallery.overlay")!!, "en.json").readText()).count()
    assertTrue(overlay > 500)
    for (tag in listOf("de", "fr", "it", "nl", "pl", "es", "pt", "pt-BR", "ru", "hu", "zh-Hans", "zh-Hant")) {
      assertTrue(tag, AppLocale(tag) in shipped)
      val catalog = StringCatalog(folder.resolve("$tag.bin").readBytes())
      val translated = (0 until S.COUNT).count { catalog[StringKey(it)] != null }
      assertTrue("$tag has $translated of ${S.COUNT}", translated > S.COUNT * 9 / 10)
      // A string only the Gallery overlay has.
      assertTrue(tag, catalog[S.spaces_connected_libraries] != null)
    }
  }

  @Test
  fun `strings are branded as the Flutter app's are`() {
    assertEquals("Support Noodle Gallery", strings("en").get(S.purchase_button_buy_immich))
    assertEquals("Noodle Gallery unterstützen", strings("de").get(S.purchase_button_buy_immich))
    for (locale in shipped) {
      val catalog = StringCatalog(folder.resolve("${locale.tag}.bin").readBytes())
      val named = (0 until S.COUNT).mapNotNull { catalog[StringKey(it)] }.filter { "Immich" in it }
      assertEquals(locale.tag, if (locale == AppLocale.English) named else emptyList<String>(), named)
    }
  }

  @Test
  fun `plurals follow the language`() {
    fun photos(tag: String, n: Int) = strings(tag).get(S.assets_count, "count" to n)
    assertEquals(listOf("1 asset", "5 assets"), listOf(1, 5).map { photos("en", it) })
    assertEquals(listOf("1 Datei", "5 Dateien"), listOf(1, 5).map { photos("de", it) })
    assertEquals("Russian has a form for few", 3, listOf(1, 3, 5).map { photos("ru", it).substringAfter(' ') }.toSet().size)
    // A text only the Gallery overlay has. Brazilian Portuguese counts 0 as one.
    assertEquals(listOf("0 espaço", "1 espaço", "5 espaços"), listOf(0, 1, 5).map { strings("pt-BR").get(S.spaces_result_count, "count" to it) })
    // A text only the Gallery overlay has. After a number the noun stays singular.
    assertEquals(listOf("1 tér", "5 tér"), listOf(1, 5).map { strings("hu").get(S.spaces_result_count, "count" to it) })
  }

  @Test
  fun `nested plurals, selects, numbers and quotes render`() {
    val pattern = "{who, select, me {You have {n, plural, one {one photo} other {{n, number} photos}}} other {{who} doesn''t}}"
    assertEquals("You have one photo", made(pattern).get(only, "who" to "me", "n" to 1))
    assertEquals("You have 12.480 photos", made(pattern).get(only, "who" to "me", "n" to 12_480))
    assertEquals("Ann doesn't", made(pattern).get(only, "who" to "Ann", "n" to 2))
    assertEquals("Don't '{x}'", made("Don't '''{x}'''").get(only))
  }

  @Test
  fun `tags mark parts, nested and inside plurals, and are left out of plain text`() {
    val strings = made("See <link>the <b>{n, plural, one {<i>one</i> doc} other {docs}}</b></link>.")
    val rich = strings.rich(only, "n" to 1)
    assertEquals(
      listOf("See " to emptyList(), "the " to listOf("link"), "one" to listOf("link", "b", "i"), " doc" to listOf("link", "b"), "." to emptyList()),
      rich.parts.map { it.text to it.tags },
    )
    assertEquals("See the docs.", strings.get(only, "n" to 2))
    assertEquals("Not a tag: a < b, <3", made("Not a tag: a < b, <3").get(only))
  }

  @Test
  fun `text in an argument is never read as a tag`() {
    val rich = made("Delete <b>{name}</b>?").rich(only, "name" to "<b>x</b>\uE200y")
    assertEquals(listOf("Delete " to emptyList(), "<b>x</b>y" to listOf("b"), "?" to emptyList()), rich.parts.map { it.text to it.tags })
  }

  @Test
  fun `a key the locale lacks, or whose translation is broken, is English with English rules`() {
    val english = "{n, plural, one {# photo} other {# photos}}"
    assertEquals("1,234 photos", made(null, english).get(only, "n" to 1234))
    assertEquals("1,234 photos", made("{n, plural, one {# Foto}", english).get(only, "n" to 1234))
    val swabian = StringCatalog(folder.resolve("swg.bin").readBytes())
    val missing = (0 until S.COUNT).map(::StringKey).first { swabian[it] == null && this.english[it]!!.none { c -> c in "{<'" } }
    assertEquals(this.english[missing], strings("swg").get(missing))
  }

  @Test
  fun `the Hungarian article fits what is filled in`() {
    fun hungarian(pattern: String, vararg values: Pair<String, Any>) = made(pattern, tag = "hu").get(only, *values)
    val photos = "Mind a(z) {n, plural, one {# fotó} other {# fotó}} mentve van"
    assertEquals(listOf("Mind az 5 fotó mentve van", "Mind a 132 fotó mentve van", "Mind az 1\u00a0001 fotó mentve van"), listOf(5, 132, 1001).map { hungarian(photos, "n" to it) })
    assertEquals("Mind a 12\u00a0480 fotó mentve van", hungarian(photos, "n" to 12_480))
    assertEquals("Az „Erdély” album", hungarian("A(z) „{album}” album", "album" to "Erdély"))
    assertEquals("A „Balaton” album", hungarian("A(z) „{album}” album", "album" to "Balaton"))
    assertEquals("Marad a(z) 🏖", hungarian("Marad a(z) {album}", "album" to "🏖"))
    assertEquals("the article a name has of its own", "Törlöd az „a(z) valami” albumot?", hungarian("Törlöd a(z) „{album}” albumot?", "album" to "a(z) valami"))
    assertEquals("a name cannot bring a mark", "Marad a Béla", hungarian("Marad a(z) {name}", "name" to "\uE300Béla"))
    assertEquals("Mind a(z) 5", made("Mind a(z) {n}", tag = "de").get(only, "n" to 5))
    assertEquals("a text of Immich's", "Hozzáadva az „Őszi képek” albumhoz", strings("hu").get(S.add_to_album_bottom_sheet_added, "album" to "Őszi képek"))
    assertEquals(listOf("A fotód mentve van", "Mind az 5 fotó mentve van", "Mind a 132 fotó mentve van"), listOf(1, 5, 132).map { strings("hu").get(S.backup_say_done, "count" to it) })
    assertEquals(listOf("Mind az 5 fotó fent van a szervereden", "Mind a 132 fotó fent van a szervereden"), listOf(5, 132).map { strings("hu").get(S.backup_verify_all, "count" to it) })
  }

  @Test
  fun `the Hungarian article looks past the marks of tags`() {
    val rich = made("Marad a(z) <b>{name}</b> és a(z) {n}.", tag = "hu").rich(only, "name" to "Anna", "n" to 2)
    assertEquals(listOf("Marad az " to emptyList(), "Anna" to listOf("b"), " és a 2." to emptyList()), rich.parts.map { it.text to it.tags })
  }

  @Test
  fun `a missing argument stays visible`() {
    assertEquals("Hello {name}", made("Hello {name}").get(only))
  }

  @Test
  fun `right to left`() {
    assertEquals(listOf("ar", "he"), shipped.filter { it.isRightToLeft }.map { it.tag }.sorted())
    for (tag in listOf("fa", "ur", "ku-Arab")) assertTrue(tag, AppLocale(tag).isRightToLeft)
    for (tag in listOf("ku-Latn", "en", "zh-Hant")) assertFalse(tag, AppLocale(tag).isRightToLeft)
  }

  @Test
  fun `the user's languages find ours`() {
    for ((wanted, expected) in listOf(
      "de-AT" to "de", "pt" to "pt", "pt-BR" to "pt-BR", "pt-AO" to "pt", "en-GB" to "en-GB", "en-AU" to "en",
      "zh" to "zh-Hans", "zh-CN" to "zh-Hans", "zh-TW" to "zh-Hant", "zh-HK" to "zh-Hant", "zh-Hant-HK" to "zh-Hant",
      "zh-Hans-TW" to "zh-Hans", "yue" to "yue-Hant", "yue-Hant-HK" to "yue-Hant", "sr" to "sr-Cyrl", "sr-Latn-RS" to "sr-Latn",
      "nb" to "nb-NO", "no-NO" to "nb-NO", "nn" to "nb-NO", "iw" to "he", "in-ID" to "id", "fil-PH" to "fil",
      "es-419" to "es", "de_CH" to "de", "ar-u-nu-latn" to "ar", "xx" to "en", "kab-DZ" to "kab", "kxm" to "kxm",
    )) assertEquals(wanted, expected, AppLocale.choose(listOf(wanted), shipped).tag)
    assertEquals("fr", AppLocale.choose(listOf("xx-YY", "fr-CA", "de"), shipped).tag)
    for (locale in shipped) assertEquals(locale, AppLocale.choose(listOf(locale.tag), shipped))
    assertEquals(AppLocale.English, AppLocale.choose(emptyList(), shipped))
  }
}

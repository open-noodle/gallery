package de.opennoodle.gallery.feature.settings

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.ui.design.strings.AppLocale
import org.junit.Assert.assertEquals
import org.junit.Test

/** `headers_settings.page.dart`, `language_settings.dart`. */
class SettingsTest {
  @Test
  fun `a header needs a name and a value that can be sent`() {
    for ((header, problem) in listOf(
      CustomHeader("", "") to null,
      CustomHeader("CF-Access-Client-Id", "abc.access") to null,
      CustomHeader(" X-Key ", " a b ") to null,
      CustomHeader("X-Key", "") to HeaderProblem.Empty,
      CustomHeader(" ", "v") to HeaderProblem.Empty,
      CustomHeader("X Key", "v") to HeaderProblem.Invalid,
      CustomHeader("X:Key", "v") to HeaderProblem.Invalid,
      CustomHeader("X-Ключ", "v") to HeaderProblem.Invalid,
      CustomHeader("X-Key", "a\nb") to HeaderProblem.Invalid,
      CustomHeader("X-Key", "é") to HeaderProblem.Invalid,
    )) assertEquals("$header", problem, HeaderProblem.of(header))
  }

  @Test
  fun `what is kept is trimmed, complete and once per name`() {
    assertEquals(
      listOf(CustomHeader("x-key", "2"), CustomHeader("B", "b")),
      HeaderProblem.cleaned(listOf(CustomHeader("X-Key", "1"), CustomHeader("", ""), CustomHeader(" B ", " b "), CustomHeader("x-key", "2"), CustomHeader("C", " "))),
    )
  }

  @Test
  fun `a language is found by its own name, its English one or its tag`() {
    val all = listOf("de", "fr", "zh-Hant", "ar").map { AppLocale(it) to nameOf(AppLocale(it)) }
    fun found(query: String) = search(all, query).map { it.first.tag }
    assertEquals(listOf("de"), found("deut"))
    assertEquals(listOf("de"), found(" german "))
    assertEquals(listOf("zh-Hant"), found("zh"))
    assertEquals(listOf("fr"), found("FRANÇ"))
    assertEquals(4, found(" ").size)
    assertEquals(emptyList<String>(), found("klingon"))
    assertEquals("Deutsch", nameOf(AppLocale("de")))
  }
}

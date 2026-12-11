package de.opennoodle.gallery.ui.design.strings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the app says before it asks for the location, in every language (`location_disclosure_copy_test.dart`). */
class DisclosureCopyTest {
  private val folder = File(System.getProperty("gallery.strings")!!)
  private val catalogs = folder.resolve("locales.txt").readLines().associateWith { StringCatalog(folder.resolve("$it.bin").readBytes()) }
  private val english = catalogs.getValue("en")

  private val required = mapOf(
    S.location_permission_content to listOf(
      "precise location", "Wi-Fi network name", "saved on this device for matching", "automatic server switching", "precise device location is not stored or shared",
    ),
    S.background_location_permission_content to listOf(
      "background location", "Wi-Fi network name", "saved on this device for matching", "automatic server switching", "precise device location is not stored or shared",
    ),
    S.map_no_location_permission_content to listOf("precise current location", "center the map", "current area", "precise device location is not stored or shared"),
    S.map_location_service_disabled_content to listOf("precise current location", "center the map", "current area", "Location services must be enabled", "open location settings"),
  )

  @Test
  fun `in English it says what is read, for what, and what becomes of it`() {
    for ((key, words) in required) for (word in words) assertTrue("$word in ${english[key]}", word in english[key].orEmpty())
  }

  @Test
  fun `in every language it is the app that asks, and a translation is one`() {
    for ((language, catalog) in catalogs) for (key in required.keys) {
      val text = catalog[key] ?: continue
      assertTrue("$language: $text", "Noodle Gallery" in text)
      assertFalse("$language: $text", "Immich" in text)
      if (language != "en") assertNotEquals(language, english[key], text)
    }
  }

  @Test
  fun `the languages that are kept up have them`() {
    for (language in listOf("de", "fr", "it", "nl", "pl", "es", "ru")) for (key in required.keys) assertTrue(language, catalogs.getValue(language)[key] != null)
  }
}

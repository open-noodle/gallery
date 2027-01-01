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
    // Play review asks for what is collected, for which feature, and for background location "even when the app is closed or
    // not in use"; it rejected the earlier wording (2026-04, 2026-12).
    S.location_permission_content to listOf(
      "Noodle Gallery collects location data to enable automatic server switching", "Wi-Fi network", "even when the app is closed or not in use",
      "saved only on this device", "Your location is not stored, sent to your server or shared",
    ),
    S.background_location_permission_content to listOf(
      "Noodle Gallery collects location data to enable automatic server switching even when the app is closed or not in use", "Wi-Fi network",
      "saved only on this device", "Your location is not stored, sent to your server or shared",
    ),
    // The map asks only for the foreground; it says so, because the app also declares background location (2026-12).
    S.map_no_location_permission_content to listOf(
      "Noodle Gallery collects location data to center the map", "current area", "only while you use the map and never in the background",
      "Your location is not stored, sent to your server or shared",
    ),
    // What the native map says before Android asks (Play rejected the map dialog's earlier title and wording, 2026-12).
    S.map_location_disclosure_content to listOf(
      "Noodle Gallery collects location data to enable", "on the map", "never in the background", "Your location is not stored, sent to your server or shared",
    ),
    S.map_location_disclosure_background to listOf(
      "automatic server switching", "Noodle Gallery collects location data", "even when the app is closed or not in use",
    ),
    S.map_location_service_disabled_content to listOf(
      "Noodle Gallery collects location data to center the map", "current area", "only while you use the map and never in the background",
      "Location services must be enabled", "open location settings",
    ),
  )

  // What backup says before Android asks for the photos and where they were taken (the intro, and the dialog before a fix).
  private val photos = mapOf(
    S.backup_intro_location_text to listOf("collects the location saved in your photos and videos", "in the background", "sent only to your server"),
    S.backup_intro_photos_text to listOf("reads the photos and videos on this phone", "in the background", "Nothing leaves this phone until you turn on backup"),
  )

  @Test
  fun `before the photos it says what is read, for what, and where it goes`() {
    for ((key, words) in photos) for (word in words) assertTrue("$word in ${english[key]}", word in english[key].orEmpty())
    for (language in listOf("de", "fr", "it", "nl", "pl", "es", "pt", "pt-BR", "ru", "hu", "zh-Hans", "zh-Hant")) for (key in photos.keys) {
      assertNotEquals(language, english[key], catalogs.getValue(language)[key])
    }
  }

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
    for (language in listOf("de", "fr", "it", "nl", "pl", "es", "pt", "pt-BR", "ru", "hu", "zh-Hans", "zh-Hant")) for (key in required.keys) assertTrue(language, catalogs.getValue(language)[key] != null)
  }
}

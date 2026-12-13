package de.opennoodle.gallery.ui.design

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.ui.design.strings.AndroidMessageFormats
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringCatalog
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The device's ICU is older than the one JVM tests use: Android 11 has ICU 66. */
@RunWith(AndroidJUnit4::class)
class DeviceStringsTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun everyKeyOfEveryLocaleParsesOnThisDevice() {
    val loader = StringsLoader(context)
    val broken = mutableListOf<String>()
    for (locale in loader.shipped) {
      val catalog = StringCatalog(context.assets.open("strings/${locale.tag}.bin").use { it.readBytes() })
      for (key in (0 until S.COUNT).map(::StringKey)) {
        val pattern = catalog[key] ?: continue
        try {
          AndroidMessageFormats.compile(pattern, locale.locale)
        } catch (e: IllegalArgumentException) {
          broken += "${locale.tag}: $pattern: ${e.message}"
        }
      }
    }
    // The two StringsTest knows.
    assertEquals(broken.joinToString("\n"), 2, broken.size)
  }

  @Test
  fun pluralsAndFallbackRender() {
    val loader = StringsLoader(context)
    assertEquals("5 Dateien", loader.load(AppLocale("de")).get(S.assets_count, "count" to 5))
    assertEquals("1 asset", loader.load(AppLocale.English).get(S.assets_count, "count" to 1))
  }
}

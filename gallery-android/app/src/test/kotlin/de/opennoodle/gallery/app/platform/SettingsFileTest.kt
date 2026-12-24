package de.opennoodle.gallery.app.platform

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.core.api.ViewerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsFileTest {
  @get:Rule val folder = TemporaryFolder()

  private val file get() = File(folder.root, "deep/settings")
  private val problems = mutableListOf<Exception>()
  private val waiting = mutableListOf<Runnable>()

  private fun open() = SettingsFile(file, { it.run() }, { problems += it })

  @Test
  fun `the defaults are the Flutter app's`() {
    assertEquals(AppSettings(ThemeChoice.System, "Indigo", false, true, true, false), open().state.value)
    assertTrue(problems.isEmpty())
  }

  @Test
  fun `what was chosen is there after a restart`() {
    open().change { it.copy(theme = ThemeChoice.Dark, haptics = false) }
    open().change { it.copy(readOnly = true) }
    assertEquals(AppSettings(theme = ThemeChoice.Dark, haptics = false, readOnly = true), open().state.value)
  }

  @Test
  fun `an arranged bar is there after a restart, a phone's and a wide window's apart`() {
    open().change { it.copy(bar = listOf("People", "Map")) }
    open().change { it.copy(barWide = listOf("Albums", "Spaces", "Library", "Favorites")) }
    val again = open().state.value
    assertEquals(listOf("People", "Map"), again.bar)
    assertEquals(listOf("Albums", "Spaces", "Library", "Favorites"), again.barWide)
    assertEquals("never arranged", null, AppSettings().bar)
  }

  @Test
  fun `a choice takes effect before it is stored, and the last one is stored`() {
    val settings = SettingsFile(file, { waiting += it }, { problems += it })
    settings.change { it.copy(haptics = false) }
    settings.change { it.copy(haptics = true, primaryColor = "Pink") }
    assertEquals("Pink", settings.state.value.primaryColor)
    waiting.reversed().forEach { it.run() }
    assertEquals(settings.state.value, open().state.value)
  }

  @Test
  fun `another version's file loses only what this one cannot read`() {
    file.parentFile!!.mkdirs()
    file.writeText("""{"theme":"Sepia","readOnly":true,"later":{"a":1}}""")
    assertEquals(AppSettings(readOnly = true), open().state.value)
    assertTrue(problems.isEmpty())
  }

  @Test
  fun `full HDR is off for settings stored before it, and kept once chosen`() {
    file.parentFile!!.mkdirs()
    file.writeText("""{"viewer":{"loadOriginal":true}}""")
    assertEquals(ViewerSettings(loadOriginal = true, hdr = false), open().state.value.viewer)
    open().change { it.copy(viewer = it.viewer.copy(hdr = true)) }
    assertEquals(ViewerSettings(loadOriginal = true, hdr = true), open().state.value.viewer)
  }

  @Test
  fun `a broken file is the defaults`() {
    file.parentFile!!.mkdirs()
    for (text in listOf("", "{", "[]", """{"readOnly":[]}""")) {
      file.writeText(text)
      assertEquals(text, AppSettings(), open().state.value)
    }
    assertEquals(4, problems.size)
  }

  @Test
  fun `a disk that is full costs the choice only its next start`() {
    val blocked = SettingsFile(File(file.apply { parentFile!!.mkdirs(); writeText("{}") }, "below"), { it.run() }, { problems += it })
    blocked.change { it.copy(haptics = false) }
    assertEquals(false, blocked.state.value.haptics)
    assertEquals(1, problems.size)
  }
}

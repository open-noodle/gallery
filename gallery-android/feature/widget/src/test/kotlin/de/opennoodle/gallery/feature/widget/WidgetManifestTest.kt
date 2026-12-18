package de.opennoodle.gallery.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** What launchers read and keep. */
class WidgetManifestTest {
  private fun xml(path: String): Element =
    DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main", path)).documentElement

  private fun NodeList.elements() = (0 until length).mapNotNull { item(it) as? Element }

  private val receivers = xml("AndroidManifest.xml").getElementsByTagName("receiver").elements()

  @Test
  fun `launchers remember these names`() {
    assertEquals(
      listOf(".RandomWidgetReceiver", ".MemoriesWidgetReceiver", ".PulseWidgetReceiver", ".BackupWidgetReceiver", ".MosaicWidgetReceiver", ".PersonWidgetReceiver", ".BirthdaysWidgetReceiver", ".QuickWidgetReceiver", ".CleanupWidgetReceiver", ".MidnightReceiver"),
      receivers.map { it.getAttribute("android:name") },
    )
    assertEquals("de.opennoodle.gallery.feature.widget.PersonWidgetReceiver", PersonWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.BirthdaysWidgetReceiver", BirthdaysWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.QuickWidgetReceiver", QuickWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.CleanupWidgetReceiver", CleanupWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.PulseWidgetReceiver", PulseWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.BackupWidgetReceiver", BackupWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.MosaicWidgetReceiver", MosaicWidgetReceiver::class.java.name)
    assertEquals("quick settings keep the tile by it", "de.opennoodle.gallery.feature.widget.BackupTile", BackupTile::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.RandomWidgetReceiver", RandomWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.MemoriesWidgetReceiver", MemoriesWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.WidgetConfigureActivity", WidgetConfigureActivity::class.java.name)
    assertEquals("in the work that waits", "de.opennoodle.gallery.feature.widget.RefreshWorker", RefreshWorker::class.java.name)
  }

  @Test
  fun `two cells by two, and every way larger`() {
    for (name in listOf("random", "memories", "pulse", "backup", "mosaic", "person", "birthdays", "quick", "cleanup")) {
      val widget = xml("res/xml/${name}_widget.xml")
      fun of(attribute: String) = widget.getAttribute("android:$attribute")
      assertEquals(listOf("110dp", "110dp", "110dp", "110dp"), listOf("minWidth", "minHeight", "minResizeWidth", "minResizeHeight").map(::of))
      assertEquals(listOf("2", "2"), listOf("targetCellWidth", "targetCellHeight").map(::of))
      assertEquals("horizontal|vertical", of("resizeMode"))
      assertEquals("home_screen", of("widgetCategory"))
      assertEquals("the phone is not woken", "0", of("updatePeriodMillis"))
      assertEquals("", of("maxResizeWidth"))
      assertEquals("nothing more to show past four by two", if (name in setOf("backup", "quick", "cleanup")) "180dp" else "", of("maxResizeHeight"))
      assertTrue(of("previewImage").isNotEmpty() && of("previewLayout").isNotEmpty() && of("description").startsWith("@string/"))
    }
  }

  @Test
  fun `random can be set up, at once or later, and memories has nothing to set`() {
    val random = xml("res/xml/random_widget.xml")
    assertEquals(WidgetConfigureActivity::class.java.name, random.getAttribute("android:configure"))
    assertEquals("reconfigurable|configuration_optional", random.getAttribute("android:widgetFeatures"))
    val memories = xml("res/xml/memories_widget.xml")
    assertEquals("" to "", memories.getAttribute("android:configure") to memories.getAttribute("android:widgetFeatures"))
    val pulse = xml("res/xml/pulse_widget.xml")
    assertEquals("All Spaces until one is chosen", WidgetConfigureActivity::class.java.name, pulse.getAttribute("android:configure"))
    assertEquals("reconfigurable|configuration_optional", pulse.getAttribute("android:widgetFeatures"))
    val backup = xml("res/xml/backup_widget.xml")
    assertEquals("" to "", backup.getAttribute("android:configure") to backup.getAttribute("android:widgetFeatures"))
    val quick = xml("res/xml/quick_widget.xml")
    assertEquals("nothing to choose", "" to "", quick.getAttribute("android:configure") to quick.getAttribute("android:widgetFeatures"))
    val cleanup = xml("res/xml/cleanup_widget.xml")
    assertEquals("nothing to choose", "" to "", cleanup.getAttribute("android:configure") to cleanup.getAttribute("android:widgetFeatures"))
    val mosaic = xml("res/xml/mosaic_widget.xml")
    assertEquals("an album or a Space is chosen first", WidgetConfigureActivity::class.java.name to "reconfigurable", mosaic.getAttribute("android:configure") to mosaic.getAttribute("android:widgetFeatures"))
    val person = xml("res/xml/person_widget.xml")
    assertEquals("a person is chosen first", WidgetConfigureActivity::class.java.name to "reconfigurable", person.getAttribute("android:configure") to person.getAttribute("android:widgetFeatures"))
    val birthdays = xml("res/xml/birthdays_widget.xml")
    assertEquals(
      "everyone's at once, reconfigurable to the favorites' or a Space's", WidgetConfigureActivity::class.java.name to "reconfigurable|configuration_optional",
      birthdays.getAttribute("android:configure") to birthdays.getAttribute("android:widgetFeatures"),
    )
  }

  @Test
  fun `the midnight alarm reaches only the app, and is set again when the clock, the zone, the phone or the app changes`() {
    val midnight = receivers.single { it.getAttribute("android:name") == ".MidnightReceiver" }
    assertEquals("false", midnight.getAttribute("android:exported"))
    assertEquals(
      setOf("BOOT_COMPLETED", "MY_PACKAGE_REPLACED", "TIME_SET", "TIMEZONE_CHANGED"),
      midnight.getElementsByTagName("action").elements().map { it.getAttribute("android:name").substringAfterLast('.') }.toSet(),
    )
    val permissions = xml("AndroidManifest.xml").getElementsByTagName("uses-permission").elements().map { it.getAttribute("android:name") }
    assertEquals(listOf("android.permission.RECEIVE_BOOT_COMPLETED"), permissions)
    assertEquals("de.opennoodle.gallery.feature.widget.MidnightReceiver", MidnightReceiver::class.java.name)
  }

  @Test
  fun `the tile is the system's to bind, and drawn when the app asks`() {
    val tile = xml("AndroidManifest.xml").getElementsByTagName("service").elements().single { it.getAttribute("android:name") == ".BackupTile" }
    assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.getAttribute("android:permission"))
    assertEquals("true", tile.getAttribute("android:exported"))
    assertEquals("@string/widget_backup_tile", tile.getAttribute("android:label"))
    val action = tile.getElementsByTagName("action").elements().single()
    assertEquals("android.service.quicksettings.action.QS_TILE", action.getAttribute("android:name"))
    val meta = tile.getElementsByTagName("meta-data").elements().associate { it.getAttribute("android:name") to it.getAttribute("android:value") }
    assertEquals(mapOf("android.service.quicksettings.ACTIVE_TILE" to "true"), meta)
  }
}

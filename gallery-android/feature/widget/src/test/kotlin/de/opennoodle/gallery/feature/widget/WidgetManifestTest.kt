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
    assertEquals(listOf(".RandomWidgetReceiver", ".MemoriesWidgetReceiver"), receivers.map { it.getAttribute("android:name") })
    assertEquals("de.opennoodle.gallery.feature.widget.RandomWidgetReceiver", RandomWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.MemoriesWidgetReceiver", MemoriesWidgetReceiver::class.java.name)
    assertEquals("de.opennoodle.gallery.feature.widget.WidgetConfigureActivity", WidgetConfigureActivity::class.java.name)
    assertEquals("in the work that waits", "de.opennoodle.gallery.feature.widget.RefreshWorker", RefreshWorker::class.java.name)
  }

  @Test
  fun `two cells by two, and every way larger`() {
    for (name in listOf("random", "memories")) {
      val widget = xml("res/xml/${name}_widget.xml")
      fun of(attribute: String) = widget.getAttribute("android:$attribute")
      assertEquals(listOf("110dp", "110dp", "110dp", "110dp"), listOf("minWidth", "minHeight", "minResizeWidth", "minResizeHeight").map(::of))
      assertEquals(listOf("2", "2"), listOf("targetCellWidth", "targetCellHeight").map(::of))
      assertEquals("horizontal|vertical", of("resizeMode"))
      assertEquals("home_screen", of("widgetCategory"))
      assertEquals("the phone is not woken", "0", of("updatePeriodMillis"))
      assertEquals("", of("maxResizeWidth"))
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
  }
}

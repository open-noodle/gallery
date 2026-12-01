package de.opennoodle.gallery.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** What a user's data depends on and no screen would show. */
class ManifestTest {
  private fun xml(path: String): Element =
    DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main", path)).documentElement

  private fun NodeList.elements() = (0 until length).mapNotNull { item(it) as? Element }

  private val application = xml("AndroidManifest.xml").getElementsByTagName("application").elements().single()

  @Test
  fun `nothing is backed up or transferred`() {
    assertEquals("false", application.getAttribute("android:allowBackup"))
    assertEquals("false", application.getAttribute("android:fullBackupContent"))
    assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
    val sections = xml("res/xml/data_extraction_rules.xml").childNodes.elements()
    assertEquals(listOf("cloud-backup", "device-transfer", "cross-platform-transfer"), sections.map { it.tagName })
    for (section in sections) {
      val rules = section.childNodes.elements()
      assertTrue(rules.all { it.tagName == "exclude" && it.getAttribute("path") == "." })
      assertEquals(
        setOf("root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref"),
        rules.map { it.getAttribute("domain") }.toSet(),
      )
    }
  }

  @Test
  fun `plain http and user certificates are allowed`() {
    assertEquals("@xml/network_security_config", application.getAttribute("android:networkSecurityConfig"))
    val config = xml("res/xml/network_security_config.xml")
    assertEquals("true", config.getElementsByTagName("base-config").elements().single().getAttribute("cleartextTrafficPermitted"))
    assertEquals(listOf("system", "user"), config.getElementsByTagName("certificates").elements().map { it.getAttribute("src") })
  }

  @Test
  fun `back is predictive, languages are listed, right to left is on`() {
    assertEquals("true", application.getAttribute("android:enableOnBackInvokedCallback"))
    assertEquals("@xml/locales_config", application.getAttribute("android:localeConfig"))
    assertEquals("true", application.getAttribute("android:supportsRtl"))
  }

  @Test
  fun `the preview claims neither links nor the sign-in callback of the Flutter app`() {
    assertEquals(0, xml("AndroidManifest.xml").getElementsByTagName("data").length)
  }
}

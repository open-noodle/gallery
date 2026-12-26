package de.opennoodle.gallery.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Background backup tells of an ended session as soon as it starts, from another thread: an expired session is stored, so it is
 * there at once. Started while [AppCore] was still being made, it found no notices to tell it with and the app crashed.
 */
class StartOrderRuleTest {
  private val graph = File(System.getProperty("user.dir"), "src/main/kotlin/de/opennoodle/gallery/app/AppGraph.kt").readText()

  @Test
  fun `background backup starts only once what it tells with is made`() {
    val starts = Regex("""\bbackground\.start\(\)""").findAll(graph).map { it.range.first }.toList()
    assertEquals("one start, by name", 1, starts.size)
    val notices = graph.indexOf("val notices: BackupNotices =")
    assertTrue("notices are made before it", notices in 0 until starts.single())
    val made = graph.substring(graph.indexOf("val background = BackgroundBackup("), graph.indexOf("val screens = BackupScreens("))
    assertTrue("not started as it is made", ".start()" !in made)
  }
}

package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldersTest {
  private val down = Navigation().push(Route.People).push(Route.Folder()).push(Route.Folder("a")).push(Route.Folder("a/b"))

  @Test
  fun `a folder above goes back to its page, and what lay below it stays`() {
    assertEquals(listOf(Route.People, Route.Folder(), Route.Folder("a")), toFolder(down, "a").pages.map { it.route })
    assertEquals(listOf(Route.People, Route.Folder()), toFolder(down, "").pages.map { it.route })
  }

  @Test
  fun `one that is not on the stack, as after a link, is opened`() {
    assertEquals(Route.Folder("x"), toFolder(down, "x").pages.last().route)
    assertEquals("where one is, nothing happens", down, toFolder(down, "a/b"))
  }

  @Test
  fun `folders are a page that links may open`() {
    assertTrue(Registry.canOpen(Route.Folder("a")))
  }
}

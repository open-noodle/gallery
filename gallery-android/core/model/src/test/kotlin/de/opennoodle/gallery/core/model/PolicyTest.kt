package de.opennoodle.gallery.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyTest {
  @Test
  fun `a capability nobody declared is absent`() {
    for (capability in Capability.entries) assertFalse(capability in Capabilities.Unknown)
    val some = Capabilities(setOf(Capability.Trash), loaded = true)
    assertEquals(listOf(Capability.Trash), Capability.entries.filter { it in some })
  }

  @Test
  fun `not loaded is not the same as unsupported`() {
    assertFalse(Capabilities.Unknown.loaded)
    assertTrue(Capabilities(loaded = true).loaded)
  }

  @Test
  fun `roles from the wire, and none for a role from a newer server`() {
    assertEquals(
      listOf(SpaceRole.Viewer, SpaceRole.Editor, SpaceRole.Owner),
      listOf("viewer", "editor", "owner").map { SpaceRole.of(it) },
    )
    for (unknown in listOf(null, "", "Owner", "moderator")) assertNull(SpaceRole.of(unknown))
  }

  @Test
  fun `read-only mode leaves Photos and looking`() {
    val free = Policy()
    assertEquals(listOf(true, true, true), listOf(free.canSelect, free.canAct, free.canSearch))
    assertEquals(Tab.entries, Tab.entries.filter(free::canOpen))
    val locked = Policy(readOnly = true)
    assertEquals(List(3) { false }, listOf(locked.canSelect, locked.canAct, locked.canSearch))
    assertEquals(listOf(Tab.Photos), Tab.entries.filter(locked::canOpen))
  }
}

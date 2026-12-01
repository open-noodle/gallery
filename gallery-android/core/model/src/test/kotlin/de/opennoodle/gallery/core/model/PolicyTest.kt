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
  fun `who may edit and manage a space`() {
    val table = mapOf(null to (false to false), SpaceRole.Viewer to (false to false), SpaceRole.Editor to (true to false), SpaceRole.Owner to (true to true))
    assertEquals(SpaceRole.entries.size + 1, table.size)
    for ((role, expected) in table) {
      val policy = Policy(role)
      assertEquals("$role", expected, policy.canEditSpace to policy.canManageSpace)
      val readOnly = Policy(role, readOnly = true)
      assertEquals("$role read-only", false to false, readOnly.canEditSpace to readOnly.canManageSpace)
    }
    assertEquals(Policy(null), Policy.Denied)
  }
}

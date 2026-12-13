package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.api.Given.context
import de.opennoodle.gallery.core.api.Given.everything
import de.opennoodle.gallery.core.api.Given.id
import de.opennoodle.gallery.core.api.Given.user
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Test

/** Links, partners and activity: every combination of what decides, against tables written by hand. */
class SharingPolicyTest {
  private fun context(viewer: RemoteId? = id("me"), readOnly: Boolean = false, online: Boolean = true, capabilities: Capabilities = everything) =
    CollectionContext(viewer, capabilities, Policy(readOnly = readOnly), online)

  private fun album(role: AlbumRole?, enabled: Boolean, shared: Boolean) = Given.album("a").let {
    Album(it.id, it.name, "", 0, 0, null, enabled, AlbumOrder.NewestFirst, 0, null, null, user("me"), role, shared)
  }

  @Test
  fun `links and partners are changed with the server, and not in read-only mode or by nobody`() {
    for (viewer in listOf(id("me"), null)) for (readOnly in listOf(false, true)) for (online in listOf(true, false)) {
      val want = when {
        viewer == null || readOnly -> CollectionAccess.Hidden
        online -> CollectionAccess.Allowed
        else -> CollectionAccess.Disabled(DisabledReason.Offline)
      }
      // Every server has them, and what it can do may not be known yet.
      for (capabilities in listOf(everything, Capabilities.Unknown)) {
        assertEquals("$viewer $readOnly $online", want, linkAccess(context(viewer, readOnly, online, capabilities)))
        assertEquals("$viewer $readOnly $online", want, partnerAccess(context(viewer, readOnly, online, capabilities)))
      }
    }
  }

  @Test
  fun `activity is for albums that are shared and whose owner wants it`() {
    for (enabled in listOf(true, false)) for (shared in listOf(true, false)) {
      assertEquals("$enabled $shared", enabled && shared, hasActivity(album(AlbumRole.Viewer, enabled, shared)))
    }
  }

  @Test
  fun `every role says something, while it is wanted and the server is there`() {
    for (role in AlbumRole.entries + null) for (enabled in listOf(true, false)) for (readOnly in listOf(false, true)) for (online in listOf(true, false)) {
      val want = when {
        readOnly -> CollectionAccess.Hidden
        !enabled -> CollectionAccess.Disabled(DisabledReason.TurnedOff)
        online -> CollectionAccess.Allowed
        else -> CollectionAccess.Disabled(DisabledReason.Offline)
      }
      assertEquals("$role $enabled $readOnly $online", want, activityAccess(album(role, enabled, true), context(readOnly = readOnly, online = online)))
    }
    assertEquals(CollectionAccess.Hidden, activityAccess(album(AlbumRole.Owner, true, true), context(viewer = null)))
  }

  @Test
  fun `one's own goes, and in one's own album everybody's`() {
    for (role in AlbumRole.entries + null) for (by in listOf("me", "ben", null)) for (readOnly in listOf(false, true)) for (online in listOf(true, false)) {
      val want = (by == "me" || role == AlbumRole.Owner) && !readOnly && online
      assertEquals("$role $by $readOnly $online", want, mayRemoveActivity(by?.let(::id), album(role, true, true), context(readOnly = readOnly, online = online)))
    }
    assertEquals("who is nobody is not the author of what nobody said", false, mayRemoveActivity(null, album(AlbumRole.Owner, true, true), context(viewer = null)))
  }

  // `partner_service_test.dart`, getCandidates

  private fun partners(vararg sharedWith: String, by: List<String> = emptyList()) =
    Partners(sharedWith.map { Partner(user(it), false) }, by.map { Partner(user(it), true) })

  private fun candidates(partners: Partners, vararg users: String) =
    partnerCandidates(users.map { ServerUser(id(it), it) }, partners, context.viewer).map { it.name }

  @Test
  fun `the other users, without oneself, by name`() = assertEquals(listOf("ann", "Ben"), candidates(partners(), "me", "Ben", "ann"))

  @Test
  fun `without those one shares with already`() = assertEquals(listOf("ben"), candidates(partners("ann"), "ann", "ben"))

  @Test
  fun `with those who share and are not shared with`() = assertEquals(listOf("ann"), candidates(partners(by = listOf("ann")), "ann"))
}

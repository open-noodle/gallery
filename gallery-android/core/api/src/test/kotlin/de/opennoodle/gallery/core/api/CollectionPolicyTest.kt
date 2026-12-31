package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.api.Given.album
import de.opennoodle.gallery.core.api.Given.context
import de.opennoodle.gallery.core.api.Given.everything
import de.opennoodle.gallery.core.api.Given.id
import de.opennoodle.gallery.core.api.Given.member
import de.opennoodle.gallery.core.api.Given.space
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every role with every operation. The tables are written by hand: for albums from `remote_album.page.dart`, `album_options.page.dart`
 * and the action matrix (the server allows editors more, as `access.ts` says, and the app offers it nowhere); for spaces from
 * `shared-spaces-permission-matrix.md` as amended by `2026-07-25-rename-spaces-design.md` (editors edit the name, the description
 * and the color), `2026-08-04-space-album-folders-design.md` (editors have the folders), `2026-08-31-space-hide-from-timeline-design.md`
 * (every member hides for themselves), `2026-08-23-space-share-links-contributed-assets-design.md` and
 * `2026-10-24-space-editor-member-management-design.md`.
 */
class CollectionPolicyTest {
  private fun context(
    capabilities: Capabilities = everything, readOnly: Boolean = false, online: Boolean = true, viewer: RemoteId? = id("me"),
  ) = CollectionContext(viewer, capabilities, Policy(readOnly = readOnly), online)

  /**
   * One letter per role: `a` allowed, `-` hidden. Then what becomes of it without the server: `s` is disabled, `m` hidden, `l` (to
   * look at what was known last) and `v` stay. Read-only mode leaves `v` alone.
   */
  private val albums = mapOf(
    //                               Owner, Editor, Viewer, none
    AlbumOperation.View to "aaa- v",
    AlbumOperation.Edit to "aa-- s",
    AlbumOperation.AddPhotos to "aa-- s",
    AlbumOperation.RemovePhotos to "a--- s",
    AlbumOperation.SetCover to "a--- s",
    AlbumOperation.ChangeOrder to "a--- s",
    AlbumOperation.SetActivity to "a--- s",
    AlbumOperation.AddUsers to "a--- s",
    AlbumOperation.RemoveUsers to "a--- s",
    AlbumOperation.Leave to "-aa- s",
    AlbumOperation.ShareLink to "a--- s",
    AlbumOperation.LinkToSpace to "a--- s",
    AlbumOperation.UnlinkFromSpace to "a--- s",
    AlbumOperation.Delete to "a--- s",
    // specs/2026-12-15-native-album-pinning-design.md: the owner, like the other menu items, disabled offline.
    AlbumOperation.Pin to "a--- s",
  )
  private val albumRoles = listOf(AlbumRole.Owner, AlbumRole.Editor, AlbumRole.Viewer, null)

  private val spaces = mapOf(
    //                                        Owner, Editor, Viewer, none
    SpaceOperation.View to "aaa- v",
    SpaceOperation.ViewMembers to "aaa- l",
    SpaceOperation.ViewPeople to "aaa- l",
    SpaceOperation.ViewAlbums to "aaa- l",
    SpaceOperation.ShowInTimeline to "aaa- s",
    SpaceOperation.SetPreferences to "aaa- s",
    SpaceOperation.HideAlbumFromMyTimeline to "aaa- s",
    SpaceOperation.Leave to "-aa- s",
    SpaceOperation.Edit to "aa-- s",
    SpaceOperation.AddPhotos to "aa-- s",
    SpaceOperation.RemovePhotos to "aa-- s",
    SpaceOperation.ShareLink to "aa-- s",
    SpaceOperation.SetCover to "aa-- s",
    SpaceOperation.EditPeople to "aa-- s",
    SpaceOperation.CreateAlbum to "aa-- s",
    SpaceOperation.LinkAlbum to "aa-- s",
    SpaceOperation.UnlinkAlbum to "aa-- s",
    SpaceOperation.ShowAlbumInSpace to "aa-- s",
    SpaceOperation.AddToAlbum to "aa-- s",
    SpaceOperation.RemoveFromAlbum to "aa-- s",
    SpaceOperation.CreateFolder to "aa-- s",
    SpaceOperation.EditFolder to "aa-- s",
    SpaceOperation.MoveAlbum to "aa-- s",
    SpaceOperation.AddMembers to "a--- m",
    SpaceOperation.ChangeRoles to "a--- m",
    SpaceOperation.SetMemberPermissions to "---- m",
    SpaceOperation.RemoveMembers to "a--- m",
    SpaceOperation.Delete to "a--- s",
  )
  private val spaceRoles = listOf(SpaceRole.Owner, SpaceRole.Editor, SpaceRole.Viewer, null)

  private fun expected(table: String, role: Int, online: Boolean, readOnly: Boolean): CollectionAccess {
    val kind = table[5]
    return when {
      table[role] == '-' -> CollectionAccess.Hidden
      kind == 'v' -> CollectionAccess.Allowed
      readOnly -> CollectionAccess.Hidden
      kind == 'l' || online -> CollectionAccess.Allowed
      kind == 'm' -> CollectionAccess.Hidden
      else -> CollectionAccess.Disabled(DisabledReason.Offline)
    }
  }

  @Test
  fun `every role with every operation of an album`() {
    assertEquals(AlbumOperation.entries.toSet(), albums.keys)
    assertEquals("a new role is a new column", AlbumRole.entries.toSet(), albumRoles.filterNotNull().toSet())
    for ((operation, table) in albums) for ((i, role) in albumRoles.withIndex()) for (online in listOf(true, false)) for (readOnly in listOf(true, false)) {
      assertEquals("$operation $role online=$online readOnly=$readOnly", expected(table, i, online, readOnly), albumAccess(operation, role, context(online = online, readOnly = readOnly)))
    }
  }

  @Test
  fun `every role with every operation of a space`() {
    assertEquals(SpaceOperation.entries.toSet(), spaces.keys)
    assertEquals("a new role is a new column", SpaceRole.entries.toSet(), spaceRoles.filterNotNull().toSet())
    for ((operation, table) in spaces) for ((i, role) in spaceRoles.withIndex()) for (online in listOf(true, false)) for (readOnly in listOf(true, false)) {
      assertEquals("$operation $role online=$online readOnly=$readOnly", expected(table, i, online, readOnly), spaceAccess(operation, role, context(online = online, readOnly = readOnly)))
    }
  }

  @Test
  fun `what an older server does not have is hidden from everybody`() {
    val albumsNeed = mapOf(
      AlbumOperation.LinkToSpace to Capability.SpaceAlbums, AlbumOperation.UnlinkFromSpace to Capability.SpaceAlbums,
      AlbumOperation.Pin to Capability.AlbumPinning,
    )
    for (operation in AlbumOperation.entries) for (missing in Capability.entries) for ((i, role) in albumRoles.withIndex()) {
      val hidden = albumsNeed[operation] == missing ||
        operation == AlbumOperation.Edit && role == AlbumRole.Editor && missing == Capability.AlbumEditors
      val want = if (hidden) CollectionAccess.Hidden else expected(albums.getValue(operation), i, online = true, readOnly = false)
      assertEquals("$operation $role without $missing", want, albumAccess(operation, role, context(Capabilities(Capability.entries.toSet() - missing, true))))
    }
    val inAlbums = setOf(
      SpaceOperation.ViewAlbums, SpaceOperation.HideAlbumFromMyTimeline, SpaceOperation.CreateAlbum, SpaceOperation.LinkAlbum, SpaceOperation.UnlinkAlbum,
      SpaceOperation.ShowAlbumInSpace, SpaceOperation.AddToAlbum, SpaceOperation.RemoveFromAlbum, SpaceOperation.CreateFolder, SpaceOperation.EditFolder,
      SpaceOperation.MoveAlbum,
    )
    for (operation in SpaceOperation.entries) for (missing in Capability.entries) for ((i, role) in spaceRoles.withIndex()) {
      val hidden = when (missing) {
        Capability.SharedSpaces -> true
        Capability.SpaceAlbums -> operation in inAlbums
        Capability.SpaceAlbumFolders -> operation in setOf(SpaceOperation.CreateFolder, SpaceOperation.EditFolder, SpaceOperation.MoveAlbum)
        Capability.SpaceAlbumHiding -> operation == SpaceOperation.HideAlbumFromMyTimeline
        else -> false
      }
      val want = if (hidden) CollectionAccess.Hidden else expected(spaces.getValue(operation), i, online = true, readOnly = false)
      assertEquals("$operation $role without $missing", want, spaceAccess(operation, role, context(Capabilities(Capability.entries.toSet() - missing, true))))
    }
    for (operation in SpaceOperation.entries) {
      assertEquals("not known yet", CollectionAccess.Hidden, spaceAccess(operation, SpaceRole.Owner, context(Capabilities.Unknown)))
    }
  }

  @Test
  fun `people are not there where faces are not recognized`() {
    for (operation in SpaceOperation.entries) for ((i, role) in spaceRoles.withIndex()) {
      val people = operation == SpaceOperation.ViewPeople || operation == SpaceOperation.EditPeople
      val want = if (people) CollectionAccess.Hidden else expected(spaces.getValue(operation), i, online = true, readOnly = false)
      assertEquals("$operation $role", want, spaceAccess(operation, role, context, hasPeople = false))
    }
  }

  /**
   * The role matrix of `2026-10-24-space-editor-member-management-design.md`: both settings of the space and of the server, each
   * role. What the server sends is computed here from the design's text, not by the app.
   */
  @Test
  fun `the owner's two settings decide for editors, the server's default where they are not set, and nobody else gains`() {
    val bools = listOf(true, false)
    for (role in spaceRoles) for (add in listOf(null, true, false)) for (roles in listOf(null, true, false)) for (serverAdd in bools) for (serverRoles in bools) {
      val editorAdds = if (add != null) add else serverAdd
      val editorChanges = if (roles != null) roles else serverRoles
      val mayAdd = role == SpaceRole.Owner || role == SpaceRole.Editor && editorAdds
      val mayChange = role == SpaceRole.Owner || role == SpaceRole.Editor && editorChanges
      val management = MemberManagement(add, roles, serverAdd, serverRoles, mayAdd, mayChange)
      fun allowed(operation: SpaceOperation, online: Boolean = true) =
        spaceAccess(operation, role, context(online = online), management) == CollectionAccess.Allowed
      val at = "$role space=$add/$roles server=$serverAdd/$serverRoles"
      assertEquals(at, mayAdd, allowed(SpaceOperation.AddMembers))
      assertEquals(at, mayChange, allowed(SpaceOperation.ChangeRoles))
      assertEquals(at, role == SpaceRole.Owner, allowed(SpaceOperation.SetMemberPermissions))
      assertEquals(at, role == SpaceRole.Owner, allowed(SpaceOperation.RemoveMembers))
      assertEquals(at, role == SpaceRole.Owner, allowed(SpaceOperation.Delete))
      for (operation in listOf(SpaceOperation.AddMembers, SpaceOperation.ChangeRoles, SpaceOperation.SetMemberPermissions, SpaceOperation.RemoveMembers)) {
        assertFalse("$at offline", allowed(operation, online = false))
      }
      assertEquals(add, management.setting(MemberPermission.EditorsAddMembers))
      assertEquals(roles, management.setting(MemberPermission.EditorsChangeRoles))
      assertEquals(serverAdd, management.serverDefault(MemberPermission.EditorsAddMembers))
      assertEquals(serverRoles, management.serverDefault(MemberPermission.EditorsChangeRoles))
    }
  }

  @Test
  fun `the server's decision wins over the role`() {
    val none = MemberManagement(null, null, false, false, canAddMembers = false, canChangeRoles = false)
    assertEquals(CollectionAccess.Hidden, spaceAccess(SpaceOperation.AddMembers, SpaceRole.Owner, context, none))
    val all = MemberManagement(null, null, true, true, canAddMembers = true, canChangeRoles = true)
    assertEquals(CollectionAccess.Allowed, spaceAccess(SpaceOperation.ChangeRoles, SpaceRole.Editor, context, all))
  }

  @Test
  fun `what tapping a member offers, for every pair of roles`() {
    val change = setOf(MemberAction.MakeEditor, MemberAction.MakeViewer)
    val remove = setOf(MemberAction.Remove)
    val leave = setOf(MemberAction.Leave)
    val off = MemberManagement(null, null, false, false, false, false)
    val on = MemberManagement(null, true, false, false, true, true)
    val owner = MemberManagement(null, null, false, false, true, true)
    // Who looks, with what the server says of them; and of whom: the creator, another owner, an editor, a viewer, a role of a later server, themselves.
    for ((role, management, wants) in listOf(
      Triple(SpaceRole.Owner, owner, listOf(emptySet(), emptySet(), change + remove, change + remove, emptySet(), emptySet())),
      Triple(SpaceRole.Owner, null, listOf(emptySet(), emptySet(), change + remove, change + remove, emptySet(), emptySet())),
      Triple(SpaceRole.Editor, off, listOf(emptySet(), emptySet(), emptySet(), emptySet(), emptySet(), leave)),
      Triple(SpaceRole.Editor, null, listOf(emptySet(), emptySet(), emptySet(), emptySet(), emptySet(), leave)),
      Triple(SpaceRole.Editor, on, listOf(emptySet(), emptySet(), change, change, emptySet(), leave)),
      Triple(SpaceRole.Viewer, off, listOf(emptySet(), emptySet(), emptySet(), emptySet(), emptySet(), leave)),
      Triple(null, off, List(6) { emptySet() }),
    )) {
      val others = listOf(
        member("creator", SpaceRole.Owner), member("another", SpaceRole.Owner), member("ed", SpaceRole.Editor), member("vi", SpaceRole.Viewer),
        member("later", null), member("me", role),
      )
      val space = space("s", role, "creator", others, management)
      for ((member, want) in others.zip(wants)) assertEquals("$role ${management?.canChangeRoles} on ${member.user.name}", want, memberActions(space, member, context))
      for (member in others) {
        assertEquals("offline", emptySet<MemberAction>(), memberActions(space, member, context(online = false)))
        assertEquals("read-only", emptySet<MemberAction>(), memberActions(space, member, context(readOnly = true)))
      }
    }
    // Made by somebody whose row says something else.
    assertEquals(emptySet<MemberAction>(), memberActions(space("s", SpaceRole.Owner, "creator"), member("creator", SpaceRole.Viewer), context))
  }

  @Test
  fun `whoever made a space owns it`() {
    val me = id("me")
    for (member in SpaceRole.entries + null) assertEquals(SpaceRole.Owner, spaceRole(me, member, me))
    for (member in SpaceRole.entries + null) assertEquals(member, spaceRole(id("another"), member, me))
    for (member in SpaceRole.entries + null) assertEquals("nobody signed in", null, spaceRole(me, member, null))
    assertEquals(null, SpaceRole.of("admin"))
    assertEquals(null, AlbumRole.of("admin"))
    for (role in AlbumRole.entries) assertEquals(role, AlbumRole.of(role.name.lowercase()))
  }

  @Test
  fun `a long press on a card offers nothing to a viewer`() {
    assertEquals(listOf(SpaceOperation.Edit, SpaceOperation.Delete), spaceCardActions(SpaceRole.Owner, context))
    assertEquals(listOf(SpaceOperation.Edit), spaceCardActions(SpaceRole.Editor, context))
    assertEquals(emptyList<SpaceOperation>(), spaceCardActions(SpaceRole.Viewer, context))
    assertEquals(emptyList<SpaceOperation>(), spaceCardActions(null, context))
    assertEquals("to be shown as offline", listOf(SpaceOperation.Edit), spaceCardActions(SpaceRole.Editor, context(online = false)))
  }

  @Test
  fun `a person of a space is edited by its editors, and where the space is not known the server decides`() {
    assertTrue(mayEditSpacePerson(space("s", SpaceRole.Owner)))
    assertTrue(mayEditSpacePerson(space("s", SpaceRole.Editor)))
    assertFalse(mayEditSpacePerson(space("s", SpaceRole.Viewer)))
    assertFalse(mayEditSpacePerson(space("s", null)))
    assertTrue(mayEditSpacePerson(null))
  }

  // Pickers

  @Test
  fun `a picker hides the albums the viewer only looks at, and no others`() {
    val all = listOf(album("own"), album("edits", "ben", AlbumRole.Editor), album("looks", "ben", AlbumRole.Viewer), album("unknown", "ben", null))
    assertEquals(listOf("own", "edits", "unknown"), albumsToAddTo(all).map { it.name })
    assertEquals(emptyList<Album>(), albumsToAddTo(all.filter { it.role == AlbumRole.Viewer }))
    assertEquals(emptyList<Album>(), albumsToAddTo(emptyList()))
  }

  @Test
  fun `a picker offers the spaces that can be written to, by name, without its own`() {
    val all = listOf(space("zoo", SpaceRole.Editor), space("Family", SpaceRole.Owner), space("looks", SpaceRole.Viewer), space("alps", SpaceRole.Editor), space("none", null))
    assertEquals(listOf("alps", "Family", "zoo"), spacesToAddTo(all, context).map { it.name })
    assertEquals(listOf("alps", "Family"), spacesToAddTo(all, context, except = id("zoo")).map { it.name })
    assertEquals(listOf("Family"), spacesToAddTo(all, context, "  FAM ").map { it.name })
    assertEquals(emptyList<Space>(), spacesToAddTo(all, context, "looks"))
    assertEquals(emptyList<Space>(), spacesToAddTo(all, context(Capabilities.Unknown)))
    assertEquals("shown, and disabled", 3, spacesToAddTo(all, context(online = false)).size)
    assertEquals(listOf("alps", "Family", "zoo"), spacesToLinkTo(all, context).map { it.name })
    assertEquals(emptyList<Space>(), spacesToLinkTo(all, context(Capabilities(setOf(Capability.SharedSpaces), true))))
  }

  @Test
  fun `the albums that can be linked are one's own or one's to edit, and not linked yet`() {
    val all = listOf(
      album("own"), album("edits", "ben", AlbumRole.Editor), album("looks", "ben", AlbumRole.Viewer), album("unknown", "ben", null), album("Linked"),
      album("Summer Trip"),
    )
    assertEquals(listOf("own", "edits", "Linked", "Summer Trip"), albumsToLink(all, emptySet()).map { it.name })
    assertEquals(listOf("own", "edits", "Summer Trip"), albumsToLink(all, setOf(id("Linked"))).map { it.name })
    assertEquals(listOf("Summer Trip"), albumsToLink(all, emptySet(), "summer").map { it.name })
    assertEquals(emptyList<Album>(), albumsToLink(all, setOf(id("Summer Trip")), "summer"))
    assertEquals(emptyList<Album>(), albumsToLink(all, emptySet(), "looks"))
  }

  // Removal

  @Test
  fun `a removal says what stayed and why`() {
    val a = id("a")
    assertEquals(SpaceRemovalMessage.Removed(1), SpaceRemoval(listOf(a), 0, emptyList()).message)
    assertEquals(SpaceRemovalMessage.KeptByAlbums(2, listOf("Trip", "Alps")), SpaceRemoval(listOf(a), 2, listOf("Trip", "Alps")).message)
    assertEquals(SpaceRemovalMessage.KeptByLibrary(1), SpaceRemoval(emptyList(), 1, emptyList()).message)
    assertEquals("the lookup failed", SpaceRemovalMessage.Kept, SpaceRemoval(emptyList(), 1, null).message)
  }
}

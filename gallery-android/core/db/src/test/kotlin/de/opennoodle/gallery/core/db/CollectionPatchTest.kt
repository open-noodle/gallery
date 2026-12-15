package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.TimelineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.SplittableRandom

/** What the user changed about albums and spaces, against streams that began before and after it (see [PatchTest]). */
class CollectionPatchTest {
  private val at = World.millis(World.NOW)

  private suspend fun World.begin() = db.write { beginStream() }
  private suspend fun World.whole() = db.write { completeSync(session, at) }
  private suspend fun World.patches() = db.read { long("SELECT count(*) FROM patch") }

  /** The columns of [fields] of the row with [key], by name; null without one. */
  private suspend fun World.row(table: RemoteTable, fields: String, vararg key: String): List<Any?>? = db.read {
    single("SELECT $fields FROM ${table.table} WHERE ${table.byKey}", *key.map { id(it) }.toTypedArray()) { row ->
      fields.split(", ").indices.map { i -> row.value(i).let { if (it is ByteArray) nameOf(remoteId(it)) else it } }
    }
  }

  private suspend fun World.isThere(table: RemoteTable, vararg key: String) = row(table, "1", *key) != null

  /** A change and where it shows; a stream's line says what is there, null for the row's removal. */
  private class Case(
    val name: String,
    val before: Any?,
    val after: Any?,
    /** Another device's, for the stream that brings it. */
    val other: Any?,
    val change: suspend World.() -> Unit,
    val read: suspend World.() -> Any?,
    val line: suspend World.(Any?) -> Unit,
  )

  private fun link(name: String, table: RemoteTable, isAdded: Boolean, vararg key: String, line: (suspend World.() -> Unit)? = null, change: suspend World.() -> Unit) = Case(
    name, before = !isAdded, after = isAdded, other = !isAdded, change = change, read = { isThere(table, *key) },
    line = { there -> if (there == true) (line ?: { db.write { upsert(table, *key.map { id(it) }.toTypedArray()) } })() else db.write { delete(table, *key.map { id(it) }.toTypedArray()) } },
  )

  private fun field(name: String, before: Any?, after: Any?, other: Any?, table: RemoteTable, field: String, vararg key: String, line: suspend World.(Any?) -> Unit, change: suspend World.() -> Unit) =
    Case(name, before, after, other, change, { row(table, field, *key)?.single() }, line)

  private suspend fun World.albumLine(title: String = "album", description: String = "", created: Long = 1, order: String = "desc", activity: Boolean = true, cover: String? = "c", pinned: Boolean = false) =
    db.write { upsert(RemoteTable.RemoteAlbum, id("album"), title, description, created, 2L, cover?.let { id(it) }, activity, pinned, order) }

  private suspend fun World.spaceLine(title: String = "space", description: String? = "about space", color: String? = null) =
    db.write { upsert(RemoteTable.SharedSpace, id("space"), title, description, color, id(viewer), null, 30, true, true, null, 1L, 2L) }

  private suspend fun World.memberLine(user: String = viewer, role: String = "owner", shown: Boolean = true) =
    db.write { upsert(RemoteTable.SharedSpaceMember, id("space"), id(user), role, 0L, shown) }

  private suspend fun World.linkLine(shown: Boolean = true, folder: String? = "f") = link("space", "album", shown, folder)
  private suspend fun World.folderLine(name: String = "f", title: String = "f", parent: String? = "g") = folder(name, "space", parent, title)

  private val cases = listOf(
    field("the name of an album", "album", "mine", "theirs", RemoteTable.RemoteAlbum, "name", "album", line = { albumLine(title = it as String) }) { edit(name = "mine") },
    field("the description", "", "mine", "theirs", RemoteTable.RemoteAlbum, "description", "album", line = { albumLine(description = it as String) }) { edit(description = "mine") },
    field("the date", 1L, 9L, 5L, RemoteTable.RemoteAlbum, "created_at", "album", line = { albumLine(created = it as Long) }) { edit(createdAt = 9) },
    field("the order", "desc", "asc", "desc", RemoteTable.RemoteAlbum, "asset_order", "album", line = { albumLine(order = it as String) }) { edit(order = "asc") },
    field("the activity", 1L, 0L, 1L, RemoteTable.RemoteAlbum, "is_activity_enabled", "album", line = { albumLine(activity = it == 1L) }) { edit(activity = false) },
    field("the cover", "c", "a", "b", RemoteTable.RemoteAlbum, "thumbnail_asset_id", "album", line = { albumLine(cover = it as String) }) { edit(cover = "a") },
    field("pinned", 0L, 1L, 0L, RemoteTable.RemoteAlbum, "is_pinned", "album", line = { albumLine(pinned = it == 1L) }) { edit(pinned = true) },
    field("the name of an album of a space", "trip", "mine", "theirs", RemoteTable.SharedSpaceAlbum, "name", "album", line = { spaceAlbum("album", it as String) }) { edit(name = "mine") },
    link("a photo into an album", RemoteTable.RemoteAlbumAsset, true, "album", "a") { db.write { patchAddedToAlbum(id("album"), listOf(id("a")), at) } },
    link("a photo into an album of a space", RemoteTable.SharedSpaceAlbumAsset, true, "album", "a") { db.write { patchAddedToAlbum(id("album"), listOf(id("a")), at) } },
    link("a photo out of an album", RemoteTable.RemoteAlbumAsset, false, "album", "b") { db.write { patchRemovedFromAlbum(id("album"), listOf(id("b")), at) } },
    link("a photo out of an album of a space", RemoteTable.SharedSpaceAlbumAsset, false, "album", "b") { db.write { patchRemovedFromAlbum(id("album"), listOf(id("b")), at) } },
    link("a user of an album", RemoteTable.RemoteAlbumUser, true, "album", "new", line = { albumUser("album", "new", "editor") }) { db.write { patchAlbumUsersAdded(id("album"), listOf(id("new")), "editor", at) } },
    link("a user removed", RemoteTable.RemoteAlbumUser, false, "album", "ben", line = { albumUser("album", "ben", "viewer") }) { db.write { patchAlbumUserRemoved(id("album"), id("ben"), at) } },
    link("an album deleted", RemoteTable.RemoteAlbum, false, "album", line = { albumLine() }) { db.write { patchAlbumDeleted(id("album"), at) } },
    link("an album of a space deleted", RemoteTable.SharedSpaceAlbum, false, "album", line = { spaceAlbum("album") }) { db.write { patchAlbumDeleted(id("album"), at) } },
    link("an album left", RemoteTable.RemoteAlbum, false, "album", line = { albumLine() }) { db.write { patchAlbumLeft(id("album"), at) } },

    field("the name of a space", "space", "mine", "theirs", RemoteTable.SharedSpace, "name", "space", line = { spaceLine(it as String) }) { db.write { patchSpace(id("space"), "mine", null, null, at) } },
    field("its description", "about space", "", "theirs", RemoteTable.SharedSpace, "description", "space", line = { spaceLine(description = it as String) }) { db.write { patchSpace(id("space"), null, "", null, at) } },
    field("its color", null, "green", "red", RemoteTable.SharedSpace, "color", "space", line = { spaceLine(color = it as String?) }) { db.write { patchSpace(id("space"), null, null, "green", at) } },
    link("a space deleted", RemoteTable.SharedSpace, false, "space", line = { spaceLine() }) { db.write { patchSpaceGone(id("space"), id(viewer), at) } },
    link("a space left", RemoteTable.SharedSpaceMember, false, "space", "viewer", line = { memberLine() }) { db.write { patchSpaceGone(id("space"), id(viewer), at) } },
    field("shown in the timeline", 1L, 0L, 1L, RemoteTable.SharedSpaceMember, "show_in_timeline", "space", "viewer", line = { memberLine(shown = it == 1L) }) { db.write { patchShownInTimeline(id("space"), id(viewer), false, at) } },
    link("a member", RemoteTable.SharedSpaceMember, true, "space", "new", line = { memberLine("new", "viewer") }) { db.write { patchMemberAdded(id("space"), id("new"), "viewer", 1, at) } },
    link("a member removed", RemoteTable.SharedSpaceMember, false, "space", "ben", line = { memberLine("ben", "viewer") }) { db.write { patchMemberRemoved(id("space"), id("ben"), at) } },
    field("a role", "viewer", "editor", "owner", RemoteTable.SharedSpaceMember, "role", "space", "ben", line = { memberLine("ben", it as String) }) { db.write { patchMemberRole(id("space"), id("ben"), "editor", at) } },
    link("a photo into a space", RemoteTable.SharedSpaceAsset, true, "space", "a") { db.write { patchAddedToSpace(id("space"), listOf(id("a")), at) } },
    link("a photo out of a space", RemoteTable.SharedSpaceAsset, false, "space", "b") { db.write { patchRemovedFromSpace(id("space"), listOf(id("b")), at) } },

    link("an album linked", RemoteTable.SharedSpaceAlbumLink, true, "space", "other", line = { link("space", "other") }) { db.write { patchLinked(id("space"), id("other"), null, id(viewer), at) } },
    link("an album unlinked", RemoteTable.SharedSpaceAlbumLink, false, "space", "album", line = { linkLine() }) { db.write { patchUnlinked(id("space"), id("album"), at) } },
    field("shown among the photos of a space", 1L, 0L, 1L, RemoteTable.SharedSpaceAlbumLink, "show_in_timeline", "space", "album", line = { linkLine(shown = it == 1L) }) { db.write { patchShownInSpace(id("space"), id("album"), false, at) } },
    link("hidden from my timeline", RemoteTable.SharedSpaceAlbumHidden, true, "space", "album", "viewer") { db.write { patchHiddenFromTimeline(id("space"), id("album"), id(viewer), true, at) } },
    link("not hidden any more", RemoteTable.SharedSpaceAlbumHidden, false, "space", "seen", "viewer") { db.write { patchHiddenFromTimeline(id("space"), id("seen"), id(viewer), false, at) } },
    field("an album moved", "f", null, "g", RemoteTable.SharedSpaceAlbumLink, "folder_id", "space", "album", line = { linkLine(folder = it as String?) }) { db.write { patchAlbumMoved(id("space"), id("album"), null, at) } },
    field("a folder renamed", "f", "mine", "theirs", RemoteTable.SharedSpaceAlbumFolder, "name", "f", line = { folderLine(title = it as String) }) { db.write { patchFolderRenamed(id("f"), "mine", at) } },
    field("a folder moved", "g", null, "h", RemoteTable.SharedSpaceAlbumFolder, "parent_id", "f", line = { folderLine(parent = it as String?) }) { db.write { patchFolderMoved(id("f"), null, at) } },
    link("a folder deleted", RemoteTable.SharedSpaceAlbumFolder, false, "f", line = { folderLine() }) { db.write { patchFolderDeleted(id("space"), id("f"), at) } },
    field("what was in a folder that is deleted", "f", "g", "h", RemoteTable.SharedSpaceAlbumLink, "folder_id", "space", "album", line = { linkLine(folder = it as String?) }) { db.write { patchFolderDeleted(id("space"), id("f"), at) } },

    link("a partner", RemoteTable.Partner, true, "viewer", "new", line = { partnerLine("viewer", "new") }) { db.write { patchPartnerAdded(id("new"), id(viewer), at) } },
    link("a partner removed", RemoteTable.Partner, false, "viewer", "ben", line = { partnerLine("viewer", "ben") }) { db.write { patchPartnerRemoved(id("ben"), id(viewer), at) } },
    field("a partner in the timeline", 0L, 1L, 0L, RemoteTable.Partner, "in_timeline", "ben", "viewer", line = { partnerLine("ben", "viewer", it == 1L) }) { db.write { patchPartnerShown(id("ben"), id(viewer), true, at) } },
    field("the name of a person", "Ann", "mine", "theirs", RemoteTable.Person, "name", "ann", line = { personLine(it as String) }) { db.write { patchPerson(id("ann"), "mine", null, at) } },
    field("a name taken away", "Ann", "", "theirs", RemoteTable.Person, "name", "ann", line = { personLine(it as String) }) { db.write { patchPerson(id("ann"), "", null, at) } },
    field("a birthday", null, 864L, 432L, RemoteTable.Person, "birth_date", "ann", line = { personLine(birth = it as Long?) }) { db.write { patchPerson(id("ann"), null, 864, at) } },
  )

  private suspend fun World.partnerLine(by: String, with: String, shown: Boolean = false) = db.write { upsert(RemoteTable.Partner, id(by), id(with), shown) }
  private suspend fun World.personLine(name: String = "Ann", birth: Long? = null) =
    db.write { upsert(RemoteTable.Person, id("ann"), 0L, 0L, id(viewer), name, null, false, false, null, birth) }

  private suspend fun World.edit(name: String? = null, description: String? = null, createdAt: Long? = null, order: String? = null, activity: Boolean? = null, cover: String? = null, pinned: Boolean? = null) =
    db.write { patchAlbum(id("album"), name, description, createdAt, order, activity, cover?.let { id(it) }, at, pinned) }

  private suspend fun World.given() {
    for (name in listOf("a", "b", "c")) asset(name)
    albumLine()
    albumUser("album", viewer, "owner")
    albumUser("album", "ben", "viewer")
    db.write { upsert(RemoteTable.RemoteAlbumAsset, id("album"), id("b")) }
    spaceLine()
    memberLine()
    memberLine("ben", "viewer")
    inSpace("space", "b")
    spaceAlbum("album", "trip", cover = "c")
    inAlbum("album", "b")
    linkLine()
    hide("space", "seen")
    folderLine()
    folder("g", "space")
    folder("h", "space")
    partnerLine("viewer", "ben")
    partnerLine("ben", "viewer")
    personLine()
    for (name in listOf("new", "other", "mine", "theirs")) id(name)
  }

  private fun each(block: suspend World.(Case) -> Unit) {
    for (case in cases) world {
      given()
      try {
        assertEquals("given", case.before, case.read(this))
        block(case)
      } catch (e: Throwable) {
        throw AssertionError("${case.name}: ${e.message}", e)
      }
    }
  }

  @Test
  fun `a stream that was under way cannot take it back, and the next one settles it`() = each { case ->
    begin()
    case.change(this)
    assertEquals(case.after, case.read(this))
    case.line(this, case.before)
    assertEquals("from before the change", case.after, case.read(this))
    whole()
    assertEquals(case.after, case.read(this))
    assertTrue("the stream began before it", patches() > 0)
    begin()
    case.line(this, case.after)
    whole()
    assertEquals(case.after, case.read(this))
    assertEquals(0L, patches())
  }

  @Test
  fun `one that begins later brings what another device made of it`() = each { case ->
    begin()
    whole()
    case.change(this)
    begin()
    case.line(this, case.other)
    assertEquals(case.other, case.read(this))
    whole()
    assertEquals(case.other, case.read(this))
    assertEquals(0L, patches())
  }

  @Test
  fun `what another device did in the meantime is not lost, though the server says it only once`() = each { case ->
    begin()
    case.change(this)
    case.line(this, case.other)
    assertEquals("it may be from before", case.after, case.read(this))
    whole()
    begin()
    whole()
    assertEquals(case.other, case.read(this))
    assertEquals(0L, patches())
  }

  @Test
  fun `where nothing was said about it, it stays`() = each { case ->
    begin()
    case.change(this)
    whole()
    begin()
    whole()
    assertEquals(case.after, case.read(this))
    assertEquals(0L, patches())
  }

  @Test
  fun `a stream that breaks off settles nothing`() = each { case ->
    begin()
    case.change(this)
    case.line(this, case.before)
    begin()
    assertEquals(case.after, case.read(this))
    assertTrue(patches() > 0)
    begin()
    case.line(this, case.other)
    whole()
    assertEquals(case.other, case.read(this))
  }

  @Test
  fun `the stream's own removal, then what it brings, is how it is`() = world {
    given()
    begin()
    db.write { patchAddedToAlbum(id("album"), listOf(id("a")), at) }
    db.write { delete(RemoteTable.RemoteAlbumAsset, id("album"), id("a")) }
    // It says both: the old removal and the link that is new.
    db.write { upsert(RemoteTable.RemoteAlbumAsset, id("album"), id("a")) }
    whole()
    begin()
    whole()
    assertTrue(isThere(RemoteTable.RemoteAlbumAsset, "album", "a"))
    assertEquals(0L, patches())
  }

  @Test
  fun `changed back, the last one counts`() = each { case ->
    if (case.before is Boolean && case.before == false) {
      begin()
      case.change(this)
      case.line(this, false)
      val table = RemoteTable.RemoteAlbumAsset
      if (case.name == "a photo into an album") {
        db.write { patchRemovedFromAlbum(id("album"), listOf(id("a")), at) }
        assertEquals(false, isThere(table, "album", "a"))
        case.line(this, true)
        assertEquals("from before", false, isThere(table, "album", "a"))
        whole()
        begin()
        case.line(this, false)
        whole()
        assertEquals(false, isThere(table, "album", "a"))
        assertEquals(0L, patches())
      }
    }
  }

  @Test
  fun `out and in again within one stream it is in`() = world {
    given()
    begin()
    db.write { patchRemovedFromAlbum(id("album"), listOf(id("b")), at) }
    db.write { patchAddedToAlbum(id("album"), listOf(id("b")), at) }
    db.write { delete(RemoteTable.RemoteAlbumAsset, id("album"), id("b")) }
    assertTrue(isThere(RemoteTable.RemoteAlbumAsset, "album", "b"))
    whole()
    begin()
    db.write { upsert(RemoteTable.RemoteAlbumAsset, id("album"), id("b")) }
    whole()
    assertTrue(isThere(RemoteTable.RemoteAlbumAsset, "album", "b"))
    assertEquals(0L, patches())
  }

  @Test
  fun `what was there is no news`() = world {
    given()
    db.write {
      patchAddedToAlbum(id("album"), listOf(id("b")), at)
      patchAddedToSpace(id("space"), listOf(id("b")), at)
      patchMemberAdded(id("space"), id("ben"), "viewer", 0, at)
    }
    assertEquals(0L, patches())
    begin()
    db.write { delete(RemoteTable.SharedSpaceAsset, id("space"), id("b")) }
    assertEquals(false, isThere(RemoteTable.SharedSpaceAsset, "space", "b"))
  }

  @Test
  fun `what is not here is neither changed nor remembered`() = world {
    db.write {
      patchAlbum(id("gone"), "x", "x", 1, "asc", true, id("a"), at)
      patchSpace(id("gone"), "x", "x", "x", at)
      patchShownInTimeline(id("gone"), id(viewer), true, at)
      patchMemberRole(id("gone"), id("ben"), "editor", at)
      patchShownInSpace(id("gone"), id("album"), true, at)
      patchAlbumMoved(id("gone"), id("album"), null, at)
      patchFolderRenamed(id("gone"), "x", at)
      patchFolderMoved(id("gone"), null, at)
      patchAddedToAlbum(id("gone"), listOf(id("a")), at)
      patchAddedToSpace(id("gone"), listOf(id("a")), at)
      patchPerson(id("gone"), "x", 1, at)
    }
    assertEquals(0L, patches())
  }

  // New things

  @Test
  fun `a new album is there with its owner, its photos and a cover, and a sync makes no second one`() = world {
    for (name in listOf("a", "b")) asset(name)
    user(viewer)
    begin()
    db.write { patchAlbumCreated(NewAlbum(id("new"), "New", "", 5, 6, null, true, "desc"), id(viewer), listOf(id("a"), id("b")), at) }
    assertEquals(listOf<Any?>("New", "a"), row(RemoteTable.RemoteAlbum, "name, thumbnail_asset_id", "new"))
    assertEquals(listOf<Any?>("owner"), row(RemoteTable.RemoteAlbumUser, "role", "new", viewer))
    assertEquals(listOf("a", "b"), shows(TimelineScope.Album(id("new"))).sorted())
    whole()
    begin()
    db.write {
      upsert(RemoteTable.RemoteAlbum, id("new"), "New", "", 5L, 6L, id("b"), true, false, "desc")
      upsert(RemoteTable.RemoteAlbumUser, id("new"), id(viewer), "owner")
      for (name in listOf("a", "b")) upsert(RemoteTable.RemoteAlbumAsset, id("new"), id(name))
    }
    whole()
    assertEquals(0L, patches())
    assertEquals(listOf<Any?>("New", "b"), row(RemoteTable.RemoteAlbum, "name, thumbnail_asset_id", "new"))
  }

  @Test
  fun `the first photos give an album its cover, which a later choice keeps`() = world {
    for (name in listOf("a", "b")) asset(name)
    remoteAlbum("album")
    db.write { patchAddedToAlbum(id("album"), listOf(id("b"), id("a")), at) }
    assertEquals(listOf<Any?>("b"), row(RemoteTable.RemoteAlbum, "thumbnail_asset_id", "album"))
    db.write { patchAddedToAlbum(id("album"), listOf(id("a")), at) }
    assertEquals(listOf<Any?>("b"), row(RemoteTable.RemoteAlbum, "thumbnail_asset_id", "album"))
    albumRow("chosen", cover = "a")
    db.write { patchAddedToAlbum(id("chosen"), listOf(id("b")), at) }
    assertEquals(listOf<Any?>("a"), row(RemoteTable.RemoteAlbum, "thumbnail_asset_id", "chosen"))
  }

  @Test
  fun `a new space is the viewer's, and in their timeline`() = world {
    db.write { patchSpaceCreated(NewSpace(id("new"), "New", null, "primary", true, true, null, 5, 5), id(viewer), at) }
    assertEquals(listOf<Any?>("New", viewer), row(RemoteTable.SharedSpace, "name, created_by_id", "new"))
    assertEquals(listOf<Any?>("owner", 1L), row(RemoteTable.SharedSpaceMember, "role, show_in_timeline", "new", viewer))
  }

  @Test
  fun `an album that is linked shows in the space with what is here of it`() = world {
    for (name in listOf("a", "b")) asset(name)
    asset("theirs", owner = "ben")
    space("space")
    member("space", role = "editor")
    albumRow("album", "Alps", "", cover = "a")
    remoteAlbum("another", "theirs")
    db.write { for (name in listOf("a", "b")) upsert(RemoteTable.RemoteAlbumAsset, id("album"), id(name)) }
    db.write { patchLinked(id("space"), id("album"), id("folder"), id(viewer), at) }
    assertEquals(listOf<Any?>("folder", 1L), row(RemoteTable.SharedSpaceAlbumLink, "folder_id, show_in_timeline", "space", "album"))
    assertEquals(listOf<Any?>("Alps", "", "a"), row(RemoteTable.SharedSpaceAlbum, "name, description, thumbnail_asset_id", "album"))
    assertEquals(listOf("a", "b"), shows(TimelineScope.Space(id("space"))).sorted())
    db.write { patchLinked(id("space"), id("album"), id("other folder"), id(viewer), at) }
    assertEquals("again: moved", listOf<Any?>("other folder"), row(RemoteTable.SharedSpaceAlbumLink, "folder_id", "space", "album"))
    db.write { patchLinked(id("space"), id("album"), null, id(viewer), at) }
    assertEquals("the server leaves it where it is", listOf<Any?>("other folder"), row(RemoteTable.SharedSpaceAlbumLink, "folder_id", "space", "album"))
    db.write { patchLinked(id("space"), id("not here"), null, id(viewer), at) }
    assertTrue(isThere(RemoteTable.SharedSpaceAlbumLink, "space", "not here"))
  }

  @Test
  fun `a deleted folder leaves what was in it one level up`() = world {
    space("space")
    folder("top", "space")
    folder("middle", "space", "top")
    folder("child", "space", "middle")
    folder("grandchild", "space", "child")
    spaceAlbum("album")
    link("space", "album", folder = "middle")
    spaceAlbum("deep")
    link("space", "deep", folder = "child")
    db.write { patchFolderDeleted(id("space"), id("middle"), at) }
    assertEquals(listOf<Any?>("top"), row(RemoteTable.SharedSpaceAlbumFolder, "parent_id", "child"))
    assertEquals(listOf<Any?>("child"), row(RemoteTable.SharedSpaceAlbumFolder, "parent_id", "grandchild"))
    assertEquals(listOf<Any?>("top"), row(RemoteTable.SharedSpaceAlbumLink, "folder_id", "space", "album"))
    assertEquals(listOf<Any?>("child"), row(RemoteTable.SharedSpaceAlbumLink, "folder_id", "space", "deep"))
    db.write { patchFolderDeleted(id("space"), id("top"), at) }
    assertEquals("at the top of the space", listOf<Any?>(null), row(RemoteTable.SharedSpaceAlbumLink, "folder_id", "space", "album"))
  }

  @Test
  fun `what is left or deleted takes its photos out of every timeline, whatever a stream still brings`() = world {
    asset("theirs", owner = "ben")
    space("space", "ben")
    member("space", role = "editor")
    inSpace("space", "theirs")
    assertEquals(listOf("theirs"), timeline())
    begin()
    db.write { patchSpaceGone(id("space"), id(viewer), at) }
    assertEquals(emptyList<String>(), timeline())
    space("space", "ben")
    member("space", role = "editor")
    inSpace("space", "theirs")
    assertEquals(emptyList<String>(), timeline())
    assertEquals(emptyList<String>(), spaceNames())
    whole()
    begin()
    db.write { deleteSpace(id("space")) }
    whole()
    assertEquals(0L, patches())
  }

  @Test
  fun `a deleted album is in no space either, a left one is`() = world {
    for (gone in listOf(true, false)) {
      spaceAlbum("album")
      link("one", "album")
      link("two", "album")
      remoteAlbum("album", "a")
      inAlbum("album", "a")
      db.write { if (gone) patchAlbumDeleted(id("album"), at) else patchAlbumLeft(id("album"), at) }
      assertEquals(false, isThere(RemoteTable.RemoteAlbum, "album"))
      assertEquals(!gone, isThere(RemoteTable.SharedSpaceAlbum, "album"))
      assertEquals(!gone, isThere(RemoteTable.SharedSpaceAlbumLink, "one", "album"))
      assertEquals(!gone, isThere(RemoteTable.SharedSpaceAlbumAsset, "album", "a"))
      db.write { wipeRemote() }
    }
  }

  @Test
  fun `a reset that began before keeps what was added, and one that begins later decides`() = world {
    given()
    db.write { beginReset() }
    begin()
    db.write { patchAddedToSpace(id("space"), listOf(id("a")), at) }
    spaceLine()
    memberLine()
    whole()
    assertTrue("not swept", isThere(RemoteTable.SharedSpaceAsset, "space", "a"))
    assertEquals("not brought again", false, isThere(RemoteTable.SharedSpaceAsset, "space", "b"))
    db.write { beginReset() }
    begin()
    spaceLine()
    whole()
    assertEquals(false, isThere(RemoteTable.SharedSpaceAsset, "space", "a"))
    assertEquals(0L, patches())
  }

  @Test
  fun `a row that waits is held as it came`() {
    val values = arrayOf<Any?>(null, true, 3L, "a b\n ü", byteArrayOf(0, -1, 5), 1.5, "", de.opennoodle.gallery.core.model.RemoteId(1, 2))
    val back = rowHeld(heldRow(values))
    assertEquals(values.size, back.size)
    for ((a, b) in values.zip(back)) if (a is ByteArray) assertEquals(a.toList(), (b as ByteArray).toList()) else assertEquals(a, b)
  }

  /**
   * Users change things at any moment of any stream. Once nobody does any more and a stream that began after the last change is
   * whole, what is here is what the server has; and until a stream has begun after a change, it shows.
   */
  @Test
  fun `whatever the order, what is here becomes what the server has`() = world {
    val names = listOf("a", "b", "c")
    for (name in names) asset(name)
    spaceLine()
    for (seed in 0L until 150L) {
      val random = SplittableRandom(seed)
      db.write {
        execute("DELETE FROM shared_space_asset")
        execute("DELETE FROM patch")
      }
      // The server: what is there, and what each stream has still to say, the removals before the rest.
      val there = HashSet<String>()
      val news = LinkedHashSet<String>()
      var pending: ArrayDeque<Pair<String, Boolean>>? = null
      suspend fun say(line: Pair<String, Boolean>) = db.write {
        if (line.second) upsert(RemoteTable.SharedSpaceAsset, id("space"), id(line.first)) else delete(RemoteTable.SharedSpaceAsset, id("space"), id(line.first))
      }
      repeat(40) {
        when (random.nextInt(5)) {
          0, 1 -> {
            val name = names[random.nextInt(3)]
            val add = random.nextBoolean()
            val mine = random.nextInt(3) > 0
            val changes = if (add) there.add(name) else there.remove(name)
            if (changes) {
              news += name
              if (mine) {
                db.write { if (add) patchAddedToSpace(id("space"), listOf(id(name)), at) else patchRemovedFromSpace(id("space"), listOf(id(name)), at) }
                assertEquals("$seed: what the user did shows", add, isThere(RemoteTable.SharedSpaceAsset, "space", name))
              }
            }
          }
          2 -> if (pending == null) {
            begin()
            pending = ArrayDeque(news.filter { it !in there }.map { it to false } + news.filter { it in there }.map { it to true })
            news.clear()
          }
          3 -> pending?.removeFirstOrNull()?.let { say(it) }
          4 -> if (pending?.isEmpty() == true) {
            whole()
            pending = null
          }
        }
      }
      while (pending?.isNotEmpty() == true) say(pending.removeFirst())
      whole()
      repeat(2) {
        begin()
        for (line in news.filter { it !in there }.map { it to false } + news.filter { it in there }.map { it to true }) say(line)
        news.clear()
        whole()
      }
      assertEquals("$seed", there, names.filter { isThere(RemoteTable.SharedSpaceAsset, "space", it) }.toSet())
      assertEquals("$seed", 0L, patches())
    }
  }
}

private suspend fun World.spaceNames(): List<String> = db.read {
  query("SELECT s.name FROM shared_space s JOIN shared_space_member m ON m.space_id = s.id WHERE m.user_id = ?1", session.account.userId) { it.text(0) }
}

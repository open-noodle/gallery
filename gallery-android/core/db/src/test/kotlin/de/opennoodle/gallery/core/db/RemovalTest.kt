package de.opennoodle.gallery.core.db

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The schema has no foreign keys, so what goes with a deleted row is said here. */
class RemovalTest {
  private suspend fun World.count(table: RemoteTable) = db.read { long("SELECT count(*) FROM ${table.table}") }

  private suspend fun World.left(vararg tables: RemoteTable) = tables.filter { count(it) > 0 }

  private suspend fun World.ids(table: RemoteTable, column: String = "id") =
    db.read { query("SELECT $column FROM ${table.table}") { nameOf(it.id(0)) } }.sorted()

  /** One row in everything that can hang on [asset]. */
  private suspend fun World.dress(asset: String) = db.write {
    upsert(RemoteTable.RemoteExif, id(asset), *arrayOfNulls(21))
    upsert(RemoteTable.AssetEdit, id("edit of $asset"), id(asset), "crop", "{}", 0)
    upsert(RemoteTable.AssetOcr, id("ocr of $asset"), id(asset), *Array(10) { 0.5 }, "text", true)
    upsert(RemoteTable.AssetFace, id("face of $asset"), id(asset), null, 1, 1, 0, 0, 1, 1, "machine-learning", true, null)
    upsert(RemoteTable.RemoteAssetCloudId, id(asset), "cloud", null, null, null, null)
    upsert(RemoteTable.RemoteAlbumAsset, id("album"), id(asset))
    upsert(RemoteTable.MemoryAsset, id("memory"), id(asset))
  }

  private val hanging = arrayOf(
    RemoteTable.RemoteExif, RemoteTable.AssetEdit, RemoteTable.AssetOcr, RemoteTable.AssetFace, RemoteTable.RemoteAssetCloudId,
    RemoteTable.RemoteAlbumAsset, RemoteTable.MemoryAsset,
  )

  @Test
  fun `an asset takes everything about it along, and nothing of its neighbour`() = world {
    for (name in listOf("gone", "kept")) {
      asset(name)
      dress(name)
    }
    db.write { deleteAssets(listOf(id("gone"), id("never was"))) }
    assertEquals(listOf("kept"), ids(RemoteTable.RemoteAsset))
    for (table in hanging) assertEquals(table.table, 1L, count(table))
  }

  @Test
  fun `the space links of a deleted asset stay, the server deletes those itself`() = world {
    asset("gone")
    inSpace("space", "gone")
    inAlbum("album", "gone")
    db.write { deleteAssets(listOf(id("gone"))) }
    assertEquals(1L, count(RemoteTable.SharedSpaceAsset))
    assertEquals(1L, count(RemoteTable.SharedSpaceAlbumAsset))
  }

  @Test
  fun `an album whose cover is deleted has none, one whose cover never arrived keeps it`() = world {
    asset("cover")
    db.write {
      upsert(RemoteTable.RemoteAlbum, id("a"), "a", "", 0L, 0L, id("cover"), true, false, "desc")
      upsert(RemoteTable.RemoteAlbum, id("b"), "b", "", 0L, 0L, id("not here yet"), true, false, "desc")
      deleteAssets(listOf(id("cover")))
    }
    val covers = db.read { query("SELECT id, thumbnail_asset_id FROM remote_album") { nameOf(it.id(0)) to it.idOrNull(1)?.let(::nameOf) } }.toMap()
    assertEquals(mapOf("a" to null, "b" to "not here yet"), covers)
  }

  @Test
  fun `a re-upload under a new id leaves nothing of the old one`() = world {
    asset("old", checksum = "same bytes")
    dress("old")
    asset("new", checksum = "same bytes")
    assertEquals(listOf("new"), ids(RemoteTable.RemoteAsset))
    assertEquals(emptyList<RemoteTable>(), left(*hanging))
  }

  @Test
  fun `an asset that gets another one's bytes replaces it`() = world {
    asset("a", checksum = "one")
    asset("b", checksum = "two")
    dress("b")
    asset("a", checksum = "two")
    assertEquals(listOf("a"), ids(RemoteTable.RemoteAsset))
    assertEquals(emptyList<RemoteTable>(), left(*hanging))
  }

  @Test
  fun `the same bytes in a library are another asset`() = world {
    asset("uploaded", checksum = "same")
    asset("library", checksum = "same", library = "lib")
    asset("library again", checksum = "same", library = "lib")
    assertEquals(listOf("library again", "uploaded"), ids(RemoteTable.RemoteAsset))
  }

  @Test
  fun `the same asset again keeps what hangs on it`() = world {
    asset("a")
    dress("a")
    asset("a", favorite = true)
    assertEquals(hanging.toList(), left(*hanging))
  }

  @Test
  fun `in one batch the later of two assets with the same bytes stays`() = world {
    db.write {
      val row = { name: String ->
        RemoteAssetRow(id(name), id(viewer), World.sha1("same"), "x", "image", "timeline", 0, 0, 0, 0)
      }
      upsertAssets(listOf(row("first"), row("second")), id(viewer), 0, zone)
    }
    assertEquals(listOf("second"), ids(RemoteTable.RemoteAsset))
  }

  @Test
  fun `a user takes along what is theirs`() = world {
    for (owner in listOf("peer", viewer)) {
      asset("photo of $owner", owner = owner)
      dress("photo of $owner")
      db.write {
        upsert(RemoteTable.User, id(owner), owner, "", false, 0L, "primary")
        upsert(RemoteTable.Memory, id("memory of $owner"), 0L, null, id(owner), "onThisDay", "{}", false, 0L, null, null, null)
        upsert(RemoteTable.MemoryAsset, id("memory of $owner"), id("photo of x"))
        upsert(RemoteTable.Person, id("person of $owner"), 0L, 0L, id(owner), "", null, false, false, null, null)
        upsert(RemoteTable.Stack, id("stack of $owner"), 0L, 0L, id(owner), id("photo of $owner"))
        upsert(RemoteTable.UserMetadata, id(owner), "preferences", "{}")
        upsert(RemoteTable.SharedSpaceMember, id("shared"), id(owner), "viewer", 0L, true)
        upsert(RemoteTable.RemoteAlbumUser, id("album"), id(owner), "viewer")
        upsert(RemoteTable.Library, id("library of $owner"), "", id(owner), 0L, 0L)
        upsert(RemoteTable.SharedSpace, id("space of $owner"), "", null, null, id(owner), null, null, true, true, null, 0L, 0L)
        upsert(RemoteTable.SharedSpaceMember, id("space of $owner"), id("someone"), "viewer", 0L, true)
        upsert(RemoteTable.RemoteAlbum, id("album of $owner"), "", "", 0L, 0L, null, true, false, "desc")
      }
    }
    partner("peer")
    db.write { upsert(RemoteTable.Partner, id(viewer), id("peer"), true) }
    db.write { deleteUser(id("peer")) }
    val now = RemoteTable.entries.associateWith { count(it) }.filterValues { it > 0 }
    val expected = mapOf(
      RemoteTable.User to 1L, RemoteTable.UserMetadata to 1L, RemoteTable.RemoteAsset to 1L, RemoteTable.RemoteExif to 1L,
      RemoteTable.RemoteAssetCloudId to 1L, RemoteTable.AssetEdit to 1L, RemoteTable.AssetOcr to 1L, RemoteTable.AssetFace to 1L,
      RemoteTable.Person to 1L, RemoteTable.Stack to 1L, RemoteTable.Memory to 1L,
      // Of the viewer's memory and of the memory nobody has.
      RemoteTable.MemoryAsset to 2L,
      // Albums belong to nobody here; the server says when one is gone.
      RemoteTable.RemoteAlbum to 2L, RemoteTable.RemoteAlbumAsset to 1L, RemoteTable.RemoteAlbumUser to 1L, RemoteTable.Library to 1L,
      RemoteTable.SharedSpace to 1L, RemoteTable.SharedSpaceMember to 2L,
    )
    assertEquals(expected, now)
  }

  @Test
  fun `a space takes its members, links and folders along, its photos stay`() = world {
    for (space in listOf("gone", "kept")) {
      member(space)
      asset("photo of $space", owner = "peer")
      inSpace(space, "photo of $space")
      linkLibrary(space, "library")
      linkAlbum(space, "album")
      hide(space, "album")
      db.write {
        upsert(RemoteTable.SharedSpace, id(space), "", null, null, id("peer"), null, null, true, true, null, 0L, 0L)
        upsert(RemoteTable.SharedSpaceAlbumFolder, id("folder of $space"), id(space), null, "", 0L, 0L)
      }
    }
    db.write { deleteSpace(id("gone")) }
    for (table in listOf(
      RemoteTable.SharedSpace, RemoteTable.SharedSpaceMember, RemoteTable.SharedSpaceAsset, RemoteTable.SharedSpaceLibrary,
      RemoteTable.SharedSpaceAlbumLink, RemoteTable.SharedSpaceAlbumHidden, RemoteTable.SharedSpaceAlbumFolder,
    )) {
      assertEquals(table.table, 1L, count(table))
    }
    assertEquals(2L, count(RemoteTable.RemoteAsset))
  }

  @Test
  fun `an album, a space album and a memory take their links along`() = world {
    db.write {
      for (name in listOf("gone", "kept")) {
        upsert(RemoteTable.RemoteAlbum, id(name), "", "", 0L, 0L, null, true, false, "desc")
        upsert(RemoteTable.RemoteAlbumAsset, id(name), id("x"))
        upsert(RemoteTable.RemoteAlbumUser, id(name), id("u"), "viewer")
        upsert(RemoteTable.SharedSpaceAlbum, id(name), "", null, null, 0L, 0L, true, "desc")
        upsert(RemoteTable.SharedSpaceAlbumAsset, id(name), id("x"))
        upsert(RemoteTable.Memory, id(name), 0L, null, id(viewer), "rule", "{}", false, 0L, null, null, null)
        upsert(RemoteTable.MemoryAsset, id(name), id("x"))
      }
      deleteAlbum(id("gone"))
      deleteSpaceAlbum(id("gone"))
      deleteMemory(id("gone"))
    }
    for (table in listOf(
      RemoteTable.RemoteAlbum, RemoteTable.RemoteAlbumAsset, RemoteTable.RemoteAlbumUser, RemoteTable.SharedSpaceAlbum,
      RemoteTable.SharedSpaceAlbumAsset, RemoteTable.Memory, RemoteTable.MemoryAsset,
    )) {
      assertEquals(table.table, 1L, count(table))
    }
  }

  private suspend fun World.library(name: String) = db.write { upsert(RemoteTable.Library, id(name), name, id("peer"), 0L, 0L) }

  @Test
  fun `a library takes along only what nothing else reaches`() = world {
    library("gone")
    library("kept")
    linkLibrary("space", "gone")
    asset("mine", library = "gone")
    partner("partner")
    asset("partner's", owner = "partner", library = "gone")
    asset("orphan", owner = "peer", library = "gone")
    asset("hidden orphan", owner = "peer", library = "gone", visibility = "hidden")
    asset("in a space", owner = "peer", library = "gone")
    inSpace("space", "in a space")
    asset("in a space album", owner = "peer", library = "gone")
    inAlbum("album", "in a space album")
    asset("in an album", owner = "peer", library = "gone")
    db.write { upsert(RemoteTable.RemoteAlbumAsset, id("album"), id("in an album")) }
    asset("elsewhere", owner = "peer", library = "kept")
    db.write {
      deleteLibrary(id("gone"), id(viewer))
      deleteLibrary(id("never was"), id(viewer))
    }
    assertEquals(listOf("kept"), ids(RemoteTable.Library))
    assertEquals(
      listOf("elsewhere", "in a space", "in a space album", "in an album", "mine", "partner's"), ids(RemoteTable.RemoteAsset),
    )
  }

  /** The six paths of rule 5: owner, partner, album, space, space album, space library. */
  private val paths: Map<String, suspend World.(String) -> Unit> = mapOf(
    "owner" to { name -> asset(name) },
    "partner" to { name -> partner("partner"); asset(name, owner = "partner") },
    "album" to { name -> asset(name, owner = "peer"); db.write { upsert(RemoteTable.RemoteAlbumAsset, id("al"), id(name)) } },
    "space" to { name -> asset(name, owner = "peer"); inSpace("space", name) },
    "space album" to { name -> asset(name, owner = "peer"); inAlbum("space al", name) },
    "space library" to { name -> asset(name, owner = "peer", library = "lib"); linkLibrary("space", "lib") },
  )

  @Test
  fun `an asset stays as long as one path reaches it, and goes with its details when none does`() = world {
    for ((path, reach) in paths) reach(path)
    asset("orphan", owner = "peer")
    dress("orphan")
    db.write { delete(RemoteTable.RemoteAlbumAsset, id("album"), id("orphan")) }
    asset("library orphan", owner = "peer", library = "unlinked")
    assertEquals(2, db.write { prune(id(viewer), 100) })
    assertEquals(paths.keys.sorted(), ids(RemoteTable.RemoteAsset))
    assertEquals(emptyList<RemoteTable>(), left(RemoteTable.RemoteExif, RemoteTable.AssetFace, RemoteTable.MemoryAsset))
    // An album somebody else's partner shares with them is no path of mine.
    db.write {
      delete(RemoteTable.Partner, id("partner"), id(viewer))
      upsert(RemoteTable.Partner, id("partner"), id("somebody else"), true)
      delete(RemoteTable.RemoteAlbumAsset, id("al"), id("album"))
      delete(RemoteTable.SharedSpaceAsset, id("space"), id("space"))
      delete(RemoteTable.SharedSpaceAlbumAsset, id("space al"), id("space album"))
      delete(RemoteTable.SharedSpaceLibrary, id("space"), id("lib"))
    }
    assertEquals(5, db.write { prune(id(viewer), 100) })
    assertEquals(listOf("owner"), ids(RemoteTable.RemoteAsset))
  }

  @Test
  fun `pruning goes in steps and says when it is done`() = world {
    repeat(5) { asset("orphan $it", owner = "peer") }
    assertEquals(listOf(2, 2, 1, 0), List(4) { db.write { prune(id(viewer), 2) } })
  }

  @Test
  fun `a sweep goes in steps, parents and links alike, and leaves what came back`() = world {
    repeat(5) { asset("stale $it") }
    asset("fresh")
    inAlbum("album", "a", "b", "c")
    db.write { beginReset() }
    asset("fresh")
    inAlbum("album", "a")
    val steps = generateSequence { runBlocking { db.write { sweep(2) } } }.takeWhile { it > 0 }.toList()
    assertEquals(7, steps.sum())
    assertEquals(2, steps.max())
    assertEquals(listOf("fresh"), ids(RemoteTable.RemoteAsset))
    assertEquals(listOf("a"), ids(RemoteTable.SharedSpaceAlbumAsset, "asset_id"))
    assertEquals(0, completeSync())
  }

  @Test
  fun `a sweep without a reset removes nothing`() = world {
    asset("a")
    assertEquals(0, db.write { sweep(100) })
  }

  // Live photos

  private suspend fun World.visibility(name: String) =
    db.read { single("SELECT visibility FROM remote_asset WHERE id = ?1", id(name)) { it.text(0) } }

  @Test
  fun `the video of a live photo is hidden, whichever of the two comes first`() = world {
    asset("video first", type = "video")
    asset("still", livePhoto = "video first")
    asset("still first", livePhoto = "video")
    asset("video", type = "video")
    asset("plain video", type = "video")
    assertEquals(listOf("hidden", "hidden", "timeline"), listOf("video first", "video", "plain video").map { visibility(it) })
    // Sent again as the server has it, it stays hidden and no timeline is read again.
    val before = db.version.value
    asset("video", type = "video")
    assertEquals("hidden", visibility("video"))
    assertEquals(emptySet<Long>(), db.changesSince(before).retiled.orEmpty() - rowKeys())
    assertEquals(true, db.changesSince(before).retiled != null)
  }

  private suspend fun World.rowKeys() = db.read { query("SELECT row_key FROM remote_asset") { it.long(0) } }.toSet()

  // Exif

  private suspend fun World.size(name: String) =
    db.read { single("SELECT width, height FROM remote_asset WHERE id = ?1", id(name)) { it.longOrNull(0) to it.longOrNull(1) } }

  private suspend fun World.exif(name: String, width: Int?, height: Int?, orientation: String?) = db.write {
    upsertExif(id(name), *exifValues(width, height, orientation))
  }

  private fun exifValues(width: Int?, height: Int?, orientation: String?): Array<Any?> =
    RemoteTable.RemoteExif.columns.drop(1).map { column ->
      when (column.name) {
        "width" -> width
        "height" -> height
        "orientation" -> orientation
        else -> null
      }
    }.toTypedArray()

  private suspend fun World.unsized(name: String) = db.write {
    upsertAssets(listOf(RemoteAssetRow(id(name), id(viewer), World.sha1(name), "x", "image", "timeline", 0, 0, 0, 0)), id(viewer), 0, zone)
  }

  @Test
  fun `exif gives an asset without a size its size, turned when the picture is`() = world {
    for (name in listOf("upright", "turned", "half", "none")) unsized(name)
    asset("sized")
    exif("upright", 400, 300, "1")
    exif("turned", 400, 300, "6")
    exif("half", null, null, "6")
    exif("none", 400, 300, null)
    exif("sized", 1, 2, "6")
    exif("not here yet", 1, 2, "6")
    assertEquals(400L to 300L, size("upright"))
    assertEquals(300L to 400L, size("turned"))
    assertEquals(null to null, size("half"))
    assertEquals(400L to 300L, size("none"))
    assertEquals(4000L to 3000L, size("sized"))
    assertEquals(6L, count(RemoteTable.RemoteExif))
  }

  @Test
  fun `exif alone rebuilds no timeline`() = world {
    unsized("a")
    val before = db.version.value
    exif("a", 400, 300, "1")
    assertEquals(emptySet<Long>(), db.changesSince(before).retiled)
  }

}

package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.ServerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.4, rule 4: a declaration beats the version, none is not an empty one, and without one the version rules of the app apply. */
class SyncRequestsTest {
  private fun types(version: String, declared: Set<String>? = null, featureLevel: Int = 0, kind: ServerKind = ServerKind.Gallery): Set<String> {
    val (major, minor, patch) = version.split('.').map { it.toInt() }
    val types = requestTypes(SyncServerFacts(major, minor, patch, featureLevel, declared, kind))
    assertEquals("no type twice", types.size, types.toSet().size)
    return types.map { it.name }.toSet()
  }

  private val all = SyncRequest.entries.map { it.name }.toSet() - "PendingResetV1"
  private val spaces = setOf(
    "SharedSpacesV1", "SharedSpaceMembersV1", "SharedSpaceAssetsV1", "SharedSpaceAssetExifsV1", "SharedSpaceToAssetsV1",
    "LibrariesV1", "LibraryAssetsV1", "LibraryAssetExifsV1", "SharedSpaceLibrariesV1",
  )
  private val spaceAlbums = setOf(
    "SharedSpaceAlbumsV1", "SharedSpaceAlbumLinksV1", "SharedSpaceAlbumToAssetsV1", "SharedSpaceAlbumAssetsV1",
    "SharedSpaceAlbumAssetExifsV1",
  )
  private val hidden = "SharedSpaceAlbumHiddensV1"
  private val younger = setOf(
    "SharedSpaceAlbumFoldersV1", "AssetFavoritesV1", "SharedSpaceStacksV1", "SharedSpacePeopleV1", "SharedSpaceAssetFacesV1",
    "SharedSpacePersonFacesV1", "SharedSpacePersonAliasesV1", "SpacePersonFavoritesV1",
  )
  private val fork = spaces + spaceAlbums + hidden + younger
  private val versions = listOf("1.140.0", "2.5.0", "3.0.1", "3.4.2", "5.0.0", "5.0.1", "5.1.0", "5.2.0", "5.6.0", "5.7.1", "5.12.0", "6.0.0")

  @Test
  fun `stock Immich is asked for nothing of Gallery's, whatever its number, and neither is what was not read`() {
    for (version in versions + "4.0.0" + "9.1.0") for (kind in listOf(ServerKind.Stock, ServerKind.Unknown)) {
      assertEquals("$kind $version", emptySet<String>(), types(version, kind = kind) intersect fork)
    }
    assertEquals("5.0.0 has no spaces", emptySet<String>(), types("5.0.0") intersect fork)
  }

  /** What each release knew; a type it did not know would have failed the whole stream (SyncEndToEndTest, 5.2.0). */
  @Test
  fun `a Gallery that declares nothing is asked for what its release had`() {
    val expected = mapOf(
      "5.0.1" to spaces, "5.1.0" to spaces, "5.1.1" to spaces, "5.2.0" to spaces + spaceAlbums, "5.2.2" to spaces + spaceAlbums,
      "5.5.0" to spaces + spaceAlbums, "5.6.0" to spaces + spaceAlbums + hidden, "5.12.0" to spaces + spaceAlbums + hidden,
      "6.0.0" to spaces + spaceAlbums + hidden,
    )
    for ((version, types) in expected) assertEquals(version, types, types(version) intersect fork)
  }

  @Test
  fun `a full declaration brings every type, whatever the version says`() {
    for (version in versions) assertEquals(version, fork, types(version, all) intersect fork)
  }

  @Test
  fun `an empty declaration brings none, however new the version`() {
    for (version in versions) assertEquals(version, emptySet<String>(), types(version, emptySet()) intersect fork)
  }

  @Test
  fun `each Gallery type alone follows its declaration`() {
    for (version in versions) for (type in fork) {
      assertEquals("$type declared at $version", setOf(type), types(version, setOf(type)) intersect fork)
      assertEquals("$type missing at $version", fork - type, types(version, all - type) intersect fork)
    }
  }

  /** The later versions that a 5.x number alone says nothing about. */
  @Test
  fun `a Gallery is asked for the types of Immich 3 3 only where it declares them`() {
    val newer = mapOf("AuthUsersV2" to "AuthUsersV1", "MemoriesV2" to "MemoriesV1", "MemoryToAssetsV2" to "MemoryToAssetsV1", "AssetFacesV3" to "AssetFacesV2")
    for (version in versions) for ((new, old) in newer) {
      val earlier = if (old == "AssetFacesV2" && version == "1.140.0" || old == "AssetFacesV2" && version == "2.5.0") "AssetFacesV1" else old
      assertTrue("$new at $version", types(version, setOf(new)).let { new in it && earlier !in it })
      for (declared in listOf(null, emptySet(), all - new)) {
        assertTrue("$old at $version with $declared", types(version, declared).let { new !in it && earlier in it })
      }
    }
  }

  /** Immich declares nothing. It marks the older ones for removal, and one it does not know fails the whole stream. */
  @Test
  fun `stock Immich is asked for the types it has had since 3 3`() {
    val newer = setOf("AuthUsersV2", "MemoriesV2", "MemoryToAssetsV2", "AssetFacesV3")
    val older = setOf("AuthUsersV1", "MemoriesV1", "MemoryToAssetsV1", "AssetFacesV2")
    for (version in listOf("3.0.1", "3.2.4")) assertEquals(version, older, types(version, kind = ServerKind.Stock) intersect (newer + older))
    for (version in listOf("3.3.0", "4.0.1", "5.0.1")) assertEquals(version, newer, types(version, kind = ServerKind.Stock) intersect (newer + older))
    assertEquals("not read", older, types("5.0.1", kind = ServerKind.Unknown) intersect (newer + older))
  }

  @Test
  fun `the second asset payload from 3 0, edits and second faces from 2 6, read text from 3 0`() {
    val second = setOf("AssetsV2", "PartnerAssetsV2", "AlbumsV2", "AlbumAssetsV2", "AssetOcrV1")
    val first = setOf("AssetsV1", "PartnerAssetsV1", "AlbumsV1", "AlbumAssetsV1")
    for (version in versions) {
      val types = types(version)
      val (major, minor) = version.split('.').map { it.toInt() }
      assertEquals(version, if (major >= 3) second else emptySet(), types intersect second)
      assertEquals(version, if (major >= 3) emptySet() else first, types intersect first)
      val edits = major > 2 || minor >= 6 && major == 2
      assertEquals(version, edits, "AssetEditsV1" in types)
      assertEquals(version, if (edits) "AssetFacesV2" else "AssetFacesV1", types.single { it.startsWith("AssetFaces") })
    }
    assertTrue("AssetEditsV1" in types("2.6.0"))
  }

  /** By the feature level alone, as the Flutter app asks (fixtures/sync, request_types_gallery_declared declares both at level 1). */
  @Test
  fun `a single type reset is asked for from Immich 4 on`() {
    assertFalse("PendingResetV1" in types("5.12.0", all))
    assertTrue("PendingResetV1" in types("4.0.0", featureLevel = 3))
    assertTrue("PendingResetV1" in types("6.0.0", all + "PendingResetV1", featureLevel = 3))
    assertFalse("PendingResetV1" in types("6.0.0", all + "PendingResetV1", featureLevel = 2))
    assertFalse("PendingResetV1" in types("4.0.0", featureLevel = 2))
  }

  @Test
  fun `pinned albums are asked for from Immich 4's album pinning on, instead of the second version`() {
    for ((level, declared) in listOf(4 to null, 4 to all, 5 to emptySet())) {
      val types = types("6.0.0", declared, featureLevel = level)
      assertEquals("$level", setOf("AlbumsV3"), types.filter { it.startsWith("Albums") }.toSet())
    }
    for (level in 0..3) {
      assertEquals("$level", setOf("AlbumsV2"), types("6.0.0", all, featureLevel = level).filter { it.startsWith("Albums") }.toSet())
    }
    assertEquals(setOf("AlbumsV1"), types("2.5.0").filter { it.startsWith("Albums") }.toSet())
  }

  @Test
  fun `absent is not empty`() {
    fun facts(features: String?) = SyncServer.facts(SyncServer.parse("""{"major":5,"minor":12,"patch":0}""")!!, features?.let { SyncServer.parse(it) })!!
    assertEquals(null, facts(null).declared)
    assertEquals(null, facts("{}").declared)
    assertEquals(null, facts("""{"syncRequestTypes":null}""").declared)
    assertEquals(emptySet<String>(), facts("""{"syncRequestTypes":[]}""").declared)
    assertEquals(setOf("SharedSpacesV1"), facts("""{"syncRequestTypes":["SharedSpacesV1"]}""").declared)
    assertEquals(null, SyncServer.facts(SyncServer.parse("{}")!!, null))
    assertEquals(
      listOf(ServerKind.Unknown, ServerKind.Stock, ServerKind.Gallery, ServerKind.Gallery),
      listOf(null, "{}", """{"syncRequestTypes":[]}""", """{"peopleStatistics":false}""").map { facts(it).kind },
    )
  }

  @Test
  fun `the people of spaces are built here only after a stream that asked for all five of their types and held none of their lines back`() {
    val types = requestTypes(SyncServerFacts(5, 12, 0, 0, all, ServerKind.Gallery))
    assertTrue(spacePeopleSynced(types, emptySet()))
    assertTrue("another type held back says nothing about them", spacePeopleSynced(types, setOf("MemoryV2")))
    for (held in listOf("SharedSpacePersonV1", "SharedSpacePersonFaceDeleteV1", "SharedSpaceAssetFaceUpdateV1", "SharedSpacePersonAliasV1", "PersonIdentityV1")) {
      assertFalse(held, spacePeopleSynced(types, setOf(held)))
    }
    for (missing in listOf("SharedSpacePeopleV1", "SharedSpaceAssetFacesV1", "SharedSpacePersonFacesV1", "SharedSpacePersonAliasesV1", "SpacePersonFavoritesV1")) {
      assertFalse(missing, spacePeopleSynced(requestTypes(SyncServerFacts(5, 12, 0, 0, all - missing, ServerKind.Gallery)), emptySet()))
    }
  }
}

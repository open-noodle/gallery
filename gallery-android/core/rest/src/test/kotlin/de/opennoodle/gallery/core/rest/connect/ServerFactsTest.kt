package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Capability.AlbumEditors
import de.opennoodle.gallery.core.model.Capability.DeclaredSyncTypes
import de.opennoodle.gallery.core.model.Capability.LockedFolder
import de.opennoodle.gallery.core.model.Capability.Map
import de.opennoodle.gallery.core.model.Capability.Memories
import de.opennoodle.gallery.core.model.Capability.SharedSpaces
import de.opennoodle.gallery.core.model.Capability.SpaceAlbumFolders
import de.opennoodle.gallery.core.model.Capability.SpaceAlbumHiding
import de.opennoodle.gallery.core.model.Capability.SpaceAlbums
import de.opennoodle.gallery.core.model.Capability.Trash
import de.opennoodle.gallery.core.model.Capability.ViewerFavorites
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.LONG
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a server can do (declared sync types before versions, unknown is absent) and how old servers pair with the app, against what the three servers really answer (`tools/testserver.sh`). */
class ServerFactsTest {
  @get:Rule val folder = TemporaryFolder()

  private fun facts(server: String) = ServerFacts(
    ApiCaller.json.decodeFromString(recorded(server, "version")),
    ApiCaller.json.decodeFromString(recorded(server, "features")),
    ApiCaller.json.decodeFromString(recorded(server, "config")),
  )

  private fun recorded(server: String, what: String) = javaClass.getResource("/servers/$server/$what.json")!!.readText()

  private fun can(server: String): Set<Capability> = facts(server).capabilities().let { all -> Capability.entries.filter { it in all }.toSet() }

  @Test
  fun `each server offers what it has`() {
    assertEquals(
      setOf(
        Memories, Trash, Map, DeclaredSyncTypes, ViewerFavorites, SharedSpaces, SpaceAlbums, AlbumEditors, SpaceAlbumFolders, SpaceAlbumHiding, Capability.SpaceLinks,
        LockedFolder, Capability.AssetEdits,
      ),
      can("gallery-5.11.1"),
    )
    assertEquals(
      "by version where nothing is declared", setOf(Memories, Trash, Map, SharedSpaces, SpaceAlbums, AlbumEditors, LockedFolder, Capability.AssetEdits),
      can("gallery-5.2.0"),
    )
    assertEquals("no fork feature on stock Immich", setOf(Memories, Trash, Map, AlbumEditors, LockedFolder, Capability.AssetEdits), can("immich-3.4.2"))
    for (server in listOf("gallery-5.11.1", "gallery-5.2.0", "immich-3.4.2")) {
      assertTrue(server, facts(server).isComplete && facts(server).capabilities().loaded)
      assertEquals(server, "Sign in with Test IdP", facts(server).config?.oauthButtonText)
    }
  }

  @Test
  fun `a declaration beats the version, both ways, and an empty one is one`() {
    val features = ServerFeatures()
    fun spaces(version: ServerVersion, types: Set<String>?) =
      SharedSpaces in ServerFacts(version, features.copy(syncRequestTypes = types)).capabilities()
    assertTrue("an unbranded server", spaces(ServerVersion(3, 4, 2), setOf("SharedSpacesV1")))
    assertFalse(spaces(ServerVersion(6, 0, 0), emptySet()))
    assertFalse("5.0.0 has none", spaces(ServerVersion(5, 0, 0), null))
    assertTrue(spaces(ServerVersion(5, 0, 1), null))
  }

  @Test
  fun `what albums can do is by the release that brought it, where nothing is declared`() {
    fun has(capability: Capability, major: Int, minor: Int, patch: Int, types: Set<String>? = null) =
      capability in ServerFacts(ServerVersion(major, minor, patch), ServerFeatures(syncRequestTypes = types)).capabilities()
    assertFalse("5.1 answers 400 for the whole stream", has(SpaceAlbums, 5, 1, 9))
    assertFalse("edits came with Immich 2.6.0", has(Capability.AssetEdits, 2, 5, 9))
    assertTrue(has(Capability.AssetEdits, 2, 6, 0))
    assertFalse("a declaration without them beats the version", has(Capability.AssetEdits, 5, 12, 0, setOf("AssetsV1")))
    assertTrue(has(SpaceAlbums, 5, 2, 0))
    assertFalse(has(SpaceAlbumHiding, 5, 5, 9))
    assertTrue(has(SpaceAlbumHiding, 5, 6, 0))
    assertFalse("younger than the declaration", has(SpaceAlbumFolders, 9, 0, 0))
    assertTrue(has(SpaceAlbumFolders, 5, 9, 0, setOf("SharedSpaceAlbumFoldersV1")))
    for (capability in listOf(SpaceAlbums, SpaceAlbumHiding, SpaceAlbumFolders)) assertFalse("$capability", has(capability, 9, 0, 0, emptySet()))
    assertFalse(has(AlbumEditors, 2, 6, 1))
    assertTrue(has(AlbumEditors, 2, 6, 2))
    assertFalse(has(LockedFolder, 1, 132, 3))
    assertTrue(has(LockedFolder, 1, 133, 0))
  }

  @Test
  fun `albums are pinned from feature level 4, and a version without a level has none`() {
    fun has(version: String) = Capability.AlbumPinning in ServerFacts(ApiCaller.json.decodeFromString<ServerVersion>(version), ServerFeatures()).capabilities()
    assertFalse("the level is the gate, not the release", has("""{"major":3,"minor":4,"patch":2,"featureLevel":3}"""))
    assertTrue(has("""{"major":3,"minor":4,"patch":2,"featureLevel":4}"""))
    assertTrue("the rolling v4 server", has("""{"major":3,"minor":4,"patch":2,"prerelease":null,"featureLevel":5}"""))
    assertFalse("no level is none", has("""{"major":9,"minor":0,"patch":0}"""))
    for (server in listOf("gallery-5.11.1", "gallery-5.2.0", "immich-3.4.2")) assertFalse(server, Capability.AlbumPinning in can(server))
    // The level says what it can do, not which release it is.
    assertEquals(ServerVersion(3, 4, 2), ApiCaller.json.decodeFromString<ServerVersion>("""{"major":3,"minor":4,"patch":2,"featureLevel":5}"""))
  }

  @Test
  fun `a smaller copy of videos is there where the server says so, and absent is no`() {
    fun has(value: Boolean?) = Capability.DataSaverVideo in ServerFacts(ServerVersion(5, 11, 1), ServerFeatures(dataSaverVideo = value)).capabilities()
    assertTrue(has(true))
    assertFalse(has(false))
    assertFalse(has(null))
  }

  @Test
  fun `notifications are there where the server says so, and absent on older servers and stock Immich is no`() {
    fun has(value: Boolean?) = Capability.Notifications in ServerFacts(ServerVersion(5, 12, 0), ServerFeatures(galleryNotifications = value)).capabilities()
    assertTrue(has(true))
    assertFalse(has(false))
    assertFalse(has(null))
    for (server in listOf("gallery-5.11.1", "gallery-5.2.0", "immich-3.4.2")) assertFalse(server, Capability.Notifications in can(server))
  }

  @Test
  fun `Spatial Scene is there while the administrator has it on, and absent on older servers and stock Immich is no`() {
    fun has(value: Boolean?) = Capability.SpatialScene in ServerFacts(ServerVersion(5, 11, 1), ServerFeatures(spatialScene = value)).capabilities()
    assertTrue(has(true))
    assertFalse(has(false))
    assertFalse(has(null))
  }

  @Test
  fun `links of a space are by the release that brought them, and only where there are spaces`() {
    fun has(major: Int, minor: Int, patch: Int, types: Set<String>? = null) =
      Capability.SpaceLinks in ServerFacts(ServerVersion(major, minor, patch), ServerFeatures(syncRequestTypes = types)).capabilities()
    assertFalse(has(5, 4, 9))
    assertTrue(has(5, 5, 0))
    assertTrue(has(5, 11, 1, setOf("SharedSpacesV1")))
    assertFalse("stock Immich takes the space and leaves it out", has(3, 4, 2, setOf("AssetsV2")))
    assertFalse(has(9, 0, 0, emptySet()))
  }

  @Test
  fun `what could not be read is neither there nor known to be missing`() {
    val known = facts("gallery-5.11.1")
    for (partial in listOf(ServerFacts(), known.copy(features = null), known.copy(version = null))) {
      assertFalse(partial.capabilities().loaded)
      assertTrue(Capability.entries.none { it in partial.capabilities() })
    }
    assertEquals(known, known.updatedBy(ServerFacts()))
    assertEquals(5, known.updatedBy(facts("gallery-5.2.0").copy(features = null)).version?.major)
    assertEquals(known.features, known.updatedBy(facts("gallery-5.2.0").copy(features = null)).features)
  }

  @Test
  fun `the version warning is the Flutter app's`() {
    fun warning(server: String, app: String) = VersionMismatch.of(ServerVersion.parse(server)!!, ServerVersion.parse(app)!!)
    assertEquals(VersionMismatch.AppTooOld, warning("2.0.0", "1.200.0"))
    assertNull(warning("2.0.0", "2.0.0"))
    assertNull("only the major counts", warning("2.1.0", "2.0.0"))
    assertEquals(VersionMismatch.ServerTooOld, warning("1.200.0", "3.0.0"))
    assertNull(warning("1.200.0", "2.0.0"))
  }

  @Test
  fun `each server is compared with its own kind`() {
    val app = AppVersions(ServerVersion(5, 11, 1), ServerVersion(3, 4, 2))
    for (server in listOf("gallery-5.11.1", "gallery-5.2.0", "immich-3.4.2")) {
      assertEquals(server, server.startsWith("immich"), facts(server).isStockImmich)
      assertNull(server, VersionMismatch.of(facts(server), app))
    }
    val stock = facts("immich-3.4.2")
    val gallery = facts("gallery-5.11.1")
    fun warning(facts: ServerFacts, version: ServerVersion) = VersionMismatch.of(facts.copy(version = version), app)
    assertNull(warning(stock, ServerVersion(2, 7, 5)))
    assertEquals(VersionMismatch.ServerTooOld, warning(stock, ServerVersion(1, 144, 0)))
    assertEquals(VersionMismatch.AppTooOld, warning(stock, ServerVersion(4, 0, 0)))
    assertNull(warning(gallery, ServerVersion(5, 0, 0)))
    assertEquals(VersionMismatch.AppTooOld, warning(gallery, ServerVersion(6, 0, 0)))
    // Gallery 4 has neither its marks nor what Immich has had since 3.0.
    assertNull(warning(ServerFacts(features = ServerFeatures(passwordLogin = true)), ServerVersion(4, 53, 0)))
    assertNull("what kind it is, is not known", VersionMismatch.of(ServerFacts(ServerVersion(3, 4, 2)), app))
    // Not branded, as from a source tree.
    assertEquals(VersionMismatch.ServerTooOld, warning(gallery, ServerVersion(3, 4, 2)))
  }

  @Test
  fun `versions are read and compared as the Flutter app does`() {
    assertEquals(ServerVersion(1, 2, 3), ServerVersion.parse("1.2.3"))
    for (text in listOf("v1.2.3", "V1.2.3", "1.2.3-debug", "1.2.3+build.5", "1.2.3-rc4")) {
      assertEquals(text, ServerVersion(1, 2, 3), ServerVersion.parse(text))
    }
    for (text in listOf("1.2.3-rc.2", "v1.2.3-rc.2", "1.2.3-rc.2+build.5")) assertEquals(text, ServerVersion(1, 2, 3, 2), ServerVersion.parse(text))
    for (text in listOf("1.2", "a.b.c", "1.2.3.4", "")) assertNull(text, ServerVersion.parse(text))
    assertEquals(listOf("1.2.3", "1.151.0-rc.2"), listOf(ServerVersion(1, 2, 3), ServerVersion(1, 151, 0, 2)).map { "$it" })
    assertTrue(ServerVersion(2, 0, 0) > ServerVersion(1, 9, 9))
    assertTrue(ServerVersion(1, 3, 0) > ServerVersion(1, 2, 9))
    assertTrue(ServerVersion(1, 2, 4) > ServerVersion(1, 2, 3))
    assertEquals(0, ServerVersion(1, 2, 3).compareTo(ServerVersion(1, 2, 3)))
    assertTrue("a later candidate", ServerVersion(1, 2, 3, 2) > ServerVersion(1, 2, 3, 1))
    assertTrue("the release after its candidates", ServerVersion(1, 2, 3) > ServerVersion(1, 2, 3, 9))
    assertTrue("a major beats any candidate", ServerVersion(2, 0, 0) > ServerVersion(1, 2, 3, 9))
    assertEquals(0, ServerVersion(1, 2, 3, 3).compareTo(ServerVersion(1, 2, 3, 3)))
    val candidate = ApiCaller.json.decodeFromString<ServerVersion>("""{"major":5,"minor":12,"patch":0,"prerelease":1,"featureLevel":2}""")
    assertEquals(ServerVersion(5, 12, 0, 1), candidate)
  }

  @Test
  fun `the live facts follow the server as it comes, and the account as it goes`() = runBlocking {
    val id = "0a000000-0000-4000-8000-000000000001"
    var up = true
    val web = MockWebServer()
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        val body = when {
          path.endsWith("/ping") -> """{"res":"pong"}"""
          path.endsWith("/login") -> """{"accessToken":"t0ken","userId":"$id"}"""
          path.endsWith("/me") -> """{"id":"$id"}"""
          path.endsWith("/logout") -> "{}"
          up && path.startsWith("/api/server/") -> recorded("gallery-5.11.1", path.substringAfterLast('/'))
          else -> return MockResponse.Builder().code(404).addHeader("Content-Type", "application/json").body("{}").build()
        }
        return MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
      }
    }
    web.start()
    Rig(folder.root).use { rig ->
      val server = (rig.signIn.find("${web.url("/")}") as FindResult.Found).server
      up = false
      rig.foreground.value = true
      rig.signIn.withPassword(server, "a", "b")
      withTimeout(LONG) { rig.connection.link.first { it?.state == de.opennoodle.gallery.core.api.ServerState.Reachable } }
      assertNull("a server that answers with nothing", rig.facts.state.value.features)
      up = true
      rig.facts.refresh()
      assertTrue(rig.facts.state.value.isComplete)
      up = false
      rig.facts.refresh()
      assertTrue("kept", rig.facts.state.value.isComplete)
      rig.call(listOf("users", "me"))
      rig.signIn.signOut()
      withTimeout(LONG) { rig.facts.state.first { it == ServerFacts() } }
    }
    web.close()
  }
}

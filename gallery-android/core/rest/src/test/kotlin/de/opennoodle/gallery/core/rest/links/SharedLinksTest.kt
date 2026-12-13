package de.opennoodle.gallery.core.rest.links

import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.LONG
import de.opennoodle.gallery.core.rest.Recorded
import de.opennoodle.gallery.core.rest.Server
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** `shared_link.service_test.dart`, and links against what three real servers answered and what none does. */
class SharedLinksTest {
  private val all = Capabilities(Capability.entries.toSet(), true)
  private fun at(text: String) = Instant.parse(text).toEpochMilli()
  private fun uuid(name: String) = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!

  private fun Server.links(capabilities: Capabilities = all) = LiveSharedLinks(scope, sessions, lists, { capabilities }, transport = transport)

  private fun <T> recorded(server: String, vararg fixtures: String, block: suspend Recorded.(LiveSharedLinks) -> T): T = runBlocking {
    val recorded = Recorded(server)
    val contract = recorded.contract(*fixtures)
    Server(recorded.id("me")).use { world ->
      val links = world.with(contract).links(if (server == "immich") Capabilities(emptySet(), true) else if (server == "old") Capabilities(all.without(Capability.SpaceLinks), true) else all)
      withTimeout(LONG) { recorded.block(links) }.also {
        assertEquals("$server ${fixtures.toList()}", emptyList<String>(), contract.unmatched)
        assertEquals("$server", fixtures.toSet(), contract.served.map { it.drop(4) }.toSet())
      }
    }
  }

  private fun Capabilities.without(one: Capability) = Capability.entries.filter { it in this && it != one }.toSet()

  private val servers = listOf("gallery", "old", "immich")

  // Against the recorded servers

  @Test
  fun `the links there are`() {
    for (server in servers) recorded(server, "links") { links ->
      assertNull(links.all.refresh())
      val all = links.all.state.value.value!!
      assertEquals(if (server == "old") 5 else 6, all.size)
      val summer = all.single { it.id == id("link") }
      assertEquals(LinkOptions("Summer", "secret", text("slug"), at("2031-02-03T04:05:06Z"), allowUpload = false, allowDownload = true, showMetadata = true), summer.options)
      assertEquals(listOf(false, null, id("a")), summer.run { listOf(isOfAlbum, album, thumbnail) })
      val alps = all.single { it.id == id("ofAlbum") }
      assertEquals(listOf(true, "Alps", id("a"), true), alps.run { listOf(isOfAlbum, album, thumbnail, options.allowUpload) })
      assertNull(alps.options.expiresAt)
      assertTrue(all.any { !it.options.showMetadata && !it.options.allowDownload })
      assertTrue(all.all { it.key.length > 20 && it.createdAt > at("2026-01-01T00:00:00Z") })
    }
    for (server in servers) recorded(server, "links-none") { links ->
      assertNull(links.all.refresh())
      assertEquals(emptyList<SharedLink>(), links.all.state.value.value)
    }
  }

  private fun Recorded.summer() = LinkDraft(
    listOf(id("a"), id("b")), options = LinkOptions("Summer", "secret", text("slug"), at("2031-02-03T04:05:06Z")),
  )

  @Test
  fun `a link of photos is made with what was chosen and nothing else`() {
    for (server in servers) recorded(server, "link-create") { links ->
      val made = links.create(summer()).await()
      assertNull(made.error)
      assertEquals(id("link"), made.link!!.id)
      assertEquals(summer().options, made.link.options)
      assertEquals(id("a"), made.link.thumbnail)
    }
    for (server in servers) recorded(server, "link-create-private") { links ->
      val draft = LinkDraft(listOf(id("b")), options = LinkOptions(allowDownload = true, showMetadata = false))
      assertFalse("an original shows its metadata", links.create(draft).await().link!!.options.allowDownload)
    }
  }

  @Test
  fun `a link of an album`() {
    for (server in servers) recorded(server, "link-create-album") { links ->
      val made = links.create(LinkDraft(emptyList(), id("album"), options = LinkOptions(allowUpload = true))).await()
      assertEquals(id("ofAlbum"), made.link!!.id)
      assertTrue(made.link.isOfAlbum)
    }
    for (server in servers) recorded(server, "link-create-album-as-editor") { links -> assertNull(links.create(LinkDraft(emptyList(), id("bensAlbum"))).await().error) }
  }

  @Test
  fun `a link of a space names it where the server knows such links`() {
    recorded("gallery", "link-create-space") { links ->
      assertTrue(links.knowsSpaces)
      assertNull(links.create(LinkDraft(listOf(id("a"), id("bens")), space = id("space"), contributed = 1)).await().error)
    }
    recorded("gallery", "link-create-space-album") { links -> assertNull(links.create(LinkDraft(emptyList(), id("album"), id("space"))).await().error) }
  }

  @Test
  fun `elsewhere it covers the viewer's own photos, and is not made of nothing`() = runBlocking {
    val recorded = Recorded("old")
    Server(recorded.id("me")).use { world ->
      val links = world.answering { 201 to """{"id":"${uuid("l")}","key":"k"}""" }.links(Capabilities(all.without(Capability.SpaceLinks), true))
      assertFalse(links.knowsSpaces)
      assertNull(links.create(LinkDraft(listOf(uuid("a"), uuid("bens")), space = uuid("space"), contributed = 1)).await().error)
      assertEquals("""{"type":"INDIVIDUAL","assetIds":["${uuid("a")}"],"allowUpload":false,"allowDownload":true,"showMetadata":true}""", world.calls.single().substringAfter("shared-links "))
      assertEquals(AppError.Unsupported, links.create(LinkDraft(listOf(uuid("bens")), space = uuid("space"), contributed = 1)).await().error)
      assertNull(links.create(LinkDraft(emptyList(), uuid("album"), uuid("space"))).await().error)
      assertEquals(2, world.calls.size)
      assertFalse(world.calls.any { "spaceId" in it })
    }
  }

  @Test
  fun `what the server refuses is said`() {
    for (server in servers) {
      recorded(server, "link-create-not-mine") { links ->
        assertEquals(AppError.Validation("Not found or no asset.share access"), links.create(LinkDraft(listOf(id("secret")))).await().error)
      }
      recorded(server, "link-create-slug-taken") { links ->
        val error = links.create(LinkDraft(listOf(id("a")), options = LinkOptions(slug = text("slug")))).await().error
        assertTrue(isSlugTaken(error))
      }
      recorded(server, "link-edit-unknown") { links ->
        val link = SharedLink(id("stranger"), "k")
        assertEquals(AppError.Validation("Shared link not found"), links.edit(link, link.options.copy(description = "No")).await().error)
      }
    }
    assertFalse(isSlugTaken(AppError.Validation("Shared link not found")))
    assertFalse(isSlugTaken(null))
  }

  @Test
  fun `a link is changed in what is different, cleared where it is empty`() {
    val before = LinkOptions("Summer", "secret", "x", at("2031-02-03T04:05:06Z"))
    for (server in servers) {
      recorded(server, "link-edit") { links ->
        val link = SharedLink(id("link"), "k", options = before, album = "kept", photos = 2, thumbnail = id("a"))
        val now = LinkOptions("Autumn", "other", text("other"), at("2031-03-03T04:05:06Z"), allowUpload = true, allowDownload = true, showMetadata = false)
        val changed = links.edit(link, now).await().link!!
        assertEquals(now.copy(allowDownload = false), changed.options)
        assertEquals("what the answer does not say", listOf("kept", 2, id("a")), changed.run { listOf(album, photos, thumbnail) })
      }
      recorded(server, "link-edit-clear") { links ->
        val changed = links.edit(SharedLink(id("link"), "k", options = before), LinkOptions()).await().link!!
        assertEquals(listOf("", "", "", null), changed.options.run { listOf(description, password, slug, expiresAt) })
      }
      recorded(server, "link-edit-one") { links ->
        val link = SharedLink(id("link"), "k", options = LinkOptions(allowDownload = false, showMetadata = false))
        val changed = links.edit(link, LinkOptions(allowDownload = true, showMetadata = true)).await().link!!
        assertEquals(true to true, changed.options.allowDownload to changed.options.showMetadata)
      }
    }
  }

  @Test
  fun `a link is deleted, and one that is gone already is too`() {
    for (server in servers) for (fixture in listOf("link-delete", "link-delete-again")) recorded(server, fixture) { links ->
      assertNull(fixture, links.delete(id("ofAlbum")).await().error)
    }
  }

  @Test
  fun `the recorded requests are all in use`() {
    val here = setOf(
      "links", "links-none", "link-create", "link-create-private", "link-create-album", "link-create-album-as-editor", "link-create-space", "link-create-space-album",
      "link-create-not-mine", "link-create-slug-taken", "link-edit", "link-edit-clear", "link-edit-one", "link-edit-unknown", "link-delete", "link-delete-again",
    )
    for (server in servers) assertEquals(here + "links-edited", Recorded(server).names.filter { it.startsWith("link") }.toSet())
  }

  // What shows

  private fun row(name: String, more: String = "") = """{"id":"${uuid(name)}","key":"key-$name","type":"INDIVIDUAL","assets":[]$more}"""

  @Test
  fun `what was confirmed shows at once, what was refused never`() = runBlocking {
    Server(uuid("me")).use { world ->
      var answer = 200 to "[${row("one")},${row("two")}]"
      val links = world.answering { call -> if (call.startsWith("GET")) answer else if ("refuse" in call) 400 to """{"message":"no"}""" else if (call.startsWith("DELETE")) 204 to "" else 201 to row("new") }.links()
      links.all.refresh()
      fun shown() = links.all.state.value.value!!.map { it.key }
      links.create(LinkDraft(listOf(uuid("a")), options = LinkOptions(description = "refuse"))).await()
      assertEquals(listOf("key-one", "key-two"), shown())
      links.create(LinkDraft(listOf(uuid("a")))).await()
      assertEquals(listOf("key-new", "key-one", "key-two"), shown())
      links.delete(uuid("one")).await()
      assertEquals(listOf("key-new", "key-two"), shown())
      // Without the server it is there as it was.
      world.link.value = ServerLink("https://photos.test", ServerState.Unreachable)
      answer = 500 to ""
      assertEquals(AppError.Unreachable, links.all.refresh())
      assertEquals(listOf("key-new", "key-two"), shown())
    }
  }

  @Test
  fun `rows of older and newer servers are read for what they say`() = runBlocking {
    Server(uuid("me")).use { world ->
      val links = world.answering {
        200 to """[${row("bare")},{"key":"no id"},{"id":"${uuid("x")}"},3,null,
          {"id":"${uuid("new")}","key":"k","type":"SPACE","extra":{},"allowDownload":"yes","expiresAt":17,"assets":"many"}]"""
      }.links()
      assertNull(links.all.refresh())
      val all = links.all.state.value.value!!
      assertEquals(listOf("key-bare", "k"), all.map { it.key })
      assertEquals(LinkOptions(allowUpload = false, allowDownload = false, showMetadata = false), all[0].options)
      assertEquals(listOf(false, null, null), all[1].run { listOf(isOfAlbum, photos, options.expiresAt) })
    }
    Server(uuid("me")).use { world ->
      val links = world.answering { 200 to "{}" }.links()
      assertEquals("what is no answer", AppError.Unreachable, links.all.refresh())
      assertEquals("a link that was made and cannot be read", AppError.Unreachable, links.create(LinkDraft(listOf(uuid("a")))).await().error)
    }
  }

  @Test
  fun `nothing is sent by nobody, and a session that ends takes the answer with it`() = runBlocking {
    Server(uuid("me")).use { world ->
      val links = world.answering { 201 to row("new") }.links()
      world.sessions.signOut()
      assertEquals(AppError.Unauthorized, links.create(LinkDraft(listOf(uuid("a")))).await().error)
      assertEquals(AppError.Unauthorized, links.delete(uuid("a")).await().error)
      assertEquals(0, world.calls.size)
    }
  }

  // Without a server

  private fun photo(name: String, owner: String? = "me", onServer: Boolean = true) = AssetFacts(
    AssetRef(RowKey(0, name.hashCode().toLong()), if (onServer) uuid(name) else null, if (onServer) null else DeviceKey("v", "1", 1)), owner?.let(::uuid),
  )

  private fun draft(space: String? = null) = LinkDraft.of(
    listOf(photo("theirs", "peer"), photo("a"), photo("phone", null, onServer = false)), uuid("me"), space?.let(::uuid),
  )

  @Test
  fun `a link is of what is on the server, and counts others' photos, last, where it covers them`() {
    assertEquals(listOf(uuid("theirs"), uuid("a")) to 0, draft().run { assets to contributed })
    assertEquals(listOf(uuid("a"), uuid("theirs")) to 1, draft("space").run { assets to contributed })
    assertEquals(0, LinkDraft.of(listOf(photo("a")), uuid("me"), uuid("space")).contributed)
  }

  @Test
  fun `its address is the external domain's where there is one`() {
    fun address(slug: String?, server: String, domain: String?) = linkAddress("k", slug, server, domain)
    assertEquals("https://photos.test/share/k", address(null, "https://photos.test", null))
    assertEquals("https://photos.test/share/k", address("", "https://photos.test/", " "))
    assertEquals("https://links.test/share/k", address(null, "https://photos.test", "https://links.test/"))
    assertEquals("https://photos.test/s/summer", address("summer", "https://photos.test", ""))
    assertEquals("https://x/s/s", SharedLink(uuid("l"), "k", options = LinkOptions(slug = "s")).address("https://x", null))
  }

  @Test
  fun `it has expired when its time has come`() {
    val link = SharedLink(uuid("l"), "k", options = LinkOptions(expiresAt = 1_000))
    assertEquals(listOf(false, true, true), listOf(999L, 1_000L, 1_001L).map(link::isExpired))
    assertFalse(SharedLink(uuid("l"), "k").isExpired(Long.MAX_VALUE))
  }

  @Test
  fun `the list is read by who looks`() = runBlocking {
    Server(uuid("me")).use { world ->
      val links = world.answering { 200 to "[${row("one")}]" }.links()
      assertEquals(0, world.calls.size)
      val shown = withTimeout(LONG) { links.all.state.first { it.value != null } }
      assertEquals("key-one", shown.value!!.single().key)
    }
  }
}

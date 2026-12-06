package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The table of 4.5 from outside: what the server has in what form, and what becomes of the photo. */
class AnswersTest : BackupTest() {
  private fun bytes(text: String) = text.toByteArray()

  /** A server that another device wrote to, or that forgot, since the last sync. */
  private suspend fun App.ready(vararg photos: Pair<String, String>) {
    for ((name, content) in photos) phone.add(name, content = content)
    setUp(me)
    index()
    syncs()
  }

  @Test
  fun `one that sync already brought is not even asked about`() = app {
    cloud.store(me, bytes("a"))
    ready("a.jpg" to "a")
    assertDone(0, run())
    assertEquals(0, cloud.events.size)
    assertEquals(1, totals().backedUp)
  }

  @Test
  fun `uploaded by another device since the last sync it is not sent, and confirming until sync says so`() = app {
    ready("a.jpg" to "a")
    cloud.store(me, bytes("a"))
    var confirming = 0
    onStep = { if (it == "journal accept: after") confirming = -1 }
    assertDone(0, run())
    assertEquals(-1, confirming)
    assertEquals(emptyList<Any>(), uploads())
    assertEquals("the run looked for it in a sync", 1, totals().backedUp)
    assertEquals(emptyList<Accepted>(), journal.accepted(account))
  }

  @Test
  fun `while sync cannot say so it is uploaded, confirming, and not sent again`() = app {
    ready("a.jpg" to "a")
    cloud.before = { if (it.url.encodedPath == "/api/sync/stream") Cloud.error(500, "x") else null }
    assertDone(1, run())
    assertEquals(listOf(1, 0, 0), totals().let { listOf(it.confirming, it.waiting, it.backedUp) })
    run()
    assertEquals(1, uploads().size)
    cloud.before = { null }
    run()
    assertEquals(listOf(0, 1), totals().let { listOf(it.confirming, it.backedUp) })
  }

  @Test
  fun `in the server's trash it stays there`() = app {
    val asset = cloud.store(me, bytes("a"))
    ready("a.jpg" to "a")
    cloud.change(asset) { trashed = true }
    syncs()
    assertDone(0, run())
    assertEquals(1, totals().inServerTrash)
    assertEquals(emptyList<Any>(), uploads())
  }

  @Test
  fun `deleted for good it waits for the user's answer, and is uploaded again, once, when they want it (owner, 2026-12-06)`() = app {
    ready("a.jpg" to "a")
    run()
    cloud.delete(cloud.of(me).single())
    syncs()
    assertDone(0, run())
    assertEquals(1 to 1, totals().run { deletedOnServer to heldForAnswer })
    val held = engine.deletedOnServer().single().device
    engine.keepOnDevice(listOf(held))
    assertDone(0, run())
    engine.retry(listOf(held))
    assertDone(1, run())
    assertEquals(2, uploads().size)
    assertDone(0, run())
  }

  @Test
  fun `deleted for good before any sync saw it, it is uploaded again`() = app {
    ready("a.jpg" to "a")
    cloud.before = { if (it.url.encodedPath == "/api/sync/stream") Cloud.error(500, "x") else null }
    run()
    cloud.delete(cloud.of(me).single())
    cloud.before = { null }
    run()
    assertEquals("one complete sync without it may have begun before the upload", 1, totals().confirming)
    run()
    run()
    assertEquals(1, totals().backedUp)
    assertEquals(2, uploads().size)
  }

  @Test
  fun `what the server has and sync does not bring makes everything be synced again, once`() = app {
    ready("a.jpg" to "a")
    cloud.before = { if (it.url.encodedPath == "/api/sync/stream") Cloud.error(500, "x") else null }
    run()
    cloud.before = { null }
    // The stream lost it.
    val asset = cloud.of(me).single()
    me.sync.remove("X", SyncServerModel.data()) { _, row -> asset.id in "$row" }
    val resets = { me.sync.streamed.size }
    repeat(5) { run() }
    assertEquals("a server that is busy with it leaves it out of a sync or two", 0, logged.count { "did not bring" in it })
    install.clock += 3_600_000
    repeat(5) { run() }
    assertEquals(1, totals().confirming)
    assertEquals("not sent again", 1, uploads().size)
    assertTrue("${resets()}", logged.count { "did not bring" in it } == 1)
    cloud.change(asset) { }
    run()
    assertEquals(1, totals().backedUp)
  }

  // Resolved duplicates

  @Test
  fun `one that was resolved as a duplicate is kept as one, and is needing attention once the other is in the trash`() = app {
    val kept = cloud.store(me, bytes("kept"))
    val gone = cloud.store(me, bytes("a"))
    cloud.resolve(kept, gone)
    ready("a.jpg" to "a")
    assertDone(0, run())
    assertEquals(listOf(1, 0), totals().let { listOf(it.keptAsDuplicate, it.waiting) })
    assertEquals(emptyList<Any>(), uploads())
    cloud.requests.clear()
    run()
    assertEquals("known from now on", emptyList<String>(), cloud.requests.toList())
    cloud.change(kept) { trashed = true }
    syncs()
    run()
    assertEquals(listOf(0, 1), totals().let { listOf(it.keptAsDuplicate, it.needsAttention) })
    cloud.change(kept) { trashed = false }
    syncs()
    run()
    assertEquals(1, totals().keptAsDuplicate)
  }

  @Test
  fun `when the kept one is deleted for good its duplicate uploads as any photo`() = app {
    val kept = cloud.store(me, bytes("kept"))
    cloud.resolve(kept, cloud.store(me, bytes("a")))
    ready("a.jpg" to "a")
    run()
    cloud.delete(kept)
    syncs()
    run()
    syncs()
    run()
    assertEquals(listOf("a.jpg"), names())
    assertEquals(1, totals().backedUp)
  }

  @Test
  fun `the kept one is not synced yet, so it is asked about`() = app {
    ready("a.jpg" to "a", "b.jpg" to "b")
    val kept = cloud.store(me, bytes("kept"))
    cloud.resolve(kept, cloud.store(me, bytes("a")))
    val trashed = cloud.store(me, bytes("trashed"))
    cloud.resolve(trashed, cloud.store(me, bytes("b")))
    cloud.change(trashed) { this.trashed = true }
    cloud.before = { if (it.url.encodedPath == "/api/sync/stream") Cloud.error(500, "x") else null }
    run()
    assertTrue("GET /api/assets/${kept.id}" in cloud.requests)
    assertEquals(listOf(1, 1), totals().let { listOf(it.keptAsDuplicate, it.needsAttention) })
  }

  @Test
  fun `a duplicate resolved between the check and the upload is noticed in the answer`() = app {
    ready("a.jpg" to "a")
    val kept = cloud.store(me, bytes("kept"))
    val other = cloud.store(me, bytes("another"))
    onStep = { if (it == "upload: before") cloud.resolve(kept, other).also { cloud.tombstones[me.id to Cloud.hex(bytes("a"))] = kept.id } }
    run()
    run()
    assertEquals("the 200 is not the photo", 1, totals().keptAsDuplicate)
  }

  @Test
  fun `an id that cannot be read is no photo to upload again`() = app {
    ready("a.jpg" to "a")
    cloud.change(cloud.store(me, bytes("a"))) { visibility = "locked" }
    cloud.before = { if (it.url.encodedPath == "/api/sync/stream") Cloud.error(500, "x") else null }
    assertDone(0, run())
    assertEquals(1, totals().confirming)
    cloud.before = { null }
    run()
    assertEquals(1, totals().backedUp)
    assertEquals(emptyList<Any>(), uploads())
  }

  @Test
  fun `another user's copy backs nothing up`() = app {
    cloud.store(cloud.user("you"), bytes("a"))
    ready("a.jpg" to "a")
    assertDone(1, run())
    assertEquals(2, cloud.assets.size)
  }

  @Test
  fun `an id that turns out to be somebody else's says nothing about the photo`() = app {
    val theirs = cloud.store(cloud.user("you"), bytes("kept"))
    // A partner's photo is synced too.
    val row = cloud.store(me, bytes("kept"), id = theirs.id).also { cloud.assets[theirs.id] = theirs }
    me.sync.put("AssetV2", JsonObject(me.sync.rows().last() + ("ownerId" to JsonPrimitive(cloud.user("you").id))))
    me.sync.put("PartnerV1", SyncServerModel.data("sharedById" to cloud.user("you").id, "sharedWithId" to me.id, "inTimeline" to true), "sharedById")
    cloud.tombstones[me.id to Cloud.hex(bytes("a"))] = row.id
    ready("a.jpg" to "a")
    assertEquals(1, facts.assets(session, listOf(remoteId(Cloud.bytes(row.id.replace("-", ""))))).filterNotNull().size)
    assertDone(0, run())
    assertEquals(listOf(0, 1), totals().let { listOf(it.keptAsDuplicate, it.confirming) })
  }

  // Edits

  private suspend fun App.edit(name: String, content: String) {
    phone.edit(phone.files.single { it.name == name }, content)
    index()
  }

  private fun stacks() = cloud.events.filterIsInstance<Cloud.Event.Stacked>().map { it.ids.map { id -> String(cloud.assets.getValue(id).bytes) } }

  @Test
  fun `an edit is uploaded and goes on top of what it replaces`() = app {
    ready("a.jpg" to "original")
    run()
    edit("a.jpg", "edited")
    assertDone(1, run())
    assertEquals(listOf(listOf("edited", "original")), stacks())
    edit("a.jpg", "edited again")
    run()
    assertEquals(listOf("edited again", "edited"), stacks().last())
    run()
    assertEquals(2, stacks().size)
  }

  @Test
  fun `an edit of an edit that was never uploaded goes on top of what the server has (immich-31577, immich-31082)`() = app {
    ready("a.jpg" to "original")
    run()
    edit("a.jpg", "one")
    edit("a.jpg", "two")
    run()
    assertEquals(listOf(listOf("two", "original")), stacks())
    assertEquals(2, names().size)
  }

  @Test
  fun `an edit before any sync saw the original goes on top of it all the same`() = app {
    ready("a.jpg" to "original")
    cloud.before = { if (it.url.encodedPath == "/api/sync/stream") Cloud.error(500, "x") else null }
    run()
    edit("a.jpg", "edited")
    run()
    assertEquals(listOf(listOf("edited", "original")), stacks())
  }

  @Test
  fun `an upload is never stacked with itself (immich-31851)`() = app {
    ready("a.jpg" to "original")
    run()
    edit("a.jpg", "edited")
    run()
    edit("a.jpg", "original")
    run()
    edit("a.jpg", "edited")
    run()
    for (ids in cloud.events.filterIsInstance<Cloud.Event.Stacked>().map { it.ids }) assertEquals(ids.size, ids.toSet().size)
    assertEquals(2, names().size)
    assertEquals(1, stacks().size)
  }

  @Test
  fun `an edit that the server keeps as a duplicate of the original is on top of nothing`() = app {
    ready("a.jpg" to "original")
    run()
    cloud.tombstones[me.id to Cloud.hex(bytes("edited"))] = cloud.of(me).single().id
    edit("a.jpg", "edited")
    run()
    assertEquals(emptyList<Any>(), stacks())
    assertEquals(1, totals().keptAsDuplicate)
  }

  @Test
  fun `nothing is stacked on what is in the trash, gone, or somebody else's`() = app {
    ready("a.jpg" to "a", "b.jpg" to "b", "c.jpg" to "c")
    run()
    val byContent = cloud.of(me).associateBy { String(it.bytes) }
    cloud.change(byContent.getValue("a")) { trashed = true }
    cloud.delete(byContent.getValue("b"))
    cloud.delete(byContent.getValue("c"))
    cloud.store(cloud.user("you"), bytes("c"))
    syncs()
    for (name in listOf("a", "b", "c")) edit("$name.jpg", "$name edited")
    run()
    assertEquals(emptyList<Any>(), stacks())
    assertEquals(3, totals().backedUp)
    assertEquals(emptyList<PendingFollowup>(), journal.followups(account))
  }

  @Test
  fun `stacking that fails fails nothing, and is tried again`() = app {
    ready("a.jpg" to "original")
    run()
    edit("a.jpg", "edited")
    cloud.before = { if (it.url.encodedPath == "/api/stacks") Cloud.error(500, "x") else null }
    assertDone(1, run())
    assertEquals(1, totals().backedUp)
    val left = journal.followups(account).single()
    assertTrue(left.what is Followup.Stack && left.nextAt > install.clock)
    run()
    assertEquals(1, journal.followups(account).single().tries)
    install.clock = left.nextAt
    cloud.before = { null }
    run()
    assertEquals(listOf(listOf("edited", "original")), stacks())
    assertEquals(emptyList<PendingFollowup>(), journal.followups(account))
  }

  @Test
  fun `stacking that the server refuses is given up`() = app {
    ready("a.jpg" to "original")
    run()
    edit("a.jpg", "edited")
    cloud.before = { if (it.url.encodedPath == "/api/stacks") Cloud.error(403, "Stacks can only be created from assets you own") else null }
    run()
    assertEquals(emptyList<PendingFollowup>(), journal.followups(account))
    assertEquals(1, totals().backedUp)
  }

  @Test
  fun `an edit that another device uploaded meanwhile is stacked, as one that was accepted before the process died`() = app {
    ready("a.jpg" to "original")
    run()
    edit("a.jpg", "edited")
    cloud.store(me, bytes("edited"))
    assertDone(0, run())
    assertEquals(listOf(listOf("edited", "original")), stacks())
  }

  // Verify

  private fun groups(outcome: VerifyOutcome) = (outcome as VerifyOutcome.Checked).result.counts.mapKeys { it.key.name }

  @Test
  fun `every photo is checked and put where it belongs`() = app {
    val contents = listOf("backed up", "locked", "trashed", "duplicate", "attention", "missing", "new").associateWith { it }
    for (name in contents.keys) phone.add("$name.jpg", content = name)
    phone.add("scan.tif")
    phone.add("unread.jpg")
    phone.files.last().onDisk = true
    cloud.store(me, bytes("backed up"))
    cloud.change(cloud.store(me, bytes("locked"))) { visibility = "locked" }
    cloud.change(cloud.store(me, bytes("trashed"))) { trashed = true }
    cloud.resolve(cloud.store(me, bytes("kept")), cloud.store(me, bytes("duplicate")))
    val keptInTrash = cloud.store(me, bytes("kept in trash"))
    cloud.resolve(keptInTrash, cloud.store(me, bytes("attention")))
    cloud.change(keptInTrash) { trashed = true }
    setUp(me)
    syncs()
    // Types are known after a run.
    engine.choose(account, BackupSettings(false))
    scan()
    hash()
    db.write { execute("UPDATE device_asset SET checksum = NULL, state = 'unreadable' WHERE name = 'unread.jpg'") }
    phone.add("unhashed.jpg")
    scan()
    cloud.requests.clear()
    facts.acceptTypes(account, setOf(".jpg"))
    val outcome = engine.verify()
    assertEquals(
      mapOf(
        "BackedUp" to 1, "BackedUpNotCheckable" to 1, "InServerTrash" to 1, "KeptAsDuplicate" to 1, "NeedsAttention" to 1, "Missing" to 2,
        "NotSupported" to 1, "Unreadable" to 1, "NotHashed" to 1,
      ),
      groups(outcome),
    )
    assertFalse((outcome as VerifyOutcome.Checked).result.resynced)
    assertEquals(setOf("missing.jpg", "new.jpg"), outcome.result.files.getValue(VerifyGroup.Missing).map { key -> phone.files.single { it.id == key.id }.name }.toSet())
    assertFalse("nothing is uploaded by looking", "POST /api/assets" in cloud.requests)
  }

  @Test
  fun `a server restored from an old backup is noticed, everything is synced again, and what is missing uploads`() = app {
    ready("old.jpg" to "old", "new.jpg" to "new")
    run()
    assertEquals(2, totals().backedUp)
    cloud.restore { String(it.bytes) == "old" }
    // The restored server tells what it has, after a reset; and nothing about what it does not know of.
    me.sync.remove("X", SyncServerModel.data()) { _, row -> cloud.assets.keys.none { it in "$row" } }
    me.sync.forgetDeletions()
    assertEquals("believed as before", 2, totals().backedUp)
    val outcome = engine.verify() as VerifyOutcome.Checked
    assertEquals(mapOf("BackedUp" to 1, "Missing" to 1), groups(outcome))
    assertTrue(outcome.result.resynced)
    assertDone(1, run())
    assertEquals(2, names().size)
    assertFalse((engine.verify() as VerifyOutcome.Checked).result.resynced)
  }

  @Test
  fun `what was only uploaded or deleted elsewhere meanwhile is no disagreement`() = app {
    ready("a.jpg" to "a", "b.jpg" to "b")
    run()
    val b = cloud.of(me).single { String(it.bytes) == "b" }
    var first = true
    cloud.before = { request ->
      if (request.isCheck() && first) {
        first = false
        cloud.delete(b)
      }
      null
    }
    val result = (engine.verify() as VerifyOutcome.Checked).result
    assertFalse(result.resynced)
    assertEquals(mapOf(VerifyGroup.BackedUp to 1, VerifyGroup.Missing to 1), result.counts)
  }

  @Test
  fun `it is not possible without the server, and says so`() = app {
    ready("a.jpg" to "a")
    cloud.before = { mockwebserver3.MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build() }
    assertTrue(engine.verify() in setOf(VerifyOutcome.NotPossible(GlobalReason.Checking), VerifyOutcome.NotPossible(GlobalReason.ServerUnreachable)))
    sessions.signOut()
    assertEquals(VerifyOutcome.NotPossible(GlobalReason.SignedOut), engine.verify())
  }
}

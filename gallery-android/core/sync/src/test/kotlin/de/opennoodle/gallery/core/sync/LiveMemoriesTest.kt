package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.MemoryLists
import de.opennoodle.gallery.core.api.MemoryPage
import de.opennoodle.gallery.core.api.ServerLane
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerMemories
import de.opennoodle.gallery.core.api.ServerMemory
import de.opennoodle.gallery.core.api.ServerMemoryPhoto
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.api.midnight
import de.opennoodle.gallery.core.db.DatabaseCollections
import de.opennoodle.gallery.core.db.RemoteAssetRow
import de.opennoodle.gallery.core.db.RemoteTable
import de.opennoodle.gallery.core.db.setFavorite
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.upsert
import de.opennoodle.gallery.core.db.upsertAssets
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SaidLists
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

/** `memory_service_test.dart`, `memory_provider_test.dart`. */
class LiveMemoriesTest {
  @get:Rule val folder = TemporaryFolder()

  private val zone = ZoneId.of("Europe/Berlin")
  private fun id(name: String) = RemoteId.parse(SyncServerModel.id(name))!!

  private class Lists : MemoryLists {
    override val lane = SaidLists.Said<ServerLane>()
    val of = mapOf(true to SaidLists.Said<ServerMemories>(), false to SaidLists.Said<ServerMemories>())
    override fun all(saved: Boolean) = of.getValue(saved)
    val changed = CopyOnWriteArrayList<String>()
    @Volatile var refusal: AppError? = null
    override suspend fun change(id: RemoteId, isSaved: Boolean?, seenAt: Instant?): AppError? {
      changed += "$isSaved $seenAt"
      return refusal
    }
  }

  private inner class World(val rig: Rig) {
    val lists = Lists()
    val sync = AskedSync()
    val registry = ServerLists(rig.scope, rig.sessions, rig.connection.link, rig.cache)
    val account = MutableStateFlow<AccountKey?>(rig.session.account)
    @Volatile var now: Instant = Instant.parse("2026-06-01T21:30:00Z")
    val rests = Channel<Duration>(Channel.UNLIMITED)
    val goOn = Channel<Unit>()
    val invalidated = CopyOnWriteArrayList<Unit>()
    val memories = LiveMemories(rig.scope, account, DatabaseCollections(rig.db), lists, registry, sync, { Clock.fixed(now, zone) }) {
      rests.send(it)
      goOn.receive()
    }
    val today get() = now.atZone(zone).toLocalDate()

    init {
      runBlocking {
        rig.db.write {
          startSession(rig.session)
          upsertAssets(listOf(photo("mine"), photo("other")), id("viewer"), 0, ZoneId.of("UTC"))
          upsert(RemoteTable.Memory, id("own"), 0L, null, id("viewer"), "onThisDay", """{"year":2020}""", true, 0L, null, null, null)
          upsert(RemoteTable.MemoryAsset, id("own"), id("mine"))
        }
      }
    }

    private fun photo(name: String) = RemoteAssetRow(
      id(name), id("viewer"), name.toByteArray().copyOf(20), name, "image", "timeline", 0, 0, 0, 0, null, 1, 1, null, false, false, null, null, null, null,
    )

    fun said(name: String, photo: String = "of $name") = ServerMemory(id(name), id("ben"), MemoryFacts(MemoryKind.OnThisDay, 2019), photos = listOf(ServerMemoryPhoto(id(photo), id("ben"))))
    fun says(vararg names: String, day: Long = today.toEpochDay()) {
      lists.lane.current.value = ServerListState(ServerLane(day, names.map { said(it) }), 1)
    }

    fun fails(value: ServerLane? = null) {
      lists.lane.current.value = ServerListState(value, error = AppError.Unreachable)
    }

    suspend fun lane() = memories.lane.filterNotNull().first().map { it.id }
    suspend fun laneIs(vararg names: String) = memories.lane.first { lane -> lane != null && lane.map { it.id } == names.map(::id) }
    suspend fun all(saved: Boolean = false) = memories.all(saved).first { it.memories != null }
  }

  private fun world(block: suspend World.() -> Unit) = runBlocking {
    SyncServerModel().start().use { model ->
      Rig(folder.newFolder(), model.address, RemoteId.parse(model.userId)!!).use { rig -> withTimeout(60_000) { World(rig).block() } }
    }
  }

  // The lane

  @Test
  fun `it is the server's, with those of somebody else's photos`() = world {
    says("shared", "another")
    laneIs("shared", "another")
  }

  @Test
  fun `a new year recap is first until it is opened, by the viewer's day`() = world {
    val facts = MemoryFacts(MemoryKind.Rule, rule = "year_recap", numbers = mapOf("year" to 2025))
    fun says(seen: Long?) {
      val recap = said("recap").copy(facts = facts, showAt = midnight(today), seenAt = seen)
      lists.lane.current.value = ServerListState(ServerLane(today.toEpochDay(), listOf(said("shared"), recap)), 1)
    }
    says(null)
    laneIs("recap", "shared")
    says(1)
    laneIs("shared", "recap")
    memories.markSeen(id("recap"))
    assertNull(memories.setSaved(id("recap"), true))
    lists.refusal = AppError.Unreachable
    assertEquals(AppError.Unreachable, memories.setSaved(id("recap"), false))
    assertEquals(listOf("null 2026-06-01T21:30:00Z", "true null", "false null"), lists.changed.toList())
  }

  @Test
  fun `without the server it is the viewer's own, and none are none`() = world {
    fails()
    laneIs("own")
    says()
    laneIs()
  }

  @Test
  fun `the viewer's own are there before the server has said anything`() = world { laneIs("own") }

  @Test
  fun `what was said of another day gives way, and comes back when there is nothing else`() = world {
    says("yesterday's", day = today.toEpochDay() - 1)
    laneIs("own", "yesterday's")
    rig.db.write { execute("DELETE FROM memory") }
    lists.lane.current.value = ServerListState(
      ServerLane(today.toEpochDay() - 9, listOf(said("over").copy(hideAt = 1))), 1, isRefreshing = true,
    )
    assertNull("not while it may still say more", memories.lane.first { it == null })
    fails(ServerLane(today.toEpochDay() - 9, listOf(said("over").copy(hideAt = 1))))
    laneIs("over")
  }

  @Test
  fun `a photo that went into the trash or the locked folder is not shown, and neither is a memory of nothing else`() = world {
    lists.lane.current.value = ServerListState(ServerLane(today.toEpochDay(), listOf(said("two").copy(photos = listOf("mine", "other").map { ServerMemoryPhoto(id(it), id("viewer")) }), said("one", "mine"))), 1)
    laneIs("two", "one")
    rig.db.write { execute("UPDATE remote_asset SET visibility = 'locked' WHERE id = ?1", id("mine")) }
    laneIs("two")
    assertEquals(listOf(id("other")), memories.lane.first()!!.single().photos.map { it.id })
  }

  @Test
  fun `a favorite shows, and a sync that changes nothing of it says nothing`() = world {
    lists.lane.current.value = ServerListState(ServerLane(today.toEpochDay(), listOf(said("one", "mine"))), 1)
    val seen = MutableStateFlow(emptyList<List<Memory>?>())
    val job = rig.scope.launch { memories.lane.collect { lane -> seen.update { it + listOf(lane) } } }
    // Counted once this collector has the lane: another's seeing it says nothing of when this one does.
    val before = seen.first { it.lastOrNull()?.map { memory -> memory.id } == listOf(id("one")) }.count { it != null }
    rig.db.write(urgent = true) { execute("UPDATE remote_asset SET duration_ms = duration_ms") }
    delay(300)
    assertEquals(before, seen.value.count { it != null })
    rig.db.write(urgent = true) { setFavorite(id("mine"), true) }
    memories.lane.first { it!!.single().cover.details.isFavorite }
    job.cancel()
  }

  @Test
  fun `turned off there are none, anywhere, and the server is not asked`() = world {
    sync.preferences.value = UserPreferences(memories = false)
    says("shared")
    laneIs()
    assertEquals(0, all().memories!!.size)
    assertEquals(false, memories.isOn.first())
    assertEquals(0, lists.lane.current.subscriptionCount.value)
    assertEquals(emptyList<Memory>(), memories.those(listOf(id("own"))))
    assertTrue("no timer either", rests.tryReceive().isFailure)
    sync.preferences.value = UserPreferences()
    laneIs("shared")
  }

  @Test
  fun `nobody sees another's`() = world {
    says("shared")
    laneIs("shared")
    // What was read for the one is still held when the other looks.
    account.value = AccountKey(id("other"), "here")
    assertTrue(memories.lane.first().orEmpty().isEmpty())
    account.value = null
    assertEquals(emptyList<Memory>(), memories.lane.filterNotNull().first())
  }

  @Test
  fun `after midnight it is another day's, and the server is asked again`() = world {
    val job = rig.scope.launch { memories.lane.collect { } }
    val read = java.util.concurrent.atomic.AtomicInteger()
    val probe = registry.get("probe", setOf(MemoryLists.TOPIC), kotlinx.serialization.serializer<String>()) { de.opennoodle.gallery.core.api.Page("${read.incrementAndGet()}") }
    val looking = rig.scope.launch { probe.state.collect { } }
    val rest = rests.receive()
    assertEquals("a clock may be set, so it is looked at now and then", Duration.ofMinutes(1), rest)
    now = Instant.parse("2026-06-01T21:59:30Z")
    goOn.send(Unit)
    assertEquals("a few seconds after", Duration.ofSeconds(35), rests.receive())
    now = Instant.parse("2026-06-01T22:00:05Z")
    says("yesterday's", day = today.toEpochDay() - 1)
    val before = read.get()
    goOn.send(Unit)
    rests.receive()
    withTimeout(5_000) { while (read.get() == before && before > 0) delay(5) }
    says("today's")
    laneIs("today's")
    looking.cancel()
    job.cancel()
    withTimeout(10_000) { while (lists.lane.current.subscriptionCount.value > 0) delay(20) }
    assertTrue("nobody looks: no timer", withTimeoutOrNull(500) { goOn.send(Unit) } == null)
  }

  @Test
  fun `what is synced of memories is a reason to ask again`() = world {
    val reads = java.util.concurrent.atomic.AtomicInteger()
    val probe = registry.get("probe", setOf(MemoryLists.TOPIC), kotlinx.serialization.serializer<String>(), eachVisit = false) { de.opennoodle.gallery.core.api.Page("${reads.incrementAndGet()}") }
    rig.scope.launch { probe.state.collect { } }
    probe.refresh()
    delay(300)
    sync.status.value = SyncStatus(completedAt = 0)
    delay(300)
    val first = reads.get()
    sync.status.value = SyncStatus(completedAt = 1)
    delay(300)
    assertEquals("nothing of memories", first, reads.get())
    rig.db.write { upsert(RemoteTable.MemoryAsset, id("own"), id("other")) }
    sync.status.value = SyncStatus(completedAt = 2)
    withTimeout(5_000) { while (reads.get() == first) delay(5) }
  }

  // All of them

  @Test
  fun `the list is the server's, and the viewer's own where it cannot be had`() = world {
    for (saved in listOf(false, true)) {
      lists.of.getValue(saved).current.value = ServerListState(ServerMemories(listOf(said("shared $saved")), 1, 1), 1, hasMore = !saved)
      val page = all(saved)
      assertEquals(listOf(id("shared $saved")), page.memories!!.map { it.id })
      assertEquals(false to !saved, page.isLocal to page.hasMore)
      lists.of.getValue(saved).current.value = ServerListState(error = AppError.Unreachable)
      val local = memories.all(saved).first { it.memories != null && it.isLocal }
      assertEquals(listOf(id("own")), local.memories!!.map { it.id })
      assertEquals(AppError.Unreachable, local.error)
    }
  }

  @Test
  fun `nothing here and no server is an empty list with its reason, and what was read stays when it fails`() = world {
    rig.db.write { execute("DELETE FROM memory") }
    lists.of.getValue(false).current.value = ServerListState(error = AppError.Unreachable)
    assertEquals(0 to AppError.Unreachable, all().let { it.memories!!.size to it.error })
    lists.of.getValue(false).current.value = ServerListState(ServerMemories(listOf(said("kept")), 1), 1, error = AppError.Unreachable)
    val page = memories.all(false).first { it.memories?.isNotEmpty() == true }
    assertEquals(false to listOf(id("kept")), page.isLocal to page.memories!!.map { it.id })
    lists.of.getValue(false).current.value = ServerListState(isRefreshing = true)
    assertEquals(null, memories.all(false).first { it.memories == null }.memories)
  }

  // One of them

  @Test
  fun `a link finds what was synced, and nobody else's`() = world {
    says("shared")
    assertEquals(id("own"), memories.one(id("own"))!!.id)
    assertNull(memories.one(id("shared")))
    account.value = null
    assertNull(memories.one(id("own")))
  }

  @Test
  fun `after the process ended those that were open are found, in their order`() = world {
    says("shared")
    assertEquals(listOf(id("own"), id("shared")), memories.those(listOf(id("own"), id("gone"), id("shared"))).map { it.id })
  }
}

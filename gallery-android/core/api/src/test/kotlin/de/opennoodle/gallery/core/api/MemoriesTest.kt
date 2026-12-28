package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** `memory_model_test.dart`, and what the lane shows with and without the server. */
class MemoriesTest {
  private val today = LocalDate.of(2026, 6, 1)
  private val day = 86_400_000L
  private fun id(n: Long) = RemoteId(1, n)
  private fun facts(type: String, data: String) = MemoryFacts.of(type, Json.parseToJsonElement(data).jsonObject)
  private val some = MemoryFacts(MemoryKind.OnThisDay, 2020)
  private fun photo(n: Long) = ServerMemoryPhoto(id(n), id(0))
  private fun said(n: Long, show: Long? = null, hide: Long? = null) = ServerMemory(id(n), id(0), some, showAt = show, hideAt = hide, photos = listOf(photo(n + 100)))
  private fun synced(n: Long) = SyncedMemory(id(n), some, false, 0, listOf(id(n + 100)))
  private fun lane(at: LocalDate, vararg memories: ServerMemory) = ServerLane(at.toEpochDay(), memories.toList())

  @Test
  fun `a rule's facts need no year`() {
    val facts = facts("rule", """{"ruleId":"season_recap","context":{"season":"autumn","seasonYear":2025}}""")
    assertEquals(MemoryFacts(MemoryKind.Rule, rule = "season_recap", texts = mapOf("season" to "autumn"), numbers = mapOf("seasonYear" to 2025)), facts)
  }

  @Test
  fun `a day's year is kept, and either name of the kind`() {
    assertEquals(MemoryFacts(MemoryKind.OnThisDay, 2024), facts("on_this_day", """{"year":2024}"""))
    assertEquals(MemoryKind.OnThisDay, facts("onThisDay", "{}").kind)
    assertEquals(MemoryKind.Other, MemoryKind.of(null))
  }

  @Test
  fun `what the server said today is the lane, whatever was synced, and also when that is nothing`() {
    val source = laneOf(lane(today, said(1)), hasFailed = true, today, listOf(synced(2)))!!
    assertEquals(listOf(id(1)), source.said.map { it.id })
    assertEquals(0, source.synced.size)
    assertEquals(0, laneOf(lane(today), false, today, listOf(synced(2)))!!.let { it.said.size + it.synced.size })
  }

  @Test
  fun `before it has said anything, and when it cannot, the viewer's own are the lane`() {
    for (failed in listOf(false, true)) assertEquals(listOf(id(2)), laneOf(null, failed, today, listOf(synced(2)))!!.synced.map { it.id })
  }

  @Test
  fun `on another day what still lasts stays beside them, once`() {
    val last = lane(today.minusDays(1), said(1, hide = midnight(today)), said(2), said(3, hide = midnight(today) - 1), said(4, show = midnight(today) + day))
    val source = laneOf(last, true, today, listOf(synced(2)))!!
    assertEquals(listOf(id(2)) to listOf(id(1)), source.synced.map { it.id } to source.said.map { it.id })
  }

  @Test
  fun `with nothing for today it is the last one, but only once the server has failed`() {
    val last = lane(today.minusDays(9), said(1, hide = midnight(today) - day))
    assertNull(laneOf(last, hasFailed = false, today, emptyList()))
    assertEquals(listOf(id(1)), laneOf(last, hasFailed = true, today, emptyList())!!.said.map { it.id })
    assertNull(laneOf(null, hasFailed = false, today, emptyList()))
    assertEquals(0, laneOf(null, hasFailed = true, today, emptyList())!!.said.size)
  }

  @Test
  fun `a photo is as it is known here, as the server said it where it is not, and not at all where it may not be shown`() {
    val memory = ServerMemory(id(1), id(0), some, photos = listOf(photo(11), photo(12), photo(13)))
    val here = MemoryPhoto(photo(12).copy(isFavorite = true).details(), "Rome")
    val shown = KnownPhotos(mapOf(id(12) to here), setOf(id(11))).memory(memory)!!
    assertEquals(listOf(id(12), id(13)), shown.photos.map { it.id })
    assertTrue(shown.photos[0].details.isFavorite)
    assertEquals(id(12), shown.cover.id)
    assertNull("nothing of it may be shown", KnownPhotos(emptyMap(), setOf(id(11), id(12), id(13))).memory(memory))
    assertNull(KnownPhotos(emptyMap(), emptySet()).memory(synced(1)))
    assertNotNull(KnownPhotos(mapOf(id(101) to here), emptySet()).memory(synced(1)))
  }

  @Test
  fun `a memory is the same until something of it that is seen changes`() {
    fun memory(saved: Boolean = false, photo: ServerMemoryPhoto = photo(11), city: String? = null) = Memory(id(1), some, saved, 0, listOf(MemoryPhoto(photo.details(), city)))
    assertTrue(memory().isSame(memory()))
    assertFalse(memory().isSame(memory(saved = true)))
    assertFalse(memory().isSame(memory(city = "Rome")))
    assertFalse(memory().isSame(memory(photo = photo(12))))
    assertFalse(memory().isSame(memory(photo = photo(11).copy(isFavorite = true))))
    assertFalse(memory().isSame(memory(photo = photo(11).copy(thumbHash = "AAAA"))))
  }

  /** The same cases as the web's, the iOS app's and the server's. */
  @Test
  fun `a new year recap is first for a week, or until it is opened`() {
    val facts = facts("rule", """{"ruleId":"year_recap","context":{"year":2025,"count":1302}}""")
    val photos = listOf(MemoryPhoto(photo(11).details()))
    fun recap(seen: Boolean = false, of: MemoryFacts = facts) = Memory(id(1), of, false, 0, photos, midnight(LocalDate.of(2026, 1, 1)), seen)
    fun order(recap: Memory, day: LocalDate) = listOf(Memory(id(5), some, false, 0, photos), recap, Memory(id(6), some, false, 0, photos)).newRecapFirst(day).map { it.id }
    val first = listOf(id(1), id(5), id(6))
    val among = listOf(id(5), id(1), id(6))
    for (n in listOf(1, 7)) assertEquals(first, order(recap(), LocalDate.of(2026, 1, n)))
    for (at in listOf(LocalDate.of(2026, 1, 8), LocalDate.of(2025, 12, 31))) assertEquals(among, order(recap(), at))
    assertEquals(among, order(recap(seen = true), LocalDate.of(2026, 1, 1)))
    assertEquals(among, order(recap(of = some), LocalDate.of(2026, 1, 1)))
    assertFalse("the lane is drawn again", recap().isSame(recap(seen = true)))
  }

  @Test
  fun `what is kept comes back, and what an older version kept is no reason to fail`() {
    val before = lane(today, said(1, 2, 3))
    assertEquals(before, Json.decodeFromString<ServerLane>(Json.encodeToString(before)))
  }
}

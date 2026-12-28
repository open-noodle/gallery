package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.SyncedMemory
import de.opennoodle.gallery.core.model.AccountKey
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `medium/repositories/memory_repository_test.dart`, and the order of v4.0. */
class DatabaseMemoriesTest {
  private val day = 86_400_000L
  private val today = 20_000 * day
  private val World.read get() = DatabaseCollections(db)

  private suspend fun World.memory(
    name: String, vararg photos: String = arrayOf("photo"), type: String = "onThisDay", data: String = """{"year":2019}""", owner: String = viewer, saved: Boolean = false,
    at: Long = 0, show: Long? = null, hide: Long? = null, seen: Long? = null, deleted: Boolean = false,
  ) = db.write {
    upsert(RemoteTable.Memory, id(name), 0L, if (deleted) 1L else null, id(owner), type, data, saved, at, seen, show, hide)
    for (photo in photos) upsert(RemoteTable.MemoryAsset, id(name), id(photo))
  }

  private suspend fun World.lane() = read.lane(session.account, today).first()
  private suspend fun World.all(saved: Boolean = false) = read.memories(session.account, today, saved).first()
  private fun World.names(memories: List<SyncedMemory>) = memories.map { nameOf(it.id) }

  @Test
  fun `memories of every kind are in the lane`() = world {
    asset("photo")
    memory("day")
    memory("rule", type = "rule", data = """{"ruleId":"pets"}""")
    memory("birthday", type = "birthday", data = """{"personName":"Alice"}""")
    memory("new", type = "unknown")
    val lane = lane()
    assertEquals(setOf("day", "rule", "birthday", "new"), names(lane).toSet())
    assertEquals("Alice", lane.single { it.facts.kind == MemoryKind.Birthday }.facts.personName)
    assertEquals("pets", lane.single { it.facts.kind == MemoryKind.Rule }.facts.rule)
    assertEquals(2019, lane.single { it.facts.kind == MemoryKind.OnThisDay }.facts.year)
  }

  @Test
  fun `a year recap says whether it was opened, and since when it is there`() = world {
    asset("photo")
    val data = """{"ruleId":"year_recap","context":{"year":2025}}"""
    memory("new", type = "rule", data = data, show = today)
    memory("opened", type = "rule", data = data, show = today, seen = today + 1)
    val lane = lane().associateBy { nameOf(it.id) }
    assertEquals(mapOf("new" to false, "opened" to true), lane.mapValues { it.value.isSeen })
    assertEquals(setOf(today to 2025), lane.values.map { it.showAt to it.facts.recapYear }.toSet())
  }

  @Test
  fun `the day decides, and what has no beginning or end is not bound by it`() = world {
    asset("photo")
    memory("always")
    memory("now", show = today - 10 * day, hide = today + 10 * day)
    memory("over", show = today - 20 * day, hide = today - 10 * day)
    memory("to come", show = today + 10 * day, hide = today + 20 * day)
    memory("from then on", show = today - 10 * day)
    memory("until then", hide = today - 10 * day)
    memory("only today", show = today, hide = today + day - 1)
    assertEquals(setOf("always", "now", "from then on", "only today"), names(lane()).toSet())
    assertEquals("all that were shown", setOf("always", "now", "over", "from then on", "until then", "only today"), names(all()).toSet())
  }

  @Test
  fun `birthdays come first in the lane, then by the day shown and the day it is about`() = world {
    asset("photo")
    memory("old", show = today - day, at = 9)
    memory("new", show = today, at = 1)
    memory("newer", show = today, at = 2)
    memory("dateless", at = 99)
    memory("birthday", type = "birthday", show = today - 2 * day)
    assertEquals(listOf("birthday", "newer", "new", "old", "dateless"), names(lane()))
    assertEquals(listOf("newer", "new", "old", "birthday", "dateless"), names(all()))
  }

  @Test
  fun `only what the timeline shows, oldest first, and no memory without any`() = world {
    for (visibility in listOf("archive", "hidden", "locked")) asset(visibility, visibility = visibility)
    asset("trashed", deleted = true)
    asset("late", at = "2020-05-02T12:00:00Z")
    asset("early", at = "2020-05-01T12:00:00Z")
    memory("mixed", "late", "archive", "hidden", "locked", "trashed", "never synced", "early")
    memory("none", "archive", "trashed", "never synced")
    memory("gone", "early", deleted = true)
    memory("empty", *emptyArray<String>())
    assertEquals(listOf("mixed"), names(lane()))
    assertEquals(listOf("early", "late"), lane().single().photos.map(::nameOf))
  }

  @Test
  fun `a link that came before its photo and its memory counts once they are here`() = world {
    db.write { upsert(RemoteTable.MemoryAsset, id("m"), id("photo")) }
    assertEquals(0, lane().size)
    memory("m", *emptyArray<String>())
    assertEquals(0, lane().size)
    asset("photo")
    assertEquals(listOf("m"), names(lane()))
  }

  @Test
  fun `the viewer's own only, and of the account whose rows these are`() = world {
    asset("photo")
    memory("mine")
    memory("ben's", owner = "ben")
    assertEquals(listOf("mine"), names(lane()))
    assertNull(read.memory(session.account, id("ben's")))
    assertEquals("mine", nameOf(read.memory(session.account, id("mine"))!!.id))
    for (other in listOf(AccountKey(id("another"), "here"), AccountKey(id(viewer), "elsewhere"))) {
      assertEquals(0, read.lane(other, today).first().size)
      assertEquals(0, read.memories(other, today, false).first().size)
      assertNull(read.memory(other, id("mine")))
      assertEquals(0, read.memoryPhotosNow(other, listOf(id("photo"))).shown.size)
    }
  }

  @Test
  fun `the saved ones`() = world {
    asset("photo")
    memory("saved", saved = true)
    memory("not")
    assertEquals(listOf("saved"), names(all(saved = true)))
    assertTrue(all().single { nameOf(it.id) == "saved" }.isSaved)
  }

  @Test
  fun `a link finds one whatever its day, and what is no memory's data is no reason to fail`() = world {
    asset("photo")
    memory("over", hide = today - day, data = "not json")
    memory("odd", data = "[1]")
    assertEquals(null, read.memory(session.account, id("over"))!!.facts.year)
    assertEquals(2, all().size)
  }

  @Test
  fun `photos are as they are here, and gone where they may not be shown`() = world {
    asset("shown", favorite = true)
    asset("film", type = "video")
    for (visibility in listOf("archive", "hidden", "locked")) asset(visibility, visibility = visibility)
    asset("trashed", deleted = true)
    db.write { execute("INSERT INTO remote_exif (asset_id, city, mark) VALUES (?1, ?2, 0)", id("shown"), "Lis‮bon") }
    val known = read.memoryPhotosNow(session.account, listOf("shown", "film", "archive", "hidden", "locked", "trashed", "never synced").map(::id))
    assertEquals(setOf("shown", "film"), known.shown.keys.map(::nameOf).toSet())
    assertEquals(setOf("archive", "hidden", "locked", "trashed"), known.gone.map(::nameOf).toSet())
    val shown = known.shown.getValue(id("shown"))
    assertEquals("Lisbon" to true, shown.city to shown.details.isFavorite)
    assertEquals(AssetKind.Video, known.shown.getValue(id("film")).details.kind)
  }

  @Test
  fun `what is shown follows what is synced`() = world {
    asset("photo")
    memory("m")
    coroutineScope {
      val seen = async { read.memoryPhotos(session.account, listOf(id("photo"))).take(2).toList() }
      while (db.version.value == 0L) kotlinx.coroutines.delay(5)
      kotlinx.coroutines.delay(300)
      db.write(urgent = true) { setFavorite(id("photo"), true) }
      assertEquals(listOf(false, true), seen.await().map { it.shown.getValue(id("photo")).details.isFavorite })
    }
    val (version, _) = read.memoriesChangedSince(null)
    assertFalse(read.memoriesChangedSince(version).second)
    asset("another")
    assertFalse("a photo is no memory", read.memoriesChangedSince(version).second)
    memory("n")
    assertTrue(read.memoriesChangedSince(version).second)
  }
}

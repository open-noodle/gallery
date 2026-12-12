package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.FreeUpKeep
import de.opennoodle.gallery.core.api.FreeUpRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Free up space's candidates (`local_asset_repository_test.dart > getRemovalCandidates`). Given the server's photos and the phone's
 * files, when Free up space scans with its rules, then only files whose bytes the user's own photo has, out of the server's trash and
 * out of the locked folder, taken at or before the cutoff and kept by no rule, are offered; files the rules let go but whose bytes the
 * server lacks are counted.
 */
class FreeUpQueryTest {
  private val cutoff = World.millis("2024-01-01T00:00:00Z")
  private val before = "2023-12-31T00:00:00Z"
  private val after = "2024-01-02T00:00:00Z"

  private suspend fun World.scan(rules: FreeUpRules = FreeUpRules(cutoff)) = db.read { freeUp(session, rules) }

  private suspend fun World.offered(rules: FreeUpRules = FreeUpRules(cutoff)): List<String> = scan(rules)!!.photos.map { fileName(it.row.low) }

  private fun phone(block: suspend World.() -> Unit) = world {
    album("camera", AlbumSelection.Selected, camera = true)
    block()
  }

  private fun kept(name: String) = DeviceAlbumId("external_primary", name)

  @Test
  fun `nothing is offered before a complete sync`() = phone {
    asset("a")
    file("a", "camera", at = before)
    assertNull(scan())
  }

  @Test
  fun `returns only assets that match all criteria`() = phone {
    asset("mine")
    file("mine", "camera", at = before)
    asset("later")
    file("later", "camera", at = after)
    partner("anna")
    asset("hers", owner = "anna")
    file("hers", "camera", at = before)
    asset("trashed", deleted = true)
    file("trashed", "camera", at = before)
    asset("favorite", favorite = true)
    file("favorite", "camera", at = before, favorite = true)
    completeSync()
    val found = scan()!!
    assertEquals(listOf("mine"), found.photos.map { fileName(it.row.low) })
    // The partner's and the trashed one's bytes are not the user's on the server now: they stay, and are said to.
    assertEquals(2, found.notOnServer)
  }

  @Test
  fun `includes favorites when keepFavorites is false`() = phone {
    asset("a", favorite = true)
    file("a", "camera", at = before, favorite = true)
    completeSync()
    assertEquals(listOf("a"), offered(FreeUpRules(cutoff, keepFavorites = false)))
  }

  @Test
  fun `a favorite on either side stays while favorites are kept`() = phone {
    asset("both", favorite = true)
    file("both", "camera", at = before, favorite = true)
    asset("phone only")
    file("phone only", "camera", at = before, favorite = true)
    asset("server only", favorite = true)
    file("server only", "camera", at = before)
    asset("neither")
    file("neither", "camera", at = before)
    completeSync()
    assertEquals(listOf("neither"), offered())
    assertEquals(0, scan()!!.notOnServer)
  }

  @Test
  fun `a type kept stays, the other goes, and with none kept both go`() = phone {
    asset("photo")
    file("photo", "camera", at = before)
    asset("video", type = "video")
    file("video", "camera", at = before, type = "video")
    completeSync()
    assertEquals(listOf("video"), offered(FreeUpRules(cutoff, keep = FreeUpKeep.Photos)))
    assertEquals(listOf("photo"), offered(FreeUpRules(cutoff, keep = FreeUpKeep.Videos)))
    assertEquals(setOf("photo", "video"), offered(FreeUpRules(cutoff, keep = FreeUpKeep.None)).toSet())
  }

  @Test
  fun `includes assets at exact cutoff date, and none after it`() = phone {
    asset("at")
    file("at", "camera", at = "2024-01-01T00:00:00Z")
    asset("just after")
    file("just after", "camera", at = "2024-01-01T00:00:01Z")
    completeSync()
    assertEquals(listOf("at"), offered())
  }

  @Test
  fun `returns empty list when no assets match criteria`() = phone {
    asset("a")
    file("a", "camera", at = after)
    completeSync()
    assertEquals(emptyList<String>(), offered())
    assertEquals(0, scan()!!.notOnServer)
  }

  @Test
  fun `handles multiple assets with same checksum`() = phone {
    asset("a")
    file("one", "camera", at = before, checksum = "bytes of a")
    file("two", "camera", at = before, checksum = "bytes of a")
    completeSync()
    assertEquals(setOf("one", "two"), offered().toSet())
  }

  @Test
  fun `excludes assets with null checksum, which are not on the server yet`() = phone {
    file("unhashed", "camera", at = before, checksum = null)
    completeSync()
    assertEquals(emptyList<String>(), offered())
    assertEquals(1, scan()!!.notOnServer)
  }

  @Test
  fun `files of kept albums stay, of any number of them, and nothing kept keeps nothing`() = phone {
    album("WhatsApp Images")
    album("Telegram")
    for ((name, where) in listOf("camera photo" to "camera", "whatsapp photo" to "WhatsApp Images", "telegram photo" to "Telegram")) {
      asset(name)
      file(name, where, at = before)
    }
    completeSync()
    assertEquals(setOf("camera photo", "telegram photo"), offered(FreeUpRules(cutoff, keptAlbums = setOf(kept("WhatsApp Images")))).toSet())
    assertEquals(listOf("camera photo"), offered(FreeUpRules(cutoff, keptAlbums = setOf(kept("WhatsApp Images"), kept("Telegram")))))
    assertEquals(3, offered(FreeUpRules(cutoff, keptAlbums = emptySet())).size)
  }

  @Test
  fun `combines kept albums with the kept type`() = phone {
    album("kept")
    asset("photo in kept")
    file("photo in kept", "kept", at = before)
    asset("video in kept", type = "video")
    file("video in kept", "kept", at = before, type = "video")
    asset("video")
    file("video", "camera", at = before, type = "video")
    asset("photo")
    file("photo", "camera", at = before)
    completeSync()
    assertEquals(listOf("video"), offered(FreeUpRules(cutoff, keep = FreeUpKeep.Photos, keptAlbums = setOf(kept("kept")))))
  }

  @Test
  fun `a file of any album may go, backed up or not, as in Flutter`() = phone {
    album("Downloads")
    asset("download")
    file("download", "Downloads", at = before)
    completeSync()
    assertEquals(listOf("download"), offered())
  }

  @Test
  fun `a locked photo's or a library's bytes do not count, nor do stale rows`() = phone {
    asset("locked", visibility = "locked")
    file("locked", "camera", at = before)
    asset("of a library", library = "lib")
    file("of a library", "camera", at = before)
    completeSync()
    assertEquals(emptyList<String>(), offered())
    assertEquals(2, scan()!!.notOnServer)
  }

  @Test
  fun `the size is the file's, and the newest comes first`() = phone {
    asset("old")
    file("old", "camera", at = "2020-01-01T00:00:00Z", size = 300)
    asset("new")
    file("new", "camera", at = before, size = 700)
    completeSync()
    val found = scan()!!
    assertEquals(listOf("new", "old"), found.photos.map { fileName(it.row.low) })
    assertEquals(1_000L, found.bytes)
  }
}

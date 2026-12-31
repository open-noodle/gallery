package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the backup page says of how far back the backup is: when the newest photo was taken that is left and has nothing of its own
 * in its way ([BackupStatus.newestLeft]; iOS `NewestLeftTests.swift`). Photos are added oldest first.
 */
class NewestLeftTest : BackupTest() {
  private val one = Budget(uploads = 1)

  /** A minute after the one before. */
  private fun App.add(vararg names: String) = names.map { name ->
    phone.now += 60
    phone.add(name)
  }

  /** The name of that photo. */
  private suspend fun App.newest(): String? = status().newestLeft?.let { at -> phone.files.single { it.second * 1000 == at }.name }

  @Test
  fun `it goes back as photos arrive, and is gone with the last`() = app {
    add("1.jpg", "2.jpg", "3.jpg")
    setUp(me)
    index()
    assertNull("nothing is known before a complete sync", newest())
    syncs()
    assertEquals("3.jpg", newest())
    run(budget = one)
    assertEquals(listOf("3.jpg"), names())
    assertEquals("the server took it, whether a sync has said so or not", "2.jpg", newest())
    run()
    assertNull(newest())
    syncs()
    assertNull(newest())
  }

  /** A run sends what it has asked the server about before it looks at what is new: the page says no photo it has not come to. */
  @Test
  fun `a new photo is not where the backup is before the run comes to it`() = app {
    add("1.jpg", "2.jpg", "3.jpg")
    setUp(me)
    val seen = ArrayList<String?>()
    cloud.before = { request ->
      if (request.isUpload()) runBlocking {
        if (seen.isEmpty()) {
          add("new.jpg")
          index()
        }
        seen += newest()
      }
      null
    }
    backUp()
    val order = listOf("3.jpg", "2.jpg", "1.jpg", "new.jpg")
    assertEquals(order, names())
    assertEquals(order, seen)
    assertNull(newest())
    add("newer.jpg")
    index()
    assertEquals("outside a run it is the newest of all", "newer.jpg", newest())
  }

  @Test
  fun `one that is not hashed yet counts`() = app {
    add("1.jpg")
    setUp(me)
    index()
    add("unread.jpg")
    scan()
    syncs()
    assertEquals(1, totals().hashing)
    assertEquals("unread.jpg", newest())
  }

  @Test
  fun `one that failed is left out until its next try`() = app {
    add("1.jpg", "bad.jpg")
    setUp(me)
    index()
    val seen = ArrayList<String?>()
    cloud.before = { request -> if (request.isUpload()) runBlocking { seen += newest() }.let { if (seen.size == 1) Cloud.error(400, "no") else null } else null }
    run(budget = one)
    assertEquals(listOf("1.jpg"), names())
    assertEquals("the failed one does not hide the next one", listOf("bad.jpg", "1.jpg"), seen)
    assertNull("only the failed one is left", newest())
    add("3.jpg")
    index()
    assertEquals("3.jpg", newest())
    run()
    install.clock += Backoff.LONGEST
    assertEquals("to be tried now", "bad.jpg", newest())
  }

  @Test
  fun `what is in the way of one photo does not hide the next one`() = app {
    val (_, left, bad) = add("1.jpg", "left.jpg", "bad.jpg")
    setUp(me)
    index()
    syncs()
    assertEquals("bad.jpg", newest())
    engine.leaveOut(engine.items(listOf(key(bad))))
    assertEquals("left out by the user", "left.jpg", newest())
    engine.keepOnDevice(listOf(key(left)))
    assertEquals("kept off the server", "1.jpg", newest())
  }

  @Test
  fun `one the server deleted waits for the user's answer, and is left out`() = app {
    add("gone.jpg")
    setUp(me)
    backUp()
    syncs()
    cloud.delete(cloud.of(me).single())
    syncs()
    phone.now -= 3_600
    add("1.jpg")
    index()
    assertEquals(1, totals().heldForAnswer)
    assertEquals("1.jpg", newest())
  }

  @Test
  fun `one that is too large for the room there is does not hide the next one, and on a full server the newest is next`() = app {
    add("1.jpg", "2.jpg", "large.jpg", "last.jpg")
    phone.files.single { it.name == "large.jpg" }.content = "x".repeat(5_000)
    setUp(me)
    index()
    me.quota = 100
    val seen = ArrayList<String?>()
    cloud.before = { if (it.isUpload()) runBlocking { seen += newest() }; null }
    run()
    assertEquals("the server says what room there is once it has refused one", listOf("last.jpg", "large.jpg", "2.jpg", "1.jpg"), seen)
    assertEquals(GlobalReason.QuotaFull, status().reason)
    assertEquals("large.jpg", newest())
  }

  /** More than a page of them: it looks on behind them. */
  @Test
  fun `many that are taken hide nothing`() = app {
    add(*Array(60) { "$it.jpg" })
    setUp(me)
    index()
    run(budget = Budget(uploads = 50))
    assertEquals(50, names().size)
    assertEquals("9.jpg", newest())
  }

  /** Videos wait for Wi-Fi while photos go: where the photos are is said, and the next video once only videos are left. */
  @Test
  fun `a kind that may not go now is left out while the other goes, and is next after it`() = app {
    add("1.jpg", "film.mp4")
    setUp(me)
    turn(true, NetworkRules(photosOnMobileData = true))
    network(NetworkKind.Metered)
    index()
    syncs()
    assertEquals("1.jpg", newest())
    assertFalse(status().newestLeftWaits)
    turn(true)
    assertEquals(GlobalReason.NoUnmeteredNetwork, status().reason)
    assertEquals("where nothing goes, the newest of all is next", "film.mp4", newest())
    turn(true, NetworkRules(photosOnMobileData = true))
    run()
    assertEquals(listOf("1.jpg"), names())
    assertEquals("only videos are left", "film.mp4", newest())
    assertTrue(status().newestLeftWaits)
    add("3.jpg")
    index()
    assertEquals("a photo goes again", "3.jpg", newest())
    assertFalse(status().newestLeftWaits)
  }

  @Test
  fun `an upload says when its photo was taken`() = app {
    val at = add("1.jpg").single().second * 1000
    setUp(me)
    val seen = ArrayList<Long?>()
    cloud.before = { if (it.isUpload()) seen += engine.uploading.value.values.map { file -> file.createdAt }; null }
    backUp()
    assertEquals(listOf(at), seen)
  }
}

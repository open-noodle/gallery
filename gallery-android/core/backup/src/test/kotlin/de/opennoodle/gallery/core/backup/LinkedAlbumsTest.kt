package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.serialization.json.JsonArray
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Device albums into server albums (slice 32): Flutter's "Sync albums" and "Organize into albums" (`sync_linked_album.service.dart`,
 * `background_worker.service.dart`), against the server's rules, on Gallery and on stock Immich.
 */
@RunWith(Parameterized::class)
class LinkedAlbumsTest(private val gallery: Boolean) : BackupTest() {
  override val isGallery get() = gallery

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "gallery {0}")
    fun servers() = listOf(true, false)

    const val TRIPS = "Pictures/Trips/"
  }

  private suspend fun App.syncAlbums(on: Boolean = true) = engine.choose(account, BackupSettings(true, syncAlbums = on))

  /** Backup on, the camera and Trips chosen, sync albums on. */
  private suspend fun App.ready(sync: Boolean = true) {
    setUp(me, Phone.CAMERA, TRIPS)
    if (sync) syncAlbums()
  }

  private fun albums() = cloud.albumsOf(me)

  private fun albumRequests() = cloud.requests.filter { it.contains("/albums") }

  // Given/When/Then, as Flutter has it

  @Test
  fun `off by default, nothing is made and the server's albums are not asked about`() = app {
    phone.add("a.jpg", TRIPS)
    ready(sync = false)
    assertDone(1, backUp())
    assertEquals(Organized.Off, engine.organize())
    assertEquals(emptyMap<String, List<String>>(), albums())
    assertEquals(emptyList<String>(), albumRequests())
  }

  @Test
  fun `each chosen device album gets a server album of its name, with what was uploaded from it`() = app {
    phone.add("a.jpg", TRIPS)
    phone.add("b.jpg", TRIPS)
    phone.add("c.jpg")
    phone.add("private.jpg", "Pictures/Private/")
    ready()
    assertDone(3, backUp())
    assertEquals(mapOf("Trips" to listOf("a.jpg", "b.jpg"), "Camera" to listOf("c.jpg")), albums())
  }

  @Test
  fun `an album of the user's own with the name is used, and what is in it stays`() = app {
    val byHand = cloud.store(me, "by hand".toByteArray(), "by hand.jpg")
    cloud.album(me, "Trips", byHand)
    val someoneElses = cloud.user("you")
    cloud.album(someoneElses, "Camera")
    phone.add("a.jpg", TRIPS)
    phone.add("c.jpg")
    ready()
    assertDone(2, backUp())
    assertEquals(mapOf("Trips" to listOf("a.jpg", "by hand.jpg"), "Camera" to listOf("c.jpg")), albums())
    assertEquals(emptyList<String>(), cloud.listed.values.filter { it.owner == someoneElses.id && it.name != "Camera" }.map { it.name })
  }

  @Test
  fun `of several with the name the oldest is used`() = app {
    val older = cloud.album(me, "Trips")
    cloud.album(me, "Trips")
    phone.add("a.jpg", TRIPS)
    ready()
    assertDone(1, backUp())
    assertEquals(1, cloud.albums.getValue(older).size)
  }

  @Test
  fun `photos the server has from elsewhere go in too, also in the background`() = app {
    phone.add("a.jpg", TRIPS)
    cloud.store(me, "bytes of a.jpg".toByteArray(), "from the web.jpg")
    ready()
    index()
    syncs()
    assertDone(0, run(RunReason.Job))
    assertEquals(mapOf("Trips" to listOf("from the web.jpg")), albums())
  }

  @Test
  fun `organize now adds what came from elsewhere since`() = app {
    phone.add("a.jpg", TRIPS)
    ready()
    assertDone(1, backUp())
    phone.add("b.jpg", TRIPS)
    index()
    // Another app uploaded it.
    cloud.store(me, "bytes of b.jpg".toByteArray(), "b.jpg")
    assertEquals(Organized.Done(1), engine.organize())
    assertEquals(listOf("a.jpg", "b.jpg"), albums()["Trips"])
  }

  @Test
  fun `what the user took out of the album is not put back`() = app {
    phone.add("a.jpg", TRIPS)
    phone.add("b.jpg", TRIPS)
    ready()
    assertDone(2, backUp())
    val trips = cloud.listed.entries.single { it.value.name == "Trips" }.key
    synchronized(cloud) { cloud.albums.getValue(trips).removeAll { cloud.assets.getValue(it).name == "a.jpg" } }
    assertEquals(Organized.Done(0), engine.organize())
    assertEquals(listOf("b.jpg"), albums()["Trips"])
  }

  @Test
  fun `nothing is ever taken out of an album`() = app {
    phone.add("a.jpg", TRIPS)
    ready()
    assertDone(1, backUp())
    phone.delete(phone.files.single())
    index()
    engine.organize()
    choose(TRIPS, AlbumSelection.None)
    engine.organize()
    assertEquals(listOf("a.jpg"), albums()["Trips"])
    assertEquals(emptyList<Cloud.Event>(), cloud.events.filterIsInstance<Cloud.Event.Deleted>())
  }

  @Test
  fun `a deleted server album unlinks, and comes back only when the user chooses`() = app {
    phone.add("a.jpg", TRIPS)
    ready()
    assertDone(1, backUp())
    synchronized(cloud) {
      val trips = cloud.listed.entries.single { it.value.name == "Trips" }.key
      cloud.listed -= trips
      cloud.albums -= trips
    }
    phone.add("b.jpg", TRIPS)
    assertDone(1, backUp())
    assertEquals(Organized.Done(0), engine.organize())
    assertEquals(null, albums()["Trips"])
    assertEquals(Organized.Done(2), engine.organize(relink = true))
    assertEquals(listOf("a.jpg", "b.jpg"), albums()["Trips"])
  }

  @Test
  fun `a renamed device album is another album, the old server album keeps its photos, the new one gets them when chosen`() = app {
    phone.add("a.jpg", TRIPS)
    ready()
    assertDone(1, backUp())
    phone.move(phone.files.single(), "Pictures/Trips 2026/")
    index()
    engine.organize()
    assertEquals(mapOf("Trips" to listOf("a.jpg")), albums())
    choose("Pictures/Trips 2026/")
    assertEquals(Organized.Done(1), engine.organize(relink = true))
    assertEquals(mapOf("Trips" to listOf("a.jpg"), "Trips 2026" to listOf("a.jpg")), albums())
  }

  @Test
  fun `turned on later, what was uploaded before goes in`() = app {
    phone.add("a.jpg", TRIPS)
    ready(sync = false)
    assertDone(1, backUp())
    syncAlbums()
    assertEquals(Organized.Done(1), engine.organize(relink = true))
    assertEquals(listOf("a.jpg"), albums()["Trips"])
  }

  @Test
  fun `offline it says so, and the next run links and fills`() = app {
    phone.add("a.jpg", TRIPS)
    ready(sync = false)
    assertDone(1, backUp())
    syncAlbums()
    cloud.before = { if (it.url.encodedPath.contains("/albums")) mockwebserver3.MockResponse.Builder().code(503).build() else null }
    assertTrue("${engine.organize()}", engine.organize() is Organized.Failed)
    assertEquals(emptyMap<String, List<String>>(), albums())
    cloud.before = { null }
    run()
    assertEquals(listOf("a.jpg"), albums()["Trips"])
  }

  @Test
  fun `a reset of sync keeps the links`() = app {
    phone.add("a.jpg", TRIPS)
    ready()
    assertDone(1, backUp())
    sync.resync()
    syncs()
    phone.add("b.jpg", TRIPS)
    assertDone(1, backUp())
    assertEquals(mapOf("Trips" to listOf("a.jpg", "b.jpg")), albums())
  }

  @Test
  fun `in the trash or locked on the server, it is not added`() = app {
    phone.add("a.jpg", TRIPS)
    phone.add("b.jpg", TRIPS)
    cloud.change(cloud.store(me, "bytes of a.jpg".toByteArray(), "a.jpg")) { trashed = true }
    cloud.change(cloud.store(me, "bytes of b.jpg".toByteArray(), "b.jpg")) { visibility = "locked" }
    ready()
    index()
    syncs()
    run()
    engine.organize()
    assertEquals(emptyList<String>(), albums()["Trips"])
  }

  @Test
  fun `runs at once in one process make one album`() = app {
    phone.add("a.jpg", TRIPS)
    ready()
    index()
    syncs()
    coroutineScope { listOf(async { engine.organize(relink = true) }, async { engine.organize() }, async { run() }).awaitAll() }
    assertEquals(mapOf("Trips" to listOf("a.jpg")), albums())
  }

  @Test
  fun `two phones that make the album at once end with one, and both use it`() {
    val other = Install(folder.newFolder())
    // Both have asked for the list before either made one.
    val listed = CountDownLatch(2)
    cloud.before = { request ->
      if (request.method == "GET" && request.url.encodedPath == "/api/albums" && listed.count > 0) {
        listed.countDown()
        listed.await(10, TimeUnit.SECONDS)
      }
      null
    }
    runBlocking {
      App(install, cloud.address).use { first ->
        App(other, cloud.address).use { second ->
          first.phone.add("a.jpg", TRIPS)
          second.phone.add("b.jpg", TRIPS)
          for (app in listOf(first, second)) {
            app.ready()
            app.index()
            app.syncs()
          }
          coroutineScope { listOf(first, second).map { async { it.engine.organize() } }.awaitAll() }
          assertEquals(0, listed.count)
          for (app in listOf(first, second)) app.run()
          for (app in listOf(first, second)) app.engine.organize()
        }
      }
    }
    assertEquals(mapOf("Trips" to listOf("a.jpg", "b.jpg")), albums())
  }

  @Test
  fun `a refusal of the album is no failure of the upload`() = app {
    phone.add("a.jpg", TRIPS)
    ready()
    cloud.before = { if (it.method == "PUT" && it.url.encodedPath.contains("/albums/")) Cloud.error(500, "no") else null }
    assertDone(1, backUp())
    assertEquals(listOf("a.jpg"), names())
    cloud.before = { null }
    install.clock += Backoff.LONGEST
    run()
    assertEquals(listOf("a.jpg"), albums()["Trips"])
  }

  @Test
  fun `an upload is in its album at once, before the run ends`() = app {
    phone.add("a.jpg", TRIPS)
    phone.now += 1
    phone.add("b.jpg", TRIPS)
    ready()
    var seen: List<String>? = null
    onStep = { if (it == "upload: before" && names().size == 1) seen = albums()["Trips"] }
    assertDone(2, backUp())
    assertEquals(listOf("b.jpg"), seen)
  }

  @Test
  fun `a photo of a device album that is no longer chosen does not go into its album, also when asked for`() = app {
    phone.add("a.jpg", TRIPS)
    ready()
    assertDone(1, backUp())
    choose(TRIPS, AlbumSelection.None)
    phone.add("b.jpg", TRIPS)
    index()
    engine.request(listOf(key(phone.files.single { it.name == "b.jpg" })))
    run()
    engine.organize()
    assertEquals(listOf("a.jpg", "b.jpg"), names().sorted())
    assertEquals(listOf("a.jpg"), albums()["Trips"])
  }

  @Test
  fun `a photo the server would not add is asked about again`() = app {
    phone.add("a.jpg", TRIPS)
    ready(sync = false)
    assertDone(1, backUp())
    syncAlbums()
    val asset = cloud.of(me).single().id
    var refusals = 1
    cloud.before = {
      if (it.method == "PUT" && it.url.encodedPath.contains("/albums/") && refusals-- > 0) {
        SyncServerModel.json(JsonArray(listOf(SyncServerModel.data("id" to asset, "success" to false, "error" to "no_permission"))))
      } else {
        null
      }
    }
    assertEquals(Organized.Done(0), engine.organize(relink = true))
    assertEquals(Organized.Done(1), engine.organize())
    assertEquals(listOf("a.jpg"), albums()["Trips"])
  }

  @Test
  fun `an album deleted while it is being filled is unlinked at once`() = app {
    phone.add("a.jpg", TRIPS)
    ready(sync = false)
    assertDone(1, backUp())
    syncAlbums()
    cloud.before = { request ->
      if (request.method == "PUT" && request.url.encodedPath.contains("/albums/")) {
        synchronized(cloud) {
          val id = request.url.encodedPath.split('/')[3]
          cloud.listed -= id
          cloud.albums -= id
        }
      }
      null
    }
    assertEquals(Organized.Done(0), engine.organize(relink = true))
    assertEquals(listOf<RemoteId?>(null), journal.links(account).map { it.remote })
  }
}

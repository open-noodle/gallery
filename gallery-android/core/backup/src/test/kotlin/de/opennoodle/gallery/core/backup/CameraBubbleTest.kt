package de.opennoodle.gallery.core.backup

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch

/** The one camera app of the tests' phone. */
internal const val CAMERA_APP = "com.google.android.GoogleCamera"

/**
 * The camera bubble (Flutter's `camera_bubble.service.dart`): what is taken while albums or spaces are chosen goes there as well as
 * into the backup, by when it was taken, also when it is uploaded long after the choice changed.
 */
class CameraBubbleTest : BackupTest() {
  private fun remote(name: String) = RemoteId.parse(SyncServerModel.id(name))!!
  private val album = CollectionTarget.Album(remote("album"))
  private val space = CollectionTarget.Space(remote("space"))
  private val spaceAlbum = CollectionTarget.SpaceAlbum(remote("space"), remote("space album"))

  /** [second] after the start of the clock: windows that ended a month before now are pruned. */
  private fun App.take(name: String, second: Long) {
    phone.now = install.clock / 1000 + second
    phone.add(name)
  }

  private fun App.at(millis: Long) = install.clock + millis

  private fun App.namesIn(ids: List<String>): List<String> {
    val names = cloud.of(me).associate { it.id to it.name }
    return ids.map { names[it] ?: "?" }.sorted()
  }

  @Test
  fun `what is taken while something is chosen goes there, and nothing else does`() = app {
    cloud.albums[SyncServerModel.id("album")] = mutableListOf()
    cloud.albums[SyncServerModel.id("space album")] = mutableListOf()
    cloud.spaces[SyncServerModel.id("space")] = mutableListOf()
    setUp(me)
    take("before.jpg", 1_000)
    journal.aimCamera(account, listOf(album, space), at(1_500_000))
    take("both.jpg", 2_000)
    journal.aimCamera(account, listOf(spaceAlbum), at(2_500_000))
    take("space album.jpg", 3_000)
    journal.aimCamera(account, emptyList(), at(3_500_000))
    take("after.jpg", 4_000)
    // All of it is uploaded only now, when nothing is chosen any more.
    assertDone(4, backUp())
    assertEquals(listOf("both.jpg"), namesIn(cloud.albums.getValue(SyncServerModel.id("album"))))
    assertEquals(listOf("both.jpg"), namesIn(cloud.spaces.getValue(SyncServerModel.id("space"))))
    assertEquals(listOf("space album.jpg"), namesIn(cloud.albums.getValue(SyncServerModel.id("space album"))))
    assertEquals(emptyList<PendingFollowup>(), journal.followups(account))
  }

  @Test
  fun `what is uploaded by hand goes only where the user said, and the backup's own goes on to what is chosen`() = app {
    cloud.albums[SyncServerModel.id("album")] = mutableListOf()
    cloud.spaces[SyncServerModel.id("space")] = mutableListOf()
    setUp(me)
    journal.aimCamera(account, listOf(space), at(500_000))
    take("by hand.jpg", 1_000)
    take("by itself.jpg", 2_000)
    index()
    engine.request(listOf(key(phone.files.single { it.name == "by hand.jpg" })), listOf(Destination.Album(album.album)))
    assertDone(2, backUp())
    assertEquals(listOf("by hand.jpg"), namesIn(cloud.albums.getValue(SyncServerModel.id("album"))))
    assertEquals(listOf("by itself.jpg"), namesIn(cloud.spaces.getValue(SyncServerModel.id("space"))))
  }

  /** All of it while the album is chosen. Without an owner the folder tells, as the emulator's camera saves to Pictures. */
  @Test
  fun `only what a camera app took goes to what is chosen, and all of it is backed up`() = app {
    cloud.albums[SyncServerModel.id("album")] = mutableListOf()
    setUp(me, Phone.CAMERA, "Pictures/", "Pictures/WhatsApp/")
    journal.aimCamera(account, listOf(album), at(500_000))
    phone.now = install.clock / 1000 + 1_000
    fun save(name: String, folder: String, owner: String?) = phone.add(name, folder).also { it.owner = owner }
    save("camera.jpg", Phone.CAMERA, CAMERA_APP)
    save("camera elsewhere.jpg", "Pictures/", CAMERA_APP)
    save("camera folder, nobody known.jpg", Phone.CAMERA, null)
    save("messenger.jpg", "Pictures/WhatsApp/", "com.whatsapp")
    save("messenger in the camera folder.jpg", Phone.CAMERA, "com.whatsapp")
    save("elsewhere, nobody known.jpg", "Pictures/WhatsApp/", null)
    assertDone(6, backUp())
    assertEquals(listOf("camera elsewhere.jpg", "camera folder, nobody known.jpg", "camera.jpg"), namesIn(cloud.albums.getValue(SyncServerModel.id("album"))))
  }

  /** The next process hears of it from a sync, not from an answer, and goes by what is written down. */
  @Test
  fun `one by hand whose answer was lost goes only where the user said as well`() {
    cloud.albums[SyncServerModel.id("album")] = mutableListOf()
    cloud.spaces[SyncServerModel.id("space")] = mutableListOf()
    val goOn = CountDownLatch(1)
    app {
      setUp(me)
      journal.aimCamera(account, listOf(space), at(500_000))
      take("by hand.jpg", 1_000)
      index()
      syncs()
      engine.request(listOf(key(phone.files.single())), listOf(Destination.Album(album.album)))
      val there = CountDownLatch(1)
      cloud.after = { request, answer ->
        if (request.isUpload()) {
          there.countDown()
          goOn.awaitLong()
        }
        answer
      }
      val running = scope.async { run() }
      assertTrue(there.awaitLong())
      die("upload on its way")
      cloud.after = { _, answer -> answer }
      goOn.countDown()
      runCatching { running.await() }
    }
    app {
      index()
      syncs()
      assertEquals(Stop.Done, run().stop)
      assertEquals(emptyList<ManualRequest>(), journal.manual(account))
      assertEquals(emptyList<PendingFollowup>(), journal.followups(account))
    }
    assertEquals(listOf("by hand.jpg"), names())
    assertEquals(cloud.of(me).map { it.id }, cloud.albums.getValue(SyncServerModel.id("album")))
    assertEquals(emptyList<String>(), cloud.spaces.getValue(SyncServerModel.id("space")))
  }
}

class CameraWindowsTest {
  @get:Rule val folder = TemporaryFolder()
  private val me = AccountKey(RemoteId(1, 1), "here")
  private val you = AccountKey(RemoteId(2, 2), "here")
  private val album = CollectionTarget.Album(RemoteId(3, 3))
  private val space = CollectionTarget.Space(RemoteId(4, 4))
  private val spaceAlbum = CollectionTarget.SpaceAlbum(RemoteId(4, 4), RemoteId(5, 5))

  private fun journal(block: suspend Journal.() -> Unit) = runBlocking {
    val journal = Journal.open(BundledSQLiteDriver(), File(folder.root, "backup.sqlite").path)
    try {
      journal.block()
    } finally {
      journal.close()
    }
  }

  @Test
  fun `a choice holds from when it was made until the next one`() = journal {
    aimCamera(me, listOf(album), 100)
    aimCamera(me, listOf(space, spaceAlbum, space), 200)
    assertEquals(listOf(space, spaceAlbum), cameraTargetsNow(me))
    assertEquals(listOf(space, spaceAlbum), cameraTargets(me).first())
    assertEquals(emptyList<Destination>(), cameraDestinations(me, 99))
    assertEquals(listOf(Destination.Album(album.album)), cameraDestinations(me, 100))
    assertEquals(listOf(Destination.Album(album.album)), cameraDestinations(me, 199))
    assertEquals("a space album is an album", listOf(Destination.Space(space.space), Destination.Album(spaceAlbum.album)), cameraDestinations(me, 200))
    assertEquals(listOf(Destination.Space(space.space), Destination.Album(spaceAlbum.album)), cameraDestinations(me, 10_000))
  }

  @Test
  fun `choosing nothing ends it, and what was taken before still goes where it was to go`() = journal {
    aimCamera(me, listOf(album), 100)
    aimCamera(me, emptyList(), 200)
    assertEquals(emptyList<CollectionTarget>(), cameraTargetsNow(me))
    assertEquals(listOf(Destination.Album(album.album)), cameraDestinations(me, 150))
    assertEquals(emptyList<Destination>(), cameraDestinations(me, 200))
    assertEquals(listOf(CameraWindow(100, 200, listOf(album))), cameraWindows(me))
  }

  @Test
  fun `the same choice again changes nothing, nor does nothing after nothing`() = journal {
    aimCamera(me, emptyList(), 50)
    aimCamera(me, listOf(album), 100)
    aimCamera(me, listOf(album), 200)
    assertEquals(listOf(CameraWindow(100, null, listOf(album))), cameraWindows(me))
  }

  @Test
  fun `a clock set back does not end a window before it began`() = journal {
    aimCamera(me, listOf(album), 100)
    aimCamera(me, listOf(space), 50)
    assertEquals(listOf(CameraWindow(100, 100, listOf(album)), CameraWindow(50, null, listOf(space))), cameraWindows(me))
  }

  @Test
  fun `each account has its own`() = journal {
    aimCamera(me, listOf(album), 100)
    assertEquals(emptyList<CollectionTarget>(), cameraTargetsNow(you))
    assertEquals(emptyList<Destination>(), cameraDestinations(you, 150))
  }

  @Test
  fun `the end of the bubble ends what is chosen for all but the account that has it`() = journal {
    aimCamera(me, listOf(album), 100)
    aimCamera(you, listOf(space), 100)
    endCamera(keep = me, 200)
    assertEquals(listOf(CameraWindow(100, null, listOf(album))), cameraWindows(me))
    assertEquals(listOf(CameraWindow(100, 200, listOf(space))), cameraWindows(you))
    endCamera(keep = null, 300)
    assertEquals("what was taken before still goes there", listOf(Destination.Album(album.album)), cameraDestinations(me, 299))
    assertEquals(emptyList<Destination>(), cameraDestinations(me, 300))
    assertEquals("not ended again", listOf(CameraWindow(100, 200, listOf(space))), cameraWindows(you))
  }

  @Test
  fun `an end before the choice leaves nothing of it, and one with nothing to end writes nothing`() = journal {
    aimCamera(me, listOf(album), 100)
    endCamera(keep = null, 0)
    assertEquals(emptyList<Destination>(), cameraDestinations(me, 100))
    val before = version
    endCamera(keep = null, 300)
    endCamera(keep = me, 300)
    assertEquals(before, version)
  }

  @Test
  fun `windows that ended long ago are pruned, the open one never`() = journal {
    aimCamera(me, listOf(album), 100)
    aimCamera(me, listOf(space), 200)
    prune(me, 1_000)
    assertEquals(listOf(CameraWindow(200, null, listOf(space))), cameraWindows(me))
  }
}

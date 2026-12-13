package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Device-only photos that are added to an album or a space (`remote_album_service.dart`, `pending_album_uploads.provider.dart`). */
class UploadsIntoCollectionsTest : BackupTest() {
  private fun App.keyOf(name: String) = key(phone.files.single { it.name == name })
  private fun remote(name: String) = RemoteId.parse(SyncServerModel.id(name))!!
  private val App.uploads get() = UploadsIntoCollections(engine, facts, sessions)
  private val album = CollectionTarget.Album(remote("album"))
  private val space = CollectionTarget.Space(remote("space"))
  private val spaceAlbum = CollectionTarget.SpaceAlbum(remote("space"), remote("album"))

  private suspend fun App.pending(into: CollectionTarget) = uploads.pending(into).first().map { it.name }

  @Test
  fun `they are uploaded, and then where they were to go`() = app {
    for (name in listOf("a.jpg", "b.jpg", "c.jpg")) phone.add(name, "Pictures/Private/")
    cloud.albums[SyncServerModel.id("album")] = mutableListOf()
    cloud.spaces[SyncServerModel.id("space")] = mutableListOf()
    signIn(me)
    index()
    syncs()
    assertEquals(setOf(keyOf("a.jpg")), uploads.request(listOf(keyOf("a.jpg")), album))
    assertEquals(setOf(keyOf("b.jpg")), uploads.request(listOf(keyOf("b.jpg")), space))
    assertEquals(setOf(keyOf("c.jpg")), uploads.request(listOf(keyOf("c.jpg")), spaceAlbum))
    assertEquals(listOf("a.jpg", "c.jpg"), pending(album))
    assertEquals(listOf("b.jpg"), pending(space))
    assertEquals(listOf("a.jpg", "c.jpg"), pending(spaceAlbum))
    assertEquals(3, run().uploaded)
    for (into in listOf(album, space, spaceAlbum)) assertEquals(emptyList<String>(), pending(into))
    val assets = cloud.of(me).associate { it.name to it.id }
    assertEquals(listOf("a.jpg", "c.jpg").map(assets::get).toSet(), cloud.albums.getValue(SyncServerModel.id("album")).toSet())
    assertEquals(listOf(assets["b.jpg"]), cloud.spaces.getValue(SyncServerModel.id("space")))
  }

  @Test
  fun `a file that is gone is not taken`() = app {
    phone.add("a.jpg", "Pictures/Private/")
    signIn(me)
    index()
    val gone = DeviceKey("external_primary", "v1", 999_999)
    assertEquals(setOf(keyOf("a.jpg")), uploads.request(listOf(keyOf("a.jpg"), gone), album))
    assertEquals(emptySet<DeviceKey>(), uploads.request(listOf(gone), album))
    assertEquals(listOf("a.jpg"), pending(album))
  }

  @Test
  fun `how far each is, and what failed can be tried again or forgotten`() = app {
    phone.add("a.jpg", "Pictures/Private/")
    phone.add("bad.jpg", "Pictures/Private/")
    signIn(me)
    index()
    syncs()
    uploads.request(listOf(keyOf("a.jpg"), keyOf("bad.jpg")), album)
    // By its name: "bad" is hexadecimal, and the boundaries and the device id of a form are random hexadecimal too.
    onUploads { if (Cloud.Form.parse(it).fileName == "bad.jpg") Cloud.error(400, "no") else null }
    cloud.albums[SyncServerModel.id("album")] = mutableListOf()
    run()
    val failed = uploads.pending(album).first().single()
    assertEquals("bad.jpg" to AppError.Validation("no"), failed.name to failed.error)
    assertEquals(0.0, failed.fraction, 0.0)
    uploads.retry(album)
    assertNull("waiting again", uploads.pending(album).first().single().error)
    run()
    uploads.dismissFailed(album)
    assertEquals(emptyList<String>(), pending(album))
    assertEquals("the other one is not touched", 1, cloud.of(me).size)
  }

  @Test
  fun `nobody signed in uploads nothing, and another account sees none of it`() = app {
    phone.add("a.jpg", "Pictures/Private/")
    signIn(me)
    index()
    sessions.signOut()
    assertEquals(emptySet<DeviceKey>(), uploads.request(listOf(keyOf("a.jpg")), album))
    assertEquals(emptyList<String>(), pending(album))
    signIn(me)
    uploads.request(listOf(keyOf("a.jpg")), album)
    assertEquals(listOf("a.jpg"), pending(album))
    sessions.signOut()
    until("nothing of it") { pending(album).isEmpty() }
  }
}

package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal val remoteId = RemoteId.parse("11111111-1111-4111-8111-111111111111")!!
internal val deviceKey = DeviceKey("external_primary", "v1", 7)

internal fun photo(
  remote: RemoteId? = remoteId,
  device: DeviceKey? = null,
  version: Long = 1,
  row: Long = 1,
  edited: Boolean = false,
  locked: Boolean = false,
  video: Boolean = false,
  hash: String? = "1QcSHQRnh493V4dIh4eXh1h4kJUI",
) = ImageSubject.Photo(AssetRef(RowKey(0, row), remote, device), version, hash, video, edited, isLocked = locked, deviceVersion = device?.let { 5L })

internal fun cell(subject: ImageSubject = photo(), side: Int = 100) = ImageRequest(subject, ImagePurpose.Cell, side)

class ImageRequestTest {
  private fun kinds(request: ImageRequest, preferRemote: Boolean = false) = locations(request, preferRemote).map {
    when (it) {
      is ImageLocation.Device -> "device"
      is ImageLocation.Server -> it.size.name
    }
  }

  private fun server(request: ImageRequest) = locations(request, true).filterIsInstance<ImageLocation.Server>().first()

  @Test
  fun `the phone's copy comes first`() {
    assertEquals(listOf("device"), kinds(cell(photo(remote = null, device = deviceKey))))
    assertEquals(listOf("Thumbnail"), kinds(cell()))
    assertEquals(listOf("device", "Thumbnail"), kinds(cell(photo(device = deviceKey))))
  }

  @Test
  fun `remote first when the user prefers it, with the copy for when there is no server`() {
    assertEquals(listOf("Thumbnail", "device"), kinds(cell(photo(device = deviceKey)), preferRemote = true))
    assertEquals("what is only here is still here", listOf("device"), kinds(cell(photo(remote = null, device = deviceKey)), preferRemote = true))
  }

  @Test
  fun `an edited photo is the server's, its copy on the phone is another picture`() {
    assertEquals(listOf("Thumbnail"), kinds(cell(photo(device = deviceKey, edited = true))))
  }

  @Test
  fun `the size follows what is drawn`() {
    assertEquals(listOf("Thumbnail"), kinds(cell(side = 375)))
    assertEquals(listOf("Preview"), kinds(cell(side = 376)))
    assertEquals("a whole picture as large as a cell", listOf("Thumbnail"), kinds(ImageRequest(photo(), ImagePurpose.Whole, 375)))
    assertEquals(listOf("Preview"), kinds(ImageRequest(photo(), ImagePurpose.Whole, 376)))
    assertEquals(listOf("Preview"), kinds(ImageRequest(photo(), ImagePurpose.Preview, 100)))
    assertEquals(listOf("Original"), kinds(ImageRequest(photo(), ImagePurpose.Original, 100)))
    assertEquals("no picture is the original of a video", listOf("Preview"), kinds(ImageRequest(photo(video = true), ImagePurpose.Original, 100)))
  }

  @Test
  fun `the requests are those of the app before`() {
    val thumbnail = server(cell())
    assertEquals(listOf("assets", "$remoteId", "thumbnail"), thumbnail.path)
    assertEquals(listOf("size" to "thumbnail", "edited" to "true", "c" to "1QcSHQRnh493V4dIh4eXh1h4kJUI"), thumbnail.query)
    assertEquals(listOf("size" to "preview", "edited" to "true"), server(ImageRequest(photo(hash = null), ImagePurpose.Preview, 1)).query)
    val original = server(ImageRequest(photo(), ImagePurpose.Original, 1))
    assertEquals(listOf("assets", "$remoteId", "original"), original.path)
    assertEquals(listOf("edited" to "true"), original.query)
  }

  @Test
  fun `a space's person is asked for where its members are, anyone else where they are owned`() {
    val person = RemoteId(1, 2)
    val space = RemoteId(3, 4)
    val own = server(cell(ImageSubject.Face(person, updatedAt = 9)))
    assertEquals(listOf("people", "$person", "thumbnail") to listOf("c" to "9"), own.path to own.query)
    val inSpace = server(cell(ImageSubject.Face(person, space)))
    assertEquals(listOf("shared-spaces", "$space", "people", "$person", "thumbnail") to emptyList<Any>(), inSpace.path to inSpace.query)
    assertNotEquals("one id in two places is two pictures", own.cacheKey, inSpace.cacheKey)
    assertNotEquals(own.cacheKey, server(cell(ImageSubject.Face(person, updatedAt = 10))).cacheKey)
    for (text in listOf("person:$person", "space-person:$person", "$person")) assertEquals(text, ImageSubject.Face(person, space), faceOf(text, space))
    assertNull(faceOf("people:$person", null))
    assertNull(faceOf("person:", null))
  }

  @Test
  fun `a depth map is asked for by its photo and kept by when it was made, a server's that does not say by the photo`() {
    val made = server(ImageRequest(ImageSubject.Depth(remoteId, "2026-11-17T10:00:00.000Z", "hash"), ImagePurpose.Preview, 600))
    assertEquals(listOf("assets", "$remoteId", "depth") to listOf("c" to "hash", "v" to "2026-11-17T10:00:00.000Z"), made.path to made.query)
    val again = server(ImageRequest(ImageSubject.Depth(remoteId, "2026-11-18T10:00:00.000Z", "hash"), ImagePurpose.Preview, 600))
    assertNotEquals("a map made again is not the one kept", made.cacheKey, again.cacheKey)
    val unsaid = server(ImageRequest(ImageSubject.Depth(remoteId, null, null), ImagePurpose.Preview, 600))
    assertEquals(emptyList<Any>(), unsaid.query)
    assertTrue("kept for offline", unsaid.cacheKey != null && unsaid.size == ServerSize.Preview)
    assertNotEquals("not the photo's own preview", server(ImageRequest(photo(), ImagePurpose.Preview, 600)).cacheKey, unsaid.cacheKey)
  }

  @Test
  fun `a moment's picture is cut at the time the server listed it, and kept like a thumbnail`() {
    val face = RemoteId(5, 6)
    val moment = server(cell(ImageSubject.Moment(face, 31.5)))
    assertEquals(listOf("faces", "$face", "sightings", "thumbnail") to listOf("time" to "31.5"), moment.path to moment.query)
    assertEquals(ServerSize.Thumbnail, moment.size)
    assertNotEquals(moment.cacheKey, server(cell(ImageSubject.Moment(face, 2.0))).cacheKey)
    assertEquals("a whole second is written as the server listed it", listOf("time" to "2.0"), server(cell(ImageSubject.Moment(face, 2.0))).query)
  }

  @Test
  fun `what is kept is kept by content, and a locked photo and an original are not`() {
    val key = { subject: ImageSubject, purpose: ImagePurpose -> server(ImageRequest(subject, purpose, 100)).cacheKey }
    val one = key(photo(), ImagePurpose.Cell)
    assertEquals("not by where it stands in this app", one, key(photo(row = 2, version = 9), ImagePurpose.Cell))
    assertNotEquals(one, key(photo(hash = "AAAAAAAA"), ImagePurpose.Cell))
    assertNotEquals(one, key(photo(edited = true), ImagePurpose.Cell))
    assertNotEquals(one, key(photo(), ImagePurpose.Preview))
    assertNotEquals(one, key(photo(remote = RemoteId(1, 1)), ImagePurpose.Cell))
    assertNull(key(photo(), ImagePurpose.Original))
    for (purpose in ImagePurpose.entries) assertNull("$purpose", key(photo(locked = true), purpose))
  }

  @Test
  fun `a photo is asked for anew when it comes from elsewhere`() {
    assertEquals(photo(), photo())
    assertNotEquals(photo(remote = null, device = deviceKey), photo(device = deviceKey))
    assertNotEquals(photo(), photo(version = 2))
    assertFalse(photo() == photo(locked = true))
    assertTrue(photo().key == photo(device = deviceKey).key)
  }

  @Test
  fun `a subject is made of what a timeline knows`() {
    val details = AssetDetails(
      AssetRef(RowKey(0, 4), remoteId, deviceKey), RemoteId(1, 1), AssetKind.Video, "a.MP4", 0, null, 4, 3, 1_000, false, true, null, false, false,
      AssetVisibility.Locked, null, null, null, null, byteArrayOf(1, 2, 3), 55, 0,
    )
    val photo = ImageSubject.Photo.of(details)
    assertEquals(details.contentVersion, photo.version)
    assertEquals("AQID", photo.thumbHash)
    assertTrue(photo.isVideo && photo.isEdited && photo.isLocked)
    assertEquals(55L, photo.deviceVersion)
    assertFalse(photo.isRaw)
    assertTrue(setOf("dng", "cr3", "raf").all { it in RAW_EXTENSIONS })
  }
}

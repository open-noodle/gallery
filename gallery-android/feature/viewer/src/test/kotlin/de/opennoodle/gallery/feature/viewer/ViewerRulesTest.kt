package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.RowSuccessors
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `asset_viewer.page.dart`, `asset_page.widget.dart`, `asset_page_controls_test.dart`, `asset_viewer_provider_test.dart`. */
class ViewerRulesTest {
  private fun list(vararg rows: Long, successors: RowSuccessors = RowSuccessors.None) = IndexSnapshot(
    1, rows.size, null, rows, IntArray(rows.size), IntArray(rows.size), IntArray(rows.size), if (rows.isEmpty()) IntArray(0) else intArrayOf(0),
    successors = successors,
  )

  private fun row(low: Long) = RowKey(0, low)

  @Test
  fun `the open photo is followed to where it is now`() {
    assertEquals(Follow.At(2, row(5), isSame = true), follow(list(9, 8, 5, 4), row(5), was = 0))
  }

  @Test
  fun `a device file that became the server's photo is followed as that photo`() {
    val merged = list(9, 7, successors = RowSuccessors(longArrayOf(5), longArrayOf(7)))
    assertEquals(Follow.At(1, row(7), isSame = true), follow(merged, row(5), was = 0))
  }

  @Test
  fun `when the photo is gone the one in its place is shown, or the last`() {
    assertEquals(Follow.At(1, row(4), isSame = false), follow(list(9, 4, 3), row(5), was = 1))
    assertEquals(Follow.At(1, row(4), isSame = false), follow(list(9, 4), row(5), was = 3))
  }

  @Test
  fun `when another photo of a stack goes on top, the one that is shown is followed`() {
    // Given 7 shown from the stack of 5, when the list has 7 in the place of 5, then it is the same photo.
    assertEquals(Follow.At(2, row(7), isSame = true), follow(list(9, 4, 7), row(5), was = 1, shown = row(7)))
    // When both have a row, or neither, then what is shown does not matter.
    assertEquals(Follow.At(1, row(5), isSame = true), follow(list(7, 5), row(5), was = 0, shown = row(7)))
    assertEquals(Follow.At(1, row(4), isSame = false), follow(list(9, 4), row(5), was = 1, shown = row(7)))
  }

  @Test
  fun `an empty list closes the viewer`() {
    assertEquals(Follow.Close, follow(list(), row(5), was = 0))
  }

  @Test
  fun `controls show, except that a video opens without them`() {
    assertTrue(Chrome(isVideo = false).shown)
    assertFalse(Chrome(isVideo = true).shown)
  }

  @Test
  fun `zoom hides the controls, and coming back brings them only if they were there`() {
    val shown = Chrome(isVideo = false)
    shown.zoomed(true)
    assertFalse(shown.shown)
    shown.zoomed(false)
    assertTrue(shown.shown)

    val hidden = Chrome(isVideo = false).apply { toggle() }
    hidden.zoomed(true)
    hidden.zoomed(false)
    assertFalse(hidden.shown)
  }

  @Test
  fun `a tap toggles the controls, or with tap to navigate its outer quarters step`() {
    assertEquals(TapIs.Toggle, tapIs(10f, 400f, navigate = false, rtl = false))
    assertEquals(TapIs.Previous, tapIs(99f, 400f, navigate = true, rtl = false))
    assertEquals(TapIs.Toggle, tapIs(101f, 400f, navigate = true, rtl = false))
    assertEquals(TapIs.Toggle, tapIs(299f, 400f, navigate = true, rtl = false))
    assertEquals(TapIs.Next, tapIs(301f, 400f, navigate = true, rtl = false))
    // Right to left, the next photo lies to the left.
    assertEquals(TapIs.Next, tapIs(99f, 400f, navigate = true, rtl = true))
    assertEquals(TapIs.Previous, tapIs(301f, 400f, navigate = true, rtl = true))
  }

  @Test
  fun `a drag down closes past its distance or speed, and never when flung up`() {
    val dp = 2f
    assertFalse(dismisses(70 * dp, 0f, dp))
    assertTrue(dismisses(73 * dp, 0f, dp))
    assertTrue(dismisses(10 * dp, 950 * dp, dp))
    assertFalse(dismisses(10 * dp, 850 * dp, dp))
    assertFalse(dismisses(200 * dp, -400 * dp, dp))
  }

  @Test
  fun `the cell picture first, then the preview, and the original only when it adds pixels or is asked for`() {
    assertEquals(listOf(ImagePurpose.Whole, ImagePurpose.Preview), pictures(isVideo = false, drawnSide = 1080f, loadOriginal = false))
    assertEquals(listOf(ImagePurpose.Whole, ImagePurpose.Preview, ImagePurpose.Original), pictures(isVideo = false, drawnSide = 2400f, loadOriginal = false))
    assertEquals(listOf(ImagePurpose.Whole, ImagePurpose.Preview, ImagePurpose.Original), pictures(isVideo = false, drawnSide = 500f, loadOriginal = true))
    assertEquals(listOf(ImagePurpose.Whole, ImagePurpose.Preview), pictures(isVideo = true, drawnSide = 4000f, loadOriginal = true))
  }

  @Test
  fun `the window is HDR for a photo at rest that is, waits between photos, and is as before for everything else`() {
    fun light(picture: SettledPicture?, on: Boolean = true, landed: Boolean = true, closing: Boolean = false, show: Boolean = false) =
      windowLight(on, landed, closing, show, picture)
    val hdr = SettledPicture(row(1), isKnown = true, hasGainmap = true)
    val sdr = SettledPicture(row(1), isKnown = true, hasGainmap = false)
    assertEquals(WindowLight.Full, light(hdr))
    assertEquals("the small picture may have none", WindowLight.Full, light(hdr.copy(isKnown = false)))
    assertEquals(WindowLight.Standard, light(sdr))
    assertEquals("its preview is on its way", WindowLight.AsItIs, light(sdr.copy(isKnown = false)))
    assertEquals("between two photos", WindowLight.AsItIs, light(null))
    assertEquals(WindowLight.Standard, light(hdr, on = false))
    assertEquals("it flies in: as it was before, also when the phone was turned", WindowLight.AsItIs, light(hdr, landed = false))
    assertEquals("it flies in with a small picture", WindowLight.AsItIs, light(sdr, landed = false))
    assertEquals(WindowLight.Standard, light(hdr, closing = true))
    assertEquals(WindowLight.Standard, light(hdr, show = true))
    assertEquals("closing between two photos", WindowLight.Standard, light(null, closing = true))
  }

  @Test
  fun `where the viewer is opened from decides its menu`() {
    assertEquals(ViewerOrigin.Main, originOf(TimelineScope.Main(LibraryView.Both)))
    assertEquals(ViewerOrigin.Trash, originOf(TimelineScope.Trash))
    assertEquals(ViewerOrigin.Archive, originOf(TimelineScope.Archive))
    assertEquals(ViewerOrigin.Favorites, originOf(TimelineScope.Favorites))
    assertEquals(ViewerOrigin.DeviceAlbum, originOf(TimelineScope.DeviceAlbum("external_primary", "1")))
    assertEquals(ViewerOrigin.Other, originOf(TimelineScope.Album(RemoteId(1, 2))))
    assertEquals("the locked folder's own, and only there", ViewerOrigin.Locked, originOf(TimelineScope.Locked))
  }

  @Test
  fun `a locked photo is shown nowhere but in the locked folder`() {
    assertFalse(mayShow(AssetVisibility.Locked, ViewerOrigin.Main))
    assertFalse(mayShow(AssetVisibility.Locked, ViewerOrigin.DeepLink))
    assertTrue(mayShow(AssetVisibility.Locked, ViewerOrigin.Locked))
    assertTrue(mayShow(AssetVisibility.Archive, ViewerOrigin.Main))
    assertTrue(mayShow(null, ViewerOrigin.Main))
  }

  @Test
  fun `the scope comes back after the process ended`() {
    val saved = OpenPhoto(TimelineScope.Album(RemoteId(1, 2)), row(7), ViewerOrigin.Other)
    assertEquals(saved, OpenPhoto.restore(saved.save()))
    assertNull(OpenPhoto.restore("not json"))
  }

  @Test
  fun `a photo on the phone turned by its orientation keeps the upright size it was stored with`() {
    // The phone's list is read upright already (width and height swapped for 90 and 270): turning it again would lay it down.
    val upright = photo(1, device = true, remote = false, width = 3000, height = 4000, orientation = 90)
    assertEquals(3000, upright.shownWidth())
    assertEquals(4000, upright.shownHeight())
  }
}


/** `data_saver_video_test.dart`, `data_saver_video_viewer_test.dart`. */
class DataSaverTest {
  @Test
  fun `the smaller copy plays off unmetered networks, where the server has it and the switch is on`() {
    assertEquals(VideoPath.DataSaver, videoPath(offered = true, on = true, original = false) { false })
    assertEquals(VideoPath.Playback, videoPath(offered = true, on = true, original = false) { true })
    assertEquals(VideoPath.Playback, videoPath(offered = true, on = false, original = false) { false })
    assertEquals("the network unreadable", VideoPath.Playback, videoPath(offered = true, on = true, original = false) { error("no") })
    assertEquals(VideoPath.Original, videoPath(offered = true, on = false, original = true) { true })
  }

  @Test
  fun `a server without the copy never has the network read`() {
    var read = false
    assertEquals(VideoPath.Playback, videoPath(offered = false, on = true, original = false) { read = true; false })
    assertFalse(read)
  }

  @Test
  fun `the switch is on until it is turned off`() {
    assertTrue(de.opennoodle.gallery.core.api.ViewerSettings().dataSaver)
  }

  @Test
  fun `each path is the server's`() {
    val id = RemoteId(1, 2)
    assertEquals(listOf("assets", "$id", "video", "data-saver"), VideoPath.DataSaver.of(id))
    assertEquals(listOf("assets", "$id", "video", "playback"), VideoPath.Playback.of(id))
    assertEquals(listOf("assets", "$id", "original"), VideoPath.Original.of(id))
  }

}

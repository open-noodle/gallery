package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.SpaceRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** On which photos each action acts, and in which direction: `mobile/test/unit/presentation/actions`, as far as it is no widget. */
class EligibilityTest {
  private val photos: Surface = Surface.Photos()

  private fun of(action: AssetAction, vararg selection: AssetFacts, on: Surface = photos, context: ActionContext = flutter()) =
    eligibility(action, selection.toList(), on, context)

  /** "Favorite a b", "hidden" or "offline Favorite". */
  private fun Eligibility.text(vararg of: AssetFacts) = when (this) {
    Eligibility.Hidden -> "hidden"
    is Eligibility.Disabled -> "$reason $verb"
    is Eligibility.Enabled -> "$verb " + targets.joinToString(" ") { target -> "${of.indexOf(target)}" }
  }

  private fun says(expected: String, action: AssetAction, vararg selection: AssetFacts, on: Surface = photos, context: ActionContext = flutter()) =
    assertEquals(expected, of(action, *selection, on = on, context = context).text(*selection))

  private val mine = photo("mine")
  private val another = photo("another")
  private val theirs = photo("theirs", owner = "peer")
  private val merged = photo("merged", onDevice = true)
  private val local = photo("local", onServer = false)
  private val archived = photo("archived", visibility = AssetVisibility.Archive)
  private val locked = photo("locked", visibility = AssetVisibility.Locked)
  private val trashed = photo("trashed", trashed = true)
  private val liked = photo("liked", favorite = true)
  private val stacked = photo("stacked", stack = "one")

  @Test
  fun archive() {
    says("Archive 0 1", AssetAction.Archive, mine, another)
    says("Archive 0", AssetAction.Archive, mine, theirs, local)
    says("Unarchive 0", AssetAction.Archive, archived)
    says("Archive 1", AssetAction.Archive, archived, mine)
    says("Archive 1", AssetAction.Archive, archived, mine, theirs)
    says("hidden", AssetAction.Archive, theirs)
    says("hidden", AssetAction.Archive, locked)
    says("hidden", AssetAction.Archive, mine, on = Surface.Locked)
    says("hidden", AssetAction.Archive)
  }

  @Test
  fun favorite() {
    says("Favorite 0 1", AssetAction.Favorite, mine, another)
    says("Favorite 1", AssetAction.Favorite, liked, mine)
    says("Unfavorite 0", AssetAction.Favorite, liked)
    says("Favorite 0", AssetAction.Favorite, theirs)
    says("hidden", AssetAction.Favorite, local)
    // E32: the direction comes from the same photos that change.
    says("Favorite 1", AssetAction.Favorite, liked, theirs)
    says("Unfavorite 0 1", AssetAction.Favorite, liked, photo("theirs too", owner = "peer", favorite = true))
  }

  @Test
  fun `on a server without favorites of the viewer, only own photos`() {
    val old = flutter(capabilities = Capabilities(setOf(Capability.Trash), loaded = true))
    says("Favorite 0", AssetAction.Favorite, mine, theirs, context = old)
    says("Unfavorite 0", AssetAction.Favorite, liked, theirs, context = old)
    says("hidden", AssetAction.Favorite, theirs, context = old)
  }

  @Test
  fun `delete has three ways`() {
    says("Trash 0", AssetAction.Delete, mine)
    says("Trash 0", AssetAction.Delete, mine, theirs, local)
    says("Trash 0", AssetAction.Delete, merged)
    says("DeleteForever 0", AssetAction.Delete, trashed)
    says("DeleteForever 0 1", AssetAction.Delete, trashed, locked)
    says("DeleteForever 0", AssetAction.Delete, locked, on = Surface.Locked)
    says("DeleteForever 0", AssetAction.Delete, mine, context = flutter(capabilities = Capabilities(setOf(Capability.ViewerFavorites), loaded = true)))
    says("DeleteFromDevice 0", AssetAction.Delete, local)
    says("DeleteFromDevice 0", AssetAction.Delete, photo("file", onDevice = true, owner = null), on = Surface.DeviceAlbum)
    says("hidden", AssetAction.Delete, theirs)
    // Only what is not there yet goes into the trash, so taking it back restores nothing that was there before.
    says("Trash 1", AssetAction.Delete, trashed, mine)
    says("Trash 0 1", AssetAction.Delete, locked, mine)
  }

  @Test
  fun `nothing is deleted for good because the server has not said what it can`() =
    says("Trash 0", AssetAction.Delete, mine, context = flutter(capabilities = Capabilities.Unknown))

  @Test
  fun `while no device file may be deleted, what is only on the phone stays and the server's go`() {
    val off = flutter(deviceDeletion = false)
    says("hidden", AssetAction.Delete, local, context = off)
    says("hidden", AssetAction.Delete, photo("file", onDevice = true, owner = null), on = Surface.DeviceAlbum, context = off)
    says("Trash 0", AssetAction.Delete, merged, local, context = off)
    says("hidden", AssetAction.RemoveDeviceCopy, merged, context = off)
    says("RemoveDeviceCopy 0", AssetAction.RemoveDeviceCopy, merged, mine, local)
    assertEquals(DeviceDeletion.Off.isAllowed, false)
  }

  @Test
  fun lock() {
    says("Lock 0 1", AssetAction.Lock, mine, another)
    says("Lock 1", AssetAction.Lock, locked, mine)
    says("Unlock 0", AssetAction.Lock, locked, on = Surface.Locked)
    says("Lock 0", AssetAction.Lock, mine, theirs, local)
    says("hidden", AssetAction.Lock, theirs)
  }

  @Test
  fun restore() {
    says("Restore 0", AssetAction.Restore, trashed, on = Surface.Trash)
    says("Restore 0", AssetAction.Restore, trashed, mine, on = Surface.Trash)
    says("hidden", AssetAction.Restore, mine, on = Surface.Trash)
    says("hidden", AssetAction.Restore, photo("theirs", owner = "peer", trashed = true), on = Surface.Trash)
  }

  @Test
  fun stack() {
    says("Stack 0 1", AssetAction.Stack, mine, another)
    says("Stack 0 1", AssetAction.Stack, stacked, mine)
    says("Unstack 0", AssetAction.Stack, stacked)
    says("hidden", AssetAction.Stack, mine)
    says("hidden", AssetAction.Stack, mine, theirs)
    says("hidden", AssetAction.Stack, theirs, photo("theirs too", owner = "peer"))
    says("Unstack 0", AssetAction.Stack, stacked, theirs)
  }

  @Test
  fun `date, location and tags are of own photos`() {
    for (action in listOf(AssetAction.EditDateTime, AssetAction.EditLocation, AssetAction.Tag)) {
      says("$action 0", action, mine, theirs, local)
      says("hidden", action, theirs)
    }
    says("hidden", AssetAction.Tag, mine, context = flutter(preferences = UserPreferences(tags = false)))
    says("hidden", AssetAction.Tag, mine, context = flutter(preferences = null))
  }

  @Test
  fun `downloads, links and uploads`() {
    says("Download 0 1", AssetAction.Download, mine, theirs, local)
    says("hidden", AssetAction.Download, local)
    says("ShareLink 0 1", AssetAction.ShareLink, mine, theirs, local)
    says("hidden", AssetAction.ShareLink, local)
    says("hidden", AssetAction.ShareLink, mine, on = Surface.Space(SpaceRole.Viewer))
    says("hidden", AssetAction.ShareLink, mine, on = Surface.Space(null))
    says("ShareLink 0", AssetAction.ShareLink, theirs, on = Surface.Space(SpaceRole.Editor))
    says("Upload 1", AssetAction.Upload, mine, local)
    says("hidden", AssetAction.Upload, mine, merged)
    says("hidden", AssetAction.Upload, photo("file", onDevice = true, owner = null), on = Surface.DeviceAlbum)
    says("Share 0 1 2", AssetAction.Share, mine, theirs, local)
    says("hidden", AssetAction.Share)
  }

  /**
   * The album page's own bar: a slideshow of what is chosen, in the album's order, on any album, also without the
   * server; the cover of one photo.
   */
  @Test
  fun `an album's slideshow and cover`() {
    for (album in listOf(Surface.Album(true), Surface.Album(false))) {
      says("Slideshow 0 1", AssetAction.Slideshow, mine, theirs, local, on = album)
      says("hidden", AssetAction.Slideshow, local, on = album)
      says("Slideshow 0", AssetAction.Slideshow, mine, on = album, context = flutter(online = false))
    }
    for (elsewhere in listOf(photos, Surface.Favorites, Surface.Space(SpaceRole.Owner), Surface.SpaceAlbum(SpaceRole.Owner))) {
      says("hidden", AssetAction.Slideshow, mine, on = elsewhere)
    }
    says("SetAlbumCover 0", AssetAction.SetAlbumCover, mine, on = Surface.Album(true))
    // Flutter's rule (its fixture): the one of the server's among the phone's. The album page's own bar asks for one chosen alone.
    says("SetAlbumCover 0", AssetAction.SetAlbumCover, mine, local, on = Surface.Album(true))
    says("hidden", AssetAction.SetAlbumCover, mine, another, on = Surface.Album(true))
    says("hidden", AssetAction.SetAlbumCover, mine, on = Surface.Album(false))
  }

  @Test
  fun `a role that is not known grants nothing`() {
    for (action in listOf(AssetAction.RemoveFromSpace, AssetAction.ShareLink)) {
      says("hidden", action, mine, on = Surface.Space(null))
      says("$action 0", action, mine, on = Surface.Space(SpaceRole.Owner))
    }
    says("hidden", AssetAction.RemoveFromAlbum, mine, on = Surface.SpaceAlbum(null))
    says("hidden", AssetAction.RemoveFromAlbum, mine, on = Surface.SpaceAlbum(SpaceRole.Viewer))
    says("RemoveFromAlbum 0", AssetAction.RemoveFromAlbum, theirs, on = Surface.SpaceAlbum(SpaceRole.Editor))
    says("NothingOnServer RemoveFromAlbum", AssetAction.RemoveFromAlbum, local, on = Surface.SpaceAlbum(SpaceRole.Editor))
  }

  @Test
  fun `read-only offers nothing, anywhere`() {
    val all = listOf(mine, theirs, local, merged, archived, locked, trashed, liked, stacked)
    val surfaces = listOf(
      photos, Surface.Favorites, Surface.Archive, Surface.Album(true), Surface.Album(false), Surface.Space(SpaceRole.Owner),
      Surface.SpaceAlbum(SpaceRole.Owner), Surface.Partner, Surface.DeviceAlbum, Surface.Trash, Surface.Locked,
    )
    for (surface in surfaces) {
      assertTrue("$surface", offeredActions(all, surface, flutter(troubleshooting = true, spaces = 1)).isNotEmpty())
      assertEquals("$surface", emptyList<Any>(), offeredActions(all, surface, flutter(troubleshooting = true, spaces = 1, readOnly = true)))
    }
  }

  @Test
  fun `without the server, what needs it says so and stays where it is`() {
    val offline = flutter(online = false, spaces = 1, troubleshooting = true)
    val selection = listOf(merged)
    for ((action, found) in offeredActions(selection, photos, offline)) {
      val online = eligibility(action, selection, photos, flutter(spaces = 1, troubleshooting = true))
      if (action == AssetAction.Share || action == AssetAction.Troubleshoot) {
        assertTrue("$action", found is Eligibility.Enabled)
      } else {
        assertEquals("$action", Eligibility.Disabled((online as Eligibility.Enabled).verb, DisabledReason.Offline), found)
      }
    }
    assertEquals(
      "nothing is missing from the bar", offeredActions(selection, photos, flutter(spaces = 1, troubleshooting = true)).map { it.first },
      offeredActions(selection, photos, offline).map { it.first },
    )
    says("Offline Share", AssetAction.Share, merged, mine, context = offline)
    // The phone's own photo waits for the server by itself.
    says("Upload 0", AssetAction.Upload, local, context = offline)
    says("Offline DeleteFromDevice", AssetAction.Delete, local, context = offline)
    says("Offline RemoveDeviceCopy", AssetAction.RemoveDeviceCopy, merged, context = offline)
  }

  @Test
  fun `troubleshoot is for one photo, when the setting is on`() {
    says("Troubleshoot 0", AssetAction.Troubleshoot, mine, context = flutter(troubleshooting = true))
    says("hidden", AssetAction.Troubleshoot, mine)
    says("hidden", AssetAction.Troubleshoot, mine, another, context = flutter(troubleshooting = true))
  }

  @Test
  fun `signed out, nothing is mine`() {
    for (action in listOf(AssetAction.Delete, AssetAction.Archive, AssetAction.Lock, AssetAction.Tag)) {
      says("hidden", action, mine, context = flutter(viewer = null, deviceDeletion = false))
    }
  }

  @Test
  fun `every timeline has a surface`() {
    val one = id("one")
    assertEquals(Surface.Photos(Surface.Origin.Person), Surface.of(TimelineScope.Person(one)))
    assertEquals(Surface.Photos(Surface.Origin.Search), Surface.of(TimelineScope.Other("search", "")))
    assertEquals(Surface.Album(false), Surface.of(TimelineScope.Album(one)))
    assertEquals(Surface.Space(null), Surface.of(TimelineScope.Space(one)))
    assertEquals(Surface.SpaceAlbum(SpaceRole.Editor), Surface.of(TimelineScope.SpaceAlbum(one, one), role = SpaceRole.Editor))
    assertEquals(Surface.DeviceAlbum, Surface.of(TimelineScope.DeviceAlbum("v", "b")))
    // Removing from spaces is of the Photos tab alone.
    for (scope in listOf(TimelineScope.Videos, TimelineScope.RecentlyAdded, TimelineScope.Place("Berlin"), TimelineScope.RemoteAssets(listOf(one)))) {
      says("hidden", AssetAction.RemoveFromSpaces, mine, on = Surface.of(scope), context = flutter(spaces = 1))
    }
    says("RemoveFromSpaces 0", AssetAction.RemoveFromSpaces, mine, on = Surface.of(TimelineScope.Main()), context = flutter(spaces = 1))
  }

  // selection_targets_test.dart

  private fun targets(vararg selection: AssetFacts, pick: SpacePick = SpacePick.Default, viewer: String? = "me") =
    when (val found = spaceTargets(selection.toList(), viewer?.let(::id), pick)) {
      is SpaceTargets.Blocked -> "${found.problem}"
      is SpaceTargets.Open -> found.assets.joinToString(" ") { "${selection.indexOf(it)}" } + " without ${found.leftOut}"
    }

  @Test
  fun `a space takes own photos and those still to be uploaded`() {
    assertEquals("0 1 2 without 0", targets(mine, local, merged))
    assertEquals(" without 0", targets())
    assertEquals("NotYours", targets(mine, theirs))
    assertEquals("Locked", targets(mine, locked))
    assertEquals("nobody signed in", "NotYours", targets(mine, viewer = null))
    assertEquals("nor then a file of the phone", "NotYours", targets(local, viewer = null))
  }

  @Test
  fun `adding only one's own is there, and off`() {
    assertEquals(SpacePick.AllOrNothing, SpacePick.Default)
    assertEquals("0 without 1", targets(mine, theirs, pick = SpacePick.OwnOnly))
    assertEquals("NotYours", targets(theirs, pick = SpacePick.OwnOnly))
    assertEquals("Locked", targets(theirs, locked, mine, pick = SpacePick.OwnOnly))
  }

  @Test
  fun `a space takes as many as one request may hold`() {
    val many = List(MAX_SPACE_ASSETS) { mine }
    assertTrue(spaceTargets(many, ME) is SpaceTargets.Open)
    assertEquals(SpacePickProblem.TooMany, (spaceTargets(many + another, ME) as SpaceTargets.Blocked).problem)
    assertTrue("own ones count", spaceTargets(many + theirs, ME, SpacePick.OwnOnly) is SpaceTargets.Open)
  }

  // open_in_browser_action_test.dart

  @Test
  fun `a photo's page in the browser`() {
    val asset = id("a")
    for (origin in ViewerOrigin.entries) {
      val page = when (origin) {
        ViewerOrigin.Favorites -> "/favorites"
        ViewerOrigin.Trash -> "/trash"
        ViewerOrigin.Archive -> "/archive"
        else -> ""
      }
      assertEquals("https://photos.test$page/photos/$asset", webAddressOf("https://photos.test", asset, origin))
    }
    assertEquals("https://photos.test/sub/photos/$asset", webAddressOf("https://photos.test/sub/api", asset, ViewerOrigin.Main))
  }

  @Test
  fun `the viewer's bar`() {
    fun bar(asset: AssetFacts, origin: ViewerOrigin = ViewerOrigin.Main, deletion: Boolean = true, edit: Boolean = true, readOnly: Boolean = false) =
      viewerBar(ViewerContext(asset, ME, origin, deviceDeletion = deletion, readOnly = readOnly), edit).joinToString(" ")
    assertEquals("Share Edit Add Delete", bar(mine))
    assertEquals("Share Add Delete", bar(mine, edit = false))
    assertEquals("Share Add", bar(theirs))
    assertEquals("Share Upload Delete", bar(local))
    assertEquals("Share Upload", bar(local, deletion = false))
    assertEquals("Restore Share Delete", bar(trashed, ViewerOrigin.Trash))
    assertEquals("Share", bar(locked, ViewerOrigin.Locked))
    assertEquals("", bar(mine, readOnly = true))
  }

  @Test
  fun `the viewer's menu without the server`() {
    fun menu(online: Boolean) = viewerMenu(ViewerContext(mine, ME, ViewerOrigin.Other, isOnline = online))
    assertEquals(menu(true).map { it.first }, menu(false).map { it.first })
    assertTrue(menu(true).all { it.second == null })
    assertEquals(
      listOf(ViewerAction.OpenInfo, ViewerAction.ViewInTimeline, ViewerAction.Slideshow), menu(false).filter { it.second == null }.map { it.first },
    )
    assertTrue("those with a button of their own", menu(true).none { it.first in listOf(ViewerAction.Share, ViewerAction.Delete, ViewerAction.Archive) })
    assertTrue(viewerMenu(ViewerContext(merged, ME)).none { it.first == ViewerAction.RemoveDeviceCopy })
    assertEquals(
      listOf(ViewerAction.OpenInfo, ViewerAction.Cast, ViewerAction.Slideshow), viewerMenu(ViewerContext(mine, ME, readOnly = true)).map { it.first },
    )
  }

  @Test
  fun `a photo becomes the picture of the person whose page it is seen from, for whoever may choose it`() {
    fun offered(context: ViewerContext) = viewerMenu(context).filter { it.first == ViewerAction.SetPersonPicture }.map { it.second }
    fun seen(asset: AssetFacts, mayChoose: Boolean? = true, isOnline: Boolean = true, readOnly: Boolean = false, origin: ViewerOrigin = ViewerOrigin.Other) =
      ViewerContext(asset, ME, origin, isOnline = isOnline, readOnly = readOnly, person = mayChoose?.let(::ViewedPerson))
    assertEquals(listOf(null), offered(seen(theirs)))
    assertEquals(listOf(DisabledReason.Offline), offered(seen(theirs, isOnline = false)))
    for (none in listOf(seen(theirs, false), seen(theirs, null), seen(local), seen(theirs, readOnly = true))) assertEquals(emptyList<Any?>(), offered(none))
    // Given a link that opened a photo over that page, then not: the photo need not show them.
    assertEquals(emptyList<Any?>(), offered(seen(theirs, origin = ViewerOrigin.DeepLink)))
  }

  @Test
  fun `a photo of a stack is put on top by its owner, unless it is there already`() {
    fun offered(context: ViewerContext) = viewerMenu(context).filter { it.first == ViewerAction.PutOnTop }.map { it.second }
    val top = AssetFacts(stacked.ref, stacked.owner, stack = stacked.stack, isStackTop = true)
    assertEquals(listOf(null), offered(ViewerContext(stacked, ME)))
    assertEquals(listOf(DisabledReason.Offline), offered(ViewerContext(stacked, ME, isOnline = false)))
    for (none in listOf(top, mine, photo("theirs of a stack", owner = "peer", stack = "one"))) assertEquals(emptyList<Any?>(), offered(ViewerContext(none, ME)))
    for (origin in listOf(ViewerOrigin.Trash, ViewerOrigin.Locked)) assertEquals("$origin", emptyList<Any?>(), offered(ViewerContext(stacked, ME, origin)))
    assertEquals(emptyList<Any?>(), offered(ViewerContext(stacked, ME, readOnly = true)))
  }

  @Test
  fun `a cover is offered where the photo is seen in a space or an album whose cover the viewer may change`() {
    fun covers(context: ViewerContext) = viewerMenu(context).filter { it.first == ViewerAction.SetSpaceCover || it.first == ViewerAction.SetAlbumCover }
    // Given a photo seen in a space whose owners and editors may change its cover, when the menu is read, then it offers it.
    assertEquals(listOf(ViewerAction.SetSpaceCover to null), covers(ViewerContext(theirs, ME, ViewerOrigin.Other, space = ViewedSpace(mayCover = true))))
    // Given a viewer of the space, or no space, then it does not.
    assertEquals(emptyList<Any>(), covers(ViewerContext(theirs, ME, ViewerOrigin.Other, space = ViewedSpace(mayCover = false))))
    assertEquals(emptyList<Any>(), covers(ViewerContext(theirs, ME, ViewerOrigin.Other)))
    // Given several photos chosen behind the viewer, a photo only this phone has, or one somebody else is looking at, then neither.
    assertEquals(emptyList<Any>(), covers(ViewerContext(theirs, ME, ViewerOrigin.Other, space = ViewedSpace(true), isOfSelection = true)))
    assertEquals(emptyList<Any>(), covers(ViewerContext(local, ME, ViewerOrigin.Other, space = ViewedSpace(true))))
    assertEquals(emptyList<Any>(), covers(ViewerContext(theirs, ME, ViewerOrigin.Other, space = ViewedSpace(true), readOnly = true)))
    // Without the server it is there, and does nothing.
    assertEquals(listOf(ViewerAction.SetSpaceCover to DisabledReason.Offline), covers(ViewerContext(theirs, ME, ViewerOrigin.Other, space = ViewedSpace(true), isOnline = false)))
    // An album's cover is its owner's.
    assertEquals(listOf(ViewerAction.SetAlbumCover to null), covers(ViewerContext(mine, ME, ViewerOrigin.Other, album = ViewedAlbum(false, false))))
    assertEquals(emptyList<Any>(), covers(ViewerContext(mine, ME, ViewerOrigin.Other, album = ViewedAlbum(false, true, isOwner = false))))
  }
}

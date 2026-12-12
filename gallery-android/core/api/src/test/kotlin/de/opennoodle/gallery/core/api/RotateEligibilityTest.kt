package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Turns of a selection (slice 34, the web's `RotateAction`): the viewer's own stills that the server edits, where the server has
 * edits at all, on the surfaces that offer dates and places; never on a space, a partner's or someone else's album, the trash or
 * the locked folder. A mixed selection turns its own part.
 */
class RotateEligibilityTest {
  private val edits = Capabilities(setOf(Capability.Trash, Capability.AssetEdits), loaded = true)
  private val context = flutter(capabilities = edits)

  private fun still(name: String, owner: String? = "me", trashed: Boolean = false, visibility: AssetVisibility? = AssetVisibility.Timeline, editable: Boolean = true) =
    photo(name, owner = owner, trashed = trashed, visibility = visibility).let {
      AssetFacts(it.ref, it.owner, it.kind, it.visibility, it.isTrashed, it.isFavorite, it.stack, isEditableStill = editable)
    }

  private val mine = still("mine")
  private val theirs = still("theirs", owner = "peer")
  private val clip = photo("clip", kind = AssetKind.Video)
  private val gif = still("gif", editable = false)
  private val local = photo("local", onServer = false)

  private fun text(e: Eligibility, vararg of: AssetFacts) = when (e) {
    Eligibility.Hidden -> "hidden"
    is Eligibility.Disabled -> "${e.reason} ${e.verb}"
    is Eligibility.Enabled -> "${e.verb} " + e.targets.joinToString(" ") { "${of.indexOf(it)}" }
  }

  private fun says(expected: String, vararg selection: AssetFacts, on: Surface = Surface.Photos(), with: ActionContext = context) =
    assertEquals(expected, text(eligibility(AssetAction.Rotate, selection.toList(), on, with), *selection))

  @Test
  fun `own stills turn, and only they of a mixed selection`() {
    says("Rotate 0", mine)
    says("Rotate 1 4", theirs, mine, clip, gif, still("also mine"), local)
    says("hidden", theirs, clip, gif, local)
  }

  @Test
  fun `a server without edits offers none, and offline they wait for it`() {
    says("hidden", mine, with = flutter(capabilities = Capabilities(setOf(Capability.Trash), loaded = true)))
    says("hidden", mine, with = flutter(capabilities = Capabilities.Unknown))
    says("Offline Rotate", mine, with = flutter(capabilities = edits, online = false))
    says("hidden", mine, with = flutter(capabilities = edits, readOnly = true))
  }

  @Test
  fun `where dates and places are offered, and nowhere else`() {
    for (surface in listOf(Surface.Photos(), Surface.Photos(Surface.Origin.Person), Surface.Favorites, Surface.Archive, Surface.Album(isOwner = true))) {
      says("Rotate 0", mine, on = surface)
    }
    for (surface in listOf(
      Surface.Album(isOwner = false), Surface.Space(SpaceRole.Owner), Surface.SpaceAlbum(SpaceRole.Editor), Surface.Partner, Surface.DeviceAlbum,
      Surface.Trash, Surface.Locked,
    )) {
      says("hidden", mine, on = surface)
    }
    says("hidden", still("trashed", trashed = true))
    says("hidden", still("locked", visibility = AssetVisibility.Locked))
  }

  @Test
  fun `what the server edits is known from the photo`() {
    fun details(kind: AssetKind = AssetKind.Image, name: String = "a.jpg", motion: Boolean = false, animated: Boolean = false) = AssetDetails(
      AssetRef(RowKey(0, 1), id("a")), ME, kind, name, 0, null, 1, 1, null, false, false, if (motion) id("m") else null, motion, animated,
      AssetVisibility.Timeline, null, null, null, null, null, null, 0,
    )
    assertEquals(true, details().facts().isEditableStill)
    assertEquals(false, details(AssetKind.Video).facts().isEditableStill)
    assertEquals(false, details(motion = true).facts().isEditableStill)
    assertEquals(false, details(animated = true).facts().isEditableStill)
    for (name in listOf("a.gif", "b.SVG", "c.insp")) assertEquals(name, false, details(name = name).facts().isEditableStill)
  }
}

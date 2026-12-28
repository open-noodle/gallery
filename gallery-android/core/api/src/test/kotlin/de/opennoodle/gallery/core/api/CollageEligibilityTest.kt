package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.SpaceRole
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A collage of a selection: of two or more photos the viewer sees, whoever's they are, since it makes a new photo of the viewer's own.
 * Videos and what is only on this phone are left out; the trash and the locked folder never offer it.
 */
class CollageEligibilityTest {
  private val mine = photo("mine")
  private val another = photo("another")
  private val theirs = photo("theirs", owner = "peer")
  private val clip = photo("clip", kind = AssetKind.Video)
  private val local = photo("local", onServer = false)
  private val trashed = photo("trashed", trashed = true)
  private val locked = photo("locked", visibility = AssetVisibility.Locked)

  private fun says(expected: String, vararg selection: AssetFacts, on: Surface = Surface.Photos(), with: ActionContext = flutter()) {
    val found = when (val e = eligibility(AssetAction.CreateCollage, selection.toList(), on, with)) {
      Eligibility.Hidden -> "hidden"
      is Eligibility.Disabled -> "${e.reason}"
      is Eligibility.Enabled -> e.targets.joinToString(" ") { "${selection.indexOf(it)}" }
    }
    assertEquals("$on", expected, found)
  }

  @Test
  fun `two photos or more, whoever's`() {
    says("hidden", mine)
    says("0 1", mine, theirs)
    says("0 1 2", mine, another, theirs)
  }

  @Test
  fun `only what can be in one counts`() {
    says("1 4", clip, mine, local, trashed, another, locked)
    says("hidden", mine, clip, local, trashed, locked)
  }

  @Test
  fun `it needs the server, and nobody with a borrowed phone makes one`() {
    says("Offline", mine, another, with = flutter(online = false))
    says("hidden", mine, another, with = flutter(readOnly = true))
  }

  @Test
  fun `where photos are seen, but not in the trash, the locked folder or a folder of this phone`() {
    val seen = Surface.Origin.entries.map(Surface::Photos) + listOf(Surface.Favorites, Surface.Archive, Surface.Album(true), Surface.Album(false), Surface.Partner) +
      (SpaceRole.entries + null).flatMap { listOf(Surface.Space(it), Surface.SpaceAlbum(it)) }
    for (surface in seen) says("0 1", mine, another, on = surface)
    for (surface in listOf(Surface.Trash, Surface.Locked, Surface.DeviceAlbum)) says("hidden", mine, another, on = surface)
  }
}

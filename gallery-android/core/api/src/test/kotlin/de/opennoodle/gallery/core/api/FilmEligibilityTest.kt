package de.opennoodle.gallery.core.api

import org.junit.Assert.assertEquals
import org.junit.Test

/** A film of a selection: of the photos a collage takes ([CollageEligibilityTest]), three or more, and only where the server makes films. */
class FilmEligibilityTest {
  private val mine = photo("mine")
  private val another = photo("another")
  private val theirs = photo("theirs", owner = "peer")
  private val clip = photo("clip", kind = AssetKind.Video)
  private val trashed = photo("trashed", trashed = true)

  private fun context(films: Boolean = true, online: Boolean = true) = ActionContext(ME, GALLERY, flutter().policy, TAGS, online, films = films)

  private fun says(expected: String, vararg selection: AssetFacts, on: Surface = Surface.Photos(), with: ActionContext = context()) {
    val found = when (val e = eligibility(AssetAction.CreateFilm, selection.toList(), on, with)) {
      Eligibility.Hidden -> "hidden"
      is Eligibility.Disabled -> "${e.reason}"
      is Eligibility.Enabled -> e.targets.joinToString(" ") { "${selection.indexOf(it)}" }
    }
    assertEquals("$on", expected, found)
  }

  @Test
  fun `three photos or more, whoever's, and nothing else`() {
    says("0 1 2", mine, another, theirs)
    says("0 2 4", mine, clip, another, trashed, theirs)
    says("hidden", mine, another, clip)
  }

  @Test
  fun `only on a server that makes films, and with it`() {
    says("hidden", mine, another, theirs, with = context(films = false))
    says("Offline", mine, another, theirs, with = context(online = false))
  }

  @Test
  fun `wherever a collage is offered`() {
    val surfaces = listOf(
      Surface.Photos(), Surface.Favorites, Surface.Archive, Surface.Album(true), Surface.Album(false), Surface.Space(null), Surface.SpaceAlbum(null), Surface.Partner,
      Surface.DeviceAlbum, Surface.Trash, Surface.Locked,
    )
    for (surface in surfaces) assertEquals("$surface", AssetAction.CreateCollage in actionsOf(surface), AssetAction.CreateFilm in actionsOf(surface))
  }
}

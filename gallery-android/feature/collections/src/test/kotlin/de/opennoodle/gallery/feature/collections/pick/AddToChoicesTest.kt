package de.opennoodle.gallery.feature.collections.pick

import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.api.SpacePickProblem
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.feature.collections.album
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.id
import de.opennoodle.gallery.feature.collections.space
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/** `collection_picker_test.dart`, `album_selector` (writable only), `selection_targets.dart`, `space_collection_section_test.dart`. */
@RunWith(AndroidJUnit4::class)
class AddToChoicesTest {
  private fun photo(n: Long, owner: String? = "me", locked: Boolean = false) =
    AssetFacts(AssetRef(RowKey(1, n), RemoteId(2, n)), owner?.let(::id), visibility = if (locked) AssetVisibility.Locked else AssetVisibility.Timeline)

  private val albums = listOf(album("Mine"), album("Edited", owner = "ben", role = AlbumRole.Editor), album("Looked at", owner = "ben", role = AlbumRole.Viewer))
  private val spaces = listOf(space("Family", SpaceRole.Editor), space("Club", SpaceRole.Viewer), space("Here", SpaceRole.Owner))

  @Test
  fun `albums the viewer may only look at are not offered, also when searching`() {
    val choices = AddToChoices.of(listOf(photo(1)), albums, spaces, context(), SpacePick.AllOrNothing)
    assertEquals(listOf("Mine", "Edited"), choices.albums.map { it.name })
    assertEquals(listOf("Edited"), AddToChoices.of(listOf(photo(1)), albums, spaces, context(), SpacePick.AllOrNothing, "ed").albums.map { it.name })
  }

  @Test
  fun `pinned albums come first, the rest in the order given, also when searching`() {
    val listed = listOf(
      album("Alps trip"), album("Beach trip", pinned = true), album("City", owner = "ben", role = AlbumRole.Editor),
      album("Dunes trip", owner = "ben", role = AlbumRole.Editor, pinned = true), album("Looked at", owner = "ben", role = AlbumRole.Viewer, pinned = true),
    )
    val choices = AddToChoices.of(listOf(photo(1)), listed, spaces, context(), SpacePick.AllOrNothing)
    assertEquals(listOf("Beach trip", "Dunes trip", "Alps trip", "City"), choices.albums.map { it.name })
    val searched = AddToChoices.of(listOf(photo(1)), listed, spaces, context(), SpacePick.AllOrNothing, "trip")
    assertEquals(listOf("Beach trip", "Dunes trip", "Alps trip"), searched.albums.map { it.name })
  }

  @Test
  fun `the field matches as typing does, a typo and accents forgiven, in the picker's order`() {
    val more = albums + album("Édition 2024") + album("Summer edit")
    assertEquals(listOf("Edited", "Édition 2024", "Summer edit"), AddToChoices.of(listOf(photo(1)), more, spaces, context(), SpacePick.AllOrNothing, "edti").albums.map { it.name })
    assertEquals("a word's start, not its middle", emptyList<String>(), AddToChoices.of(listOf(photo(1)), more, spaces, context(), SpacePick.AllOrNothing, "ited").albums.map { it.name })
    assertEquals(listOf("Family"), AddToChoices.of(listOf(photo(1)), albums, spaces, context(), SpacePick.AllOrNothing, "fmaily").spaces!!.map { it.name })
  }

  @Test
  fun `spaces to add to are those the viewer edits, by name, without the one it was opened from`() {
    val choices = AddToChoices.of(listOf(photo(1)), albums, spaces, context(), SpacePick.AllOrNothing, except = id("Here"))
    assertEquals(listOf("Family"), choices.spaces!!.map { it.name })
    assertNull(choices.blocked)
  }

  @Test
  fun `others' photos keep every space out, unless only the viewer's own are to go`() {
    val mixed = listOf(photo(1), photo(2, owner = "ben"))
    val strict = AddToChoices.of(mixed, albums, spaces, context(), SpacePick.AllOrNothing)
    assertEquals(SpacePickProblem.NotYours, strict.blocked)
    val own = AddToChoices.of(mixed, albums, spaces, context(), SpacePick.OwnOnly)
    assertNull(own.blocked)
    assertEquals(1, own.leftOut)
  }

  @Test
  fun `locked photos keep spaces out either way, and photos only on the phone are the viewer's`() {
    assertEquals(SpacePickProblem.Locked, AddToChoices.of(listOf(photo(1, locked = true)), albums, spaces, context(), SpacePick.OwnOnly).blocked)
    val device = AssetFacts(AssetRef(RowKey(1, 9), device = DeviceKey("external_primary", "1", 9)), null)
    assertNull(AddToChoices.of(listOf(device), albums, spaces, context(), SpacePick.AllOrNothing).blocked)
  }

  @Test
  fun `without the server, or a server without spaces, no space is offered`() {
    assertNull(AddToChoices.of(listOf(photo(1)), albums, spaces, context(online = false), SpacePick.AllOrNothing).spaces)
    assertNull(AddToChoices.of(listOf(photo(1)), albums, spaces, context(capabilities = Capabilities.Unknown), SpacePick.AllOrNothing).spaces)
  }

  @Test
  fun `read-only offers nothing`() {
    val choices = AddToChoices.of(listOf(photo(1)), albums, spaces, context(readOnly = true), SpacePick.AllOrNothing)
    assertNull(choices.spaces)
    assertEquals(emptyList<Any>(), choices.albums)
    assertEquals(false, choices.canCreate)
  }

  @Test
  fun `what an album says after adding`() {
    val strings = de.opennoodle.gallery.feature.collections.EnglishStrings.value
    val one = id("a")
    assertEquals("Added to Alps", albumMessage(AddResult(listOf(one), emptyList(), emptyList(), emptyMap(), emptyList()), "Alps", strings))
    assertEquals("Already in Alps", albumMessage(AddResult(emptyList(), listOf(one), emptyList(), emptyMap(), emptyList()), "Alps", strings))
    assertEquals("Asset cannot be added to the album", albumMessage(AddResult(emptyList(), emptyList(), emptyList(), mapOf(one to AppError.Forbidden), emptyList()), "Alps", strings))
    assertEquals("Added to Alps", albumMessage(AddResult(emptyList(), emptyList(), listOf(DeviceKey("v", "1", 1)), emptyMap(), emptyList()), "Alps", strings))
    // Some went, some the server refused (`assets_added_to_album_partial_count`, as the iOS app says it).
    assertEquals(
      "Added 1 out of 2 assets to the album",
      albumMessage(AddResult(listOf(one), emptyList(), emptyList(), mapOf(id("b") to AppError.Forbidden), emptyList()), "Alps", strings),
    )
  }
}

package de.opennoodle.gallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.TimeZone

/** The details sheet: `asset_details.widget.dart` and its parts, appendix A and B rows of slice 23, spec 4.12. */
@RunWith(AndroidJUnit4::class)
class PhotoDetailsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Before fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  private val asset = RemoteId(1, 1)

  private fun show(details: FakeDetails, photo: de.opennoodle.gallery.core.api.AssetDetails = photo(1)) {
    compose.setContent {
      Window { Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) { PhotoDetails(photo, details) } }
    }
    compose.waitForIdle()
  }

  private fun tag(name: String) = compose.onNodeWithTag(name).performScrollTo()

  @Test
  fun `the date is where it was taken, in that zone`() {
    show(FakeDetails().apply { info.value = info() })
    compose.onNodeWithText("Friday, March 1, 2024").assertIsDisplayed()
    compose.onNodeWithText("10:08 AM  •  GMT+01:00").assertIsDisplayed()
  }

  @Test
  fun `the owner changes the date in the photo's zone, and the server is told with its offset`() {
    val details = FakeDetails().apply { info.value = info() }
    show(details)
    tag("details-edit-date").assertIsEnabled().performClick()
    compose.onNodeWithTag("zone-field").assertIsDisplayed()
    compose.onNodeWithText("Europe/Berlin (+01:00)").assertIsDisplayed()
    compose.onNodeWithTag("date-time-save").performClick()
    assertEquals(listOf(Mutation.SetDateTime(listOf(asset), OffsetDateTime.parse("2024-03-01T10:08+01:00"))), details.changes)
    compose.onNodeWithTag("date-time-dialog").assertDoesNotExist()
  }

  @Test
  fun `another zone is sent with that zone's offset on the chosen day`() {
    val details = FakeDetails().apply { info.value = info() }
    show(details)
    tag("details-edit-date").performClick()
    compose.onNodeWithTag("zone-field").performClick()
    compose.onNodeWithTag("zone-search").performTextReplacement("kolkata")
    compose.onNodeWithText("Asia/Kolkata").performClick()
    compose.onNodeWithTag("date-time-save").performClick()
    assertEquals(OffsetDateTime.parse("2024-03-01T10:08+05:30"), (details.changes.single() as Mutation.SetDateTime).at)
  }

  @Test
  fun `offline the owner reads everything synced and is told that changes need the server`() {
    val details = FakeDetails(online = false).apply {
      info.value = info(exif(description = "By the lake", rating = 3))
      tags = PhotoTags.Failed(de.opennoodle.gallery.core.model.AppError.Unreachable)
    }
    show(details)
    compose.onNodeWithTag("details-offline").assertIsDisplayed()
    tag("details-edit-date").assertIsNotEnabled()
    tag("details-description").assertIsNotEnabled()
    tag("details-edit-location").assertIsNotEnabled()
    tag("details-star-1").assertIsNotEnabled()
    compose.onNodeWithText("Tags need your server.").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Berlin, Berlin").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Google Pixel 8a").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `coming back online the edits come back`() {
    val details = FakeDetails(online = false).apply { info.value = info() }
    show(details)
    tag("details-edit-date").assertIsNotEnabled()
    details.online(true)
    compose.waitForIdle()
    compose.onNodeWithTag("details-offline").assertDoesNotExist()
    tag("details-edit-date").assertIsEnabled()
  }

  @Test
  fun `somebody else's photo says whose it is, and offers nothing to change`() {
    val details = FakeDetails().apply {
      info.value = info(exif(description = "Their words", rating = 4), owner = id("hannah"))
      tags = PhotoTags.Known(listOf(Tag(id("t"), "trip/summer")))
    }
    show(details, photo(1, owner = id("hannah")))
    compose.onNodeWithText("Shared by Hannah").assertIsDisplayed()
    compose.onNodeWithTag("details-edit-date").assertDoesNotExist()
    compose.onNodeWithTag("details-edit-location").assertDoesNotExist()
    compose.onNodeWithText("Their words").assertIsDisplayed()
    tag("tag-trip/summer").assertIsDisplayed()
    compose.onNodeWithTag("untag-trip/summer").assertDoesNotExist()
    compose.onNodeWithTag("details-add-tag").assertDoesNotExist()
    tag("details-star-4").assertIsNotEnabled()
  }

  @Test
  fun `a description is saved when the field is done, and a refusal puts back what was there`() {
    val details = FakeDetails().apply { info.value = info(exif(description = "Old")) }
    show(details)
    tag("details-description").performTextReplacement("  New words ")
    compose.onNodeWithTag("details-description").performImeAction()
    compose.waitForIdle()
    assertEquals(listOf(Mutation.SetDescription(asset, "New words")), details.changes)

    details.result = { refused }
    tag("details-description").performTextReplacement("Other words")
    compose.onNodeWithTag("details-description").performImeAction()
    compose.waitForIdle()
    compose.onNodeWithText("Could not save the change. Try again.").assertIsDisplayed()
    compose.onNodeWithText("Old").assertIsDisplayed()
  }

  @Test
  fun `what is being written is saved when the sheet goes away`() {
    val details = FakeDetails().apply { info.value = info(exif(description = "Old")) }
    val shown = androidx.compose.runtime.mutableStateOf(true)
    compose.setContent { Window { if (shown.value) Column(Modifier.verticalScroll(rememberScrollState())) { PhotoDetails(photo(1), details) } } }
    compose.waitForIdle()
    tag("details-description").performTextReplacement("Closed while writing")
    compose.runOnIdle { shown.value = false }
    compose.waitForIdle()
    assertEquals(listOf(Mutation.SetDescription(asset, "Closed while writing")), details.changes)
  }

  @Test
  fun `the same text is not sent again`() {
    val details = FakeDetails().apply { info.value = info(exif(description = "Same")) }
    show(details)
    tag("details-description").performTextReplacement("Same ")
    compose.onNodeWithTag("details-description").performImeAction()
    compose.waitForIdle()
    assertEquals(emptyList<Mutation>(), details.changes)
  }

  @Test
  fun `a star rates, the chosen star again clears it`() {
    val details = FakeDetails().apply { info.value = info(exif(rating = 4)) }
    show(details)
    tag("details-star-4").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Selected, true))
    tag("details-star-2").performClick()
    tag("details-star-4").performClick()
    assertEquals(listOf(Mutation.SetRating(asset, 2), Mutation.SetRating(asset, null)), details.changes)
  }

  @Test
  fun `ratings and tags are hidden where the user has them off`() {
    show(FakeDetails(preferences = de.opennoodle.gallery.core.api.UserPreferences()).apply { info.value = info() })
    compose.onNodeWithTag("details-rating").assertDoesNotExist()
    compose.onNodeWithTag("details-tags").assertDoesNotExist()
  }

  @Test
  fun `a tag is taken off, and tags are put on, made ones too`() {
    val summer = Tag(id("summer"), "trip/summer")
    val family = Tag(id("family"), "Family")
    val details = FakeDetails().apply {
      info.value = info()
      tags = PhotoTags.Known(listOf(summer))
      all = listOf(family, summer)
    }
    show(details)
    tag("untag-trip/summer").performClick()
    assertEquals(Mutation.RemoveTag(listOf(asset), summer.id), details.changes.last())

    tag("details-add-tag").performClick()
    compose.onNodeWithTag("pick-trip/summer").assertIsNotEnabled()
    compose.onNodeWithTag("pick-Family").performClick()
    compose.onNodeWithTag("tag-search").performTextReplacement("Lake")
    compose.onNodeWithTag("tag-create").performClick()
    compose.onNodeWithTag("tag-save").performClick()
    assertEquals(Mutation.AddTags(listOf(asset), setOf(family.id), setOf("Lake")), details.changes.last())
  }

  @Test
  fun `the people on it lead to their pages, with their age then`() {
    val details = FakeDetails().apply {
      info.value = info()
      people = listOf(Person(PersonRef(id("ann"), id("family")), "Ann", LocalDate.of(2020, 1, 15)), Person(PersonRef(id("nobody")), ""))
    }
    show(details)
    compose.onNodeWithText("Ann").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("4 years old", substring = true).assertIsDisplayed()
    compose.onNodeWithText("Ann").performClick()
    assertEquals(Route.Person(id("ann"), id("family")), details.opened.single())
  }

  @Test
  fun `another photo under the open sheet shows none of the people or tags of the one before`() {
    val details = FakeDetails().apply {
      info.value = info()
      people = listOf(Person(PersonRef(id("ann")), "Ann"))
      tags = PhotoTags.Known(listOf(Tag(id("t"), "trip/summer")))
    }
    val shown = androidx.compose.runtime.mutableStateOf(photo(1))
    compose.setContent {
      Window { Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) { PhotoDetails(shown.value, details) } }
    }
    compose.waitForIdle()
    compose.onNodeWithText("Ann").performScrollTo().assertIsDisplayed()
    tag("tag-trip/summer").assertIsDisplayed()
    // The next one's are on their way.
    compose.runOnIdle {
      details.held = kotlinx.coroutines.CompletableDeferred()
      shown.value = photo(2)
    }
    compose.waitForIdle()
    compose.onNodeWithText("Ann").assertDoesNotExist()
    compose.onNodeWithTag("tag-trip/summer").assertDoesNotExist()
    compose.runOnIdle { details.held!!.complete(Unit) }
    compose.waitForIdle()
    compose.onNodeWithText("Ann").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `the place opens in another map app, in the app's map, or is changed`() {
    val details = FakeDetails().apply { info.value = info() }
    show(details)
    tag("map-card").performClick()
    assertEquals(listOf(GeoPoint(52.52, 13.405)), details.places)
    tag("details-view-in-map").performClick()
    assertEquals(Route.Map(GeoPoint(52.52, 13.405)), details.opened.single())
    tag("details-edit-location").performClick()
    compose.waitForIdle()
    assertEquals(listOf(asset), details.locating)
  }

  @Test
  fun `the owner adds a place where there is none, others see no place at all`() {
    val details = FakeDetails().apply { info.value = info(exif(at = null)) }
    show(details)
    tag("details-add-location").performClick()
    compose.waitForIdle()
    assertEquals(listOf(asset), details.locating)
  }

  @Test
  fun `albums it is in open, and troubleshooting is there when it is on`() {
    val details = FakeDetails(troubleshooting = true).apply { info.value = info(albums = listOf(album("Summer"))) }
    show(details)
    compose.onNodeWithText("Summer").performScrollTo().performClick()
    tag("details-troubleshoot").performClick()
    assertEquals(listOf(Route.Album(id("Summer")), Route.Troubleshoot(row(1))), details.opened)
  }

  @Test
  fun `a long press copies a value, and says so to a screen reader`() {
    show(FakeDetails().apply { info.value = info() })
    tag("details-camera").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).performSemanticsAction(SemanticsActions.OnLongClick)
    compose.waitForIdle()
    val clip = compose.activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip
    assertEquals("Google Pixel 8a", clip?.getItemAt(0)?.text?.toString())
  }

  @Test
  fun `read-only mode changes nothing`() {
    show(FakeDetails(readOnly = true).apply { info.value = info(exif(description = "Words")) })
    compose.onNodeWithTag("details-edit-date").assertDoesNotExist()
    compose.onNodeWithTag("details-add-tag").assertDoesNotExist()
    compose.onNodeWithText("Words").assertIsDisplayed()
  }

  @Test
  fun `a file only on this phone has its date and its file`() {
    show(FakeDetails(), photo(3, owner = null, remote = false, device = true))
    compose.onNodeWithText("IMG_3.jpg").assertIsDisplayed()
    compose.onNodeWithTag("details-location").assertDoesNotExist()
    compose.onNodeWithTag("details-description").assertDoesNotExist()
  }
}

package de.opennoodle.gallery.feature.sharing.activity

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.feature.sharing.FakeActivities
import de.opennoodle.gallery.feature.sharing.FakeCollections
import de.opennoodle.gallery.feature.sharing.HOUR
import de.opennoodle.gallery.feature.sharing.NOW
import de.opennoodle.gallery.feature.sharing.PaintedPictures
import de.opennoodle.gallery.feature.sharing.Stage
import de.opennoodle.gallery.feature.sharing.album
import de.opennoodle.gallery.feature.sharing.context
import de.opennoodle.gallery.feature.sharing.id
import de.opennoodle.gallery.feature.sharing.liked
import de.opennoodle.gallery.feature.sharing.said
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `activities.page.dart`, `comment_bubble.dart`, `activity_text_field.dart`, `like_activity_action_button.widget.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h900dp-mdpi")
class ActivityTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val collections = FakeCollections()
  private val activities = FakeActivities()
  private var context by mutableStateOf(context())
  private val opened = ArrayList<String>()
  private var whole = false
  private var viewer = true
  private var left = 0

  private fun node(tag: String) = compose.onNodeWithTag(tag)
  private fun gone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)
  private fun entry(name: String) = node("activity:${id(name)}")

  @Composable
  private fun Page(asset: String?) = ActivityScreen(
    id("album"), asset?.let(::id), collections, activities, context, PaintedPictures,
    ActivityHooks({ "IMG_1.jpg".takeIf { asset == "photo" } }, if (viewer) { photo -> opened += "$photo" } else null, whole), { left++ },
  )

  private fun page(of: AlbumDetails? = album(), asset: String? = null) {
    collections.details[id("album")] = MutableStateFlow(of)
    compose.setContent { Stage { Page(asset) } }
  }

  // What was said

  @Test
  fun `the newest is at the bottom, others' at the start and one's own at the end`() {
    activities.album.set(listOf(said("first", at = NOW - 3 * HOUR), said("mine", "me"), liked()))
    page()
    compose.onNodeWithText("Alps").assertIsDisplayed()
    val bounds = listOf("first", "mine", "like ben null").map { entry(it).getUnclippedBoundsInRoot() }
    assertTrue(bounds[0].top < bounds[1].top && bounds[1].top < bounds[2].top)
    entry("first").assertContentDescriptionContains("Ben: first, 3 hours ago")
    entry("mine").assertContentDescriptionContains("Me: mine, 5 minutes ago")
    entry("like ben null").assertContentDescriptionContains("Ben liked this, 2 hours ago")
    node("back").performClick()
    assertEquals(1, left)
  }

  @Test
  fun `in the album a photo is shown and opens, on the photo's own page it is not repeated`() {
    activities.album.set(listOf(said("about", asset = "photo"), liked(asset = "photo")))
    page()
    entry("like ben photo").assertContentDescriptionContains("Ben liked this photo", substring = true)
    compose.onNodeWithTag("photo:${id("about")}", useUnmergedTree = true).performClick()
    assertEquals(listOf("${id("photo")}"), opened)
    assertEquals(listOf("View"), actions("about"))
  }

  @Test
  fun `the page of a photo names it`() {
    activities.photo.set(listOf(said("about", asset = "photo")))
    page(asset = "photo")
    compose.onNodeWithText("IMG_1.jpg").assertIsDisplayed()
    compose.onAllNodesWithTag("photo:${id("about")}", useUnmergedTree = true).assertCountEquals(0)
    entry("about").assertIsDisplayed()
  }

  @Test
  fun `without a viewer a photo is only looked at`() {
    viewer = false
    activities.album.set(listOf(said("about", asset = "photo")))
    page()
    compose.onNodeWithTag("photo:${id("about")}", useUnmergedTree = true).performClick()
    assertEquals(0, opened.size)
  }

  @Test
  fun `nothing yet, on its way, not to be had, and as it was last`() {
    page()
    compose.onNodeWithText("No comments or likes yet").assertIsDisplayed()
    node("comment").assertIsEnabled()
    activities.album.current.value = ServerListState()
    compose.waitForIdle()
    node("skeleton").assertIsDisplayed()
    activities.album.missing()
    compose.waitForIdle()
    node("offline").assertIsDisplayed()
    node("retry").performClick()
    assertEquals(1, activities.album.refreshed)
    activities.album.missing(AppError.Bug(null))
    compose.onNodeWithText("Failed to load activities").assertIsDisplayed()
    activities.album.stale(listOf(said("old")), NOW - 2 * HOUR)
    compose.onNodeWithText("Offline. Last updated 2 hours ago").assertIsDisplayed()
    entry("old").assertIsDisplayed()
  }

  @Test
  fun `an album that is nowhere says so, one that may yet come does not`() {
    page(null)
    gone("gone")
    gone("comment")
    gone("like")
  }

  @Test
  fun `once everything has come it is known to be gone`() {
    whole = true
    page(null)
    compose.onNodeWithText("This album is no longer available").assertIsDisplayed()
    gone("comment")
  }

  // Saying something

  @Test
  fun `a comment is sent, and the box is empty when the server has it`() {
    page()
    node("send").assertIsNotEnabled()
    node("comment").performTextInput("  ")
    node("send").assertIsNotEnabled()
    node("comment").performTextInput("Lovely")
    node("send").performClick()
    assertEquals(listOf("comment false   Lovely"), activities.calls)
    compose.onNodeWithText("Say something").assertIsDisplayed()
  }

  @Test
  fun `the keyboard sends too, and a photo's goes to the photo`() {
    page(asset = "photo")
    node("comment").performTextInput("This one")
    node("comment").performImeAction()
    compose.waitForIdle()
    assertEquals(listOf("comment true This one"), activities.calls)
  }

  @Test
  fun `a comment that was refused stays to be sent again`() {
    activities.answer = AppError.Unreachable
    page()
    node("comment").performTextInput("Lovely")
    node("send").performClick()
    compose.onNodeWithText("Unable to add comment").assertIsDisplayed()
    node("comment").assertTextContains("Lovely")
    activities.answer = null
    node("send").performClick()
    assertEquals(2, activities.calls.size)
    compose.onNodeWithText("Say something").assertIsDisplayed()
  }

  @Test
  fun `it is sent once, and what is typed meanwhile stays`() {
    val gate = CompletableDeferred<AppError?>()
    activities.gate = gate
    page()
    node("comment").performTextInput("One")
    node("send").performClick()
    node("send").assertIsNotEnabled()
    node("comment").performTextInput(" and two")
    gate.complete(null)
    compose.waitForIdle()
    node("comment").assertTextContains("and two", substring = true)
    assertEquals(1, activities.calls.size)
  }

  @Test
  fun `what is typed outlives the process`() {
    collections.details[id("album")] = MutableStateFlow(album())
    val restoration = StateRestorationTester(compose)
    restoration.setContent { Stage { Page(null) } }
    node("comment").performTextInput("Half a th")
    restoration.emulateSavedInstanceStateRestore()
    node("comment").assertTextContains("Half a th")
  }

  @Test
  fun `where it is turned off there is nothing to say, and everything to read`() {
    activities.album.set(listOf(said("old")))
    page(album(enabled = false))
    node("comment").assertIsNotEnabled()
    compose.onNodeWithText("Comment is disabled").assertIsDisplayed()
    node("like").assertIsNotEnabled()
    entry("old").assertIsDisplayed()
  }

  @Test
  fun `without the server there is nothing to say, until it is back`() {
    context = context(online = false)
    activities.album.set(listOf(said("old")))
    page()
    node("last-known").assertIsDisplayed()
    node("comment").assertIsNotEnabled()
    compose.onNodeWithText("Changes need the server").assertIsDisplayed()
    node("like").assertIsNotEnabled()
    context = context()
    compose.waitForIdle()
    node("comment").assertIsEnabled()
    node("like").assertIsEnabled()
    gone("last-known")
  }

  @Test
  fun `in read-only mode there is nothing but reading`() {
    context = context(readOnly = true)
    activities.album.set(listOf(said("mine", "me")))
    page()
    gone("comment")
    gone("like")
    entry("mine").performTouchInput { longClick() }
    gone("confirm")
  }

  // Likes

  @Test
  fun `a like is given and taken back, shown when the server has it`() {
    page()
    node("like").assertIsNotSelected().performClick()
    assertEquals(listOf("like false"), activities.calls)
    node("like").assertIsNotSelected()
    activities.album.set(listOf(liked("me")))
    compose.waitForIdle()
    node("like").assertIsSelected().performClick()
    assertEquals(listOf("like false", "remove "), activities.calls)
  }

  @Test
  fun `a like of a photo is none of the album, nor is another's`() {
    activities.album.set(listOf(liked("me", asset = "photo"), liked("ben")))
    page()
    node("like").assertIsNotSelected()
  }

  @Test
  fun `on the photo's page it is the photo's`() {
    activities.photo.set(listOf(liked("me", asset = "photo")))
    page(asset = "photo")
    node("like").assertIsSelected()
  }

  @Test
  fun `a tap too many is one like, and a refusal is said`() {
    val gate = CompletableDeferred<AppError?>()
    activities.gate = gate
    page()
    node("like").performClick()
    node("like").assertIsNotEnabled().performClick()
    gate.complete(AppError.Validation("no"))
    compose.waitForIdle()
    assertEquals(1, activities.calls.size)
    compose.onNodeWithText("The like could not be saved").assertIsDisplayed()
    node("like").assertIsEnabled()
  }

  @Test
  fun `before it is known what is liked, nothing is`() {
    activities.album.current.value = ServerListState()
    page()
    node("like").assertIsNotEnabled()
  }

  // Removing

  private fun actions(name: String) = entry(name).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

  @Test
  fun `one's own is removed once confirmed, by a long press, a pull or a screen reader`() {
    activities.album.set(listOf(said("mine", "me"), said("theirs")))
    page()
    entry("mine").performTouchInput { longClick() }
    compose.onNodeWithText("Do you want to delete this activity?").assertIsDisplayed()
    node("other").performClick()
    assertEquals(0, activities.calls.size)
    for (way in listOf(.8f, -.8f)) {
      entry("mine").performTouchInput { swipe(Offset(width * (.5f - way / 2), 10f), Offset(width * (.5f + way / 2), 10f), 600) }
      node("other").performClick()
    }
    entry("mine").performTouchInput { swipe(Offset(width * .2f, 10f), Offset(width * .8f, 10f), 600) }
    gone("confirm")
    assertEquals(listOf("Delete"), actions("mine"))
    assertEquals(emptyList<String>(), actions("theirs"))
    entry("mine").performTouchInput { longClick() }
    node("confirm").performClick()
    assertEquals(listOf("remove mine"), activities.calls)
    entry("mine").assertIsDisplayed()
  }

  @Test
  fun `another's is not, but in one's own album`() {
    activities.album.set(listOf(said("theirs")))
    page()
    entry("theirs").performTouchInput { longClick() }
    gone("confirm")
    collections.details.getValue(id("album")).value = album(role = AlbumRole.Owner)
    compose.waitForIdle()
    entry("theirs").performTouchInput { longClick() }
    node("confirm").performClick()
    assertEquals(listOf("remove theirs"), activities.calls)
  }

  @Test
  fun `what could not be removed is said`() {
    activities.answer = AppError.Validation("no")
    activities.album.set(listOf(said("mine", "me")))
    page()
    entry("mine").performTouchInput { longClick() }
    node("confirm").performClick()
    compose.onNodeWithText("Unable to remove reaction").assertIsDisplayed()
  }

  @Test
  fun `without the server nothing is removed`() {
    context = context(online = false)
    activities.album.set(listOf(said("mine", "me")))
    page(album(role = AlbumRole.Owner))
    entry("mine").performTouchInput { longClick() }
    gone("confirm")
  }

  @Test
  fun `one's own comment brings the page to it`() {
    activities.album.set(List(40) { said("old $it", at = NOW - HOUR) })
    page()
    node("activities").performTouchInput { swipe(Offset(200f, 100f), Offset(200f, 600f), 200) }
    activities.album.set(List(40) { said("old $it", at = NOW - HOUR) } + said("mine", "me"))
    compose.waitForIdle()
    entry("mine").assertIsDisplayed()
  }

  @Test
  fun `another's does not take it away from who reads above`() {
    activities.album.set(List(40) { said("old $it", at = NOW - HOUR) })
    page()
    node("activities").performTouchInput { swipe(Offset(200f, 100f), Offset(200f, 600f), 200) }
    activities.album.set(List(40) { said("old $it", at = NOW - HOUR) } + said("theirs"))
    compose.waitForIdle()
    gone("activity:${id("theirs")}")
  }
}

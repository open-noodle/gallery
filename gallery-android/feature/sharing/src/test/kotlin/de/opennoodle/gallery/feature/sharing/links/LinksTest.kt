package de.opennoodle.gallery.feature.sharing.links

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.links.LinkDraft
import de.opennoodle.gallery.core.rest.links.LinkOptions
import de.opennoodle.gallery.core.rest.links.LinkResult
import de.opennoodle.gallery.core.rest.links.SharedLink
import de.opennoodle.gallery.feature.sharing.DAY
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.feature.sharing.FakeLinks
import de.opennoodle.gallery.feature.sharing.FakeOutlet
import de.opennoodle.gallery.feature.sharing.HOUR
import de.opennoodle.gallery.feature.sharing.InUtc
import de.opennoodle.gallery.feature.sharing.NOW
import de.opennoodle.gallery.feature.sharing.PaintedPictures
import de.opennoodle.gallery.feature.sharing.Stage
import de.opennoodle.gallery.feature.sharing.context
import de.opennoodle.gallery.feature.sharing.id
import de.opennoodle.gallery.feature.sharing.link
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `shared_link.page.dart`, `shared_link_item.dart`, `shared_link_edit.page.dart` and `shared_link_edit_consent_test.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h1400dp-mdpi")
class LinksTest {
  @get:Rule(order = 0) val zone = InUtc()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private val links = FakeLinks(link("summer", LinkOptions("Our summer", "secret", "summer", NOW + 2 * DAY), null), link("alps", LinkOptions(expiresAt = NOW - HOUR), "Alps"))
  private val outlet = FakeOutlet()
  private val search = ListSearch()
  private var context by mutableStateOf(context())
  private val opened = ArrayList<String>()
  private var left = 0

  private fun node(tag: String) = compose.onNodeWithTag(tag)
  private fun gone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)
  private fun linkTag(name: String) = "link:${id(name)}"

  // The list

  @Composable
  private fun List() = SharedLinksScreen(links, context, outlet, PaintedPictures, { opened += "$it" }, { left++ }, search = search)

  private fun list(rtl: Boolean = false) = compose.setContent {
    CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) { Stage { List() } }
  }

  @Test
  fun `it stands over the dock, whose Search searches it`() {
    val dock = PageDock()
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Stage { List() } } }
    compose.waitForIdle()
    assertTrue(dock.wanted)
  }

  @Test
  fun `each link says what it is of, what may be done and how long it is good for`() {
    list()
    node(linkTag("summer")).assertTextContains("Individual shared").assertTextContains("Our summer").assertTextContains("Expires in 2 days").assertTextContains("Download")
      .assertTextContains("EXIF").assertTextContains("Password")
    node(linkTag("alps")).assertTextContains("Alps").assertTextContains("Expired")
    gone("last-known")
    node(linkTag("summer")).performClick()
    assertEquals(listOf("${id("summer")}"), opened)
    node("back").performClick()
    assertEquals(1, left)
  }

  @Test
  fun `a search narrows them by title and description`() {
    list()
    search.follow(SearchedList.SharedLinks)
    search.set(ListQuery("our sumer"))
    node(linkTag("summer")).assertIsDisplayed()
    gone(linkTag("alps"))
    search.set(ListQuery("alps"))
    node(linkTag("alps")).assertIsDisplayed()
    gone(linkTag("summer"))
    search.set(ListQuery("xyz"))
    node("links-none").assertIsDisplayed()
  }

  @Test
  fun `none, not yet, not to be had, and as it was last`() {
    links.all.set(emptyList())
    list()
    compose.onNodeWithText("You don't have any shared links").assertIsDisplayed()
    links.all.current.value = de.opennoodle.gallery.core.api.ServerListState()
    node("skeleton").assertIsDisplayed()
    links.all.missing()
    node("offline").assertIsDisplayed()
    node("retry").performClick()
    assertEquals(1, links.all.refreshed)
    links.all.missing(AppError.Bug(null))
    compose.onNodeWithText("Failed to load shared links").assertIsDisplayed()
    links.all.stale(listOf(link("summer")), NOW - 3 * HOUR)
    compose.onNodeWithText("Offline. Last updated 3 hours ago").assertIsDisplayed()
    node(linkTag("summer")).assertIsDisplayed()
  }

  @Test
  fun `its address is copied from the menu, by a long press and by a screen reader, and shared`() {
    list()
    node("more:${id("summer")}").performClick()
    node("copy").performClick()
    assertEquals(listOf("https://photos.test/s/summer"), outlet.copied)
    compose.onNodeWithText("Copied to clipboard").assertIsDisplayed()
    node("more:${id("alps")}").performClick()
    node("share").performClick()
    assertEquals(listOf("https://photos.test/share/key-alps"), outlet.shared)
    node(linkTag("alps")).performTouchInput { longClick(Offset(200f, 20f)) }
    assertEquals("https://photos.test/share/key-alps", outlet.copied.last())
    action("summer", "Copy link")
    assertEquals(3, outlet.copied.size)
  }

  private fun action(link: String, label: String) {
    val actions = node(linkTag(link)).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
    compose.runOnUiThread { actions.single { it.label == label }.action() }
    compose.waitForIdle()
  }

  @Test
  fun `without a server's address there is none to copy`() {
    outlet.server = null
    list()
    node("more:${id("summer")}").performClick()
    node("copy").performClick()
    assertEquals(0, outlet.copied.size)
    compose.onNodeWithText("Cannot fetch the server url").assertIsDisplayed()
  }

  @Test
  fun `a link is deleted once confirmed, and the server has done it`() {
    list()
    node("more:${id("summer")}").performClick()
    node("delete").performClick()
    assertEquals(0, links.calls.size)
    node("other").performClick()
    assertEquals(0, links.calls.size)
    action("summer", "Delete")
    node("confirm").performClick()
    assertEquals(listOf<Any>(id("summer")), links.calls)
    gone(linkTag("summer"))
    links.answer = { LinkResult(AppError.Unreachable) }
    action("alps", "Delete")
    node("confirm").performClick()
    compose.onNodeWithText("Unable to delete shared link").assertIsDisplayed()
    node(linkTag("alps")).assertIsDisplayed()
  }

  @Test
  fun `the question whether to delete outlives the process`() {
    val restoration = StateRestorationTester(compose)
    restoration.setContent { Stage { List() } }
    action("summer", "Delete")
    restoration.emulateSavedInstanceStateRestore()
    node("confirm").performClick()
    assertEquals(listOf<Any>(id("summer")), links.calls)
  }

  private fun pull(link: String, by: Float, millis: Long = 600) {
    node(linkTag(link)).performTouchInput { swipe(Offset(width / 2f, 30f), Offset(width / 2f + by * width, 30f), millis) }
    compose.waitForIdle()
  }

  @Test
  fun `pulled aside far enough it asks, and comes back`() {
    list()
    val at = node(linkTag("summer")).fetchSemanticsNode().positionInRoot
    pull("summer", -.2f)
    gone("confirm")
    pull("summer", .45f)
    gone("confirm")
    pull("summer", -.48f)
    node("confirm").assertIsDisplayed()
    assertEquals(at, node(linkTag("summer")).fetchSemanticsNode().positionInRoot)
    assertEquals(0, links.calls.size)
  }

  @Test
  fun `the other way from right to left`() {
    list(rtl = true)
    pull("summer", -.48f)
    gone("confirm")
    pull("summer", .48f)
    node("confirm").assertIsDisplayed()
  }

  @Test
  fun `without the server links are there to copy, and stay`() {
    context = context(online = false)
    list()
    pull("summer", -.48f, 200)
    gone("confirm")
    node("more:${id("summer")}").performClick()
    node("delete").assertIsNotEnabled()
    node("copy").performClick()
    assertEquals(1, outlet.copied.size)
    assertTrue(node(linkTag("summer")).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().none { it.label == "Delete" })
  }

  // A new one

  private val photos = LinkDraft(listOf(id("a"), id("b")))
  private var asked = 0

  @Composable
  private fun New(draft: LinkDraft?) = NewLinkScreen(draft, links, context, outlet, { asked++ }, { left++ })

  private fun new(draft: LinkDraft? = photos) = compose.setContent { Stage { New(draft) } }

  private fun click(tag: String) = node(tag).performScrollTo().performClick()

  @Test
  fun `a link is made with what was chosen, shown and copied`() {
    new()
    node("description").performTextInput("Our trip ")
    node("password").performTextInput("pw")
    node("slug").performTextInput("trip")
    click("upload")
    click("expiry:Day")
    compose.onNodeWithText("Dec 2, 2026", substring = true).assertIsDisplayed()
    click("create")
    val sent = links.calls.single() as LinkDraft
    assertEquals(photos.assets, sent.assets)
    assertEquals(LinkOptions("Our trip", "pw", "trip", NOW + DAY, allowUpload = true), sent.options)
    assertEquals("the domain of links may be new", 1, asked)
    node("ready").assertIsDisplayed()
    assertEquals(listOf("https://photos.test/share/key-new"), outlet.copied)
    node("address").performClick()
    assertEquals(2, outlet.copied.size)
    node("share-link").performClick()
    assertEquals(listOf("https://photos.test/share/key-new"), outlet.shared)
    node("done").performClick()
    assertEquals(1, left)
  }

  @Test
  fun `there is no download without metadata, and it comes back with it`() {
    new()
    node("download").performScrollTo().assertIsOn()
    click("metadata")
    node("download").assertIsOff().assertIsNotEnabled()
    click("metadata")
    node("download").assertIsOn().assertIsEnabled()
  }

  @Test
  fun `a new link never expires until one says when`() {
    new()
    node("expiry:Never").performScrollTo().assertIsSelected()
    node("expires").assertTextContains("Expires ∞")
    click("expiry:Year")
    node("expiry:Year").assertIsSelected()
    click("expiry:Never")
    click("create")
    assertEquals(null, (links.calls.single() as LinkDraft).options.expiresAt)
  }

  @Test
  fun `a time is chosen from a calendar and a clock`() {
    new()
    click("expiry-time")
    node("date").performClick()
    node("time").performClick()
    // In a week, at noon, unless one says otherwise.
    val at = java.time.Instant.ofEpochMilli(NOW + 7 * DAY).atZone(java.time.ZoneId.systemDefault()).toLocalDate().atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    click("create")
    assertEquals(at, (links.calls.single() as LinkDraft).options.expiresAt)
  }

  @Test
  fun `a refused address says so at its field, until it is changed`() {
    links.answer = { LinkResult(AppError.Validation("Failed to save shared link")) }
    new()
    node("slug").performTextInput("taken")
    click("create")
    compose.onNodeWithText("This custom URL is already in use").performScrollTo().assertIsDisplayed()
    gone("problem")
    node("slug").performTextInput("2")
    compose.onAllNodesWithTag("ready").assertCountEquals(0)
    compose.onNodeWithText("Access this shared link with a custom URL name").assertIsDisplayed()
    node("slug").performTextInput("/x")
    compose.onNodeWithText("Warning: a custom URL name with a forward slash may not behave as you expect.").assertIsDisplayed()
  }

  @Test
  fun `what went wrong is said, and what was typed stays`() {
    links.answer = { LinkResult(AppError.Validation("no")) }
    new()
    node("description").performTextInput("kept")
    click("create")
    node("problem").performScrollTo().assertTextContains("Error while creating shared link")
    node("description").assertTextContains("kept")
    links.answer = { LinkResult(AppError.Unreachable) }
    click("create")
    node("problem").performScrollTo().assertTextContains("needs the server", substring = true)
  }

  @Test
  fun `a tap too many makes one link`() {
    links.answer = null
    new()
    click("create")
    click("create")
    assertEquals(1, links.calls.size)
    links.waiting.single().complete(LinkResult(null, link("new")))
    compose.waitForIdle()
    node("ready").assertIsDisplayed()
  }

  @Test
  fun `without the server nothing is made, and it comes back without leaving`() {
    context = context(online = false)
    new()
    node("create").performScrollTo().assertIsNotEnabled()
    node("needs-server").assertIsDisplayed()
    context = context()
    compose.waitForIdle()
    node("create").performScrollTo().assertIsEnabled()
    gone("needs-server")
  }

  @Test
  fun `in read-only mode the page goes`() {
    context = context(readOnly = true)
    new()
    compose.waitForIdle()
    assertEquals(1, left)
  }

  @Test
  fun `what was typed, and the link that was made, outlive the process`() {
    val restoration = StateRestorationTester(compose)
    restoration.setContent { Stage { New(photos) } }
    node("description").performTextInput("kept")
    click("metadata")
    click("expiry:Week")
    restoration.emulateSavedInstanceStateRestore()
    node("description").assertTextContains("kept")
    node("metadata").performScrollTo().assertIsOff()
    node("expiry:Week").performScrollTo().assertIsSelected()
    click("create")
    restoration.emulateSavedInstanceStateRestore()
    node("address").assertTextContains("https://photos.test/share/key-new")
    assertEquals(1, links.calls.size)
  }

  private val space = id("space")

  @Test
  fun `it warns, with a count, when the photos include other members'`() {
    new(photos.copy(space = space, contributed = 2))
    node("contributed").assertTextContains("2 photos in this link were contributed by other members", substring = true)
    node("create").performScrollTo().assertIsEnabled()
  }

  @Test
  fun `it does not warn when all of them are the creator's`() {
    new(photos.copy(space = space))
    gone("contributed")
  }

  @Test
  fun `it warns without a count of an album of a space`() {
    new(LinkDraft(emptyList(), id("album"), space))
    node("contributed").assertTextContains("This album is in a shared space", substring = true)
  }

  @Test
  fun `it does not warn outside a space`() {
    new(photos)
    gone("contributed")
    compose.onNodeWithText("Let anyone with the link see the selected photo(s)").assertIsDisplayed()
  }

  @Test
  fun `an album's link says what it is of`() {
    new(LinkDraft(emptyList(), id("album")))
    gone("contributed")
    compose.onNodeWithText("Let anyone with the link see photos and people in this album.").assertIsDisplayed()
  }

  @Test
  fun `a server without such links leaves others' photos out, and says so`() {
    links.knowsSpaces = false
    new(photos.copy(space = space, contributed = 1))
    gone("contributed")
    node("left-out").assertIsDisplayed()
    compose.onNodeWithText("1 selected photo is owned by another member and will not be included").assertIsDisplayed()
    node("create").performScrollTo().assertIsEnabled()
  }

  @Test
  fun `and makes none of nothing`() {
    links.knowsSpaces = false
    new(photos.copy(space = space, contributed = 2))
    node("nothing-owned").assertIsDisplayed()
    node("create").performScrollTo().assertIsNotEnabled()
  }

  @Test
  fun `while the photos are read there is nothing to choose`() {
    new(null)
    node("skeleton").assertIsDisplayed()
    gone("create")
  }

  // One there is

  @Composable
  private fun Edit(name: String) = EditLinkScreen(id(name), links, context, outlet, { left++ })

  private fun edit(name: String = "summer") = compose.setContent { Stage { Edit(name) } }

  @Test
  fun `a link shows what it has, and sends what was changed`() {
    edit()
    node("description").assertTextContains("Our summer")
    node("slug").assertTextContains("summer")
    node("address").assertTextContains("https://photos.test/s/summer")
    node("description").performTextInput("New: ")
    click("upload")
    click("save")
    val (link, options) = links.calls.single() as Pair<*, *>
    assertEquals(links.all.state.value.value!![0], link)
    assertEquals(LinkOptions("New: Our summer", "secret", "summer", NOW + 2 * DAY, allowUpload = true), options)
    assertEquals(1, left)
  }

  @Test
  fun `the password is hidden until asked for`() {
    edit()
    node("password").assertTextContains("••••••")
    node("password-shown").performClick()
    node("password").assertTextContains("secret")
  }

  @Test
  fun `what is changed elsewhere meanwhile is not taken back`() {
    edit()
    links.all.set(listOf(link("summer", LinkOptions("Theirs", "secret", "summer", NOW + 2 * DAY))))
    compose.waitForIdle()
    click("upload")
    click("save")
    val (link, options) = links.calls.single() as Pair<*, *>
    assertEquals("what is different is from what was there", "Our summer", (link as SharedLink).options.description)
    assertEquals("Our summer", (options as LinkOptions).description)
  }

  @Test
  fun `a failure stays on the page`() {
    links.answer = { LinkResult(AppError.Validation("no")) }
    edit()
    click("save")
    node("problem").performScrollTo().assertTextContains("Failed to edit shared link")
    assertEquals(0, left)
    links.answer = { LinkResult(AppError.Validation("Failed to save shared link")) }
    click("save")
    compose.onNodeWithText("This custom URL is already in use").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `it is deleted once confirmed, and the page goes with it`() {
    edit()
    click("delete")
    node("other").performClick()
    assertEquals(0, links.calls.size)
    click("delete")
    node("confirm").performClick()
    compose.waitForIdle()
    assertEquals(listOf<Any>(id("summer")), links.calls)
    assertEquals(1, left)
    gone("gone")
  }

  @Test
  fun `one that is gone says so`() {
    edit("nowhere")
    node("gone").assertIsDisplayed()
    links.all.missing()
    node("offline").assertIsDisplayed()
  }

  @Test
  fun `without the server it is there to copy, and nothing to change`() {
    context = context(online = false)
    links.all.stale(listOf(link("summer", LinkOptions("Our summer"))), NOW - HOUR)
    edit()
    for (tag in listOf("description", "password", "slug", "metadata", "download", "upload", "expiry:Day", "expiry-time", "save", "delete")) node(tag).performScrollTo().assertIsNotEnabled()
    node("copy-link").performScrollTo().performClick()
    assertEquals(listOf("https://photos.test/share/key-summer"), outlet.copied)
    assertFalse(links.calls.any())
  }

  @Test
  fun `a time that has passed is shown as it is`() {
    edit("alps")
    node("expires").performScrollTo().assertTextContains("Dec 1, 2026", substring = true)
    gone("problem")
  }
}

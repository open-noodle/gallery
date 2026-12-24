package de.opennoodle.gallery.feature.sharing.partners

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.feature.sharing.FakeCollections
import de.opennoodle.gallery.feature.sharing.FakeTimelines
import de.opennoodle.gallery.feature.sharing.PaintedPictures
import de.opennoodle.gallery.feature.sharing.Stage
import de.opennoodle.gallery.feature.sharing.context
import de.opennoodle.gallery.feature.sharing.id
import de.opennoodle.gallery.feature.sharing.partner
import de.opennoodle.gallery.feature.sharing.sharingRows
import de.opennoodle.gallery.ui.design.components.LibraryRowItem
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.PageDock
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** `partner_page_test.dart`, `partner_action_test.dart`, `partner_detail.page.dart` and the rows of `library.page.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h900dp-mdpi")
class PartnersTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val collections = FakeCollections()
  private var context by mutableStateOf(context())
  private val opened = ArrayList<String>()
  private var left = 0
  private val search = ListSearch()

  private fun node(tag: String) = compose.onNodeWithTag(tag)
  private fun gone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  // Who shares with whom

  @Composable
  private fun List() = PartnersScreen(collections, context, PaintedPictures, { opened += "$it" }, { left++ }, search = search)

  private fun list(vararg with: String, by: kotlin.collections.List<String> = emptyList()) {
    collections.known.value = Partners(with.map { partner(it) }, by.map { partner(it) })
    compose.setContent { Stage { List() } }
  }

  @Test
  fun `it stands over the dock, whose Search searches it`() {
    val dock = PageDock()
    compose.setContent { CompositionLocalProvider(LocalPageDock provides dock) { Stage { List() } } }
    compose.waitForIdle()
    assertTrue(dock.wanted)
  }

  @Test
  fun `nobody yet, with a way to begin`() {
    list()
    compose.onNodeWithText("Your photos are not yet shared with any partner.").assertIsDisplayed()
    node("add-first").performClick()
    node("nobody").assertIsDisplayed()
  }

  @Test
  fun `a row for each, with name and address, and a way to remove each`() {
    list("Ann", "Ben")
    for (name in listOf("Ann", "Ben")) {
      compose.onNodeWithText(name).assertIsDisplayed()
      compose.onNodeWithText("${name.lowercase()}@test.local").assertIsDisplayed()
      node("remove:${id(name)}").assertIsEnabled()
    }
    gone("by:${id("Ann")}")
    node("back").performClick()
    assertEquals(1, left)
  }

  @Test
  fun `those who share are there to open, also where one shares with nobody`() {
    list(by = listOf("Zoe"))
    compose.onNodeWithText("Your photos are not yet shared with any partner.").assertIsDisplayed()
    node("add-first").assertIsEnabled()
    compose.onNodeWithText("Zoe's photos").performClick()
    assertEquals(listOf("${id("Zoe")}"), opened)
    gone("remove:${id("Zoe")}")
  }

  @Test
  fun `a search narrows both sides by name or address`() {
    list("Ann", "Ben", by = listOf("Zoe"))
    search.follow(SearchedList.Partners)
    search.set(ListQuery("ben"))
    node("with:${id("Ben")}").assertIsDisplayed()
    gone("with:${id("Ann")}")
    gone("by:${id("Zoe")}")
    search.set(ListQuery("zoe@test"))
    node("by:${id("Zoe")}").assertIsDisplayed()
    gone("add-first")
    search.set(ListQuery("xyz"))
    node("partners-none").assertIsDisplayed()
    search.follow(null)
    node("with:${id("Ann")}").assertIsDisplayed()
  }

  @Test
  fun `before they are read there is nothing to say`() {
    collections.known.value = null
    compose.setContent { Stage { List() } }
    node("skeleton").assertIsDisplayed()
  }

  private fun users(vararg names: String) = collections.users.set(names.map { ServerUser(id(it), it, "$it@test.local") })

  @Test
  fun `the one who is chosen is added, once the server has said so`() {
    users("Ann", "Ben", "me", "Zoe")
    list("Ben")
    node("add").performClick()
    gone("candidate:${id("me")}")
    gone("candidate:${id("Ben")}")
    node("candidate:${id("Zoe")}").assertIsDisplayed()
    node("candidate:${id("Ann")}").performClick()
    assertEquals(listOf<CollectionChange>(CollectionChange.AddPartner(id("Ann"))), collections.changes)
    gone("candidates")
    compose.onAllNodesWithText("Ann").assertCountEquals(0)
    collections.known.value = Partners(listOf(partner("Ann"), partner("Ben")), emptyList())
    compose.onNodeWithText("Ann").assertIsDisplayed()
  }

  @Test
  fun `nobody is added when it is dismissed`() {
    users("Ann")
    list()
    node("add").performClick()
    node("close").performClick()
    gone("candidates")
    assertEquals(0, collections.changes.size)
  }

  @Test
  fun `the people to choose from may be on their way, or not to be had`() {
    list("Ben")
    collections.users.current.value = ServerListState()
    node("add").performClick()
    node("skeleton").assertIsDisplayed()
    collections.users.missing()
    node("offline").assertIsDisplayed()
  }

  @Test
  fun `one is removed once confirmed`() {
    list("Ann", "Ben")
    node("remove:${id("Ann")}").performClick()
    compose.onNodeWithText("Ann will no longer be able to access your photos.").assertIsDisplayed()
    node("other").performClick()
    assertEquals(0, collections.changes.size)
    node("remove:${id("Ann")}").performClick()
    node("confirm").assertTextEquals("Remove").performClick()
    assertEquals(listOf<CollectionChange>(CollectionChange.RemovePartner(id("Ann"))), collections.changes)
  }

  @Test
  fun `what the server refuses is said`() {
    collections.answer = AppError.Validation("no")
    users("Ann")
    list("Ben")
    node("add").performClick()
    node("candidate:${id("Ann")}").performClick()
    compose.onNodeWithText("Unable to add partners").assertIsDisplayed()
    node("remove:${id("Ben")}").performClick()
    node("confirm").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Unable to remove partner").assertIsDisplayed()
  }

  @Test
  fun `without the server they are there to see, and to open`() {
    context = context(online = false)
    list("Ann", by = listOf("Zoe"))
    node("add").assertIsNotEnabled()
    node("remove:${id("Ann")}").assertIsNotEnabled()
    node("needs-server").assertIsDisplayed()
    node("by:${id("Zoe")}").assertIsEnabled()
    context = context()
    compose.waitForIdle()
    node("add").assertIsEnabled()
  }

  @Test
  fun `in read-only mode nothing is offered`() {
    context = context(readOnly = true)
    list("Ann")
    gone("add")
    gone("remove:${id("Ann")}")
  }

  @Test
  fun `a question that was open is asked again after the process was gone`() {
    collections.known.value = Partners(listOf(partner("Ann")), emptyList())
    val restoration = StateRestorationTester(compose)
    restoration.setContent { Stage { List() } }
    node("remove:${id("Ann")}").performClick()
    restoration.emulateSavedInstanceStateRestore()
    node("confirm").performClick()
    assertEquals(listOf<CollectionChange>(CollectionChange.RemovePartner(id("Ann"))), collections.changes)
  }

  // One's photos

  private var timelines = FakeTimelines(7)
  private val seen = ArrayList<Int>()

  private fun page(shown: Boolean = false, host: TimelineHost = PlainTimeline(PaintedPictures)) {
    collections.known.value = Partners(emptyList(), listOf(partner("Zoe", shown)))
    compose.setContent { Stage { PartnerScreen(id("Zoe"), collections, timelines, context, host, { left++ }) } }
  }

  @Test
  fun `the photos of the partner, under their name`() {
    page()
    compose.onNodeWithText("Zoe").assertIsDisplayed()
    assertEquals(listOf<TimelineScope>(TimelineScope.Partner(id("Zoe"))), timelines.opened)
    compose.onAllNodesWithTag("tile").assertCountEquals(7)
    node("in-timeline").assertIsOff().assertTextContains("Show photos and videos from this user in your timeline")
  }

  @Test
  fun `whatever draws them gets the timeline and the choice to put above`() {
    page(host = { source, snapshot, _, header ->
      seen += snapshot.size
      header()
      Text("${source.scope}")
    })
    assertEquals(7, seen.last())
    node("in-timeline").assertIsDisplayed()
    gone("grid")
  }

  @Test
  fun `the choice changes when the server has taken it`() {
    val gate = CompletableDeferred<CollectionResult>()
    collections.gate = gate
    page()
    node("in-timeline").performClick()
    assertEquals(listOf<CollectionChange>(CollectionChange.ShowPartnerInTimeline(id("Zoe"), true)), collections.changes)
    node("in-timeline").assertIsOff().assertIsNotEnabled()
    collections.known.value = Partners(emptyList(), listOf(partner("Zoe", true)))
    gate.complete(CollectionResult())
    compose.waitForIdle()
    node("in-timeline").assertIsOn().assertIsEnabled()
    collections.gate = null
    node("in-timeline").performClick()
    assertEquals(CollectionChange.ShowPartnerInTimeline(id("Zoe"), false), collections.changes.last())
  }

  @Test
  fun `a refusal is said, and nothing changes`() {
    collections.answer = AppError.Forbidden
    page(shown = true)
    node("in-timeline").performClick()
    compose.onNodeWithText("The timeline setting could not be changed").assertIsDisplayed()
    node("in-timeline").assertIsOn().assertIsEnabled()
  }

  @Test
  fun `without the server the photos are there, and the choice is not to be changed`() {
    context = context(online = false)
    page()
    compose.onAllNodesWithTag("tile").assertCountEquals(7)
    node("in-timeline").assertIsNotEnabled().assertTextContains("Changes need the server")
    context = context(readOnly = true)
    compose.waitForIdle()
    gone("in-timeline")
  }

  @Test
  fun `none, not yet, and not to be read`() {
    timelines = FakeTimelines(0)
    page()
    node("empty").assertIsDisplayed()
    node("in-timeline").assertIsDisplayed()
    timelines.state.value = TimelineState.Loading
    compose.waitForIdle()
    node("skeleton").assertIsDisplayed()
    timelines.state.value = TimelineState.Failed(IllegalStateException())
    compose.waitForIdle()
    node("failed").assertIsDisplayed()
  }

  @Test
  fun `one who does not share any more is not shown`() {
    page()
    collections.known.value = Partners(listOf(partner("Zoe")), emptyList())
    compose.waitForIdle()
    node("gone").assertIsDisplayed()
    gone("grid")
    gone("in-timeline")
  }

  @Test
  fun `a timeline that was opened is closed`() {
    var there by mutableStateOf(true)
    collections.known.value = Partners(emptyList(), listOf(partner("Zoe")))
    compose.setContent { Stage { if (there) PartnerScreen(id("Zoe"), collections, timelines, context, PlainTimeline(PaintedPictures), { }) } }
    compose.waitForIdle()
    there = false
    compose.waitForIdle()
    assertEquals(1 to 1, timelines.opened.size to timelines.closed)
  }

  // Library

  @Test
  fun `Library has links, partners, and the photos of each who shares`() {
    val rows = sharingRows(collections.partners, PaintedPictures)
    collections.known.value = Partners(listOf(partner("Ann")), listOf(partner("Ben"), partner("Zoe")))
    val to = ArrayList<Route>()
    compose.setContent { Stage { androidx.compose.foundation.layout.Column { for (row in rows.rows()) LibraryRowItem(row, { to += it }) } } }
    for (text in listOf("Shared links", "Partners", "Ben's photos", "Zoe's photos")) compose.onNodeWithText(text).performClick()
    assertEquals(listOf(Route.SharedLinks, Route.Partners, Route.Partner(id("Ben")), Route.Partner(id("Zoe"))), to)
    collections.known.value = Partners.None
    compose.waitForIdle()
    compose.onAllNodesWithText("Ben's photos").assertCountEquals(0)
    compose.onAllNodesWithText("Ann's photos").assertCountEquals(0)
  }
}

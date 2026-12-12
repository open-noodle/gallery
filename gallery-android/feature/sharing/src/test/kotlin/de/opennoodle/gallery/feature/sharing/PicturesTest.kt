package de.opennoodle.gallery.feature.sharing

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.links.LinkDraft
import de.opennoodle.gallery.core.rest.links.LinkOptions
import de.opennoodle.gallery.feature.sharing.activity.ActivityHooks
import de.opennoodle.gallery.feature.sharing.activity.ActivityScreen
import de.opennoodle.gallery.feature.sharing.links.EditLinkScreen
import de.opennoodle.gallery.feature.sharing.links.NewLinkScreen
import de.opennoodle.gallery.feature.sharing.links.SharedLinksScreen
import de.opennoodle.gallery.feature.sharing.partners.PartnerScreen
import de.opennoodle.gallery.feature.sharing.partners.PartnersScreen
import de.opennoodle.gallery.feature.sharing.partners.PlainTimeline
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h2000dp-mdpi")
class PicturesTest {
  @get:Rule(order = 0) val zone = InUtc()
  @get:Rule(order = 1) val compose = createComposeRule()

  private val phone = DpSize(412.dp, 915.dp)
  private val tablet = DpSize(1280.dp, 800.dp)

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(
    name: String, size: DpSize = phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", before: () -> Unit = {}, content: @Composable () -> Unit,
  ) {
    compose.setContent {
      DeviceConfigurationOverride(
        DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
          DeviceConfigurationOverride.Locales(LocaleList(language)) then
          DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
      ) { Stage(dark, haptics = false) { Box(Modifier.testTag("window")) { content() } } }
    }
    compose.waitForIdle()
    before()
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  // Links

  private val links = FakeLinks(
    link("summer", LinkOptions("Our summer at the lake, for the grandparents", "secret", "summer", NOW + 2 * DAY, allowUpload = true)),
    link("alps", LinkOptions(expiresAt = NOW - HOUR, allowDownload = false), "Alps 2026"), link("plain", LinkOptions(allowDownload = false, showMetadata = false)),
    link("party", LinkOptions("Who comes?", expiresAt = NOW + 5 * HOUR), "Birthday party"),
  )
  private val outlet = FakeOutlet()

  @Composable
  private fun List() = SharedLinksScreen(links, context(), outlet, PaintedPictures, {}, {})

  @Test fun links() = picture("links") { List() }

  @Test fun linksDark() = picture("links-dark", dark = true) { List() }

  @Test fun linksRightToLeft() = picture("links-rtl", language = "ar") { List() }

  @Test fun linksLargestFont() = picture("links-font-200", fontScale = 2f, language = "de") { List() }

  @Test fun linksOnTablet() = picture("links-tablet", tablet) { List() }

  @Test fun linksLastKnown() = links.all.stale(links.all.state.value.value!!.take(2), NOW - 3 * HOUR).let { picture("links-last-known") { List() } }

  @Test fun linksNone() = links.all.set(emptyList()).let { picture("links-none") { List() } }

  @Test fun linksOffline() = links.all.missing().let { picture("links-offline") { List() } }

  @Test fun linksFailed() = links.all.missing(AppError.Bug(null)).let { picture("links-failed", dark = true) { List() } }

  private val photos = LinkDraft(listOf(id("a"), id("b")), null, id("space"), 1)

  @Composable
  private fun New() = NewLinkScreen(photos, links, context(), outlet, {}, {})

  @Test fun newLink() = picture("link-new") { New() }

  @Test fun newLinkDark() = picture("link-new-dark", dark = true) { New() }

  @Test fun newLinkLargestFont() = picture("link-new-font-200", DpSize(412.dp, 1900.dp), fontScale = 2f, language = "de") { New() }

  @Test fun newLinkRightToLeft() = picture("link-new-rtl", language = "ar") { New() }

  @Test fun newLinkLying() = picture("link-new-lying", DpSize(915.dp, 412.dp)) { New() }

  @Test fun newLinkReady() = picture("link-ready", before = { compose.onNodeWithTag("create").performClick() }) { NewLinkScreen(LinkDraft(listOf(id("a"))), links, context(), outlet, {}, {}) }

  @Test fun editLink() = picture("link-edit") { EditLinkScreen(id("summer"), links, context(), outlet, {}) }

  @Test fun editLinkOffline() = picture("link-edit-offline", DpSize(412.dp, 1100.dp)) { EditLinkScreen(id("summer"), links, context(online = false), outlet, {}) }

  @Test fun editLinkOnTablet() = picture("link-edit-tablet", tablet, dark = true) { EditLinkScreen(id("alps"), links, context(), outlet, {}) }

  // Partners

  private val collections = FakeCollections().apply {
    known.value = Partners(listOf(partner("Anna Berg"), partner("Konstantin Alexander von Hohenstein")), listOf(partner("Zoe", shown = true), partner("Ben")))
  }

  @Composable
  private fun Partners() = PartnersScreen(collections, context(), PaintedPictures, {}, {})

  @Test fun partners() = picture("partners") { Partners() }

  @Test fun partnersDark() = picture("partners-dark", dark = true) { Partners() }

  @Test fun partnersRightToLeft() = picture("partners-rtl", language = "ar") { Partners() }

  @Test fun partnersLargestFont() = picture("partners-font-200", fontScale = 2f, language = "de") { Partners() }

  @Test fun partnersOffline() = picture("partners-offline") { PartnersScreen(collections, context(online = false), PaintedPictures, {}, {}) }

  @Test fun partnersNone() {
    collections.known.value = Partners.None
    picture("partners-none") { Partners() }
  }

  @Composable
  private fun Partner(online: Boolean = true) = PartnerScreen(id("Zoe"), collections, FakeTimelines(40), context(online), PlainTimeline(PaintedPictures), {})

  @Test fun partner() = picture("partner") { Partner() }

  @Test fun partnerOffline() = picture("partner-offline", dark = true) { Partner(false) }

  @Test fun partnerRightToLeft() = picture("partner-rtl", language = "ar") { Partner() }

  @Test fun partnerLargestFont() = picture("partner-font-200", fontScale = 2f, language = "de") { Partner() }

  @Test fun partnerOnTablet() = picture("partner-tablet", tablet) { Partner() }

  // Activity

  private val activities = FakeActivities().apply {
    album.set(
      listOf(
        said("What a view!", at = NOW - 30 * DAY), liked("ben", NOW - 3 * DAY), said("This one is my favorite of the whole trip, can you send it to me in full size?", asset = "1", at = NOW - 2 * DAY),
        said("Of course", "me", NOW - 2 * HOUR), liked("eve", NOW - HOUR, "3"), said("Thanks", "me", NOW - 10_000),
      ),
    )
    photo.set(listOf(liked("ben", asset = "3"), said("Where was that?", asset = "3"), said("Near the hut", "me", asset = "3"), liked("me", asset = "3")))
    collections.details[id("album")] = MutableStateFlow(album("Alps 2026", AlbumRole.Owner))
  }

  @Composable
  private fun Activity(asset: String? = null, online: Boolean = true) = ActivityScreen(
    id("album"), asset?.let(::id), collections, activities, context(online), PaintedPictures, ActivityHooks({ "IMG_2031.jpg" }), {},
  )

  @Test fun activity() = picture("activity") { Activity() }

  @Test fun activityDark() = picture("activity-dark", dark = true) { Activity() }

  @Test fun activityRightToLeft() = picture("activity-rtl", language = "ar") { Activity() }

  @Test fun activityLargestFont() = picture("activity-font-200", fontScale = 2f, language = "de") { Activity() }

  @Test fun activityOfPhoto() = picture("activity-photo") { Activity("3") }

  @Test fun activityOnTablet() = picture("activity-tablet", tablet) { Activity() }

  @Test fun activityLying() = picture("activity-lying", DpSize(915.dp, 412.dp)) { Activity("3") }

  @Test fun activityOffline() = activities.album.stale(activities.album.state.value.value!!.take(3), NOW - DAY).let { picture("activity-last-known") { Activity(online = false) } }

  @Test fun activityNone() = activities.album.set(emptyList()).let { picture("activity-none") { Activity() } }
}

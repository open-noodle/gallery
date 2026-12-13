package de.opennoodle.gallery.feature.shell

import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.SearchAt
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.DpSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.account.Usage
import de.opennoodle.gallery.core.rest.connect.VersionNotice
import de.opennoodle.gallery.feature.shell.account.AccountActions
import de.opennoodle.gallery.feature.shell.account.AccountContent
import de.opennoodle.gallery.feature.shell.account.AccountLink
import de.opennoodle.gallery.feature.shell.account.AccountState
import de.opennoodle.gallery.ui.design.shell.TabTitle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The states as they look: phone, tablet, lying down, right to left, dark, largest font. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  private val stage = ShellStage().apply {
    hasSearch = true
    display = options()
  }

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String) {
    compose.waitForIdle()
    // Letters come out a shade different on another machine, and the whole is the same.
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun shell(
    name: String,
    size: DpSize = Phone,
    dark: Boolean = false,
    fontScale: Float = 1f,
    language: String = "en",
    then: () -> Unit = {},
  ) {
    compose.setContent { Window(size, dark, fontScale, language) { stage.Show() } }
    compose.waitForIdle()
    then()
    picture(name)
  }

  private fun fold() = compose.onNodeWithTag("list:Photos").performTouchInput { swipe(center, center + Offset(0f, -300f), 400) }

  @Test fun phone() = shell("phone") { stage.hosts.getValue(Tab.Photos).title = TabTitle("3 March", "2025") }

  @Test fun phoneFolded() = shell("phone-folded") { fold() }

  @Test fun phoneDark() = shell("phone-dark", dark = true) { stage.display = stage.options(narrowed = true) }

  /** The Library scrolled: photos under the header, which is white and has no band of its own. */
  @Test fun phoneOverPhotos() = shell("phone-over-photos", dark = true) {
    stage.hosts.getValue(Tab.Photos).title = TabTitle("3 March", "2025")
    stage.hosts.getValue(Tab.Photos).overPhotos = true
  }

  @Test fun phoneAsShippedNow() {
    stage.hasSearch = false
    stage.display = null
    shell("phone-without-search") { fold() }
  }

  @Test fun phoneRightToLeft() = shell("phone-rtl", language = "ar") { stage.connection = Connection.Offline }

  @Test fun phoneRightToLeftFolded() = shell("phone-rtl-folded", language = "ar") { fold() }

  @Test fun phoneLargestFont() = shell("phone-font-200", fontScale = 2f, language = "de") { stage.connection = Connection.Offline }

  /** The narrowest phone at the largest font: the bar as it came, five places with Search, each name in its place. */
  @Test fun narrowestLargestFont() = shell("phone-320-font-200", DpSize(320.dp, 640.dp), fontScale = 2f, language = "de")

  @Test fun phoneReadOnly() {
    stage.readOnly = true
    shell("phone-read-only")
  }

  @Test fun phoneBackup() {
    stage.backup = BackupSlot(BackupBadge.Failing, "") { }
    stage.connection = Connection.NeedsAttention
    shell("phone-attention")
  }

  @Test fun phoneOtherTab() {
    stage.navigation = Navigation(Tab.Library)
    shell("phone-library")
  }

  @Test fun phoneSearch() {
    stage.navigation = Navigation(search = SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}"))
    shell("phone-search")
  }

  @Test fun lying() = shell("lying", PhoneLying)

  @Test fun lyingRightToLeft() = shell("lying-rtl", PhoneLying, dark = true, language = "ar")

  @Test fun lyingLargestFont() = shell("lying-font-200", PhoneLying, fontScale = 2f, language = "de")

  @Test fun tablet() = shell("tablet", Tablet) { fold() }

  @Test fun tabletLying() = shell("tablet-lying", DpSize(Tablet.height, Tablet.width), dark = true)

  /** Searching on a tablet: the steady bar has left, as on phones, and nothing stands under the field. */
  @Test fun tabletSearch() {
    stage.navigation = Navigation(search = SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}"))
    shell("tablet-search", Tablet)
  }

  // The account sheet

  private val account = AccountState(
    "Anna Beispiel", "anna@example.org", "pink", null, Policy(), ServerLink("https://photos.example.org", ServerState.Reachable),
    Usage("48.0 GiB", "100.0 GiB", .48f), "0.1.0 build.1", "5.11.1", "5.12.0", VersionNotice.ServerOutOfDate,
  )

  private fun sheet(name: String, state: AccountState = account, dark: Boolean = false, fontScale: Float = 1f, language: String = "en") {
    compose.setContent {
      Window(Phone, dark, fontScale, language) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) { Account(state) }
      }
    }
    picture(name)
  }

  @Composable
  private fun Account(state: AccountState) = AccountContent(
    state,
    object : AccountActions {
      override fun setPicture(photo: android.net.Uri) = Unit
      override fun toggleReadOnly() = Unit
      override fun approveNetwork() = Unit
      override fun open(route: Route) = Unit
      override fun view(link: AccountLink) = Unit
      override fun signOut() = Unit
    },
    {},
    // The sides the sheet gives it.
    Modifier.padding(horizontal = 24.dp),
  )

  @Test fun account() = sheet("account")

  @Test fun accountDark() = sheet("account-dark", account.copy(policy = Policy(readOnly = true), notice = null), dark = true)

  @Test fun accountRightToLeft() = sheet("account-rtl", account.copy(link = ServerLink("https://photos.example.org", ServerState.Unreachable)), language = "ar")

  @Test fun accountLargestFont() = sheet("account-font-200", fontScale = 2f, language = "de")
}

package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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
import de.opennoodle.gallery.core.api.AddressCheck
import de.opennoodle.gallery.core.api.AddressSettings
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.HashCounts
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.api.Inspected
import de.opennoodle.gallery.core.api.KnownAddress
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.StoredFacts
import de.opennoodle.gallery.core.api.StoredIn
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.SyncedCounts
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId

/** The pages of the settings. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1700dp-mdpi")
class MorePicturesTest {
  @get:Rule val compose = createComposeRule()

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(
    name: String, size: DpSize = DpSize(412.dp, 1400.dp), dark: Boolean = false, fontScale: Float = 1f, language: String = "en", wide: Route? = null, content: @Composable (onBack: (() -> Unit)?) -> Unit,
  ) {
    compose.setContent {
      DeviceConfigurationOverride(
        DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
          DeviceConfigurationOverride.Locales(LocaleList(language)) then
          DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
      ) {
        ProvideStrings(rememberStringsLoader()) {
          CompositionLocalProvider(LocalHaptics provides Haptics(null)) {
            GalleryTheme(AppSettings(colorfulInterface = !dark).themeSettings) {
              Box(Modifier.testTag("window")) { if (wide != null) SettingsScreen({}, {}, beside = true, section = wide) { content(null) } else content { } }
            }
          }
        }
      }
    }
    compose.waitForIdle()
    // Each picture loads on its own: wait for all of them, not for the first.
    if (name.startsWith("whats-new")) compose.waitUntil(10_000) { compose.onAllNodesWithTag("feature-picture").fetchSemanticsNodes().size == WhatsNew.highlights.size }
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private val off = NetworkingState(ServerLink("https://photos.example.org", ServerState.Reachable), AddressSettings(), emptyMap(), WifiAccess(false, false))
  private val on = NetworkingState(
    ServerLink("http://192.168.1.20:2283", ServerState.Reachable),
    AddressSettings(
      true, true, "Home", KnownAddress(1, "http://192.168.1.20:2283"),
      listOf(KnownAddress(2, "https://photos.example.org"), KnownAddress(3, "https://a-rather-long-name.of-a-vpn.example.net:8443/gallery"), KnownAddress(4, "https://old.example.org")),
    ),
    mapOf(1 to AddressCheck.Works, 2 to AddressCheck.Works, 3 to AddressCheck.Checking, 4 to AddressCheck.Unreachable), WifiAccess(inFront = true, always = false),
  )

  private val networkingActions = object : NetworkingActions {
    override fun setEnabled(on: Boolean) = Unit
    override fun disclose() = Unit
    override fun refreshAccess() = Unit
    override fun openAppSettings() = Unit
    override fun openLocationSettings() = Unit
    override fun setWifi(name: String) = Unit
    override fun isAddress(text: String) = true
    override fun savable(text: String) = text
    override fun setLocal(text: String?) = Unit
    override fun addExternal(text: String) = Unit
    override fun changeExternal(id: Int, text: String) = Unit
    override fun removeExternal(id: Int) = Unit
    override fun moveExternal(id: Int, to: Int) = Unit
    override fun check(id: Int, yes: AddressCheck.Question?) = Unit
    override fun openHeaders(id: Int) = Unit
    override fun useCurrent() = Unit
  }

  @Test fun networkingOff() = picture("networking-off") { NetworkingScreen(off, networkingActions, it) }

  @Test fun networking() = picture("networking") { NetworkingScreen(on, networkingActions, it) }

  @Test fun networkingDark() = picture("networking-dark", dark = true) { NetworkingScreen(on, networkingActions, it) }

  @Test fun networkingRightToLeft() = picture("networking-rtl", language = "ar") { NetworkingScreen(on, networkingActions, it) }

  @Test fun networkingLargestFont() = picture("networking-font-200", DpSize(412.dp, 1690.dp), fontScale = 2f, language = "de") {
    NetworkingScreen(on.copy(access = WifiAccess(false, false)), networkingActions, it)
  }

  @Test fun networkingBeside() = picture("networking-two-panes", DpSize(1280.dp, 800.dp), wide = Route.NetworkingSettings) { NetworkingScreen(on, networkingActions, it) }

  private val sync = SyncPageState(
    true, 1_234, 5, SyncedCounts(98_765, 43, 21), IndexStatus(DeviceAccess(MediaAccess.Full, true), IndexPhase.UpToDate, null, 0, emptySet()),
    HashStatus(HashPhase.Running, HashCounts(1_100, 134, 0, emptyMap())), SyncStatus(error = AppError.Offline, held = setOf("MemoryV9")), cleared = true,
  )

  private val syncActions = object : SyncPageActions {
    override fun syncLocal() = Unit
    override fun syncRemote() = Unit
    override fun hash() = Unit
    override fun clearFileCache() = Unit
    override fun reset() = Unit
  }

  @Test fun syncStatus() {
    // A wheel that turns is never the same twice.
    compose.mainClock.autoAdvance = false
    picture("sync-status", DpSize(412.dp, 1100.dp)) { SyncStatusScreen(sync, syncActions, it) }
  }

  @Test fun syncStatusLargestFont() = picture("sync-status-font-200", DpSize(412.dp, 1690.dp), fontScale = 2f, language = "de") {
    SyncStatusScreen(sync.copy(signedIn = false, synced = null, hashing = null), syncActions, it)
  }

  private val log = listOf(
    "2026-12-01T10:00:00.100Z D http: GET /api/server/ping 200 3 ms", "2026-12-01T10:00:01.200Z I address: now number 1 of the others",
    "2026-12-01T10:00:02.300Z W sync: it stopped: the server did not answer a moment ago", "2026-12-01T10:00:03.400Z E start: failed", "java.io.IOException: no", "\tat a.b.C",
  )

  @Test fun logs() = picture("logs", DpSize(412.dp, 700.dp)) { LogsScreen(log, {}, {}, {}, it, zone = ZoneId.of("UTC")) }

  @Test fun logsRightToLeft() = picture("logs-rtl", DpSize(412.dp, 700.dp), language = "ar", dark = true) { LogsScreen(log, {}, {}, {}, it, zone = ZoneId.of("UTC")) }

  @Test fun whatsNew() = picture("whats-new", DpSize(412.dp, 700.dp)) { WhatsNewScreen(it) }

  @Test fun whatsNewLargestFont() = picture("whats-new-font-200", DpSize(412.dp, 900.dp), fontScale = 2f, language = "de", dark = true) { WhatsNewScreen(it) }

  @Test fun troubleshoot() = picture("troubleshoot", DpSize(412.dp, 700.dp)) {
    val server = StoredFacts(StoredIn.Server, listOf("Remote ID" to "6f1c1b32-0f6e-4ac1-8b1f-0f65d5d0a1c4", "Name" to "IMG_0001.jpg", "Stack ID" to null))
    TroubleshootScreen(Troubleshooting.Found(Inspected("IMG_0001.jpg", true, listOf(server), emptyList())), {})
  }
}

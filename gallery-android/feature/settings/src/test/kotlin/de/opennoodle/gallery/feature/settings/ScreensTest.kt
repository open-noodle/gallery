package de.opennoodle.gallery.feature.settings

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.HashCounts
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.api.Inspected
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.StoredFacts
import de.opennoodle.gallery.core.api.StoredIn
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.SyncedCounts
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeMode
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** `preference_settings/`, `nav_setting_test.dart`, `settings.page.dart`, `advanced_settings.dart`. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp-mdpi")
class ScreensTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var settings by mutableStateOf(AppSettings())
  private var hasSpaces by mutableStateOf(true)
  private lateinit var view: View

  @Composable
  private fun Host(dark: Boolean = false, content: @Composable () -> Unit) {
    DeviceConfigurationOverride(DeviceConfigurationOverride.DarkMode(dark)) {
      view = LocalView.current
      ProvideStrings(rememberStringsLoader()) { CompositionLocalProvider(LocalHaptics provides Haptics(view)) { GalleryTheme(content = content) } }
    }
  }

  private fun preferences(dark: Boolean = false, dynamic: Boolean = true) = compose.setContent {
    Host(dark) { PreferencesScreen(settings, hasSpaces, { settings = it(settings) }, {}, dynamicColors = dynamic) }
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag).performScrollTo()

  private fun assertGone(tag: String) = compose.onAllNodesWithTag(tag).assertCountEquals(0)

  @Test
  fun `the theme follows the system until it is chosen, and starts from what is on screen`() {
    preferences()
    node("theme-system").assertIsOn()
    assertGone("theme-dark")
    node("theme-system").performClick().assertIsOff()
    assertEquals(ThemeChoice.Light, settings.theme)
    node("theme-dark").assertIsOff().performClick().assertIsOn()
    assertEquals(ThemeChoice.Dark, settings.theme)
    node("theme-system").performClick()
    assertEquals(ThemeChoice.System, settings.theme)
  }

  @Test
  fun `what Share sends is chosen here, the original until then`() {
    preferences()
    node("share:Original").assertIsSelected()
    node("share:Preview").performClick().assertIsSelected()
    assertEquals(de.opennoodle.gallery.core.api.ShareQuality.Preview, settings.shareQuality)
  }

  @Test
  fun `in the dark it starts from dark`() {
    preferences(dark = true)
    node("theme-system").performClick()
    assertEquals(ThemeChoice.Dark, settings.theme)
  }

  @Test
  fun `a color has a name, one is chosen, and choosing one leaves the system's`() {
    preferences()
    node("color:Indigo").assertIsSelected().assertContentDescriptionEquals("Indigo")
    node("color:SlateGray").assertContentDescriptionEquals("Slate gray")
    node("dynamic").performClick().assertIsOn()
    node("color:Indigo").assertIsNotSelected()
    node("color:Green").performClick().assertIsSelected()
    assertEquals(AppSettings(primaryColor = "Green"), settings)
    assertEquals(ColorPreset.Green, settings.themeSettings.preset)
    node("dynamic").assertIsOff()
  }

  @Test
  fun `before Android 12 the system has no color to offer, and one chosen on another device is not missed`() {
    settings = AppSettings(dynamicColor = true, primaryColor = "Pink")
    preferences(dynamic = false)
    assertGone("dynamic")
    node("color:Pink").assertIsSelected()
  }

  // The navigation bar's page takes the place of "Show Spaces", for whoever is signed in, whatever the server.
  @Test
  fun `the navigation bar has a page of its own, while somebody is signed in`() {
    var opened = 0
    hasSpaces = false
    compose.setContent { Host { PreferencesScreen(settings, hasSpaces, { settings = it(settings) }, {}, onBar = { opened++ }) } }
    assertGone("spaces-in-dock")
    node("bar-settings").performClick()
    assertEquals(1, opened)
  }

  @Test
  fun `signed out, there is no bar to arrange`() {
    preferences()
    assertGone("bar-settings")
    assertGone("spaces-in-dock")
  }

  @Test
  fun `a selection with others' photos goes into no space, unless the viewer lets only their own go`() {
    hasSpaces = false
    preferences()
    assertGone("space-pick")
    hasSpaces = true
    node("space-pick").assertIsOff().performClick().assertIsOn()
    assertEquals(de.opennoodle.gallery.core.api.SpacePick.OwnOnly, settings.spacePick)
    node("space-pick").performClick()
    assertEquals(de.opennoodle.gallery.core.api.SpacePick.AllOrNothing, settings.spacePick)
  }

  @Test
  fun `the other switches`() {
    preferences()
    node("colorful").assertIsOn().performClick()
    assertFalse(settings.colorfulInterface)
    assertFalse(settings.themeSettings.colorful)
    node("haptics").assertIsOn().performClick()
    assertFalse(settings.haptics)
    assertEquals(Haptic.ToggleOff.constant(), shadowOf(view).lastHapticFeedbackPerformed())
  }

  @Test
  fun `a color or theme of another version is the default`() {
    assertEquals(ColorPreset.Indigo, AppSettings(primaryColor = "Chartreuse").themeSettings.preset)
    assertEquals(
      listOf(ThemeMode.System, ThemeMode.Light, ThemeMode.Dark), ThemeChoice.entries.map { AppSettings(theme = it).themeSettings.mode },
    )
  }

  // The list

  private var section by mutableStateOf<Route?>(null)
  private var beside by mutableStateOf(false)
  private var signedIn by mutableStateOf(true)
  private val opened = mutableListOf<Route>()

  private fun list() = compose.setContent {
    Host {
      SettingsScreen({}, {
        opened += it
        section = it
      }, beside = beside, section = section, signedIn = signedIn) { androidx.compose.material3.Text("detail $it") }
    }
  }

  @Test
  fun `in one pane an entry opens its page`() {
    list()
    for (tag in listOf("preferences", "photo-grid", "viewer", "backup", "notifications", "language", "networking", "advanced", "sync-status", "device-index", "logs", "whats-new")) node(tag).performClick()
    assertGone("detail")
    assertEquals("every page has an entry", Route.sections, opened.toSet())
  }

  @Test
  fun `before sign-in there is nobody's backup to choose`() {
    signedIn = false
    list()
    assertGone("backup")
    node("notifications").assertExists()
  }

  @Test
  fun `before anyone signed in there are no addresses to choose from`() {
    signedIn = false
    list()
    assertGone("networking")
    node("sync-status").assertIsDisplayed()
    signedIn = true
    node("networking").assertIsDisplayed()
  }

  @Test
  fun `in two panes the first section is there, and a tap shows another`() {
    beside = true
    list()
    compose.onNodeWithText("detail PreferenceSettings").assertIsDisplayed()
    node("preferences").assertIsSelected()
    node("logs").performClick().assertIsSelected()
    node("preferences").assertIsNotSelected()
    compose.onNodeWithText("detail Logs").assertIsDisplayed()
  }

  @Test
  fun `read-only mode has a switch, for whoever cannot hold a picture`() {
    var locked by mutableStateOf(false)
    val actions = object : AdvancedActions by nothing {
      override fun setReadOnly(on: Boolean) {
        locked = on
      }
    }
    compose.setContent { Host { AdvancedScreen(AdvancedState(LogLevel.Info, "", emptyMap<String, List<CustomHeader>>(), null, readOnly = locked), actions, {}) } }
    node("read-only-switch").assertIsOff().performClick().assertIsOn()
    assertTrue(locked)
  }

  /** Mirroring the server's trash is off by default, offered from Android 12 on, and asks for media management access. */
  @Test
  fun `mirroring the server's trash is a switch with the access it needs beside it`() {
    var state by mutableStateOf(AdvancedState(LogLevel.Info, "", emptyMap<String, List<CustomHeader>>(), null, mirror = MirrorSetting(on = false, allowed = false)))
    var asked = 0
    val actions = object : AdvancedActions by nothing {
      override fun setMirror(on: Boolean) {
        state = state.copy(mirror = state.mirror?.copy(on = on))
      }

      override fun allowMediaManagement() {
        asked++
      }
    }
    compose.setContent { Host { AdvancedScreen(state, actions, {}) } }
    node("mirror-trash").performScrollTo().assertIsOff()
    assertEquals(0, compose.onAllNodesWithTag("mirror-access").fetchSemanticsNodes().size)
    node("mirror-trash").performClick().assertIsOn()
    node("mirror-access").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Not allowed").assertExists()
    node("media-management").performScrollTo().performClick()
    assertEquals(1, asked)
    state = state.copy(mirror = MirrorSetting(on = true, allowed = true))
    compose.waitForIdle()
    assertEquals(0, compose.onAllNodesWithTag("mirror-access").fetchSemanticsNodes().size)
    compose.onNodeWithText("Allowed").assertExists()
  }

  @Test
  fun `below Android 12 there is no mirroring`() {
    compose.setContent { Host { AdvancedScreen(AdvancedState(LogLevel.Info, "", emptyMap<String, List<CustomHeader>>(), null), nothing, {}) } }
    assertEquals(0, compose.onAllNodesWithTag("mirror-trash").fetchSemanticsNodes().size)
  }

  private val nothing = object : AdvancedActions {
    override fun setLevel(level: LogLevel) = Unit
    override fun originOf(address: String): String? = null
    override fun saved(address: String) = address.substringAfter('@').substringBefore('?')
    override fun openHeaders(origin: String) = Unit
    override fun importCertificate(origin: String, file: android.net.Uri, password: String) = Unit
    override fun useInstalledCertificate(origin: String, alias: String) = Unit
    override fun removeCertificate() = Unit
    override fun setReadOnly(on: Boolean) = Unit
    override fun setTroubleshooting(on: Boolean) = Unit
    override fun setPreferRemote(on: Boolean) = Unit
    override fun setCache(thumbnails: Long, previews: Long) = Unit
    override fun clearImageCache() = Unit
    override fun sizeOf(bytes: Long) = "${bytes shr 20} MB"
  }

  @Test
  fun `troubleshooting, the server's pictures, and what pictures may take`() {
    var state by mutableStateOf(AdvancedState(LogLevel.Info, "", emptyMap<String, List<CustomHeader>>(), null))
    var cleared = 0
    val actions = object : AdvancedActions by nothing {
      override fun setTroubleshooting(on: Boolean) {
        state = state.copy(troubleshooting = on)
      }

      override fun setPreferRemote(on: Boolean) {
        state = state.copy(preferRemote = on)
      }

      override fun setCache(thumbnails: Long, previews: Long) {
        state = state.copy(cache = state.cache.copy(thumbnails = thumbnails, previews = previews))
      }

      override fun clearImageCache() {
        cleared++
      }
    }
    compose.setContent { Host { AdvancedScreen(state, actions, {}) } }
    node("troubleshooting").assertIsOff().performClick().assertIsOn()
    node("prefer-remote").assertIsOff().performClick().assertIsOn()
    val gigabyte = 1L shl 30
    node("thumbnails:$gigabyte").assertIsSelected()
    node("thumbnails:${gigabyte / 4}").performClick().assertIsSelected()
    node("previews:$gigabyte").assertIsSelected()
    node("previews:${gigabyte * 2}").performClick()
    assertEquals(gigabyte / 4 to gigabyte * 2, state.cache.thumbnails to state.cache.previews)
    node("clear-image-cache").performClick()
    assertEquals(1, cleared)
    assertGone("image-cache")
    state = state.copy(cache = state.cache.copy(clearing = true))
    node("clear-image-cache").assertIsNotEnabled()
    state = state.copy(cache = state.cache.copy(clearing = false, cleared = "12 MB"))
    node("image-cache").assert(hasText("Successfully cleared 12 MB"))
    state = state.copy(cache = state.cache.copy(failed = true))
    node("image-cache").assert(hasText("Failed to clear image cache"))
  }

  // Logs

  private val log = listOf(
    "  at the end of something that was cut",
    "2026-12-01T10:00:00.100Z D http: GET /api/x 200 3 ms",
    "2026-12-01T10:00:01.200Z I address: now number 1 of the others",
    "2026-12-01T10:00:02.300Z W sync: it stopped: why",
    "2026-12-01T10:00:03.400Z E start: failed",
    "java.io.IOException: no",
    "\tat a.b.C",
  )

  @Test
  fun `the log is entries, newest first, each with the lines that belong to it`() {
    val entries = LogEntry.parse(log)
    assertEquals(listOf(LogLevel.Error, LogLevel.Warning, LogLevel.Info, LogLevel.Debug, null), entries.map { it.level })
    assertEquals(listOf("start", "sync", "address", "http", ""), entries.map { it.tag })
    assertEquals("failed" to "java.io.IOException: no\n\tat a.b.C", entries[0].message to entries[0].details)
    assertEquals("it stopped: why" to "", entries[1].message to entries[1].details)
    assertEquals(java.time.Instant.parse("2026-12-01T10:00:02.300Z"), entries[1].at)
    assertEquals(entries.size, entries.map { it.key }.toSet().size)
    assertEquals(emptyList<LogEntry>(), LogEntry.parse(emptyList()))
  }

  private var lines by mutableStateOf<List<String>?>(null)
  private val copied = mutableListOf<String>()
  private var shared = 0

  private fun logs() = compose.setContent {
    Host { LogsScreen(lines, { shared++ }, { lines = emptyList() }, { copied += it }, {}, zone = java.time.ZoneId.of("UTC")) }
  }

  private fun entries() = compose.onAllNodesWithTag("log-entry")

  @Test
  fun `a level shows itself and what is worse`() {
    logs()
    entries().assertCountEquals(0)
    compose.onAllNodesWithText("Nothing has been logged yet").assertCountEquals(0)
    lines = log
    entries().assertCountEquals(5)
    for ((level, count) in listOf("Info" to 4, "Warning" to 3, "Error" to 2, "Debug" to 5)) {
      compose.onNodeWithTag("level:$level").performClick().assertIsSelected()
      entries().assertCountEquals(count)
    }
    lines = log.subList(1, 3)
    compose.onNodeWithTag("level:Error").performClick()
    compose.onNodeWithText("Nothing at this level").assertIsDisplayed()
  }

  @Test
  fun `an entry opens whole, is copied, and is left again`() {
    lines = log
    logs()
    compose.onNodeWithText("10:00:03.400 · start", substring = true, useUnmergedTree = true).performClick()
    compose.onNodeWithTag("copy-message").performClick()
    compose.onNodeWithTag("copy-details").performClick()
    assertEquals(listOf("failed", "java.io.IOException: no\n\tat a.b.C"), copied)
    compose.onNodeWithTag("back").performClick()
    entries().assertCountEquals(5)
    compose.onNodeWithText("10:00:00.100 · http", substring = true, useUnmergedTree = true).performClick()
    assertGone("copy-details")
  }

  @Test
  fun `the log is shared, and cleared only when that was meant`() {
    lines = log
    logs()
    compose.onNodeWithTag("share-logs").performClick()
    assertEquals(1, shared)
    compose.onNodeWithTag("clear-logs").performClick()
    // A confirmation has a title, and says what it does.
    compose.onNodeWithText("Clear logs").assertIsDisplayed()
    compose.onNodeWithTag("confirm").assert(hasText("Clear"))
    compose.onNodeWithTag("other").performClick()
    entries().assertCountEquals(5)
    compose.onNodeWithTag("clear-logs").performClick()
    compose.onNodeWithTag("confirm").performClick()
    compose.onNodeWithText("Nothing has been logged yet").assertIsDisplayed()
    compose.onNodeWithTag("clear-logs").assertIsNotEnabled()
  }

  @Test
  fun `which entry was open and at which level survives the process`() {
    lines = log
    restored({ LogsScreen(lines, {}, {}, {}, {}, zone = java.time.ZoneId.of("UTC")) }) {
      compose.onNodeWithTag("level:Warning").performClick()
      compose.onNodeWithText("10:00:03.400 · start", substring = true, useUnmergedTree = true).performClick()
    }
    compose.onNodeWithTag("log-detail").assertIsDisplayed()
    compose.onNodeWithTag("back").performClick()
    compose.onNodeWithTag("level:Warning").assertIsSelected()
  }

  // Sync status

  private val index = IndexStatus(DeviceAccess(MediaAccess.Full, true), IndexPhase.UpToDate, 1_764_583_200_000, 0, emptySet())
  private val hashing = HashStatus(HashPhase.UpToDate, HashCounts(1_100, 0, 0, emptyMap()))
  private val synced = SyncPageState(true, 1_234, 5, SyncedCounts(98_765, 43, 21), index, hashing, SyncStatus(completedAt = 1_764_583_200_000))
  private var sync by mutableStateOf(synced)
  private val jobs = mutableListOf<String>()

  private fun syncPage() = compose.setContent {
    Host {
      SyncStatusScreen(sync, object : SyncPageActions {
        override fun syncLocal() = jobs.plusAssign("local")
        override fun syncRemote() = jobs.plusAssign("remote")
        override fun hash() = jobs.plusAssign("hash")
        override fun clearFileCache() = jobs.plusAssign("clear")
        override fun reset() = jobs.plusAssign("reset")
      }, {})
    }
  }

  @Test
  fun `how a job stands`() {
    assertEquals(
      listOf(JobState.Idle, JobState.Running, JobState.Done, JobState.Failed, JobState.Failed),
      listOf(IndexPhase.Unknown, IndexPhase.Scanning("v", 1), IndexPhase.UpToDate, IndexPhase.NoAccess, IndexPhase.Failed(mapOf("v" to "x"))).map { localJob(index.copy(phase = it)) },
    )
    assertEquals(
      listOf(JobState.Idle, JobState.Running, JobState.Failed, JobState.Done, JobState.Running),
      listOf(SyncStatus(), SyncStatus(isRunning = true), SyncStatus(error = AppError.Offline, completedAt = 1), SyncStatus(completedAt = 1), SyncStatus(isRunning = true, error = AppError.Offline)).map(::remoteJob),
    )
    assertEquals(
      listOf(JobState.Idle, JobState.Failed, JobState.Failed, JobState.Running, JobState.Done), HashPhase.entries.map { hashJob(HashStatus(it, HashCounts.None)) },
    )
    assertEquals(JobState.Failed, hashJob(HashStatus(HashPhase.UpToDate, HashCounts(1, 0, 0, mapOf(HashFailure.Unreadable to 1)))))
    assertEquals(JobState.Idle, hashJob(null))
  }

  @Test
  fun `counts, also while they are not known`() {
    syncPage()
    for (count in listOf("1,234", "98,765", "5", "43", "21", "1,100")) compose.onNodeWithText(count).performScrollTo().assertIsDisplayed()
    sync = SyncPageState(false, null, null, null, index, null, SyncStatus())
    compose.onAllNodesWithText("–").assertCountEquals(6)
    sync = synced.copy(failed = true, sync = SyncStatus(held = setOf("MemoryV9")))
    node("problem").assertIsDisplayed()
    compose.onNodeWithText("can’t read some of your server’s data", substring = true).assertIsDisplayed()
  }

  @Test
  fun `the jobs run when they are tapped, not twice, and those of an account not without one`() {
    syncPage()
    for (tag in listOf("sync-local", "sync-remote", "hash")) node(tag).performClick()
    assertEquals(listOf("local", "remote", "hash"), jobs)
    sync = synced.copy(sync = SyncStatus(isRunning = true))
    node("sync-remote").assertIsNotEnabled().assert(hasStateDescription("Loading"))
    sync = synced.copy(sync = SyncStatus(error = AppError.Offline))
    node("sync-remote").assertIsEnabled().assert(hasStateDescription("Failed"))
    sync = synced.copy(signedIn = false)
    node("sync-local").assertIsEnabled()
    for (tag in listOf("sync-remote", "hash")) node(tag).assertIsNotEnabled()
  }

  @Test
  fun `the cache says what came of it, and a reset asks first`() {
    syncPage()
    node("clear-file-cache").performClick()
    sync = synced.copy(cleared = true)
    node("cleared").assert(hasText("File cache cleared"))
    sync = synced.copy(cleared = false)
    node("cleared").assert(hasText("Failed to clear file cache"))
    node("reset").performClick()
    compose.onNodeWithTag("other").performClick()
    assertEquals(listOf("clear"), jobs)
    node("reset").performClick()
    // Its verb, not "Confirm".
    compose.onNodeWithTag("confirm").assert(hasText("Reset")).performClick()
    assertEquals(listOf("clear", "reset"), jobs)
    sync = synced.copy(resetting = true)
    node("reset").assertIsNotEnabled()
    sync = synced.copy(resetFailed = true)
    node("reset").assertIsEnabled()
    node("problem").assertIsDisplayed()
  }

  // Troubleshooting one photo

  private var photo by mutableStateOf<Troubleshooting>(Troubleshooting.Loading)

  @Test
  fun `what is stored of a photo and of its copies`() {
    compose.setContent { Host { TroubleshootScreen(photo, {}) } }
    compose.onNodeWithTag("loading").assertIsDisplayed()
    val server = StoredFacts(StoredIn.Server, listOf("Remote ID" to "r1", "Stack ID" to null))
    val file = StoredFacts(StoredIn.Device, listOf("Local ID" to "d1"))
    photo = Troubleshooting.Found(Inspected("a.jpg", true, listOf(server), listOf(file, file)))
    compose.onAllNodesWithTag("facts:Device").assertCountEquals(2)
    compose.onAllNodesWithTag("facts:Server").assertCountEquals(1)
    compose.onNodeWithText("N/A").assertIsDisplayed()
    assertGone("none:Server")
    assertGone("none:Device")
    photo = Troubleshooting.Found(Inspected("a.jpg", true, listOf(server), emptyList()))
    node("none:Device").assert(hasText("No local assets found with this checksum"))
    photo = Troubleshooting.Found(Inspected("a.jpg", false, listOf(file), emptyList()))
    node("none:Server").assert(hasText("No checksum available - cannot fetch remote asset"))
    photo = Troubleshooting.Gone
    node("gone").assertIsDisplayed()
  }

  // What's new

  @Test
  fun `what is new is shown and dismissed`() {
    var shown by mutableStateOf(true)
    compose.setContent { Host { if (shown) WhatsNewDialog(WhatsNew.highlights) { shown = false } } }
    compose.onNodeWithText("Version ${WhatsNew.RELEASE}").assertIsDisplayed()
    compose.onNodeWithText("Choose a person's picture").assertIsDisplayed()
    compose.onNodeWithTag("next").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Search a person's photos").assertIsDisplayed()
    compose.onNodeWithTag("next").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Search a place's photos").assertIsDisplayed()
    compose.onNodeWithTag("next").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("See which photos are being backed up").assertIsDisplayed()
    compose.onNodeWithTag("next").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Clean up many duplicates at once").assertIsDisplayed()
    compose.onNodeWithTag("next").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("A faster map").assertIsDisplayed()
    compose.onNodeWithTag("next").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Countries in your language").assertIsDisplayed()
    compose.onNodeWithTag("next").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Fixes in the Android app").assertIsDisplayed()
    assertGone("skip")
    compose.onNodeWithTag("next").performClick()
    assertGone("whats-new")
  }

  @Test
  fun `several are gone through, or skipped`() {
    var shown by mutableStateOf(true)
    compose.setContent { Host { if (shown) WhatsNewDialog(List(3) { Highlight.BackupPictures }) { shown = false } } }
    repeat(2) {
      compose.onNodeWithTag("skip").assertIsDisplayed()
      compose.onNodeWithTag("next").assert(hasText("Next")).performClick()
      compose.waitForIdle()
    }
    compose.onNodeWithTag("next").assert(hasText("Done")).performClick()
    assertGone("whats-new")
    shown = true
    compose.onNodeWithTag("skip").performClick()
    assertGone("whats-new")
  }

  // What the system keeps of a form

  /** Shows [content], lets [edit] change it, and shows it again as after a process death. The values that were kept between. */
  private fun restored(content: @Composable () -> Unit, edit: () -> Unit): String {
    var registry by mutableStateOf(SaveableStateRegistry(null) { true })
    var shown by mutableStateOf(true)
    compose.setContent { Host { CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { if (shown) content() } } }
    edit()
    val saved = compose.runOnIdle { registry.performSave() }
    compose.runOnIdle { shown = false }
    compose.runOnIdle {
      registry = SaveableStateRegistry(saved) { true }
      shown = true
    }
    compose.waitForIdle()
    // A state is kept by its value.
    return saved.values.flatten().joinToString { "${(it as? MutableState<*>)?.value ?: it}" }
  }

  @Test
  fun `the value of a header is kept by the app and not by the system`() {
    val headers = listOf(CustomHeader("CF-Access-Client-Secret", "hunter2"), CustomHeader("X-Other", "hunter2b"))
    val saved = restored({ HeadersScreen("https://nas:443", headers, {}, {}) }) { node("header-value:1").performTextReplacement("hunter2c") }
    assertFalse(saved, "hunter2" in saved)
    node("header-name:0").assert(hasText("CF-Access-Client-Secret"))
    node("header-value:0").assert(hasText("hunter2"))
    node("header-value:1").assert(hasText("hunter2b"))
  }

  @Test
  fun `nor is the password in an address`() {
    val saved = restored({ AdvancedScreen(AdvancedState(LogLevel.Info, "", emptyMap<String, List<CustomHeader>>(), null), nothing, {}) }) {
      node("for-server").performTextReplacement("https://me:hunter2@nas.lan?key=hunter2")
    }
    assertFalse(saved, "hunter2" in saved)
    node("for-server").assert(hasText("nas.lan"))
  }

  // Licenses

  @Test
  fun `the licenses are listed and lead to their text`() {
    val licenses = License.parse("a:b\t1\tApache 2\thttps://a\nbroken\nc:d\t2\tMIT\t\n")
    assertEquals(listOf(License("a:b", "1", "Apache 2", "https://a"), License("c:d", "2", "MIT", "")), licenses)
    val seen = mutableListOf<String>()
    compose.setContent { Host { LicensesScreen(licenses, { seen += it }, {}) } }
    compose.onNodeWithText("a:b 1").performClick()
    compose.onNodeWithText("c:d 2").performClick()
    assertEquals(listOf("https://a"), seen)
  }

  // Photo grid (`asset_list_settings`)

  private fun photoGrid() = compose.setContent {
    Host { PhotoGridScreen(settings.photoGrid, hasSpaces, { edit -> settings = settings.copy(photoGrid = edit(settings.photoGrid)) }, {}) }
  }

  @Test
  fun `the grid's switches start at their defaults, and each changes its own`() {
    photoGrid()
    node("storage-indicator").assertIsOn().performClick().assertIsOff()
    node("space-badges").assertIsOn().performClick().assertIsOff()
    node("smooth-scrubbing").assertIsOff().performClick().assertIsOn()
    node("day-headings").assertIsOff().performClick().assertIsOn()
    val grid = settings.photoGrid
    assertEquals(listOf(false, false, true, true), listOf(grid.storageIndicator, grid.spaceBadges, grid.smoothScrubbing, grid.dayHeadings))
    assertEquals(4, grid.tilesPerRow)
  }

  @Test
  fun `memories above the photos are on until switched off, as in the Library's display options`() {
    photoGrid()
    node("memory-lane").assertIsOn().assert(hasText("Show memories")).performClick().assertIsOff()
    assertEquals(false, settings.photoGrid.memoryLane)
  }

  @Test
  fun `tiles per row is two to six and forgets the density two fingers chose`() {
    settings = settings.copy(photoGrid = settings.photoGrid.copy(density = 5))
    photoGrid()
    node("tiles-per-row").performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
    assertEquals(6, settings.photoGrid.tilesPerRow)
    assertEquals(null, settings.photoGrid.density)
    node("tiles-per-row").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    assertEquals(2, settings.photoGrid.tilesPerRow)
  }

  @Test
  fun `a server without spaces has no icons to switch`() {
    hasSpaces = false
    photoGrid()
    assertGone("space-badges")
  }
}

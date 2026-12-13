package de.opennoodle.gallery.feature.shell

import androidx.compose.ui.Alignment
import de.opennoodle.gallery.core.model.SearchAt
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RemoteId
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.text.BasicTextField
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.ShownPage
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.DisplayGroup
import de.opennoodle.gallery.ui.design.shell.DisplayOption
import de.opennoodle.gallery.ui.design.shell.DisplayOptions
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.GroupingControl
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.shell.TabTap
import de.opennoodle.gallery.ui.design.shell.TabTitle
import de.opennoodle.gallery.ui.design.shell.foldsDock
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.robolectric.Shadows.shadowOf

val Phone = DpSize(412.dp, 915.dp)
val PhoneLying = DpSize(915.dp, 412.dp)
val Tablet = DpSize(800.dp, 1280.dp)

val Gallery = Capabilities(setOf(Capability.SharedSpaces), loaded = true)
val Stock = Capabilities(emptySet(), loaded = true)

/** The bar as it came, before it could be arranged. */
val Standard = listOf(Tab.Photos, Tab.Albums, Tab.Spaces, Tab.Library)

/** Bars arranged with one of Albums and Spaces, as a phone's could be. */
val SpacesOnly = listOf(Tab.Spaces, Tab.Library)
val AlbumsOnly = listOf(Tab.Albums, Tab.Library)

/** A window, as a person may have set it up. */
@Composable
fun Window(
  size: DpSize = Phone,
  dark: Boolean = false,
  fontScale: Float = 1f,
  language: String = "en",
  reduced: Boolean = false,
  onView: (View) -> Unit = {},
  content: @Composable () -> Unit,
) {
  val rtl = language in setOf("ar", "he")
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then
      DeviceConfigurationOverride.DarkMode(dark) then DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    val view = LocalView.current
    onView(view)
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides if (reduced) MotionPolicy.Reduced else MotionPolicy.Full, LocalHaptics provides Haptics(view)) {
        GalleryTheme(ThemeSettings(preset = ColorPreset.Indigo)) { Box(Modifier.testTag("window")) { content() } }
      }
    }
  }
}

val View.lastHaptic: Int get() = shadowOf(this).lastHapticFeedbackPerformed()

class FakeGrouping : GroupingControl {
  override var current by mutableStateOf(Grouping.All)
  override fun choose(grouping: Grouping) {
    current = grouping
  }
}

/** The shell with pages that only count. What a test changes is seen at once. */
class ShellStage {
  var navigation by mutableStateOf(Navigation())
  var capabilities by mutableStateOf(Gallery)
  var readOnly by mutableStateOf(false)
  var bar by mutableStateOf<List<Tab>?>(null)
  var barWide by mutableStateOf<List<Tab>?>(null)
  var hasCleanup by mutableStateOf(false)
  /** How often a place's page (People and the others) was begun. */
  val placeStarts = mutableMapOf<Tab, Int>()
  var connection by mutableStateOf(Connection.Fine)
  var syncing by mutableStateOf(false)
  var backup by mutableStateOf<BackupSlot?>(null)
  var hasNotice by mutableStateOf(false)
  var hasSearch by mutableStateOf(false)
  var selecting by mutableStateOf(false)
  var grouping by mutableStateOf<FakeGrouping?>(FakeGrouping())
  /** The grouping the search's count was handed last. */
  var countGrouping: GroupingControl? = null
  var display by mutableStateOf<DisplayOptions?>(null)
  var accounts = 0
  var castingTo by mutableStateOf<String?>(null)
  var casts = 0

  /** What the Library page says from its first frame. */
  var photosTitle: TabTitle? = null

  /** Something over everything. Null: there is nothing. */
  var over by mutableStateOf<OverHost?>(null)
  var hasOver by mutableStateOf(false)

  /** An album's Years, Months and All, while it is open, and whether its photos are being chosen. */
  val albumGrouping = FakeGrouping()
  var albumSelecting by mutableStateOf(false)

  /** An album opens on its dark cover: the bars' icons are light while it is the page on top. */
  var albumOnCover by mutableStateOf(false)

  /** The room the album's dock left it at the bottom. */
  var albumRoom: androidx.compose.ui.unit.Dp? = null

  /** What a page's text is drawn with. */
  var ink: Color? = null
  val taps = mutableListOf<Pair<Tab, TabTap>>()
  val hosts = mutableMapOf<Tab, TabHost>()
  val composed = mutableSetOf<Tab>()

  val actions = object : ShellActions {
    override fun navigate(change: (Navigation) -> Navigation) {
      navigation = change(navigation)
    }
    override fun openAccount() {
      accounts++
    }
    override fun toggleReadOnly() {
      readOnly = !readOnly
      if (readOnly) navigation = navigation.readOnly()
    }
    override fun openCast() {
      casts++
    }
  }

  private val pages = Tab.entries.filter { it.route == null }.map { tab -> TabPage(tab) { Page(it) } } + placeTabs { shown, _ -> PlacePage(shown) }

  /** A page of the stack, as People's: a large page with an action, its list below its top. */
  @Composable
  private fun PlacePage(shown: ShownPage) {
    val tab = Tab.entries.first { it.route == shown.page.route }
    LaunchedEffect(Unit) { placeStarts[tab] = (placeStarts[tab] ?: 0) + 1 }
    LargePage("$tab page", onBack = { navigation = navigation.leave(shown.page.id) }, actions = { RoundButton(Icons.Tune, "Sort", "action:$tab") { } }) {
      val list = rememberLazyListState()
      LazyColumn(Modifier.fillMaxSize().testTag("list:$tab"), list) {
        item { Spacer(Modifier.height(largePageTop()).testTag("top:$tab")) }
        items(60) { Box(Modifier.fillMaxWidth().height(80.dp)) { Text("$tab $it") } }
      }
    }
  }

  @Composable
  private fun Page(host: TabHost) {
    hosts[host.tab] = host
    composed += host.tab
    ink = LocalContentColor.current
    LaunchedEffect(host) { host.taps.collect { taps += host.tab to it } }
    if (host.tab == Tab.Photos) LaunchedEffect(grouping, display, selecting) {
      host.grouping = grouping
      host.display = display
      host.selecting = selecting
    }
    // Spaces has a button of its own where Library and Collections have the account's picture.
    if (host.tab == Tab.Spaces) LaunchedEffect(host) { host.actions = { RoundButton(Icons.Tune, "Sort", "action:Spaces") { } } }
    // A page that says its title from its first frame, as the Library does.
    if (host.tab == Tab.Photos) photosTitle?.let { SideEffect { host.title = it } }
    OnBack(BackLayer.Selection, host.tab == Tab.Photos && selecting && host.isShown) { selecting = false }
    val list = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().testTag("list:${host.tab}").foldsDock(host.dock, list), list) {
      item { Spacer(Modifier.height(host.room.top)) }
      items(60) { Box(Modifier.fillMaxWidth().height(80.dp).background(if (it % 2 == 0) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface)) { Text("${host.tab} $it") } }
      item { Spacer(Modifier.height(host.room.bottom)) }
    }
    // Albums has a search, and opens an album from what it found.
    if (host.tab == Tab.Albums) {
      Column(Modifier.padding(top = host.room.top)) {
        var text by remember { mutableStateOf("") }
        BasicTextField(text, { text = it }, Modifier.testTag("field:Albums").height(48.dp).fillMaxWidth())
        RoundButton(Icons.Albums, "Open", "open:Albums") { host.open(Route.Album(RemoteId(1, 1))) }
      }
    }
  }

  @Composable
  fun Show() = Shell(
    ShellState(
      navigation, capabilities, Policy(readOnly = readOnly), connection, syncing, AccountMark("Anna", "pink", null, backup, hasNotice), castingTo,
      bar, barWide, hasCleanup,
    ),
    ShellContent(
      pages,
      if (hasSearch) SearchPage(
        // The Albums and Spaces lists search themselves, as PageSearch says.
        start = { now, policy ->
          when {
            now.listShown -> now
            (now.tab == Tab.Albums || now.tab == Tab.Spaces) && now.pages.isEmpty() -> now.searchList(policy)
            else -> now.search(SearchAt(now.tab, now.pages.size, now.topPage, "{}"), policy)
          }
        },
        chrome = { close ->
          Box(Modifier.fillMaxSize().testTag("search")) {
            RoundButton(Icons.Close, "Close", "search-close", Modifier.align(Alignment.BottomCenter), onClick = close)
          }
        },
        count = { grouping ->
          countGrouping = grouping
          Text("12 photos", Modifier.testTag("search-count"))
        },
        list = { close ->
          Box(Modifier.fillMaxSize().testTag("list-search")) {
            RoundButton(Icons.Close, "Close", "list-search-close", Modifier.align(Alignment.BottomCenter), onClick = close)
          }
        },
      ) else null,
      over = { host ->
        over = host
        if (hasOver) {
          OnBack(BackLayer.Viewer) { hasOver = false }
          Box(Modifier.fillMaxSize().testTag("over"))
        }
      },
    ) { shown, beside ->
      // An album stands over the dock, as the app's do.
      if (shown.page.route is Route.Album) {
        val dock = LocalPageDock.current
        DisposableEffect(dock) {
          dock?.wanted = true
          onDispose { dock?.wanted = false }
        }
        de.opennoodle.gallery.ui.design.shell.LightBarIcons(albumOnCover)
        val selecting = albumSelecting
        SideEffect {
          dock?.grouping = albumGrouping
          dock?.selecting = selecting
          albumRoom = dock?.room
        }
      }
      Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) { Text("${shown.page.route} ${shown.section?.route} $beside") }
    },
    actions,
  )

  fun options(narrowed: Boolean = false) = DisplayOptions(
    listOf(
      DisplayGroup("Shown", listOf(DisplayOption("Everything", Icons.Photos, !narrowed, true) { }, DisplayOption("Mine", Icons.Person, narrowed, true) { })),
      DisplayGroup(null, listOf(DisplayOption("Headings", Icons.Albums, false, false) { })),
    ),
    narrowed = narrowed,
  )
}

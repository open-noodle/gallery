package de.opennoodle.gallery.feature.shell

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.RoundedCornerShape
import de.opennoodle.gallery.core.model.Bar
import de.opennoodle.gallery.core.model.BarOffers
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.ShownPage
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.shell.BackGesture
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.BackOrder
import de.opennoodle.gallery.ui.design.shell.DockFold
import de.opennoodle.gallery.ui.design.shell.LocalBackDepth
import de.opennoodle.gallery.ui.design.shell.LocalBackOrder
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.LocalPolicy
import de.opennoodle.gallery.ui.design.shell.PageDock
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.OnBackGesture
import de.opennoodle.gallery.ui.design.shell.ShellRoom
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.shell.TabTap
import de.opennoodle.gallery.ui.design.shell.label
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow

class ShellState(
  val navigation: Navigation,
  val capabilities: Capabilities,
  val policy: Policy,
  val spacesInDock: Boolean,
  val connection: Connection,
  val syncing: Boolean,
  val account: AccountMark,
  /** The name of the television photos are cast to; null while nothing is cast. */
  val castingTo: String? = null,
  /** The places a phone's bar and a wide window's were arranged with (spec 6). Null: never arranged, as [spacesInDock] says. */
  val bar: List<Tab>? = null,
  val barWide: List<Tab>? = null,
  /** The server has cleanup; false until its probe has said so. */
  val hasCleanup: Boolean = false,
) {
  /** The tabs of the bar, without search, on a window with room both ways or not. */
  fun tabs(wide: Boolean): List<Tab> = Bar.tabs(if (wide) barWide else bar, wide, spacesInDock, BarOffers.of(capabilities, hasCleanup))
}

interface ShellActions {
  fun navigate(change: (Navigation) -> Navigation)
  fun openAccount()
  fun toggleReadOnly()

  /** The screens to cast to (slice 37). */
  fun openCast() = Unit
}

/**
 * Search over whatever tab is shown. Slice 21 registers it; without one there is no search button. Its host is its own: the room,
 * its scrolling, and the Years, Months and All of its results, which the bar shows while searching.
 */
class SearchPage(val content: @Composable (TabHost) -> Unit)

/** Draws a page of the stack. The second argument: settings show a section beside their list. */
typealias DrawPage = @Composable (ShownPage, Boolean) -> Unit

/** What lies over the bar and all pages, such as a memory that is played. While it [covers], nothing beneath it is drawn. */
@Stable
class OverHost {
  var covers by mutableStateOf(false)
}

/** The dock of each page of the stack, and the dock drawn over the pages while the top one stands over it. */
@Stable
class PageDocks internal constructor() {
  private val docks = mutableStateMapOf<Int, PageDock>()

  operator fun get(page: Int): PageDock? = docks[page]

  val all: Collection<PageDock> get() = docks.values

  fun put(page: Int, dock: PageDock) {
    docks[page] = dock
  }

  fun remove(page: Int, dock: PageDock) {
    if (docks[page] === dock) docks.remove(page)
  }

  /** Drawn above the pages, beneath what lies over everything. */
  var over by mutableStateOf<(@Composable () -> Unit)?>(null)
}

/** What the slices have registered. Back reaches [over] first. */
class ShellContent(val tabs: List<TabPage>, val search: SearchPage?, val over: (@Composable (OverHost) -> Unit)? = null, val page: DrawPage)

/** Everything of a session: tabs, bar, header, and the pages above them. Keyed by the session, so nothing of one outlives it. */
@Composable
fun Shell(state: ShellState, content: ShellContent, actions: ShellActions, modifier: Modifier = Modifier) {
  val docks = remember { PageDocks() }
  CompositionLocalProvider(LocalPolicy provides state.policy) {
    Pages(state.navigation, actions::navigate, content.page, modifier.testTag("signed-in"), content.over, docks) {
      BoxWithConstraints(Modifier.fillMaxSize()) { Home(state, content, actions, ShellWindow.of(maxWidth, maxHeight), state.navigation.pages.isNotEmpty(), docks) }
    }
  }
}

/** The pages of [navigation] above [beneath], and back through all of it in the order of 4.8. Before sign-in, too. */
@Composable
fun Pages(
  navigation: Navigation,
  navigate: ((Navigation) -> Navigation) -> Unit,
  page: DrawPage,
  modifier: Modifier = Modifier,
  over: (@Composable (OverHost) -> Unit)? = null,
  docks: PageDocks? = null,
  beneath: @Composable () -> Unit,
) {
  val order = remember { BackOrder() }
  val host = remember { OverHost() }
  CompositionLocalProvider(LocalBackOrder provides order, LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
    PredictiveBackHandler(order.isWaited) { events ->
      order.go(flow { events.collect { emit(BackGesture(it.progress, it.swipeEdge == BackEventCompat.EDGE_RIGHT)) } })
    }
    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
      val beside = maxWidth >= TWO_PANES
      val shown = remember(navigation, beside) { navigation.shown(beside) }
      PageStack(
        shown, onLeave = { id -> navigate { it.leave(id) } }, isCovered = { host.covers },
        beneath = { covered ->
          Box(
            Modifier.fillMaxSize().layout { measurable, constraints ->
              val placeable = measurable.measure(constraints)
              layout(placeable.width, placeable.height) { if (!covered()) placeable.place(0, 0) }
            },
          ) { beneath() }
        },
      ) { shown ->
        val dock = remember { PageDock() }
        if (docks != null) {
          DisposableEffect(shown.page.id) {
            docks.put(shown.page.id, dock)
            onDispose { docks.remove(shown.page.id, dock) }
          }
        }
        CompositionLocalProvider(LocalPageDock provides dock.takeIf { docks != null }) { page(shown, beside) }
      }
      docks?.over?.invoke()
      if (over != null) CompositionLocalProvider(LocalBackDepth provides OVER) { over(host) }
    }
  }
}

/** Deeper than any page. */
private const val OVER = 1_000

/** From here on the settings show a section beside their list. */
private val TWO_PANES = 600.dp

@Composable
private fun Home(state: ShellState, content: ShellContent, actions: ShellActions, window: ShellWindow, hasPages: Boolean, docks: PageDocks) {
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val direction = LocalLayoutDirection.current
  // Read-only mode shows Photos, whatever was saved before it was switched on.
  val navigation = if (state.policy.readOnly) state.navigation.copy(tab = Tab.Photos, searching = false) else state.navigation
  val fold = remember(density.density) { DockFold(density.density) }
  val focus = LocalFocusManager.current
  val keys = LocalSoftwareKeyboardController.current
  // What a tab opens is read, not typed into: the search that found it lets go of the keyboard.
  val open = { route: Route ->
    focus.clearFocus(force = true)
    keys?.hide()
    actions.navigate { it.push(route) }
  }
  val hosts = remember(fold) { Tab.entries.associateWith { tab -> TabHost(tab, fold, open) } }
  val searchHost = remember(fold) { TabHost(Tab.Photos, fold, open) }
  val tabs = state.tabs(window.both)
  val tab = navigation.tab.among(tabs)
  val host = hosts.getValue(tab)
  LaunchedEffect(tab) { fold.unfold() }

  val bottom = dockBottom()
  val top = topInset() + headerHeight() + HeaderGap
  val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  SideEffect {
    for ((key, one) in hosts) {
      val row = if (one.grouping == null) 0.dp else RowGap + RowHeight
      one.room = ShellRoom(top, if (window.rail) 40.dp + navigationBar else bottom + TabHeight + row + 24.dp)
      one.policy = state.policy
      one.tabs = tabs
      one.isShown = key == tab && !hasPages && !navigation.searching
    }
    searchHost.room = ShellRoom(top, if (window.rail) 40.dp + navigationBar else bottom + TabHeight + (if (searchHost.grouping == null) 0.dp else RowGap + RowHeight) + 24.dp)
    searchHost.policy = state.policy
    searchHost.isShown = navigation.searching && !hasPages
    // A page has the dock where a tab would, and the room it takes; a phone lying down keeps the page's own row.
    for (dock in docks.all) {
      dock.tabs = if (window.rail) 0.dp else bottom + TabHeight + 24.dp
      dock.row = RowGap + RowHeight
    }
  }

  fun tapped(target: Tab) {
    fold.unfold()
    val again = target == tab && !navigation.searching
    if (!state.policy.canOpen(target)) return
    if (!again) haptics.play(Haptic.Tick)
    actions.navigate { it.select(target, state.policy) }
    // A server without spaces is not asked for them.
    if (target != Tab.Spaces || Capability.SharedSpaces in state.capabilities) hosts.getValue(target).tap(TabTap(again))
  }

  fun search() {
    haptics.play(Haptic.Tick)
    fold.unfold()
    actions.navigate { it.search(true, state.policy) }
  }

  // From a page's dock: the pages close, as a tab of iOS goes back to its start when it is tapped.
  fun tappedOnPage(target: Tab) {
    if (!state.policy.canOpen(target)) return
    haptics.play(Haptic.Tick)
    fold.unfold()
    actions.navigate { it.copy(pages = emptyList()).select(target, state.policy) }
  }

  fun searchOnPage() {
    if (!state.policy.canSearch) return
    haptics.play(Haptic.Tick)
    fold.unfold()
    actions.navigate { it.copy(pages = emptyList()).search(true, state.policy) }
  }

  OnBack(BackLayer.Search, navigation.searching) { actions.navigate { it.search(false, state.policy) } }
  val pull = remember { BackPull() }
  val scope = rememberCoroutineScope()
  OnBackGesture(BackLayer.Tab, tab != Tab.Photos && !navigation.searching) { gesture ->
    try {
      gesture.collect { pull.follow(it.progress, it.fromRight) }
    } catch (e: CancellationException) {
      pull.recoil(scope, policy)
      throw e
    }
    fold.unfold()
    actions.navigate { it.select(Tab.Photos, state.policy) }
  }

  val settle = rememberSettle()
  val start = if (window.rail) RailWidth + WindowInsets.safeDrawing.asPaddingValues().calculateStartPadding(direction) else 0.dp
  val bar = BarState(
    tabs.map { it.place(state.policy.canOpen(it)) } + if (content.search != null) listOf(searchPlace(state.policy.canSearch)) else emptyList(), tab, navigation.searching,
  )
  Box(Modifier.fillMaxSize().graphicsLayer {
    val scale = if (policy.reduced) 1f else 1.04f - .04f * settle.value
    scaleX = scale
    scaleY = scale
  }) {
    Box(Modifier.fillMaxSize().padding(start = start)) {
      Tabs(tab, pull, hosts, content.tabs, tabs)
      if (navigation.searching) content.search?.let { page -> Box(Modifier.fillMaxSize().zIndex(1f)) { page.content(searchHost) } }
      if (!navigation.searching) {
        Header(
          host, tr(tab.label), state.connection, state.account, actions::openAccount, actions::toggleReadOnly, Modifier.zIndex(2f), state.castingTo, actions::openCast,
          onHome = { tapped(Tab.Photos) }, readOnly = state.policy.readOnly,
        )
      }
      ReadOnlyBanner(state.policy.readOnly, Modifier.align(Alignment.TopCenter).padding(top = topInset() + headerHeight() + 6.dp).zIndex(3f))
      // On the Library, under the title and the picture, where the photos begin: not through them (iOS `PhotosTab`).
      val syncAt = if (tab == Tab.Photos && !navigation.searching) top - SYNC_ABOVE_PHOTOS else topInset()
      SyncLine(state.syncing, Modifier.align(Alignment.TopCenter).padding(top = syncAt).zIndex(4f))
    }
    val keyboard by rememberKeyboardUp()
    val pageDock = navigation.pages.lastOrNull()?.let { docks[it.id] }?.takeIf { hasPages && it.isShown }
    SideEffect {
      docks.over = pageDock?.let { dock ->
        {
          Box(Modifier.fillMaxSize()) {
            AnimatedVisibility(
              !dock.selecting && !keyboard, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom).testTag("page-dock"),
              enter = slideInVertically(policy.movement(Spring.ChromeIn)) { it + 120 } + fadeIn(policy.fade()),
              exit = slideOutVertically(policy.movement(Spring.ChromeOut)) { it + 120 } + fadeOut(policy.fade()),
            ) {
              Dock(bar, dock.grouping, null, false, window.both, ::tappedOnPage, ::searchOnPage, onCircle = {})
            }
          }
        }
      }
    }
    if (window.rail) {
      val shown = if (navigation.searching) searchHost else host
      Rail(bar, shown.grouping, shown.display, ::tapped, ::search, Modifier.align(Alignment.CenterStart))
    } else {
      val shown = if (navigation.searching) searchHost else host
      val hidden = shown.selecting || keyboard
      AnimatedVisibility(
        !hidden, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom).zIndex(5f),
        enter = slideInVertically(policy.movement(Spring.ChromeIn)) { it + 120 } + fadeIn(policy.fade()),
        exit = slideOutVertically(policy.movement(Spring.ChromeOut)) { it + 120 } + fadeOut(policy.fade()),
      ) {
        Dock(bar, shown.grouping, shown.display, fold.folded, window.both, ::tapped, ::search, onCircle = {
          haptics.play(Haptic.Tick)
          if (navigation.searching) actions.navigate { it.search(false, state.policy) } else fold.unfold()
        })
      }
    }
  }
}

/** Each tab stays composed once it was shown or composed ahead, and is neither drawn nor touched while another one is. */
@Composable
private fun Tabs(tab: Tab, pull: BackPull, hosts: Map<Tab, TabHost>, pages: List<TabPage>, shown: List<Tab>) {
  val policy = LocalMotionPolicy.current
  val surface = MaterialTheme.colorScheme.surface
  val states = rememberSaveableStateHolder()
  val seen = remember { mutableStateMapOf<Tab, Boolean>() }
  val first = remember { tab }
  seen[tab] = true
  // Back leads to Photos, which then has to be there under the finger.
  if (pull.amount.value > 0f) seen[Tab.Photos] = true
  // Once the start has settled, the others are composed ahead, one at a time and unseen, so that a first visit is not their
  // first composition (spec 9: a tab's first frame within the transition budget).
  val bar by rememberUpdatedState(shown)
  LaunchedEffect(pages) {
    delay(AHEAD_MS)
    for (page in pages) {
      if (seen[page.tab] == true || page.tab !in bar) continue
      withFrameNanos { }
      val fold = hosts.getValue(page.tab).dock
      // Its first frames report its top, which is not where the shown page is.
      fold.isHeld = true
      try {
        seen[page.tab] = true
        repeat(HELD_FRAMES) { withFrameNanos { } }
      } finally {
        fold.isHeld = false
      }
      delay(AHEAD_GAP_MS)
    }
  }
  for (page in pages) {
    if (seen[page.tab] != true) continue
    key(page.tab) {
      val on = page.tab == tab
      val shown = remember { Animatable(if (page.tab == first) 1f else 0f) }
      LaunchedEffect(on) {
        if (on) {
          policy.fading { shown.animateTo(1f, policy.fade(Duration.Base)) }
        } else {
          // Stays until the next one has faded in over it.
          delay((if (policy.reduced) Duration.Quick else Duration.Base).millis.toLong())
          shown.snapTo(0f)
          // What the gesture left has gone with it.
          pull.amount.snapTo(0f)
        }
      }
      val drawn by remember { derivedStateOf { shown.value > 0f } }
      val current by rememberUpdatedState(on)
      Box(
        Modifier.zIndex(if (on) 1f else if (page.tab == Tab.Photos) 0f else .5f).fillMaxSize()
          .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
              if (drawn || current || (page.tab == Tab.Photos && pull.amount.value > 0f)) placeable.place(0, 0)
            }
          }
          .graphicsLayer {
            val leaving = page.tab != Tab.Photos
            alpha = if (current) shown.value else 1f
            val size = (if (policy.reduced || !current) 1f else .985f + .015f * shown.value) * if (leaving) pull.scale() else 1f
            scaleX = size
            scaleY = size
            if (leaving && pull.amount.value > 0f) {
              translationX = pull.shift(density)
              shape = RoundedCornerShape((30 * pull.amount.value).dp)
              clip = true
            }
          }
          .background(surface).then(if (on) Modifier.pointerInput(Unit) { } else Modifier),
        // By name: an enum is another object in the next process, which would then find nothing of what it saved.
      ) { states.SaveableStateProvider(page.tab.name) { page.content(hosts.getValue(page.tab)) } }
    }
  }
}

/** The shell settles once when the app starts, over what is already there. */
@Composable
private fun rememberSettle(): Animatable<Float, *> {
  val policy = LocalMotionPolicy.current
  var settled by rememberSaveable { mutableStateOf(false) }
  val settle = remember { Animatable(if (settled) 1f else 0f) }
  LaunchedEffect(Unit) {
    settled = true
    settle.animateTo(1f, policy.movement(Duration.Slow))
  }
  return settle
}

@Composable
private fun rememberKeyboardUp(): androidx.compose.runtime.State<Boolean> {
  val density = LocalDensity.current
  val ime = WindowInsets.ime
  return remember(ime, density) { derivedStateOf { ime.getBottom(density) > with(density) { KEYBOARD.toPx() } } }
}

/** The sync line's distance above where the Library's photos begin. */
private val SYNC_ABOVE_PHOTOS = 3.dp

/** Anything lower is a bar of the system's. */
private val KEYBOARD = 80.dp

/** Above the zone where a swipe up is the system's. */
@Composable
internal fun dockBottom(): Dp = max(26.dp, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())

/** After the first frames, while the user takes in what is there. */
private const val AHEAD_MS = 2_000L
private const val AHEAD_GAP_MS = 400L
private const val HELD_FRAMES = 4

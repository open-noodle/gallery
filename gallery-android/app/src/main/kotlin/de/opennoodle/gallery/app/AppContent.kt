package de.opennoodle.gallery.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.app.background.AndroidHealth
import de.opennoodle.gallery.app.platform.profilePhoto
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.backup.NetworkKind
import de.opennoodle.gallery.core.backup.NotificationAccess
import de.opennoodle.gallery.core.media.mediaPermissions
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.ShownPage
import de.opennoodle.gallery.core.rest.connect.AppVersions
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.core.rest.connect.SignIn
import de.opennoodle.gallery.core.rest.connect.VersionNotice
import de.opennoodle.gallery.feature.backup.LocalDevicePictures
import de.opennoodle.gallery.feature.connect.ConnectActions
import de.opennoodle.gallery.feature.connect.ConnectFrame
import de.opennoodle.gallery.feature.connect.ConnectModel
import de.opennoodle.gallery.feature.connect.ConnectScreen
import de.opennoodle.gallery.feature.connect.Question
import de.opennoodle.gallery.feature.connect.Step
import de.opennoodle.gallery.feature.locked.LockedScreen
import de.opennoodle.gallery.feature.locked.PlainLockedGrid
import de.opennoodle.gallery.feature.memories.LocalMemoryStage
import de.opennoodle.gallery.feature.memories.MemoryPlayer
import de.opennoodle.gallery.feature.people.PeopleModel
import de.opennoodle.gallery.feature.people.PeoplePage
import de.opennoodle.gallery.feature.search.PageSearch
import de.opennoodle.gallery.feature.people.PersonModel
import de.opennoodle.gallery.feature.people.PersonPage
import de.opennoodle.gallery.feature.settings.AdvancedActions
import de.opennoodle.gallery.feature.settings.MirrorSetting
import de.opennoodle.gallery.feature.settings.BubbleSetting
import de.opennoodle.gallery.app.bubble.CameraBubble
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.mutableIntStateOf
import de.opennoodle.gallery.feature.settings.AdvancedScreen
import de.opennoodle.gallery.feature.settings.AdvancedState
import de.opennoodle.gallery.feature.settings.CertificateMessage
import de.opennoodle.gallery.feature.settings.DeviceIndexScreen
import de.opennoodle.gallery.feature.settings.DeviceIndexState
import de.opennoodle.gallery.feature.settings.HeadersScreen
import de.opennoodle.gallery.feature.settings.LanguageScreen
import de.opennoodle.gallery.feature.settings.License
import de.opennoodle.gallery.feature.settings.LicensesScreen
import de.opennoodle.gallery.feature.settings.PhotoGridScreen
import de.opennoodle.gallery.feature.settings.BarScreen
import de.opennoodle.gallery.feature.settings.PreferencesScreen
import de.opennoodle.gallery.feature.library.CollectionsPage
import de.opennoodle.gallery.core.model.Bar
import de.opennoodle.gallery.core.model.BarOffers
import de.opennoodle.gallery.feature.settings.SettingsScreen
import de.opennoodle.gallery.feature.settings.ViewerSettingsScreen
import de.opennoodle.gallery.feature.shell.AccountMark
import de.opennoodle.gallery.feature.shell.Connection
import de.opennoodle.gallery.feature.shell.DrawPage
import de.opennoodle.gallery.feature.shell.Pages
import de.opennoodle.gallery.feature.shell.Shell
import de.opennoodle.gallery.feature.shell.ShellActions
import de.opennoodle.gallery.feature.shell.ShellContent
import de.opennoodle.gallery.feature.shell.ShellState
import de.opennoodle.gallery.feature.shell.account.AccountActions
import de.opennoodle.gallery.feature.shell.account.AccountLink
import de.opennoodle.gallery.feature.shell.account.AccountSheet
import de.opennoodle.gallery.feature.shell.account.AccountState
import de.opennoodle.gallery.feature.editor.EditorOverlay
import de.opennoodle.gallery.feature.viewer.CastDialog
import de.opennoodle.gallery.feature.viewer.SlideshowOptions
import de.opennoodle.gallery.feature.viewer.SlideshowOverlay
import de.opennoodle.gallery.feature.viewer.PhotoDetails
import de.opennoodle.gallery.feature.viewer.ViewerOverlay
import de.opennoodle.gallery.ui.design.components.rememberAvatar
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The first screen, which the session decides, and the pages above it. */
@Composable
fun AppContent(
  graph: AppGraph,
  core: AppCore,
  model: MainViewModel,
  connect: ConnectModel,
  main: MainState,
  settings: AppSettings,
  activity: Activity,
  modifier: Modifier = Modifier,
) {
  val session = (main.session as? SessionState.Active)?.session
  val page: DrawPage = { shown, beside -> Destination(shown, beside, graph, core, model, connect, settings, activity) }
  Box(modifier.fillMaxSize()) {
    if (session == null) {
      Pages(main.navigation, model::navigate, page, Modifier) { Connect(main, connect, model, core, activity) }
    } else {
      LocalNetworkQuestion(core, activity)
      key(session) { SignedIn(session, graph, core, model, main.navigation, settings, page, activity, Modifier) }
    }
    LinkNotices(model, Modifier.align(Alignment.BottomCenter))
  }
}

/** Why a link, or what another app handed over, opened nothing: once, plainly, over whatever there is. */
@Composable
private fun LinkNotices(model: MainViewModel, modifier: Modifier) {
  val notice by model.notice.collectAsStateWithLifecycle()
  val host = remember { SnackbarHostState() }
  val text = notice?.let {
    tr(
      when (it) {
        LinkNotice.Unsupported -> S.open_link_unsupported
        LinkNotice.ReadOnly -> S.open_link_read_only
        LinkNotice.NotHere -> S.open_link_not_here
      },
    )
  }
  LaunchedEffect(notice) {
    if (text != null) {
      host.showSnackbar(text)
      model.noticed()
    }
  }
  SnackbarHost(host, modifier.safeDrawingPadding().padding(bottom = 72.dp).testTag("link-notice"))
}

@Composable
private fun SignedIn(
  session: Session,
  graph: AppGraph,
  core: AppCore,
  model: MainViewModel,
  navigation: Navigation,
  settings: AppSettings,
  page: DrawPage,
  activity: Activity,
  modifier: Modifier,
) {
  val link by core.connection.link.collectAsStateWithLifecycle()
  val facts by core.facts.state.collectAsStateWithLifecycle()
  // Not its progress, which would draw the shell anew with every few lines.
  val syncing by remember(core) { core.sync.status.map { it.isRunning }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
  val known by core.account.facts.collectAsStateWithLifecycle()
  val file by core.account.picture.collectAsStateWithLifecycle()
  var account by rememberSaveable { mutableStateOf(false) }
  var casting by rememberSaveable { mutableStateOf(false) }
  val cast by core.casting.state.collectAsStateWithLifecycle()
  val backup = rememberBackupSlot(core) { model.navigate { it.push(Route.Backup) } }
  val backupRow = rememberBackupRow(core, backup)
  val freeUpRow = rememberFreeUpRow(core, settings.readOnly) { model.navigate { it.push(Route.FreeUpSpace) } }
  val isAccountOpen by rememberUpdatedState(account)
  val picture = rememberAvatar(file)
  val user = core.sessions.secret?.user
  val name = known.user?.name?.ifEmpty { null } ?: user?.name.orEmpty()
  val color = known.user?.avatarColor ?: "primary"
  val policy = Policy(readOnly = settings.readOnly)
  val capabilities = remember(facts) { facts.capabilities() }
  val notice = VersionNotice.of(facts, APP_VERSIONS, known.user?.isAdmin ?: user?.isAdmin ?: false)
  val stage = rememberMemories(core, session, model, activity)
  val viewerAdds = rememberViewerAdds(core)
  val viewer = rememberViewer(core, model, activity, viewerAdds)
  val editor = rememberEditor(core, activity)
  val details = rememberDetails(core, model, activity)
  val covering = remember { Covering() }
  val search = rememberSearchSession(core, session, model)
  WireSearchActions(core, search, model)
  // The selection bar's Search, on every page with a selection bar, those drawing their own too.
  val selectionSearch = remember(core, model, search, settings.readOnly) {
    if (settings.readOnly) null else searchWithSelection(model::navigate, { now -> startSearch(core, now, Policy(readOnly = core.appSettings.state.value.readOnly)) }, search.typing)
  }
  // The navigation says where a search is open; read-only mode ends it.
  LaunchedEffect(search, navigation.search, settings.readOnly) { search.follow(navigation.search.takeIf { !settings.readOnly }) }
  // A list's search the same: what is typed belongs to the list the navigation searches, and goes with it.
  val listed = PageSearch.listOf(navigation).takeIf { !settings.readOnly }
  LaunchedEffect(core, listed) { core.listSearch.follow(listed) }
  val content = remember(page, stage, viewer, viewerAdds, details, editor, search) {
    ShellContent(
      Registry.tabs({ core }, page), Registry.search({ core }, search),
      over = { host ->
        MemoryPlayer(stage, covered = isAccountOpen) { host.covers = covering.memory(it) }
        // Above a memory, whose photos it may show.
        ViewerOverlay(viewer, { host.covers = covering.viewer(it) }, details = { PhotoDetails(it, details) })
        // Add's picker and the locked folder's question, over the viewer.
        ViewerAddsLayer(viewerAdds, core)
        // Above the viewer, which stays open beneath it and shows the edited photo once it is saved.
        EditorOverlay(editor, { host.covers = covering.editor(it) })
        // Above the viewer it may be started from.
        SlideshowOverlay(viewer, { host.covers = covering.show(it) })
      },
      page,
    )
  }
  val toggleReadOnly = remember(core, model) { { setReadOnly(core, model, !core.appSettings.state.value.readOnly) } }
  val actions = remember(model) {
    object : ShellActions {
      override fun navigate(change: (Navigation) -> Navigation) = model.navigate(change)
      override fun openAccount() {
        account = true
      }
      override fun toggleReadOnly() = toggleReadOnly()
      override fun openCast() {
        casting = true
      }
    }
  }
  val pictures = remember(core) { devicePictures(core) }
  val wide = isWideWindow()
  val hasCleanup = rememberHasCleanup(core)
  if (!settings.introduced) {
    CompositionLocalProvider(LocalDevicePictures provides pictures) { Arrival(modifier) { Introduction(graph, core, model, activity) } }
    return
  }
  CompositionLocalProvider(LocalDevicePictures provides pictures, LocalMemoryStage provides stage, LocalSelectionSearch provides selectionSearch, LocalSearchSession provides search) { Arrival(modifier) { Shell(
    ShellState(
      navigation, capabilities, policy, Connection.of(link), syncing,
      AccountMark(name, color, picture, backup, hasNotice = notice != null),
      // Flutter's bars show it only while casting, and not to somebody else holding the phone.
      castingTo = cast.receiver?.name?.takeIf { cast.isConnected && !settings.readOnly },
      bar = Bar.parse(settings.bar), barWide = Bar.parse(settings.barWide), hasCleanup = hasCleanup,
    ),
    content, actions,
  ) } }
  LaunchedEffect(core) { core.linkPhotos.keepOnly(navigation) }
  LaunchedEffect(core, navigation) { core.incoming.follow(navigation) }
  LaunchedEffect(core, navigation.isInLocked) { if (!navigation.isInLocked) core.locked.left() }
  (core.sessions.state.collectAsStateWithLifecycle().value as? SessionState.Active)?.let { News(core, it.session, navigation, settings, capabilities) }
  if (casting) CastDialog(core.casting, link?.isAvailable == true) { casting = false }
  val sheet = remember(core, activity) { AccountSheetModel(graph, core, model, activity, toggleReadOnly) }
  if (account) {
    LaunchedEffect(core) { core.account.refresh() }
    AccountSheet(
      AccountState(
        name, known.user?.email?.ifEmpty { null } ?: user?.email.orEmpty(), color, picture, policy, link, known.usage,
        "${BuildConfig.VERSION_NAME} build.${BuildConfig.VERSION_CODE}", facts.version?.toString(), facts.latest?.toString(), notice, rows = listOfNotNull(backupRow, freeUpRow),
        pictureBusy = sheet.pictureBusy, pictureFailed = sheet.pictureFailed, approving = sheet.approving,
        signingOut = sheet.signingOut, signOutFailed = sheet.signOutFailed,
        // Somebody else has the phone: Photos is all there is.
        collections = !policy.readOnly && Tab.Library !in barTabs(settings, capabilities, hasCleanup, wide),
      ),
      sheet, onClose = { account = false },
    )
  }
}

/** The form gives way to what follows: once, and not again in a window that is made again, which would go blank with every turn. */
@Composable
internal fun Arrival(modifier: Modifier, content: @Composable () -> Unit) {
  val policy = LocalMotionPolicy.current
  var hasArrived by rememberSaveable { mutableStateOf(false) }
  val shown = remember { Animatable(if (hasArrived) 1f else 0f) }
  LaunchedEffect(Unit) {
    hasArrived = true
    policy.fading { shown.animateTo(1f, policy.fade(Duration.Slow)) }
  }
  Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).graphicsLayer { alpha = shown.value }) { content() }
}

private fun setReadOnly(core: AppCore, model: MainViewModel, on: Boolean) {
  core.appSettings.change { it.copy(readOnly = on) }
  if (on && core.sessions.state.value is SessionState.Active) model.navigate { it.readOnly() }
}

/** Whether the memory player or the viewer hides everything beneath them. */
private class Covering {
  private var byMemory = false
  private var byViewer = false
  private var byEditor = false
  private var byShow = false

  private val any get() = byMemory || byViewer || byEditor || byShow

  fun memory(on: Boolean): Boolean {
    byMemory = on
    return any
  }

  fun viewer(on: Boolean): Boolean {
    byViewer = on
    return any
  }

  fun editor(on: Boolean): Boolean {
    byEditor = on
    return any
  }

  fun show(on: Boolean): Boolean {
    byShow = on
    return any
  }
}

/** What the account sheet is doing. Its work outlives it. */
private class AccountSheetModel(
  private val graph: AppGraph,
  private val core: AppCore,
  private val model: MainViewModel,
  private val activity: Activity,
  private val onReadOnly: () -> Unit,
) : AccountActions {
  var pictureBusy by mutableStateOf(false)
    private set
  var pictureFailed by mutableStateOf(false)
    private set
  var approving by mutableStateOf(false)
    private set
  var signingOut by mutableStateOf(false)
    private set
  var signOutFailed by mutableStateOf(false)
    private set

  override fun setPicture(photo: Uri) {
    pictureBusy = true
    pictureFailed = false
    graph.scope.launch {
      val jpeg = withContext(Dispatchers.IO) { profilePhoto(graph.app, photo) }
      pictureFailed = jpeg == null || core.account.setPicture(jpeg) != null
      pictureBusy = false
    }
  }

  override fun toggleReadOnly() = onReadOnly()

  override fun approveNetwork() {
    approving = true
    graph.scope.launch {
      val session = (core.sessions.state.value as? SessionState.Active)?.session
      val shown = core.connection.link.value?.unverifiedNetwork
      if (session != null && shown != null) core.connection.approveNetwork(session, shown)
      approving = false
    }
  }

  override fun open(route: Route) = model.navigate { it.push(route) }

  override fun view(link: AccountLink) = activity.view(link.url)

  override fun signOut() {
    signingOut = true
    signOutFailed = false
    graph.scope.launch {
      signOutFailed = !core.signIn.signOut()
      signingOut = false
    }
  }
}

internal val APP_VERSIONS =
  AppVersions(checkNotNull(ServerVersion.parse(BuildConfig.GALLERY_VERSION)), checkNotNull(ServerVersion.parse(BuildConfig.IMMICH_VERSION)))

@Composable
private fun Connect(main: MainState, connect: ConnectModel, model: MainViewModel, core: AppCore, activity: Activity) {
  val offline by remember(core) { core.networkKind.map { it == NetworkKind.None } }.collectAsStateWithLifecycle(false)
  val state by connect.state.collectAsStateWithLifecycle()
  OnBack(BackLayer.Page, state.step != Step.Address || state.question is Question.PlainHttp || state.question == Question.LocalNetwork) { connect.back() }
  // Sent to Android's settings, the user starts the search again when back.
  val askLocalNetwork = rememberLocalNetworkRequest(activity) { granted ->
    core.localNetworkAnswered()
    if (granted == null) connect.dismiss() else connect.answer(granted)
  }
  val actions = remember(connect, model, askLocalNetwork) {
    object : ConnectActions {
      override fun setAddress(text: String) = connect.setAddress(text)
      override fun find() = connect.find()
      override fun setEmail(text: String) = connect.setEmail(text)
      override fun password(password: String) = connect.password(password)
      override fun oauth() = connect.oauth()
      override fun demo() = connect.demo()
      override fun retryOptions() = connect.retryOptions()
      override fun changePassword(current: String, new: String) = connect.changePassword(current, new)
      override fun answer(yes: Boolean) = connect.answer(yes)
      override fun dismiss() = connect.dismiss()
      override fun back() {
        connect.back()
      }
      override fun openSettings() = model.navigate { it.push(Route.Settings) }
      override fun askLocalNetwork() = askLocalNetwork()
    }
  }
  val name = androidx.compose.ui.res.stringResource(R.string.app_name)
  ConnectScreen(ConnectFrame(name, BuildConfig.VERSION_NAME, main.pending, main.session is SessionState.Expired, offline), state, actions, intro = connect.intro)
}

/** A page of the stack. Each slice adds its own, here and in [Registry.canOpen]. */
@Composable
private fun Destination(
  shown: ShownPage,
  beside: Boolean,
  graph: AppGraph,
  core: AppCore,
  model: MainViewModel,
  connect: ConnectModel,
  settings: AppSettings,
  activity: Activity,
) {
  val id = shown.page.id
  // What the page opens and the grid it draws are its own, for a search shown in their place.
  AsPage(core, id) { PageContent(shown, beside, graph, core, model, connect, settings, activity) }
}

@Composable
private fun PageContent(
  shown: ShownPage,
  beside: Boolean,
  graph: AppGraph,
  core: AppCore,
  model: MainViewModel,
  connect: ConnectModel,
  settings: AppSettings,
  activity: Activity,
) {
  val id = shown.page.id
  val leave = { model.navigate { it.leave(id) } }
  when (val route = shown.page.route) {
    Route.Settings -> SettingsScreen(
      leave, { to -> model.navigate { it.openSection(to, beside) } }, beside = beside, section = shown.section?.route,
      signedIn = core.sessions.state.collectAsStateWithLifecycle().value is SessionState.Active,
    ) { Section(it, null, graph, core, model, connect, settings, activity) }
    Route.PreferenceSettings, Route.BarSettings, Route.PhotoGridSettings, Route.ViewerSettings, Route.LanguageSettings, Route.AdvancedSettings, Route.DeviceIndex, Route.Logs,
    Route.BackupOptions, Route.NotificationSettings, Route.NetworkingSettings, Route.SyncStatus, Route.WhatsNew ->
      Section(route, leave, graph, core, model, connect, settings, activity)
    is Route.HeaderSettings -> {
      val headers by core.settings.headers.collectAsStateWithLifecycle()
      HeadersScreen(route.origin, headers[route.origin].orEmpty(), { graph.scope.launch { core.settings.setHeaders(route.origin, it) }; leave() }, leave)
    }
    Route.Licenses -> {
      val licenses by produceState<List<License>?>(null) {
        value = withContext(Dispatchers.IO) { OWN_LICENSE + License.parse(activity.assets.open("licenses.tsv").use { it.readBytes().decodeToString() }) }
      }
      LicensesScreen(licenses, activity::view, leave)
    }
    Route.Backup, Route.BackupAlbums, Route.BackupVerify, is Route.BackupPhotos, is Route.BackupChecked, Route.FreeUpSpace ->
      // A notice opens it too, and somebody else may have the phone.
      if (settings.readOnly) LaunchedEffect(id) { leave() } else BackupDestination(route, leave, graph, core, model, activity)
    Route.SharedLinks, is Route.SharedLink, is Route.NewLink, Route.Partners, is Route.Partner, is Route.AlbumActivity -> SharingDestination(route, core, model, activity, leave)
    Route.People, is Route.SpacePeople -> {
      val open = { person: PersonRef -> model.navigate { it.push(Route.Person(person.id, person.space)) } }
      val people = rememberPeople(core, (route as? Route.SpacePeople)?.space)
      // Somebody else has the phone.
      if (settings.readOnly) LaunchedEffect(id) { leave() } else PeoplePage(people, core.faces, open, leave, search = core.listSearch)
    }
    is Route.Person -> {
      val scope = rememberCoroutineScope()
      val port = pagePort(core)
      val person = remember(core, route) { PersonModel(scope, core.collections, port, core.collectionContext, PersonRef(route.id, route.space)) }
      // The person's Search: the Library with that person, not their own page, which the dock's Search searches. A space's
      // person whose space isn't shown in the timeline can't be searched there: a toast says so and nothing opens.
      val toasts = remember { androidx.compose.material3.SnackbarHostState() }
      val strings = de.opennoodle.gallery.ui.design.strings.LocalStrings.current
      val sessionSearch = LocalSearchSession.current
      val search: (de.opennoodle.gallery.core.api.Person) -> Unit = { found ->
        val ref = found.ref
        val named = ref.space?.let { space -> SearchScope.SpacePerson("$space", "${ref.id}", found.name) } ?: SearchScope.PersonalPerson("${ref.id}", found.name)
        val start = de.opennoodle.gallery.core.rest.search.SearchStart.person(named)
        val spaces = sessionSearch?.spaces?.invoke() ?: de.opennoodle.gallery.core.rest.search.SearchSpaces()
        val policy = Policy(readOnly = settings.readOnly)
        if (start.into(SearchScope.Photos(), spaces) == null) {
          val told = de.opennoodle.gallery.feature.search.droppedText(strings, de.opennoodle.gallery.feature.search.SearchDropped(listOf(found.name), SearchScope.Photos()))
          scope.launch { toasts.showSnackbar(told) }
        } else {
          model.navigate { now -> searchLibrary(core, now, policy, start, spaces) ?: now }
        }
      }
      if (settings.readOnly) LaunchedEffect(id) { leave() } else androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        PersonPage(person, core.faces, remember(core) { PersonTimelineGrid(core.photoGrid) { scope, row -> core.viewer?.open(scope, row) } }, leave, onSearch = search, videos = rememberPersonVideos(core))
        de.opennoodle.gallery.ui.design.components.ToastHost(
          toasts, Modifier.align(androidx.compose.ui.Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp).testTag("person-toasts"),
        )
      }
    }
    is Route.Search -> if (settings.readOnly) LaunchedEffect(id) { leave() } else SearchDestination(route, core, model, id)
    is Route.Photos, Route.DeviceAlbums, is Route.DeviceAlbum ->
      LibraryDestination(route, core, settings.readOnly, { to -> model.navigate { it.push(to) } }, leave)
    Route.LockedFolder -> {
      val locked = remember(core) { core.lockedPage() }
      if (settings.readOnly) LaunchedEffect(id) { leave() } else LockedScreen(locked, remember(core) { PlainLockedGrid(core.lockedPictures, locked::check) }, leave)
    }
    Route.Collections -> if (settings.readOnly) LaunchedEffect(id) { leave() } else {
      val facts by core.facts.state.collectAsStateWithLifecycle()
      val slots = remember(core) { Registry.librarySlots(core) }
      val tabs = barTabs(settings, facts.capabilities(), rememberHasCleanup(core), isWideWindow())
      CollectionsPage(core.library, core.libraryPictures, slots, tabs, { to -> model.navigate { it.push(to) } }, leave)
    }
    Route.Places, is Route.Place, is Route.Map ->
      if (settings.readOnly) LaunchedEffect(id) { leave() } else PlacesDestination(id, route, core, model, leave)
    Route.Memories, is Route.Memory -> MemoryDestination(route, core, leave)
    // Somebody else has the phone.
    is Route.Folder -> if (settings.readOnly) LaunchedEffect(id) { leave() } else FolderDestination(route, core, model, leave)
    Route.Cleanup, is Route.CleanupRewind, is Route.CleanupQueue, is Route.CleanupYear ->
      if (settings.readOnly) LaunchedEffect(id) { leave() } else CleanupDestination(route, core, model, leave)
    is Route.Troubleshoot -> if (settings.readOnly) LaunchedEffect(id) { leave() } else Troubleshoot(core, route.row, leave)
    // It opens over whatever there is, and is no page of its own.
    is Route.Asset -> AssetDestination(route, core, model, leave)
    is Route.Incoming, is Route.OpenedFile -> IncomingDestination(route, core, settings, leave)
    is Route.Album, is Route.Space, is Route.SpaceMembers, is Route.SpaceAlbums, is Route.SpaceAlbum, is Route.AddPhotos ->
      // Somebody else has the phone: Photos is all there is.
      if (settings.readOnly) LaunchedEffect(id) { leave() } else CollectionsDestination(route, id, core, model, activity, leave)
    // Destinations arrive with their slices.
    Route.Connect ->
      LaunchedEffect(id) { leave() }
  }
}

/** Of everybody, or of one space. */
@Composable
fun rememberPeople(core: AppCore, space: RemoteId?): PeopleModel {
  val scope = rememberCoroutineScope()
  return remember(core, space) { PeopleModel(scope, core.collections, core.appSettings, core.collectionContext, space) }
}

/** For the Library's `PeopleShelf`: everybody, those on most photos first. */
@Composable
fun rememberPeopleShelf(core: AppCore): PeopleModel {
  val scope = rememberCoroutineScope()
  return remember(core) { PeopleModel(scope, core.collections, core.appSettings, core.collectionContext, fixed = PeopleQuery()) }
}

private val OWN_LICENSE = listOf(License("Gallery", BuildConfig.VERSION_NAME, "GNU Affero General Public License v3.0", "https://github.com/open-noodle/gallery/blob/main/LICENSE"))

/** A part of the settings, as a page of its own or, without [onBack], beside their list. */
@Composable
private fun Section(
  route: Route,
  onBack: (() -> Unit)?,
  graph: AppGraph,
  core: AppCore,
  model: MainViewModel,
  connect: ConnectModel,
  settings: AppSettings,
  activity: Activity,
) {
  when (route) {
    Route.PreferenceSettings -> {
      val facts by core.facts.state.collectAsStateWithLifecycle()
      val signedIn = core.sessions.state.collectAsStateWithLifecycle().value is SessionState.Active
      PreferencesScreen(
        settings, Capability.SharedSpaces in facts.capabilities(), core.appSettings::change, onBack,
        onBar = if (signedIn) ({ model.navigate { it.push(Route.BarSettings) } }) else null,
      )
    }
    Route.BarSettings -> {
      val facts by core.facts.state.collectAsStateWithLifecycle()
      BarScreen(settings, BarOffers.of(facts.capabilities(), rememberHasCleanup(core)), isWideWindow(), core.appSettings::change, onBack)
    }
    Route.PhotoGridSettings -> {
      val facts by core.facts.state.collectAsStateWithLifecycle()
      PhotoGridScreen(
        settings.photoGrid, Capability.SharedSpaces in facts.capabilities(), { edit -> core.appSettings.change { it.copy(photoGrid = edit(it.photoGrid)) } }, onBack,
      )
    }
    Route.ViewerSettings -> {
      val facts by core.facts.state.collectAsStateWithLifecycle()
      ViewerSettingsScreen(
        settings.viewer, Capability.DataSaverVideo in facts.capabilities(), showsHdr(LocalConfiguration.current),
        { edit -> core.appSettings.change { it.copy(viewer = edit(it.viewer)) } }, onBack,
      ) {
        SlideshowOptions(settings.viewer.slideshow, { edit -> core.appSettings.change { it.copy(viewer = it.viewer.copy(slideshow = edit(it.viewer.slideshow))) } })
      }
    }
    Route.LanguageSettings -> LanguageScreen(graph.strings.shipped, graph.language.current(), { graph.language.choose(it, activity) }, onBack)
    Route.AdvancedSettings -> Advanced(graph, core, model, connect, settings, activity, onBack)
    Route.NetworkingSettings, Route.SyncStatus, Route.WhatsNew, Route.Logs -> SettingsSection(route, onBack, graph, core, model, activity)
    Route.DeviceIndex -> Device(graph, core, activity, onBack)
    Route.BackupOptions, Route.NotificationSettings -> BackupSettingsSection(route, onBack, graph, core, model, settings, activity)
    else -> Unit
  }
}

@Composable
private fun Advanced(graph: AppGraph, core: AppCore, model: MainViewModel, connect: ConnectModel, settings: AppSettings, activity: Activity, onBack: (() -> Unit)?) {
  val level by core.appLog.level.collectAsStateWithLifecycle()
  val headers by core.settings.headers.collectAsStateWithLifecycle()
  val certificate by core.settings.certificate.collectAsStateWithLifecycle()
  var message by remember { mutableStateOf<CertificateMessage?>(null) }
  val link by core.connection.link.collectAsStateWithLifecycle()
  // What headers and certificate are for: the server in use, or the one about to be.
  val server = link?.address ?: SignIn.withoutPassword(connect.state.collectAsStateWithLifecycle().value.address)
  val cache = remember(core, activity) { ImageCache(graph.scope, core, activity) }
  val preferRemote by core.imageSettings.preferRemote.collectAsStateWithLifecycle()
  val thumbnails by core.imageSettings.thumbnailBytes.collectAsStateWithLifecycle()
  val previews by core.imageSettings.previewBytes.collectAsStateWithLifecycle()
  // Android says nothing when media management is allowed on its page: it is read again with every return.
  var returns by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) {
    returns++
    onPauseOrDispose { }
  }
  val mirror = remember(settings.mirrorServerTrash, returns) {
    core.mediaManagement.takeIf { it.isSupported }?.let { MirrorSetting(settings.mirrorServerTrash, it.mayManageMedia()) }
  }
  val bubble = remember(settings.cameraBubble, returns) {
    BubbleSetting(settings.cameraBubble, CameraBubble.mayDrawOverApps(activity), CameraBubble.hasUsageAccess(activity))
  }
  val actions = remember(core) {
    object : AdvancedActions {
      override fun setLevel(level: LogLevel) {
        graph.scope.launch { core.appLog.setLevel(level) }
      }

      override fun originOf(address: String) = core.settings.originOf(address)

      override fun saved(address: String) = SignIn.withoutPassword(address)

      override fun openHeaders(origin: String) = model.navigate { it.push(Route.HeaderSettings(origin)) }

      override fun importCertificate(origin: String, file: android.net.Uri, password: String) {
        graph.scope.launch {
          val bytes = withContext(Dispatchers.IO) {
            try {
              activity.contentResolver.openInputStream(file)?.use { it.readAtMost(MAX_CERTIFICATE) }
            } catch (_: IOException) {
              null
            }
          }
          val imported = bytes != null && core.settings.importCertificate(origin, bytes, password)
          message = if (imported) CertificateMessage.Imported else CertificateMessage.Invalid
        }
      }

      override fun useInstalledCertificate(origin: String, alias: String) {
        graph.scope.launch { core.settings.useInstalledCertificate(origin, alias) }
      }

      override fun setReadOnly(on: Boolean) = setReadOnly(core, model, on)
      override fun setTroubleshooting(on: Boolean) = core.appSettings.change { it.copy(troubleshooting = on) }
      override fun setPreferRemote(on: Boolean) {
        graph.scope.launch { core.imageSettings.setPreferRemote(on) }
      }

      override fun setCache(thumbnails: Long, previews: Long) {
        graph.scope.launch { core.imageSettings.setCacheBytes(thumbnails, previews) }
      }

      override fun clearImageCache() = cache.clear()
      override fun sizeOf(bytes: Long) = ImageCache.sizeOf(bytes)

      // Turned on, it asks for what it needs at once, as Flutter does.
      override fun setMirror(on: Boolean) {
        core.appSettings.change { it.copy(mirrorServerTrash = on) }
        if (on && !core.mediaManagement.mayManageMedia()) allowMediaManagement()
      }

      override fun allowMediaManagement() {
        core.mediaManagement.settingsPage()?.let { page -> runCatching { activity.startActivity(page) } }
      }

      // As trash mirroring: turned on, it asks at once for what it cannot do without.
      override fun setCameraBubble(on: Boolean) {
        core.appSettings.change { it.copy(cameraBubble = on) }
        if (on && !CameraBubble.mayDrawOverApps(activity)) allowDrawOverApps()
      }

      override fun allowDrawOverApps() {
        runCatching { activity.startActivity(CameraBubble.drawOverAppsPage(activity)) }
      }

      override fun allowUsageAccess() {
        runCatching { activity.startActivity(CameraBubble.usageAccessPage()) }
      }

      override fun removeCertificate() {
        graph.scope.launch {
          core.settings.removeCertificate()
          message = CertificateMessage.Removed
        }
      }
    }
  }
  AdvancedScreen(
    AdvancedState(
      level, server, headers, certificate, message, settings.readOnly, settings.troubleshooting, preferRemote, cache.state.copy(thumbnails = thumbnails, previews = previews),
      mirror, bubble,
    ),
    actions, onBack,
  )
}

@Composable
private fun Device(graph: AppGraph, core: AppCore, activity: Activity, onBack: (() -> Unit)?) {
  val state by produceState<DeviceIndexState?>(null, core) {
    val port = core.device
    val account = (core.sessions.state.value as? SessionState.Active)?.session?.account
    core.health.shownBy(activity)
    combine(port.index, port.hashing, port.albums(account), core.background.changes, core.health.state) { index, hashing, albums, _, health ->
      DeviceIndexState(index, hashing, albums, core.background.report(), health)
    }.collect { value = it }
  }
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    core.health.notificationsAsked()
    core.health.shownBy(activity)
  }
  DeviceIndexScreen(
    state, mediaPermissions() + listOfNotNull(AndroidHealth.LOCAL_NETWORK.takeIf { state?.health?.localNetworkAllowed == false }),
    onRefresh = { graph.scope.launch { core.device.refresh() } },
    onRetry = { graph.scope.launch { core.device.retryFailed() } },
    onBackUpNow = { graph.scope.launch { core.background.backUpNow() } },
    onNotifications = {
      if (core.health.state.value.notifications == NotificationAccess.CanAsk) ask.launch(AndroidHealth.NOTIFICATIONS) else activity.openNotificationSettings()
    },
    onBack = onBack,
  )
}

private fun Activity.openNotificationSettings() = startActivity(
  Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName),
)

private fun InputStream.readAtMost(limit: Int): ByteArray {
  val buffer = ByteArray(limit)
  var size = 0
  while (size < limit) {
    val count = read(buffer, size, limit - size)
    if (count < 0) break
    size += count
  }
  return buffer.copyOf(size)
}

suspend fun shareLog(activity: Activity, export: suspend (OutputStream) -> Unit) {
  val file = activity.cacheDir.resolve("shared/gallery-log.txt")
  withContext(Dispatchers.IO) {
    file.parentFile?.mkdirs()
    file.outputStream().use { export(it) }
  }
  val uri = FileProvider.getUriForFile(activity, "${BuildConfig.APPLICATION_ID}.files", file)
  val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  send.clipData = ClipData.newRawUri(null, uri)
  activity.startActivity(Intent.createChooser(send, null))
}

private const val MAX_CERTIFICATE = 1_000_000

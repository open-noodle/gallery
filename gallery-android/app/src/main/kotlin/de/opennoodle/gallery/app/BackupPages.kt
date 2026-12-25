package de.opennoodle.gallery.app

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.api.FreeUpKeep
import de.opennoodle.gallery.feature.backup.FreeUpActions
import de.opennoodle.gallery.feature.backup.FreeUpPageState
import de.opennoodle.gallery.feature.backup.FreeUpPreviewScreen
import de.opennoodle.gallery.feature.backup.FreeUpScreen
import de.opennoodle.gallery.feature.backup.FreeUpStage
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.feature.backup.DeletedOnServerActions
import de.opennoodle.gallery.feature.backup.DeletedOnServerScreen
import de.opennoodle.gallery.feature.backup.DeletedOnServerState
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.strings.Strings
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.backup.BackgroundHealth
import de.opennoodle.gallery.core.backup.BackupGroup
import de.opennoodle.gallery.core.backup.BackupPhoto
import de.opennoodle.gallery.core.backup.BackupPhotos
import de.opennoodle.gallery.core.backup.BackupSettings
import de.opennoodle.gallery.core.backup.NotificationAccess
import de.opennoodle.gallery.core.backup.VerifyGroup
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.media.mediaPermissions
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.backup.AlbumActions
import de.opennoodle.gallery.feature.backup.AlbumPhotosScreen
import de.opennoodle.gallery.feature.backup.AlbumsScreen
import de.opennoodle.gallery.feature.backup.AlbumsState
import de.opennoodle.gallery.feature.backup.BackgroundRules
import de.opennoodle.gallery.feature.backup.BackupOptions
import de.opennoodle.gallery.feature.backup.BackupPart
import de.opennoodle.gallery.feature.backup.BackupScreen
import de.opennoodle.gallery.feature.backup.CheckedScreen
import de.opennoodle.gallery.feature.backup.DevicePictures
import de.opennoodle.gallery.feature.backup.Fix
import de.opennoodle.gallery.feature.backup.IntroActions
import de.opennoodle.gallery.feature.backup.IntroScreen
import de.opennoodle.gallery.feature.backup.IntroState
import de.opennoodle.gallery.feature.backup.Mark
import de.opennoodle.gallery.feature.backup.Moments
import de.opennoodle.gallery.feature.backup.NoticeChannel
import de.opennoodle.gallery.feature.backup.NotificationsScreen
import de.opennoodle.gallery.feature.backup.OptionsActions
import de.opennoodle.gallery.feature.backup.OptionsScreen
import de.opennoodle.gallery.feature.backup.PhotoActions
import de.opennoodle.gallery.feature.backup.PhotosScreen
import de.opennoodle.gallery.feature.backup.PhotosState
import de.opennoodle.gallery.feature.backup.Problem
import de.opennoodle.gallery.feature.backup.Remedy
import de.opennoodle.gallery.feature.backup.SettingsLinks
import de.opennoodle.gallery.feature.backup.Situation
import de.opennoodle.gallery.feature.backup.StatusActions
import de.opennoodle.gallery.feature.backup.StatusState
import de.opennoodle.gallery.feature.backup.SystemFacts
import de.opennoodle.gallery.feature.backup.VerifyActions
import de.opennoodle.gallery.feature.backup.VerifyPage
import de.opennoodle.gallery.feature.backup.VerifyScreen
import de.opennoodle.gallery.feature.backup.VerifyState
import de.opennoodle.gallery.feature.backup.albumsLine
import de.opennoodle.gallery.feature.backup.mark
import de.opennoodle.gallery.feature.backup.openSettings
import de.opennoodle.gallery.feature.backup.say
import de.opennoodle.gallery.feature.backup.sentence
import de.opennoodle.gallery.feature.backup.trouble
import de.opennoodle.gallery.feature.backup.sign
import de.opennoodle.gallery.feature.backup.suggestion
import de.opennoodle.gallery.feature.shell.BackupBadge
import de.opennoodle.gallery.feature.shell.BackupSlot
import de.opennoodle.gallery.feature.shell.BackupTrouble
import de.opennoodle.gallery.feature.shell.account.AccountRow
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/** Pictures of files that may be in no timeline. */
fun devicePictures(core: AppCore) = DevicePictures { picture, side ->
  try {
    val subject = ImageSubject.Photo(AssetRef(RowKey(-1, picture.key.id), device = picture.key), version = 0, isVideo = picture.isVideo)
    core.images.loader.load(ImageRequest(subject, ImagePurpose.Cell, side.coerceAtLeast(1))).picture.asImageBitmap()
  } catch (_: ImageError) {
    null
  }
}

/** What the shell shows of backup. Null while nothing is known. */
@Composable
fun rememberBackupSlot(core: AppCore, open: () -> Unit): BackupSlot? {
  val strings = LocalStrings.current
  val context = androidx.compose.ui.platform.LocalContext.current
  val situation by core.screens.situation.collectAsStateWithLifecycle()
  val said = remember(situation) { say(situation) }
  val badge = when (val mark = mark(said)) {
    null -> null
    Mark.Off -> BackupBadge.Off
    is Mark.Working -> BackupBadge.Working(mark.progress)
    Mark.Waiting -> BackupBadge.Waiting
    Mark.Attention -> BackupBadge.Attention
    Mark.Failing -> BackupBadge.Failing
    Mark.Done -> BackupBadge.Done
  }
  val moments = Moments(strings, android.text.format.DateFormat.is24HourFormat(context))
  val sentence = remember(said, strings, situation.now) { strings.sentence(said, moments, situation.now) }
  // While the picture has its "!", the account sheet says it first, with a way to backup.
  val trouble = remember(said, strings, situation.now) { strings.trouble(said, moments, situation.now)?.let { BackupTrouble(it.text, it.action) } }
  val current by rememberUpdatedState(open)
  return remember(badge, sentence, trouble?.text, trouble?.action) { badge?.let { BackupSlot(it, sentence, trouble) { current() } } }
}

/** The same in the account sheet, with the sign of the page it leads to: no check while anything is on its way. */
@Composable
fun rememberBackupRow(core: AppCore, slot: BackupSlot?): AccountRow? {
  val situation by core.screens.situation.collectAsStateWithLifecycle()
  val sign = remember(situation) { say(situation).sign }
  return slot?.let { AccountRow(sign, tr(S.backup), "backup", it.sentence, it.onOpen) }
}

/**
 * Free up space in the account sheet, as Flutter has it: only while device deletion is on, someone is signed in, and not
 * in read-only mode, where somebody else may have the phone.
 */
@Composable
fun rememberFreeUpRow(core: AppCore, readOnly: Boolean, open: () -> Unit): AccountRow? {
  val signedIn = core.sessions.state.collectAsStateWithLifecycle().value is SessionState.Active
  if (!DeviceDeletionSwitch.isOn || !signedIn || readOnly) return null
  val current by rememberUpdatedState(open)
  return AccountRow(StatusIcons.Storage, tr(S.free_up_space), "free-up-space", tr(S.free_up_space_settings_subtitle)) { current() }
}

/** Free up space and, over it, the preview of what would go. The screen stays on while it is shown. */
@Composable
private fun FreeUp(core: AppCore, situation: Situation, leave: () -> Unit) {
  val model = core.freeUpPage.collectAsStateWithLifecycle().value
  if (model == null || !model.isOffered) {
    LaunchedEffect(Unit) { leave() }
    return
  }
  val settings by model.settings.collectAsStateWithLifecycle()
  val stage by model.stage.collectAsStateWithLifecycle()
  val albums = situation.albums
  LaunchedEffect(model, albums) { albums?.let(model::albumsKnown) }
  KeepScreenOn(true)
  var previewing by rememberSaveable { mutableStateOf(false) }
  val found = (stage as? FreeUpStage.Found)?.scan
  if (previewing && found != null) {
    BackHandler { previewing = false }
    FreeUpPreviewScreen(found.photos, { previewing = false })
    return
  }
  val actions = remember(model, leave) {
    object : FreeUpActions {
      override fun keep(days: Int) = model.keep(days)
      override fun pick(date: Long) = model.pick(date)
      override fun keepFavorites(on: Boolean) = model.keepFavorites(on)
      override fun keepType(type: FreeUpKeep) = model.keepType(type)
      override fun toggleAlbum(album: DeviceAlbum) = model.toggleAlbum(album.id)
      override fun scan() = model.scan()
      override fun remove() = model.remove()
      override fun again() = model.again()
      override fun preview() {
        previewing = true
      }

      override fun back() = leave()
    }
  }
  FreeUpScreen(FreeUpPageState(settings, model.preset, stage, albums, situation.link?.isAvailable == false), actions)
}

/** Asks Android. Where it does not ask any more, it answers at once, and only its settings help. */
class Permissions(val photos: () -> Unit, val location: (() -> Unit) -> Unit, val notifications: (() -> Unit) -> Unit)

/** What is asked for: what [Disclosed] says before Android asks. */
private enum class Asked { Photos, Location, Notifications }

/**
 * [disclosed]: the page that calls it already says what Android will ask for, why, and what becomes of it, and asks only on a tap
 * (the introduction). Everywhere else a dialog says it first, and Android asks only when it is agreed to: Google Play's prominent
 * disclosure.
 */
@Composable
fun rememberPermissions(core: AppCore, activity: Activity, disclosed: Boolean = false, onAsked: () -> Unit = {}): Permissions {
  val scope = rememberCoroutineScope()
  var disclosing by rememberSaveable { mutableStateOf<Asked?>(null) }
  var disclosedThen by remember { mutableStateOf<() -> Unit>({ }) }
  var then by remember { mutableStateOf<() -> Unit>({ }) }
  var began by remember { mutableStateOf(0L) }
  val photos = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
    val refused = answers.isNotEmpty() && answers.filterKeys { it != Manifest.permission.ACCESS_MEDIA_LOCATION }.values.none { it }
    if (refused && answeredByItself(began, activity, mediaPermissions().first())) activity.openSettings(SettingsLinks.app(activity.packageName))
    onAsked()
    scope.launch { core.device.refresh() }
  }
  val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (!granted && answeredByItself(began, activity, Manifest.permission.ACCESS_MEDIA_LOCATION)) activity.openSettings(SettingsLinks.app(activity.packageName))
    scope.launch { core.device.refresh() }
    then()
  }
  val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    core.health.notificationsAsked()
    core.health.shownBy(activity)
    then()
  }
  val asks = remember(core, activity) {
    Permissions(
      photos = {
        began = SystemClock.elapsedRealtime()
        photos.launch(mediaPermissions().toTypedArray())
      },
      location = { next ->
        then = next
        began = SystemClock.elapsedRealtime()
        location.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
      },
      notifications = { next ->
        then = next
        core.health.shownBy(activity)
        if (Build.VERSION.SDK_INT >= 33 && core.health.state.value.notifications == NotificationAccess.CanAsk) {
          notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
          activity.openSettings(SettingsLinks.notifications(activity.packageName))
          next()
        }
      },
    )
  }
  if (disclosed) return asks
  val words = when (disclosing) {
    Asked.Photos -> Triple(S.backup_intro_photos, S.backup_intro_photos_text, S.backup_intro_choose_access)
    Asked.Location -> Triple(S.backup_intro_location, S.backup_intro_location_text, S.backup_allow_location)
    Asked.Notifications -> Triple(S.backup_intro_notifications, S.backup_intro_notifications_text, S.backup_allow_notifications)
    null -> null
  }
  if (words != null) {
    val (title, text, verb) = words
    val shown = disclosing
    Confirm(
      tr(title), tr(text), tr(verb),
      onConfirm = {
        disclosing = null
        when (shown) {
          Asked.Photos -> asks.photos()
          Asked.Location -> asks.location(disclosedThen)
          Asked.Notifications -> asks.notifications(disclosedThen)
          null -> Unit
        }
      },
      // Closed or refused: Android is not asked.
      onDismiss = { disclosing = null },
    )
  }
  return remember(asks) {
    Permissions(
      photos = { disclosing = Asked.Photos },
      location = { next -> disclosedThen = next; disclosing = Asked.Location },
      notifications = { next -> disclosedThen = next; disclosing = Asked.Notifications },
    )
  }
}

/** Sooner than anybody reads a question: there was none. */
internal fun answeredByItself(began: Long, activity: Activity, permission: String) =
  SystemClock.elapsedRealtime() - began < 400 && !activity.shouldShowRequestPermissionRationale(permission)

private fun AppCore.account(): AccountKey? = (sessions.state.value as? SessionState.Active)?.session?.account

/** Everything the pages of backup do. Its work outlives them. */
private class BackupWork(private val graph: AppGraph, private val core: AppCore, private val model: MainViewModel, private val activity: Activity, private val permissions: Permissions) {
  fun open(route: Route) = model.navigate { it.push(route) }

  fun settings(change: (BackupSettings) -> BackupSettings) {
    graph.scope.launch {
      val account = core.account() ?: return@launch
      core.screens.settings.value?.let { core.backup.choose(account, change(it)) }
    }
  }

  fun choose(choices: Map<DeviceAlbumId, AlbumSelection>) {
    graph.scope.launch {
      val account = core.account() ?: return@launch
      core.device.choose(account, choices)
      // A chosen album gets its server album now, as Flutter does on leaving the list.
      if (core.screens.settings.value?.syncAlbums == true) core.screens.organize.start(relink = true)
    }
  }

  fun syncAlbums(on: Boolean) {
    graph.scope.launch {
      val account = core.account() ?: return@launch
      val now = core.screens.settings.value ?: return@launch
      core.backup.choose(account, now.copy(syncAlbums = on))
      if (on) core.screens.organize.start(relink = true)
    }
  }

  fun skipShared(on: Boolean) {
    graph.scope.launch { core.backup.skipShared(core.account() ?: return@launch, on) }
  }

  fun tryNow() {
    graph.scope.launch {
      core.device.refresh()
      core.connection.check()
      core.backup.retryFailed()
    }
  }

  fun remedy(remedy: Remedy) {
    when (remedy) {
      Remedy.TurnOn -> settings { it.copy(enabled = true, pausedUntil = null) }
      Remedy.ChooseAlbums -> open(Route.BackupAlbums)
      Remedy.Options -> open(Route.BackupOptions)
      Remedy.SeeFailed -> open(Route.BackupPhotos(BackupGroup.Failed.name))
      Remedy.SeeAttention -> open(Route.BackupPhotos(BackupGroup.NeedsAttention.name))
      Remedy.SeeTrash -> open(Route.BackupPhotos(BackupGroup.InServerTrash.name))
      Remedy.TryNow -> tryNow()
      Remedy.BackUpNow -> graph.scope.launch { core.background.backUpNow() }
      Remedy.Resume -> graph.scope.launch { core.background.pause(null) }
    }
  }

  fun fix(problem: Problem) {
    when (problem.fix) {
      Fix.None -> Unit
      Fix.SignIn -> model.navigate { it.copy(pages = emptyList()) }
      Fix.Photos -> permissions.photos()
      Fix.Location -> permissions.location { }
      Fix.Notifications -> permissions.notifications { }
      Fix.AppSettings -> activity.openSettings(SettingsLinks.app(activity.packageName))
      Fix.BatterySettings -> activity.openSettings(SettingsLinks.battery())
      Fix.HibernationSettings -> @Suppress("DEPRECATION") activity.startActivityForResult(SettingsLinks.hibernation(activity), 0)
      Fix.StorageSettings -> activity.openSettings(SettingsLinks.storage())
      Fix.ApproveNetwork -> graph.scope.launch {
        val session = (core.sessions.state.value as? SessionState.Active)?.session
        val shown = core.connection.link.value?.unverifiedNetwork
        if (session != null && shown != null) core.connection.approveNetwork(session, shown)
      }
      Fix.TryNow -> tryNow()
      Fix.Update -> activity.view(de.opennoodle.gallery.feature.shell.account.AccountLink.Releases.url)
      Fix.ServerStorage -> core.connection.link.value?.let { activity.view(it.address.trimEnd('/') + "/user-settings") }
      Fix.Understood -> graph.scope.launch { core.background.interruptionSeen() }
    }
  }
}

@Composable
private fun rememberWork(graph: AppGraph, core: AppCore, model: MainViewModel, activity: Activity): BackupWork {
  val permissions = rememberPermissions(core, activity)
  return remember(graph, core, model, activity, permissions) { BackupWork(graph, core, model, activity, permissions) }
}

/** Not while something is on its way: whoever watches wants to see it. */
@Composable
private fun KeepScreenOn(on: Boolean) {
  val view = LocalView.current
  DisposableEffect(view, on) {
    view.keepScreenOn = on
    onDispose { view.keepScreenOn = false }
  }
}

/** Read again with every return to the app: a channel may have been turned off meanwhile. */
@Composable
private fun rememberFacts(activity: Activity, health: BackgroundHealth): SystemFacts {
  var returns by remember { mutableStateOf(0) }
  LifecycleResumeEffect(Unit) {
    returns++
    onPauseOrDispose { }
  }
  return remember(health, returns) { health.facts(activity) }
}

/** The page of photos deleted on the server, under the route of the backup lists. */
private const val DELETED_ON_SERVER = "DeletedOnServer"

/**
 * Deletes from this phone what the server deleted, through Android's question, or keeps it here and off the server.
 * Of what was chosen only what is offered now: one the server has again, or that the user kept meanwhile, is not among them.
 */
@Stable
private class DeletedOnServerWork(
  private val graph: AppGraph, private val core: AppCore, private val strings: () -> Strings, private val say: (String) -> Unit, private val leave: () -> Unit,
) : DeletedOnServerActions {
  var busy by mutableStateOf(false)
    private set

  override suspend fun load() = core.backup.deletedOnServer()

  override fun delete(chosen: Set<DeviceKey>?) = act {
    // The server's word is of the last sync: without it nothing goes.
    if (core.connection.link.value?.isAvailable != true) return@act say(strings().get(S.backup_verify_offline))
    val photos = core.backup.deletedOnServer().filter { chosen?.contains(it.device) ?: true }
    if (photos.isEmpty()) return@act
    val done = core.deletedOnServer.remove(photos)
    val words = strings()
    val kept = photos.size - done.deleted.size
    say(
      listOfNotNull(
        done.deleted.size.takeIf { it > 0 }?.let { words.get(S.actions_device_deleted, "count" to it) },
        kept.takeIf { it > 0 }?.let { words.get(S.actions_device_kept, "count" to it) },
      ).joinToString(", "),
    )
  }

  override fun keep(chosen: Set<DeviceKey>?) = act {
    val keys = core.backup.deletedOnServer().map { it.device }.filter { chosen?.contains(it) ?: true }
    if (keys.isEmpty()) return@act
    core.backup.keepOnDevice(keys)
    say(strings().get(S.backup_kept_off_count, "count" to keys.size))
  }

  override fun back() = leave()

  private fun act(block: suspend () -> Unit) {
    if (busy) return
    busy = true
    graph.scope.launch {
      try {
        block()
      } finally {
        busy = false
      }
    }
  }
}

@Composable
private fun rememberDeletedOnServer(graph: AppGraph, core: AppCore, toasts: SnackbarHostState, leave: () -> Unit): DeletedOnServerWork {
  val strings = LocalStrings.current
  val scope = rememberCoroutineScope()
  val now by rememberUpdatedState(strings)
  val leaving by rememberUpdatedState(leave)
  return remember(graph, core, toasts) { DeletedOnServerWork(graph, core, { now }, { text -> scope.launch { toasts.showSnackbar(text) } }) { leaving() } }
}

/** The pages of backup. */
@Composable
fun BackupDestination(route: Route, leave: () -> Unit, graph: AppGraph, core: AppCore, model: MainViewModel, activity: Activity) {
  val situation by core.screens.situation.collectAsStateWithLifecycle()
  val work = rememberWork(graph, core, model, activity)
  when (route) {
    Route.Backup -> {
      val health by core.health.state.collectAsStateWithLifecycle()
      val speed by core.screens.speed.collectAsStateWithLifecycle(null)
      KeepScreenOn(situation.status?.uploading?.isNotEmpty() == true)
      val toasts = remember { SnackbarHostState() }
      val deleted = rememberDeletedOnServer(graph, core, toasts, leave)
      val actions = remember(work, leave, deleted) {
        object : StatusActions {
          override val deletedOnServer get() = deleted

          override fun open(part: BackupPart) = work.open(
            when (part) {
              BackupPart.Albums -> Route.BackupAlbums
              BackupPart.Options -> Route.BackupOptions
              BackupPart.Verify -> Route.BackupVerify
              is BackupPart.Photos -> Route.BackupPhotos(part.group.name)
              is BackupPart.Checked -> Route.BackupChecked(part.group.name)
              BackupPart.DeletedOnServer -> Route.BackupPhotos(DELETED_ON_SERVER)
            },
          )

          override fun remedy(remedy: Remedy) = work.remedy(remedy)
          override fun fix(problem: Problem) = work.fix(problem)
          override fun back() = leave()
        }
      }
      Box(Modifier.fillMaxSize()) {
        BackupScreen(StatusState(situation, rememberFacts(activity, health), speed, canBackUpNow = true, busy = deleted.busy), actions)
        ToastHost(toasts, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp).testTag("backup-toasts"))
      }
    }
    Route.BackupAlbums -> Albums(situation, work, leave)
    Route.FreeUpSpace -> FreeUp(core, situation, leave)
    Route.BackupVerify -> Verify(core, situation, work, graph, leave)
    is Route.BackupPhotos -> if (route.group == DELETED_ON_SERVER) {
      val toasts = remember { SnackbarHostState() }
      val deleted = rememberDeletedOnServer(graph, core, toasts, leave)
      Box(Modifier.fillMaxSize()) {
        DeletedOnServerScreen(DeletedOnServerState(situation.status?.totals?.deletedOnServer ?: 0, situation.link?.isAvailable == false, deleted.busy, situation.status?.totals), deleted)
        ToastHost(toasts, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp).testTag("backup-toasts"))
      }
    } else {
      val group = BackupGroup.entries.firstOrNull { it.name == route.group }
      if (group == null) LaunchedEffect(Unit) { leave() } else Photos(group, situation, graph, core, leave)
    }
    is Route.BackupChecked -> {
      val group = VerifyGroup.entries.firstOrNull { it.name == route.group }
      val verified by core.screens.verify.state.collectAsStateWithLifecycle()
      val files = (verified as? VerifyState.Done)?.result?.files?.get(group)
      // The result went with the process.
      if (group == null || files == null) LaunchedEffect(Unit) { leave() } else Checked(group, files, situation, graph, core, leave)
    }
    is Route.DeviceAlbum -> {
      val album = situation.albums?.firstOrNull { it.id == DeviceAlbumId(route.volume, route.bucketId) }
      val source = remember(core, route) { core.timelines.open(TimelineScope.DeviceAlbum(route.volume, route.bucketId)) }
      DisposableEffect(source) { onDispose { source?.close() } }
      if (source != null) AlbumPhotosScreen(album, source, leave) else LaunchedEffect(Unit) { leave() }
    }
    else -> LaunchedEffect(Unit) { leave() }
  }
}

@Composable
private fun Albums(situation: Situation, work: BackupWork, leave: () -> Unit) {
  val off = situation.status?.enabled == false
  val actions = remember(work, leave, off) {
    object : AlbumActions {
      override fun choose(choices: Map<DeviceAlbumId, AlbumSelection>) = work.choose(choices)
      override fun view(album: DeviceAlbum) = work.open(Route.DeviceAlbum(album.id.volume, album.id.bucketId))
      override fun done() {
        if (off) work.remedy(Remedy.TurnOn)
        leave()
      }

      override fun back() = leave()
    }
  }
  Suggested(situation.albums, off && situation.status?.totals?.total.let { it == null || it == 0 }, work::choose)
  AlbumsScreen(AlbumsState(situation.albums, turnsOn = off, onlyPicked = situation.status?.onlyPicked == true), actions)
}

/** The camera, once, for somebody who has chosen nothing yet. */
@Composable
private fun Suggested(albums: List<DeviceAlbum>?, first: Boolean, choose: (Map<DeviceAlbumId, AlbumSelection>) -> Unit) {
  var done by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(albums != null, first) {
    if (done || albums == null) return@LaunchedEffect
    done = true
    if (first) suggestion(albums).takeIf { it.isNotEmpty() }?.let(choose)
  }
}

@Composable
private fun Verify(core: AppCore, situation: Situation, work: BackupWork, graph: AppGraph, leave: () -> Unit) {
  val state by core.screens.verify.state.collectAsStateWithLifecycle()
  KeepScreenOn(state is VerifyState.Running)
  val actions = remember(core, work, leave) {
    object : VerifyActions {
      override fun start() = core.screens.verify.start()
      override fun open(group: VerifyGroup) = work.open(Route.BackupChecked(group.name))
      override fun upload(files: List<DeviceKey>) {
        graph.scope.launch { core.backup.request(files) }
      }

      override fun back() = leave()
    }
  }
  val totals = situation.status?.totals
  VerifyScreen(
    VerifyPage(state, (totals?.total ?: 0) + (totals?.notSupported ?: 0) + (totals?.leftOut ?: 0) + (totals?.shared ?: 0), situation.link?.isAvailable == false, situation.now, situation.status?.verifiedAt), actions,
  )
}

@Composable
private fun rememberPhotoActions(group: BackupGroup?, graph: AppGraph, core: AppCore, leave: () -> Unit, busy: (Set<Any>, Boolean) -> Unit): PhotoActions {
  val mark by rememberUpdatedState(busy)
  return remember(group, core, leave) {
    object : PhotoActions {
      override suspend fun load(after: BackupCursor?) = if (group == null) BackupPhotos(emptyList(), null) else core.backup.photos(group, after, PAGE)
      override fun retry(photos: List<BackupPhoto>) {
        val rows = photos.map { it.item.row }.toSet()
        mark(rows, true)
        graph.scope.launch { core.backup.retry(photos.map { it.item.device }) }
      }

      override fun leaveOut(photo: BackupPhoto) {
        graph.scope.launch { core.backup.leaveOut(listOf(photo.item)) }
      }

      override fun upload(photo: BackupPhoto) {
        mark(setOf(photo.item.row), true)
        graph.scope.launch { core.backup.request(listOf(photo.item.device)) }
      }

      override fun restore(photo: BackupPhoto) {
        val remote = photo.remote ?: return
        mark(setOf(photo.item.row), true)
        graph.scope.launch {
          core.mutations.start(Mutation.Restore(listOf(remote))).await()
          core.sync.sync()
          mark(setOf(photo.item.row), false)
        }
      }

      override fun back() = leave()
    }
  }
}

private const val PAGE = 60

@Composable
private fun Photos(group: BackupGroup, situation: Situation, graph: AppGraph, core: AppCore, leave: () -> Unit) {
  var busy by remember { mutableStateOf(emptySet<Any>()) }
  val actions = rememberPhotoActions(group, graph, core, leave) { rows, on -> busy = if (on) busy + rows else busy - rows }
  val totals = situation.status?.totals
  // What was tried again is in another list by then, or came back.
  LaunchedEffect(totals, situation.status?.running) { if (situation.status?.running == false && group in setOf(BackupGroup.Failed, BackupGroup.Shared)) busy = emptySet() }
  val lead = if (group == BackupGroup.Waiting) {
    val strings = LocalStrings.current
    val said = say(situation)
    val context = androidx.compose.ui.platform.LocalContext.current
    strings.sentence(said, Moments(strings, android.text.format.DateFormat.is24HourFormat(context)), situation.now)
  } else {
    null
  }
  // An upload that was asked for and failed changes no total: the end of the run says it.
  val version = if (group == BackupGroup.Shared) totals to situation.status?.running else totals
  PhotosScreen(PhotosState(group, version, situation.albums.orEmpty(), situation.now, situation.link?.isAvailable == false, lead, busy), actions)
}

@Composable
private fun Checked(group: VerifyGroup, files: List<DeviceKey>, situation: Situation, graph: AppGraph, core: AppCore, leave: () -> Unit) {
  val actions = rememberPhotoActions(null, graph, core, leave) { _, _ -> }
  CheckedScreen(
    group, files, PhotosState(BackupGroup.Confirming, files, situation.albums.orEmpty(), situation.now, situation.link?.isAvailable == false),
    { keys -> BackupPhotos(core.backup.items(keys).map { BackupPhoto(it, null) }, null) }, actions,
  )
}

/** Sections of the settings. */
@Composable
fun BackupSettingsSection(route: Route, onBack: (() -> Unit)?, graph: AppGraph, core: AppCore, model: MainViewModel, settings: AppSettings, activity: Activity) {
  val work = rememberWork(graph, core, model, activity)
  val chosen by core.screens.settings.collectAsStateWithLifecycle()
  val health by core.health.state.collectAsStateWithLifecycle()
  val notifications = health.notifications == NotificationAccess.Granted
  val permissions = rememberPermissions(core, activity)
  val actions = remember(work, onBack) {
    object : OptionsActions {
      override fun setEnabled(on: Boolean) = work.settings { it.copy(enabled = on) }
      override fun setPhotosOnMobileData(on: Boolean) = work.settings { it.copy(rules = it.rules.copy(photosOnMobileData = on)) }
      override fun setVideosOnMobileData(on: Boolean) = work.settings { it.copy(rules = it.rules.copy(videosOnMobileData = on)) }
      override fun setChargingOnly(on: Boolean) = work.settings { it.copy(chargingOnly = on) }
      override fun setDelay(seconds: Int) = work.settings { it.copy(delaySeconds = seconds) }
      override fun setStaleNotice(on: Boolean) = core.appSettings.change { it.copy(staleNotice = on) }
      override fun openAlbums() = work.open(Route.BackupAlbums)
      override fun setSyncAlbums(on: Boolean) = work.syncAlbums(on)
      override fun organizeNow() = core.screens.organize.start()
      override fun setSkipShared(on: Boolean) = work.skipShared(on)
      override fun allowNotifications() = permissions.notifications { }
      override fun openChannel(channel: NoticeChannel) = activity.openSettings(SettingsLinks.channel(activity.packageName, channel))
      override fun back() {
        onBack?.invoke()
      }
    }
  }
  if (route == Route.NotificationSettings) {
    NotificationsScreen(settings.staleNotice, notifications, actions, hasBack = onBack != null)
    return
  }
  val situation by core.screens.situation.collectAsStateWithLifecycle()
  val organizing by core.screens.organize.state.collectAsStateWithLifecycle()
  val skipShared by core.screens.skipShared.collectAsStateWithLifecycle()
  OptionsScreen(
    chosen?.takeIf { skipShared != null }?.let {
      BackupOptions(
        it.enabled, it.rules.photosOnMobileData, it.rules.videosOnMobileData, BackgroundRules(it.chargingOnly, it.delaySeconds, BackupSettings.DELAYS), albumsLine(situation),
        settings.staleNotice, notifications, it.syncAlbums, organizing, skipShared == true,
      )
    },
    actions, hasBack = onBack != null,
  )
}

/** After the first sign-in on this phone. Behind it the library is already on its way. */
@Composable
fun Introduction(graph: AppGraph, core: AppCore, model: MainViewModel, activity: Activity) {
  val situation by core.screens.situation.collectAsStateWithLifecycle()
  val access by core.device.access.collectAsStateWithLifecycle()
  val health by core.health.state.collectAsStateWithLifecycle()
  val sync by core.sync.status.collectAsStateWithLifecycle()
  var asked by rememberSaveable { mutableStateOf(false) }
  val permissions = rememberPermissions(core, activity, disclosed = true) { asked = true }
  val work = remember(graph, core, model, activity, permissions) { BackupWork(graph, core, model, activity, permissions) }
  val actions = remember(work) {
    object : IntroActions {
      override fun askPhotos() = permissions.photos()
      override fun askNotifications(then: () -> Unit) = permissions.notifications(then)
      override fun askLocation(then: () -> Unit) = permissions.location(then)
      override fun suggest() {
        work.choose(suggestion(core.screens.situation.value.albums.orEmpty()).ifEmpty { return })
      }

      override fun finish(backup: Boolean) {
        if (backup) work.remedy(Remedy.TurnOn)
        core.appSettings.change { it.copy(introduced = true) }
      }

      override fun choose(choices: Map<DeviceAlbumId, AlbumSelection>) = work.choose(choices)
      override fun view(album: DeviceAlbum) = Unit
      override fun done() = Unit
      override fun back() = Unit
    }
  }
  IntroScreen(
    IntroState(access, health.notifications == NotificationAccess.Granted, situation.albums, asked || access.media != MediaAccess.None, arriving = sync.completedAt == null), actions,
  )
}

package de.opennoodle.gallery.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.app.cast.CastClient
import de.opennoodle.gallery.app.cast.CastNsd
import de.opennoodle.gallery.app.cast.CastTls
import de.opennoodle.gallery.app.cast.PassFiles
import de.opennoodle.gallery.app.cast.ServerCastMedia
import de.opennoodle.gallery.core.api.Casting
import de.opennoodle.gallery.core.rest.cast.CastKeys
import de.opennoodle.gallery.core.rest.cleanup.CleanupActions
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.search.LiveSearchServer
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchWarmUp
import de.opennoodle.gallery.core.rest.cleanup.LiveCleanupServer
import de.opennoodle.gallery.core.rest.cleanup.MarksStore
import de.opennoodle.gallery.core.rest.cleanup.ServerKind
import de.opennoodle.gallery.feature.search.SearchSessions
import de.opennoodle.gallery.feature.cleanup.CleanupPictures
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.feature.create.CreationsModel
import de.opennoodle.gallery.feature.create.SavedCreations
import kotlinx.coroutines.flow.collectLatest
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import androidx.core.net.toUri
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.app.background.AndroidHealth
import de.opennoodle.gallery.app.background.AndroidJobs
import de.opennoodle.gallery.app.background.BackupNotices
import de.opennoodle.gallery.app.background.TaskNotices
import de.opennoodle.gallery.app.background.BackupNotifications
import de.opennoodle.gallery.app.platform.AndroidBackupConditions
import de.opennoodle.gallery.app.platform.AndroidBiometrics
import de.opennoodle.gallery.app.platform.AndroidNetworkState
import de.opennoodle.gallery.app.platform.AndroidWifi
import de.opennoodle.gallery.app.platform.AppForeground
import de.opennoodle.gallery.app.platform.ClientCertificates
import de.opennoodle.gallery.app.platform.DeviceZone
import de.opennoodle.gallery.app.platform.KeystoreCipher
import de.opennoodle.gallery.app.platform.LanguageSetting
import de.opennoodle.gallery.app.platform.PictureFile
import de.opennoodle.gallery.app.platform.SettingsFile
import de.opennoodle.gallery.app.platform.StoredImageSettings
import de.opennoodle.gallery.app.platform.UserPictures
import de.opennoodle.gallery.app.platform.aboutDevice
import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.AppLog
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.ClientCertificate
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.ConnectionSettings
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceSignals
import de.opennoodle.gallery.core.api.FolderLists
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.api.ServerAddresses
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.backup.BackgroundBackup
import de.opennoodle.gallery.core.backup.BackupEngine
import de.opennoodle.gallery.core.backup.BackupNotifier
import de.opennoodle.gallery.core.backup.ForegroundBackup
import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.core.backup.Journal
import de.opennoodle.gallery.core.backup.NetworkKind
import de.opennoodle.gallery.core.backup.UploadsIntoCollections
import de.opennoodle.gallery.core.backup.endBackup
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DatabaseBackupFacts
import de.opennoodle.gallery.core.db.DatabaseFreeUp
import de.opennoodle.gallery.core.db.DatabaseTrashMirror
import de.opennoodle.gallery.core.db.DatabaseLockedPhotos
import de.opennoodle.gallery.core.db.DatabaseServerCache
import de.opennoodle.gallery.core.db.DatabaseTimelines
import de.opennoodle.gallery.core.db.DeviceStore
import de.opennoodle.gallery.core.device.CheckedDeletion
import de.opennoodle.gallery.core.device.DeletedOnServerCopies
import de.opennoodle.gallery.core.device.DeviceFileTypes
import de.opennoodle.gallery.core.device.DeviceIndex
import de.opennoodle.gallery.core.device.TrashMirrorCopies
import de.opennoodle.gallery.core.api.FreeUpSource
import de.opennoodle.gallery.core.backup.TrashMirror
import de.opennoodle.gallery.feature.backup.FreeUpModel
import de.opennoodle.gallery.app.platform.MediaManagement
import de.opennoodle.gallery.app.platform.MediaStoreDeleter
import de.opennoodle.gallery.app.platform.SystemQuestions
import de.opennoodle.gallery.core.api.DeletedOnServerRemoval
import de.opennoodle.gallery.core.api.DeviceDeletion
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.http.AddressSwitcher
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.ClientTls
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.FileSessionStore
import de.opennoodle.gallery.core.http.LogBook
import de.opennoodle.gallery.core.http.NetworkSettings
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.ProxyCookies
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.SealedFile
import de.opennoodle.gallery.core.http.ServerAddress
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.StoredNetwork
import de.opennoodle.gallery.core.http.clearAddresses
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.http.origin
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.serverPictures
import de.opennoodle.gallery.core.media.AndroidDeviceLibrary
import de.opennoodle.gallery.core.media.AndroidMediaEvents
import de.opennoodle.gallery.core.media.AndroidMediaSource
import de.opennoodle.gallery.core.media.AndroidOriginals
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.library.LibraryFacts
import de.opennoodle.gallery.feature.library.LibraryModel
import de.opennoodle.gallery.feature.library.LibraryPictures
import de.opennoodle.gallery.feature.library.TrashActions
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.account.Account
import de.opennoodle.gallery.core.rest.account.LiveAccount
import de.opennoodle.gallery.core.rest.activity.Activities
import de.opennoodle.gallery.core.rest.activity.LiveActivities
import de.opennoodle.gallery.core.rest.collections.LiveCollectionLists
import de.opennoodle.gallery.core.rest.folders.LiveFolderLists
import de.opennoodle.gallery.core.rest.connect.LiveServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerSignIn
import de.opennoodle.gallery.core.rest.connect.SignIn
import de.opennoodle.gallery.core.rest.create.FilmCalls
import de.opennoodle.gallery.core.rest.links.LiveSharedLinks
import de.opennoodle.gallery.core.rest.links.SharedLinks
import de.opennoodle.gallery.core.rest.memories.LiveMemoryLists
import de.opennoodle.gallery.core.rest.memories.LiveRecaps
import de.opennoodle.gallery.core.rest.search.migrated
import de.opennoodle.gallery.core.rest.search.needsMigration
import de.opennoodle.gallery.core.rest.transfer.Downloads
import de.opennoodle.gallery.core.rest.transfer.OutgoingShares
import de.opennoodle.gallery.core.sync.AssetMutations
import de.opennoodle.gallery.core.sync.Collections
import de.opennoodle.gallery.core.sync.SyncCoordinator
import de.opennoodle.gallery.core.sync.clearSyncedData
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.collections.TimelineGrid
import de.opennoodle.gallery.feature.collections.albums.AlbumsModel
import de.opennoodle.gallery.feature.collections.spaces.SpacesModel
import de.opennoodle.gallery.feature.create.FilmShelf
import de.opennoodle.gallery.feature.locked.LockedModel
import de.opennoodle.gallery.feature.memories.LoadedMemoryPictures
import de.opennoodle.gallery.feature.memories.LocalMemoryStage
import de.opennoodle.gallery.feature.memories.MemoryLane
import de.opennoodle.gallery.feature.people.LoadedFaces
import de.opennoodle.gallery.feature.photos.PhotosHooks
import de.opennoodle.gallery.feature.photos.PhotosModel
import de.opennoodle.gallery.feature.photos.PhotosPictures
import de.opennoodle.gallery.feature.places.AndroidWhereabouts
import de.opennoodle.gallery.feature.places.MapKit
import de.opennoodle.gallery.feature.places.MapServer
import de.opennoodle.gallery.feature.places.PlacePictures
import de.opennoodle.gallery.feature.settings.themeSettings
import de.opennoodle.gallery.feature.sharing.SharingPictures
import de.opennoodle.gallery.feature.widget.LiveWidgetServer
import de.opennoodle.gallery.feature.widget.WidgetStore
import de.opennoodle.gallery.feature.widget.Widgets
import de.opennoodle.gallery.feature.widget.sessionEnd
import de.opennoodle.gallery.feature.viewer.ViewerStage
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.map.MapEngine
import de.opennoodle.gallery.ui.map.MapLibreEngine
import de.opennoodle.gallery.ui.timeline.PhotoPlaces
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Wires everything by hand. The only place that sees implementations. */
class AppGraph(val app: Application) {
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val redactor = Redactor()
  private val logDisk = Dispatchers.IO.limitedParallelism(1)
  val log = FileLog({ app.noBackupFilesDir.resolve("log") }, redactor, executor = logDisk.asExecutor(), level = LogLevel.Info)
  val strings = StringsLoader(app)
  val language = LanguageSetting(app) { strings.shipped }
  private val foreground = AppForeground(app)
  val notifications = BackupNotifications(app, strings)

  /** Android's own questions before a photo of this phone is deleted, over whatever screen the app shows. */
  val questions = SystemQuestions()

  private val network by lazy { AndroidNetworkState(app) }
  private val conditions by lazy { AndroidBackupConditions(app, foreground.state) }

  fun problem(what: String, e: Throwable?) = log.write(LogLevel.Warning, "background", what, e)

  val startup = Startup(CoroutineScope(scope.coroutineContext + Dispatchers.IO)) { attempt ->
    try {
      AppCore(
        app, CoroutineScope(attempt.scope.coroutineContext + Dispatchers.Default), attempt::ifItFails, log, logDisk, redactor, network, foreground, conditions,
        ::stringsNow, notifications, questions,
      )
    } catch (e: Exception) {
      log.write(LogLevel.Error, "start", "failed", e)
      throw e
    }
  }

  /** Ready once the database is open and the stored session is read; no network is involved. The activity keeps the splash screen until then. */
  val core: Deferred<AppCore> = startup.result

  /** Where there is no screen: in the language the app has now. */
  fun stringsNow(): Strings = strings.load(LanguageSetting.wrap(app).resources.configuration)

  /** Null until it is ready. */
  @OptIn(ExperimentalCoroutinesApi::class)
  fun coreNow(): AppCore? = if (core.isCompleted && !core.isCancelled) core.getCompleted() else null
}

/** What cleanup's probe answered last, per account. */
private const val CLEANUP_SUPPORTED = "cleanup.supported"

/** What needs the disk or the Keystore to come up. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppCore(
  private val app: Application,
  private val scope: CoroutineScope,
  ifItFails: (suspend () -> Unit) -> Unit,
  private val log: FileLog,
  logDisk: CoroutineDispatcher,
  private val redactor: Redactor,
  private val network: NetworkState,
  foreground: AppForeground,
  private val conditions: AndroidBackupConditions,
  private val strings: () -> Strings,
  notifications: BackupNotifications,
  questions: SystemQuestions,
) {
  private val cipher = KeystoreCipher("gallery.secrets")
  private val folder = app.noBackupFilesDir.resolve("connection")

  private fun problem(what: String) = { e: Throwable -> log.write(LogLevel.Error, what, "cannot be read: ${e.javaClass.name}") }

  private val stored = NetworkSettings(SealedFile(folder.resolve("settings"), cipher, StoredNetwork.serializer(), problem("settings")))
  private val cookieDisk = Dispatchers.IO.limitedParallelism(1)
  private val cookies = ProxyCookies(
    SealedFile(folder.resolve("cookies"), cipher, ProxyCookies.serializer, problem("cookies")),
    run = { block -> cookieDisk.asExecutor().execute(block) },
  )
  private val certificates = ClientCertificates(app, stored, ::reconnect)
  private val tls = ClientTls(certificates.source)
  private val base = galleryHttpClient(ClientIdentity(BuildConfig.VERSION_NAME, Build.MODEL), log, tls)
  private val store = FileSessionStore(folder.resolve("session"), cipher, log)
  private val zone = DeviceZone(app)

  /** The one connection that writes: what the server sent and what is on this phone are one database. */
  val database = runBlocking {
    val file = app.noBackupFilesDir.resolve("core/core.sqlite").apply { parentFile?.mkdirs() }
    CoreDatabase.open(BundledSQLiteDriver(), file.path)
  }.also { database -> ifItFails { database.close() } }
  private val serverCache = DatabaseServerCache(database)
  private val journal = runBlocking {
    Journal.open(BundledSQLiteDriver(), app.noBackupFilesDir.resolve("backup/backup.sqlite").apply { parentFile?.mkdirs() }.path)
  }.also { journal -> ifItFails { journal.close() } }
  private val clearCookies = SessionEndHook { _, _ -> cookies.clear() }
  private val pictures = app.noBackupFilesDir.resolve("pictures")
  private val cleanupFolder = app.noBackupFilesDir.resolve("cleanup")
  // Marks not applied belong to the synced library of the account that made them.
  private val clearCleanup = SessionEndHook { account, reason -> if (AccountData.RemoteTables in reason.clears) cleanupFolder.resolve(account.local).deleteRecursively() }
  private val clearPicture = SessionEndHook { account, reason -> if (AccountData.Caches in reason.clears) picture(account).clear() }

  /** Creations saved here that the server was not told of yet. */
  private val creationsFolder = app.noBackupFilesDir.resolve("creations")
  private val clearCreations = SessionEndHook { account, _ -> creationsFolder.resolve(account.local).delete() }

  private fun picture(account: AccountKey) = PictureFile(pictures.resolve(account.local))

  val appSettings: AppSettingsPort =
    SettingsFile(app.noBackupFilesDir.resolve("settings.json"), Dispatchers.IO.limitedParallelism(1).asExecutor(), problem("app settings")).apply {
      // Search's hidden sections become the Filters page's Hidden widgets, once.
      if (state.value.search.needsMigration) change { it.copy(search = it.search.migrated()) }
    }

  private val shownInWidgets = WidgetStore(app.noBackupFilesDir.resolve("widgets"), onProblem = problem("widgets"))
  private val clearWidgets = shownInWidgets.sessionEnd { scope.launch { Widgets.redraw(app, ::widgetProblem) } }

  private fun widgetProblem(e: Throwable) = log.write(LogLevel.Error, "widget", "failed", e)

  private val lockedMark = MarkFile(app.noBackupFilesDir.resolve("locked/open"))
  private val biometrics = AndroidBiometrics(
    app, app.noBackupFilesDir.resolve("locked/pin"), { (sessions.state.value as? SessionState.Active)?.session?.account?.local }, strings, problem("the kept PIN"),
  )
  private val clearPin = LockedVault.sessionEnd(biometrics, lockedMark)
  /** Loads nothing before the first map. */
  val mapEngine: MapEngine = MapLibreEngine(app, app.cacheDir.resolve("map"), "Gallery/${BuildConfig.VERSION_NAME}")
  private val clearMap = SessionEndHook { _, reason -> if (AccountData.Caches in reason.clears) mapEngine.clear() }

  /** A session whose end was cut short ends before there are any. */
  @Volatile private var shownImages: Images? = null
  private val clearImages = SessionEndHook { account, reason ->
    shownImages?.let { images ->
      images.sessionEnd.onEnd(account, reason)
      if (AccountData.Caches in reason.clears) {
        faces.clear()
        memoryPictures.clear()
      }
    } ?: Images.wipe(app, reason)
  }

  /** What is made after the sessions, and joins their end hooks once it is: see [SessionEndLater]. */
  private val clearLater = SessionEndLater()

  val sessions: SessionManager = runBlocking {
    SessionManager.restore(scope, store, listOf(clearCookies, clearAddresses(stored), clearSyncedData(database, serverCache), clearPicture, clearCleanup, clearImages, clearMap, clearPin, clearWidgets, clearCreations, endBackup(journal), clearLater)) { log.write(LogLevel.Error, "session", "end hook", it) }
  }

  /** Who was signed in when the process started. */
  val restored: Session? = session

  val session: Session? get() = (sessions.state.value as? SessionState.Active)?.session

  init {
    sessions.secret?.let { secret ->
      redactor.remember(secret.token)
      secret.endpoint.toHttpUrlOrNull()?.let(redactor::remember)
    }
    stored.state.value.headersByOrigin.values.flatten().forEach { redactor.rememberHeader(it.name, it.value) }
  }

  val connection =
    ServerConnection(scope, sessions, base, { stored.state.value.headersFor(it) }, network, foreground.state, log, cookies, store::link)
  val wifi = AndroidWifi(app)
  val addresses: ServerAddresses = AddressSwitcher(scope, sessions, connection, stored, network, foreground.state, wifi, redactor, log)
  val facts = LiveServerFacts(scope, sessions, connection.link, connection::transport, serverCache)
  val sync: SyncStatusPort = SyncCoordinator(
    scope, sessions, connection, database, serverCache, foreground.state, zone.state,
    { level, text, error -> log.write(level, "sync", text, error) },
    onRelease = facts::released,
  ) { facts.refresh() }
  val account: Account = LiveAccount(
    scope, sessions, connection.link, connection::transport, { session, path, query -> connection.picture(session, path, query, MAX_PICTURE) }, serverCache, ::picture,
  )
  val signIn: SignIn = ServerSignIn(
    scope, sessions, store, base, stored, network, redactor, cookies,
    SealedFile(folder.resolve("oauth"), cipher, ServerSignIn.PendingOAuth.serializer(), problem("oauth")),
  )
  val appLog: AppLog = LogBook(log, stored, scope, logDisk) { aboutDevice(app) }

  val locked = LockedVault(
    scope, sessions.state, connection.link, lockedMark, connection::transport, { text, error -> log.write(LogLevel.Warning, "locked", "$text: ${error.javaClass.simpleName}") },
    biometrics, sessions,
  )
  private val lockedPhotos = DatabaseLockedPhotos(database)

  val timelines: TimelinePort = DatabaseTimelines(
    scope, database, sessions.state, zone.state, onFailure = { log.write(LogLevel.Error, "timeline", "cannot be read", it) }, lockedFolder = locked.folder.isOpen,
  )
  val imageSettings: ImageSettings = StoredImageSettings(app)
  /** Faces in memory; what is on the disk is [images]'. */
  val faces: LoadedFaces by lazy { LoadedFaces(images.loader) }
  val memoryPictures: LoadedMemoryPictures by lazy { LoadedMemoryPictures(images.loader) }

  /** A photo the Photos tab is to show, and where its photos are. */
  val shownInTimeline = MutableSharedFlow<RowKey>(extraBufferCapacity = 1)
  var photoPlaces: () -> PhotoPlaces? = { null }
    private set

  /** The open session's viewer, while it is composed. */
  var viewer: ViewerStage? = null

  /** The editor over the viewer, while the app is composed. */
  var editor: de.opennoodle.gallery.feature.editor.EditorStage? = null
  val images: Images = serverPictures(app, scope, imageSettings, connection) { (sessions.state.value as? SessionState.Active)?.session }.also { images ->
    shownImages = images
    app.registerComponentCallbacks(object : ComponentCallbacks2 {
      override fun onTrimMemory(level: Int) {
        images.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
          faces.clear()
          memoryPictures.clear()
        }
      }

      override fun onConfigurationChanged(newConfig: Configuration) = Unit
      @Deprecated("What it stands for is part of onTrimMemory.")
      override fun onLowMemory() = Unit
    })
  }

  /** Photos of this phone, with or without a server. */
  private val originals = AndroidOriginals(app)
  private val events = AndroidMediaEvents(app).also { events ->
    locked.watch(foreground.state, events.screenOn)
    scope.forgetLocked(lockedPhotos, images::forget)
  }
  val device: DeviceCatalogPort = events.let { events ->
    val signals = object : DeviceSignals {
      override val foreground = foreground.state
      override val resumes = foreground.resumes
      override val changes = events.changes
      override val screenOn = events.screenOn
    }
    DeviceIndex(scope, AndroidMediaSource(app), DeviceStore(database) { zone.state.value }, originals, sessions.state, signals, onProblem = { what, e ->
      log.write(LogLevel.Warning, "device", what, e)
    }).also { it.start() }
  }

  /** Uploads, downloads and whatever else outlives the screen that began it. */
  val tasks = TaskProgressStore()
  private val backupFacts = DatabaseBackupFacts(database)

  /** Off until somebody turns it on. Runs while a screen is up, and in [background]. */
  val backup = BackupEngine(
    scope, sessions, connection, backupFacts, device, originals, sync, journal, conditions, tasks,
    log = { text, error -> log.write(LogLevel.Warning, "backup", text, error) },
  ).also { ForegroundBackup(scope, it, sessions, backupFacts, foreground.state).start() }

  /** What other apps share with this one or open with it. */
  val incoming = AppIncoming(app, scope, backup, tasks, strings)

  /** Collages made here, until they are uploaded. */
  private val collages = CollageUploads(app.noBackupFilesDir.resolve("collages"), scope, incoming.uploads, { connection.link.value?.isAvailable == true })

  fun createPorts() = AppCreatePorts(app, this, scope, collages, strings)

  private val takesVideos = facts.state.map { Capability.FilmVideos in it.capabilities() }.stateIn(scope, SharingStarted.Eagerly, false)

  /** The films the server makes for who is signed in. */
  val films: StateFlow<FilmShelf?> = sessions.state.map { (it as? SessionState.Active)?.session }.distinctUntilChanged().map { now ->
    now?.let { FilmShelf(FilmCalls(connection.transport(it)), takesVideos, sync::request) }
  }.stateIn(scope, SharingStarted.Eagerly, null).also { films ->
    // Whether it makes any decides what is offered for a selection, long before Create is opened.
    scope.launch {
      combine(films, connection.link.map { it?.isAvailable == true }.distinctUntilChanged(), ::Pair).collectLatest { (shelf, isHere) ->
        if (shelf != null && isHere && !shelf.isSupported.value) shelf.load()
      }
    }
  }

  /** The one way to the media store's deletion; Android asks the user each time. */
  private val deleter = MediaStoreDeleter(app, questions)
  private val fileTypes = DeviceFileTypes { backupFacts.find(it)?.type }

  /** Files of this phone, as device deletion deletes them: only while [DeviceDeletionSwitch] is on, and copies only after a live check. */
  private val deviceDeletion: DeviceDeletion = CheckedDeletion(fileTypes, originals, backup.copyCheck, deleter)

  /** Photos the server deleted, deleted here too when the user asks: whatever the switch says. */
  val deletedOnServer: DeletedOnServerRemoval = DeletedOnServerCopies(fileTypes, originals, deleter)

  /** What Free up space may take, and the phone's deletion it takes it with, each copy checked live first. */
  val freeUp: FreeUpSource = DatabaseFreeUp(database) { session }

  /** Free up space's choices and steps, one per signed-in session, kept while the app runs (a rotation keeps a scan). */
  val freeUpPage: StateFlow<FreeUpModel?> = sessions.state.map { (it as? SessionState.Active)?.session }.distinctUntilChanged().map { now ->
    now?.let {
      FreeUpModel(
        scope, freeUp, deviceDeletion, { appSettings.state.value.freeUp }, { saved -> appSettings.change { it.copy(freeUp = saved) } }, System::currentTimeMillis,
      )
    }
  }.stateIn(scope, SharingStarted.Eagerly, null)

  /** Device trash mirroring, once the user turned it on and allowed media management. */
  val mediaManagement = MediaManagement(app, appSettings, foreground.state, questions)
  private val mirrorFacts = DatabaseTrashMirror(database)
  private val trashMirror = TrashMirror({ session }, mirrorFacts, TrashMirrorCopies(fileTypes, originals, deleter, deleter), mediaManagement) {
    log.write(LogLevel.Info, "mirror", it)
  }.also { mirror ->
    // What it does is derived each time: a change, the app back in front, or the setting, and it looks again.
    mirror.follow(scope, merge(mirrorFacts.changes, foreground.resumes, appSettings.state.map { it.mirrorServerTrash }.distinctUntilChanged().map { }))
  }

  val mutations: AssetMutationsPort = AssetMutations(
    scope, sessions, connection, database, { facts.state.value.capabilities() }, tasks, device = deviceDeletion, onChanged = sync::request,
    log = { level, text, error -> log.write(level, "actions", text, error) },
  )

  /** What only the server lists, read again when a change says so. */
  val serverLists = ServerLists(scope, sessions, connection.link, serverCache, { text, e -> log.write(LogLevel.Error, "lists", text, e) }).also { lists ->
    // What the server can do is known only once it was asked.
    scope.launch { facts.state.collect { lists.reconsider() } }
    // Before the next account can sign in, not whenever the lists hear of it: a screen of the next one would read them first.
    clearLater += { lists.forgetAll() }
  }

  val collections: CollectionsPort = Collections(
    scope, sessions, connection, database, LiveCollectionLists(serverLists, { facts.state.value.capabilities() }, connection::transport), serverLists, sync,
    UploadsIntoCollections(backup, backupFacts, sessions), log = { level, text, error -> log.write(level, "collections", text, error) },
    memories = LiveMemoryLists(serverLists, { facts.state.value.capabilities() }, transport = connection::transport),
  ).also { collections -> clearLater += { collections.people.forget() } }

  val recaps = LiveRecaps(sessions, connection::transport).also { recaps ->
    clearLater += {
      recaps.forget()
      withContext(Dispatchers.IO) { sharedRecaps(app.cacheDir).listFiles()?.forEach { it.delete() } }
    }
  }

  /** What only the server knows of folders. */
  val folders: FolderLists = LiveFolderLists(serverLists, connection::transport)

  val links: SharedLinks = LiveSharedLinks(
    scope, sessions, serverLists, { facts.state.value.capabilities() }, { text, error -> log.write(LogLevel.Warning, "links", "$text: $error") }, connection::transport,
  )
  val activities: Activities =
    LiveActivities(scope, sessions, serverLists, { text, error -> log.write(LogLevel.Warning, "activity", "$text: $error") }, connection::transport)
  val linkPhotos = LinkPhotos(SelectionFiles(app.noBackupFilesDir.resolve("link-photos")))
  private val userPictures = UserPictures(
    { user -> (sessions.state.value as? SessionState.Active)?.let { PictureFile(pictures.resolve(it.session.account.local).resolve("users/$user")) } },
    { user, version ->
      val session = (sessions.state.value as? SessionState.Active)?.session ?: throw AppException(AppError.Unauthorized)
      connection.picture(session, listOf("users", "$user", "profile-image"), listOf("d" to "$version"), MAX_PICTURE)
    },
  )
  val sharingPictures: SharingPictures = AppSharingPictures(images.loader, userPictures, lockedPhotos::contains)

  /** Library's own lists, the phone's albums and the pinned row. */
  val library = LibraryModel(
    scope, timelines, appSettings,
    combine(facts.state, connection.link) { facts, link -> LibraryFacts(facts.capabilities(), link?.isAvailable == true, facts.config?.trashDays) },
    sessions.state.flatMapLatest { device.albums((it as? SessionState.Active)?.session?.account) },
    collections.partners,
    sessions.state.map { state -> (state as? SessionState.Active)?.session?.account?.let { "${it.userId}/${it.local}" } },
  )
  val libraryPictures = LibraryPictures.of(images.loader)
  val trash = TrashActions(mutations)

  /** Turns a selection's photos (web `RotateAction`). It goes on when the page that asked is left, as the other changes do. */
  fun rotate(photos: List<RemoteId>, degrees: Int): Deferred<de.opennoodle.gallery.core.rest.editor.Rotated>? {
    val session = session ?: return null
    return scope.async {
      de.opennoodle.gallery.core.rest.editor.Rotations(de.opennoodle.gallery.core.rest.editor.EditServer(connection.transport(session))).turn(photos, degrees)
        .also { sync.request() }
    }
  }

  // Library Cleanup, one hub per signed-in session, on the main thread as its sessions are.
  val cleanupActions: CleanupActions = MutationCleanupActions(mutations) { sync.request() }
  val cleanupPictures: CleanupPictures = AppCleanupPictures(images.loader, lockedPhotos::contains)
  private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  val cleanup: StateFlow<CleanupHub?> = sessions.state.map { (it as? SessionState.Active)?.session }.distinctUntilChanged().map { session ->
    session?.let { s ->
      CleanupHub(
        cleanupScope, LiveCleanupServer({ connection.transport(s) }) { zone.state.value.id }, MarksStore({ cleanupFolder.resolve(s.account.local) }), s.account.userId,
        { cleanupKind(facts.state.value) }, { Capability.Trash in facts.state.value.capabilities() },
        remembered = { serverCache.read(s.account, CLEANUP_SUPPORTED)?.toBooleanStrictOrNull() },
        remember = { serverCache.write(s.account, CLEANUP_SUPPORTED, "$it") },
      )
    }
  }.stateIn(cleanupScope, SharingStarted.Eagerly, null)

  init {
    // A server whose kind was not known when Library asked is asked once it is.
    cleanupScope.launch { facts.state.map(::cleanupKind).distinctUntilChanged().collect { kind -> if (kind != ServerKind.Unknown) cleanup.value?.probe() } }
  }

  /** The suggestions made of the user's photos, one model per signed-in session: its row of memories and its page show the same. */
  val creations: StateFlow<CreationsModel?> = sessions.state.map { (it as? SessionState.Active)?.session }.distinctUntilChanged().map { now ->
    now?.let { CreationsModel(AppCreationPorts(this, scope, it, collages, SavedCreations(creationsFolder.resolve(it.account.local)))) }
  }.stateIn(scope, SharingStarted.Eagerly, null)

  /** The user came back to where they are shown. */
  private val creationsAgain = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

  fun loadCreations() {
    creationsAgain.tryEmit(Unit)
  }

  init {
    // Read while a screen is up, and again when it comes back or the server does.
    val isWanted = combine(collections.memories.isOn, foreground.state, connection.link, appSettings.state) { isOn, isShown, link, settings ->
      isOn && isShown && link?.isAvailable == true && !settings.readOnly
    }.distinctUntilChanged()
    scope.launch {
      combine(creations, isWanted, creationsAgain.onStart { emit(Unit) }) { model, wanted, _ -> model.takeIf { wanted } }.collectLatest {
        it?.load()
        it?.drawAll()
      }
    }
  }
  val mapServer: Flow<MapServer> = combine(facts.state, connection.link, ::mapServer).distinctUntilChanged()
  val placePictures = PlacePictures.of(images.loader)
  val mapKit = MapKit(
    mapEngine, AndroidWhereabouts(app), { appSettings.state.value.askedForLocation }, { appSettings.change { it.copy(askedForLocation = true) } },
  )
  val libraryRows = Registry.library(this)

  /** What decides who may do what with albums, spaces and people, besides the role. */
  val collectionContext: Flow<CollectionContext> = combine(sessions.state, facts.state, appSettings.state, connection.link) { session, facts, settings, link ->
    CollectionContext(
      (session as? SessionState.Active)?.session?.account?.userId, facts.capabilities(), Policy(readOnly = settings.readOnly), link?.isAvailable == true,
    )
  }
  val downloads = Downloads(scope, sessions, connection, AndroidDeviceLibrary(app), device, tasks)
  val shares = OutgoingShares(scope, sessions, connection, app.cacheDir.resolve("outgoing"), tasks).also { shares ->
    scope.launch { shares.clearLeftovers() }
    clearLater += { shares.clearAll() }
  }
  private val castMedia = ServerCastMedia(
    { session }, { connection.link.value?.address }, { s -> CastKeys(connection.transport(s)) }, PassFiles(app.noBackupFilesDir.resolve("cast")), scope,
  )

  /** Photos on a television. A build without it (`-Pgallery.cast=false`) has none, and shows no way to it. */
  val casting: Casting = if (BuildConfig.CAST) CastClient(scope, CastNsd(app), CastTls, castMedia) else Casting.None

  init {
    // Casting ends with the session; a pass that an ended process left behind is taken back when its account is here again.
    scope.launch {
      sessions.state.collect { state ->
        if (state is SessionState.Active) {
          if (BuildConfig.CAST) castMedia.tidy(state.session)
        } else {
          casting.disconnect()
        }
      }
    }
  }
  private val lockedTransfers = AppLockedTransfers(
    app, scope,
    OutgoingShares(scope, sessions, connection, app.cacheDir.resolve("outgoing-locked"), tasks).also { shares ->
      scope.launch { shares.clearLeftovers() }
      clearLater += { shares.clearAll() }
    },
    downloads,
  )
  val lockedPictures = lockedPictures(images.loader)

  /** Whether the server can be had, and whether it makes films. */
  private val hereWithFilms = combine(connection.link.map { it?.isAvailable == true }, films.flatMapLatest { it?.isSupported ?: flowOf(false) }, ::Pair)

  /** What decides which actions are offered, besides the photos. */
  val actionContext: Flow<ActionContext> =
    combine(sessions.state, facts.state, appSettings.state, hereWithFilms, sync.preferences) { session, facts, settings, (isHere, hasFilms), preferences ->
      ActionContext(
        (session as? SessionState.Active)?.session?.account?.userId, facts.capabilities(), Policy(readOnly = settings.readOnly), preferences, isHere,
        troubleshooting = settings.troubleshooting, deviceDeletion = DeviceDeletionSwitch.isOn, films = hasFilms,
      )
    }

  /** Who is signed in, for what is said about others' photos. */
  fun viewer(): RemoteId? = (sessions.state.value as? SessionState.Active)?.session?.account?.userId

  /** Shares, downloads and uploads that a selection asks for. */
  val actionTransfers = AppActionTransfers(app, scope, shares, downloads, backup, tasks)

  /** Main thread. */
  fun lockedPage(): LockedModel = locked.page(timelines, actionContext, mutations, lockedTransfers)

  val selections = SelectionFiles(app.noBackupFilesDir.resolve("selections")).also { files -> clearLater += { files.keepOnly(emptySet()) } }

  val networkKind: StateFlow<NetworkKind> = conditions.network
  val health = AndroidHealth(app, conditions.localNetworkAllowed)

  /** Where the server is, in which network. */
  private val whereabouts = combine(connection.link.map { it?.address }.distinctUntilChanged(), network.changes.onStart { emit(Unit) }) { _, _ -> }

  /** The server, or the address of it for home, is on the local network. */
  val usesLocalNetwork: Flow<Boolean> =
    combine(whereabouts, addresses.settings.map { it.enabled && it.local != null }.distinctUntilChanged()) { _, hasHome -> hasHome || connection.isLocal() }

  /** Android asked the user about the local network: what could not be reached before is tried now. */
  fun localNetworkAnswered() {
    health.localNetworkAsked(true)
    conditions.checkLocalNetwork()
    health.refresh()
    scope.launch { connection.check() }
    scope.launch { addresses.lookAgain() }
  }

  val background = BackgroundBackup(
    scope, backup, sessions, device, sync, conditions, AndroidJobs(app) { text, error -> log.write(LogLevel.Warning, "background", text, error) },
    object : BackupNotifier {
      override fun onStale(since: Long, reason: GlobalReason?) {
        log.write(LogLevel.Warning, "background", "nothing whole since $since: $reason")
        scope.launch(Dispatchers.IO) { notices.stale() }
      }

      override fun onSessionEnded() {
        log.write(LogLevel.Warning, "background", "the server ended the session")
        scope.launch(Dispatchers.IO) { notices.sessionEnded() }
      }
    },
    log = { text, error -> log.write(LogLevel.Warning, "background", text, error) },
  )

  val screens = BackupScreens(scope, sessions, backup, background, device, sync, connection.link)
  private val notices: BackupNotices = BackupNotices(app, strings, backup, screens, appSettings.state, foreground.state)

  init {
    // Not before [notices] is made: an expired session is told of at once, from another thread.
    background.start()
    scope.launch(Dispatchers.IO) { notices.follow(this@AppCore.scope, tasks, background) }
    val taskNotices = TaskNotices(app, strings, tasks).also { it.follow(scope) }
    // What was under way, what was told of it, and the files shared into the app are the account's that ends.
    clearLater += {
      tasks.clear()
      taskNotices.clear()
      withContext(Dispatchers.IO) {
        incoming.store.batches().forEach { incoming.store.delete(it.id) }
        collages.clear()
      }
      casting.disconnect()
    }
    scope.launch {
      sessions.state.first { it is SessionState.Active }
      collages.start()
    }
    val chosen = sessions.state.flatMapLatest { state -> (state as? SessionState.Active)?.let { backup.settings(it.session.account) } ?: flowOf(null) }
    scope.launch(Dispatchers.IO) {
      notifications.channels()
      notifications.follow(scope, backup, background, chosen, foreground.state)
    }
    scope.launch { whereabouts.collect { conditions.checkLocalNetwork(connection.isLocal()) } }
    // Nobody announces that a permission or a restriction changed.
    scope.launch {
      merge(foreground.resumes, background.running.map { }).collect {
        conditions.checkLocalNetwork()
        health.refresh()
      }
    }
  }

  /** The pages' photos, by page: a search is shown in place of a page's own. */
  val pageTimelines = PageTimelines(timelines, scope)

  /** The selection of each page with a selection bar, for the search on it. */
  val pageSelections = PageSelections()

  /** The signed-in session's page search, kept while the session lasts, on the main thread: a window made again finds it as it was. */
  val searches = SearchSessions(CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate), sessions.state) { session, work, save ->
    searchSessionOf(this, session, work, save)
  }

  /** The Photos tab's, kept while the app runs: a window that turns finds them as they were. Nothing is read while it is not shown. */
  val photos = PhotosModel(
    scope, pageTimelines.of(Page.rootOf(Tab.Photos)), appSettings,
    combine(sessions.state, sync.status) { session, status -> status.takeIf { session is SessionState.Active } }, connection.link,
    { (sessions.state.value as? SessionState.Active)?.session?.account }, selections,
  )
  val photoPictures by lazy { PhotosPictures.of(images, photos::details) }

  /** Search's options of the Library, read ahead for the signed-in session. */
  private var warmUp: Pair<Session, SearchWarmUp>? = null

  /** The signed-in session's warm-up; null while nobody is signed in. */
  @Synchronized
  fun searchWarmUp(): SearchWarmUp? {
    val now = session ?: return null
    return warmUp?.takeIf { it.first === now }?.second ?: SearchWarmUp(LiveSearchServer(connection.transport(now))).also { warmUp = now to it }
  }

  /** When the Photos tab first shows: the Library's options, once, so that its first search opens with them. */
  fun warmSearch() {
    // Read-only mode asks nothing ahead.
    if (appSettings.state.value.readOnly) return
    val warm = searchWarmUp() ?: return
    scope.launch { warm.warm(SearchScope.Photos(photos.state.value.view)) }
  }
  val photosHooks = PhotosHooks(
    open = { row, _ -> viewer?.open(TimelineScope.Main(photos.state.value.view), row, { photoPlaces() }) },
    preload = { row -> viewer?.preload(TimelineScope.Main(photos.state.value.view), row) },
    uploads = backup.tiles, lane = {
      // The memory lane hides while the Photos tab is searched.
      val searched by pageTimelines.searched.collectAsState()
      if (Page.rootOf(Tab.Photos) !in searched) LocalMemoryStage.current?.let { MemoryLane(collections.memories, it) }
    }, show = shownInTimeline, places = { photoPlaces = it },
    actions = { selection, host -> PhotoActions(this@AppCore, selection, Surface.Photos(), photos::details, host.room.bottom, host::open) },
  )

  /** Albums and spaces. The tabs' models are kept while the app runs; pages make their own. */
  val albumsModel = AlbumsModel(scope, collections, appSettings, collectionContext, sync.status) { sync.sync() }
  val spacesModel = SpacesModel(scope, collections, appSettings, collectionContext, sync.status) { sync.sync() }

  /** The list searched where it is, one at a time: what its field holds, never saved. */
  val listSearch = de.opennoodle.gallery.core.rest.search.ListSearch()
  val collectionPictures: CollectionPictures = object : CollectionPictures {
    override suspend fun photo(asset: RemoteId, side: Int) = sharingPictures.photo(asset, side)
    override suspend fun avatar(user: RemoteId, version: Long) = sharingPictures.avatar(user, version)
  }
  /** A density settled on in an album or a space is where the next start opens, as on iOS. */
  val photoGrid: PhotoGrid by lazy { TimelineGrid(images, photos.grid) { level -> photos.change { it.copy(density = level) } } }
  val accountKey: () -> AccountKey? = { (sessions.state.value as? SessionState.Active)?.session?.account }

  val widgets = Widgets(
    app, scope, sessions, timelines, collections, sync, connection.link, images, LiveWidgetServer { ApiCaller(connection.transport(it)) }, shownInWidgets, strings,
    appSettings.state.map { it.themeSettings }.stateIn(scope, SharingStarted.Eagerly, appSettings.state.value.themeSettings),
    { link -> Intent(app, MainActivity::class.java).apply { if (link != null) setAction(Intent.ACTION_VIEW).setData(link.toUri()) } },
    { connection.check() }, ::widgetProblem,
  ).also { it.start() }

  /** Copies made for other apps, but for those of this process, which they may still be reading. False when some stay. */
  suspend fun clearFileCache(): Boolean {
    shares.clearLeftovers()
    return withContext(Dispatchers.IO) { app.cacheDir.resolve("shared").deleteRecursively() }
  }

  val settings = object : ConnectionSettings {
    override fun originOf(address: String) = ServerAddress.parse(address)?.url?.origin

    override val headers: StateFlow<Map<String, List<CustomHeader>>> = part { it.headersByOrigin }
    override val certificate: StateFlow<ClientCertificate?> = part { it.certificate }

    override suspend fun setHeaders(origin: String, headers: List<CustomHeader>) {
      headers.forEach { redactor.rememberHeader(it.name, it.value) }
      stored.setHeaders(origin, headers)
    }

    override suspend fun importCertificate(origin: String, pkcs12: ByteArray, password: String) =
      certificates.import(origin, pkcs12, password)

    override suspend fun useInstalledCertificate(origin: String, alias: String) = certificates.useInstalled(origin, alias)
    override suspend fun removeCertificate() = certificates.remove()
  }

  private fun <T> part(of: (StoredNetwork) -> T): StateFlow<T> =
    stored.state.map(of).stateIn(scope, SharingStarted.Eagerly, of(stored.state.value))

  private fun reconnect() {
    tls.reload()
    base.connectionPool.evictAll()
  }

  private companion object {
    /** The server makes them smaller than this. */
    const val MAX_PICTURE = 4_000_000
  }
}

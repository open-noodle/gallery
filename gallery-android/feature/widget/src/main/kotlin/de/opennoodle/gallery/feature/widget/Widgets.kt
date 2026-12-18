package de.opennoodle.gallery.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.PowerManager
import android.view.WindowManager
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import java.io.IOException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** The application, for widgets, which the system starts by themselves. Fails when the app does not start. */
interface WidgetHost {
  suspend fun widgets(): Widgets

  /** In the app's language, without waiting for the rest. */
  fun strings(): Strings

  /** [base] in the app's language. */
  fun localized(base: Context): Context
}

/** The app's widgets. One per process. */
class Widgets(
  private val context: Context,
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val timelines: TimelinePort,
  collections: CollectionsPort,
  private val sync: SyncStatusPort,
  private val link: Flow<ServerLink?>,
  images: Images,
  private val server: WidgetServer,
  internal val store: WidgetStore,
  internal val shelf: WidgetShelf,
  internal val strings: () -> Strings,
  internal val theme: StateFlow<ThemeSettings>,
  /** The app, at a link. */
  internal val open: (String?) -> Intent,
  /** Asks whether the server is there, when no screen does. */
  private val reach: suspend () -> Unit,
  private val problem: (Throwable) -> Unit,
  /**
   * This phone's backup as the Backup widget and the tile show it; null while it is not known. Read only while one of them is there:
   * it keeps backup's screens' sources going.
   */
  private val backup: Flow<ShelfBackup?> = flowOf(null),
  /** Whether the screen is on: progress is drawn only then. */
  private val interactive: () -> Boolean = { context.getSystemService(PowerManager::class.java)?.isInteractive != false },
  private val clock: () -> Long = System::currentTimeMillis,
  /** Library Cleanup of the session, whose overview's figures a Cleanup widget shows; null while there is none. */
  private val cleanup: () -> CleanupHub? = { null },
) {
  /** Now, as the widgets say how old what they show is. */
  internal fun now(): Long = clock()

  internal val session: StateFlow<SessionState> get() = sessions.state

  internal val albums = collections.albums

  internal val spaces = collections.spaces

  private val spacesList by lazy { collections.lists.spaces }

  /** Everybody the People page shows, those of Spaces too. */
  internal val people: Flow<PeopleList> by lazy { collections.people.list(PeopleQuery()) }

  private val photos = TimelinePhotos(timelines)

  private val library = object : ShelfLibrary {
    override suspend fun spaces(): List<ShelfSpace>? {
      val spaces = withTimeoutOrNull(5.seconds) { collections.spaces.first() } ?: return null
      val listed = spacesList.state.value.value?.associateBy { it.id }.orEmpty()
      return spaces.map { space ->
        val server = listed[space.id]
        val who = space.lastContributorId?.let { id ->
          space.lastContributor?.let { name -> ShelfContributor(id, name, space.members.firstOrNull { it.user.id == id }?.user?.avatarColor) }
        }
        ShelfSpace(
          space.id, space.name, space.color, space.photos, space.newPhotos, who, space.lastActivityAt,
          server?.recent ?: space.recent.mapNotNull { it.ref.remote }, space.cover?.ref?.remote,
          ShelfSpace.neverOpened(space.newPhotos, server?.photos, space.lastContributorId),
        )
      }
    }

    override suspend fun people(): List<ShelfPerson>? {
      val names = spaces()?.associate { it.id to it.name }.orEmpty()
      val list = withTimeoutOrNull(10.seconds) { people.first { it.origin != PeopleOrigin.Nowhere || it.error != null } } ?: return null
      if (list.origin == PeopleOrigin.Nowhere) return null
      return list.people.map { ShelfPerson(it.ref.id, it.name, it.ref.space, it.ref.space?.let(names::get), it.birthDate, it.photos, it.updatedAt, it.isFavorite, it.isPet) }
    }

    override suspend fun spacePeople(space: RemoteId): List<ShelfPerson>? {
      val list = withTimeoutOrNull(10.seconds) {
        collections.people.list(PeopleQuery(), space).first { it.origin != PeopleOrigin.Nowhere || it.error != null }
      } ?: return null
      if (list.origin == PeopleOrigin.Nowhere) return null
      return list.people.map { ShelfPerson(it.ref.id, it.name, space, null, it.birthDate, it.photos, it.updatedAt, it.isFavorite, it.isPet) }
    }

    override suspend fun spacePersonPhotos(space: RemoteId, person: RemoteId): List<RemoteId>? {
      val list = collections.lists.photosOf(space, person)
      if (list.refresh() != null) return null
      return list.state.value.value
    }

    override suspend fun albumCount(album: RemoteId): Int? = withTimeoutOrNull(5.seconds) { collections.albums.first() }?.firstOrNull { it.id == album }?.photos

    override suspend fun backup(): ShelfBackup? = if (isBackupShown()) withTimeoutOrNull(2.seconds) { backup.filterNotNull().first() } else null

    override suspend fun cleanup(): ShelfCleanup? = this@Widgets.cleanup()?.let { CleanupFetch.of(it, clock()) }

    override suspend fun facts(asset: RemoteId): ShelfPhotoFacts? = withTimeoutOrNull(2.seconds) { collections.photoInfo(asset).first() }?.let { info ->
      ShelfPhotoFacts(info.exif?.city?.takeIf { it.isNotBlank() } ?: info.exif?.country, info.ownerName)
    }
  }

  private val writer = ShelfWriter(
    sessions, shelf, photos, server,
    albums = { withTimeoutOrNull(5.seconds) { collections.albums.first() }?.map { it.id to it.name } },
    memoryTitle = { years -> strings().get(S.years_ago, "years" to years) },
    now = clock,
    problem = problem,
    library = library,
    mosaics = ::mosaicSources,
    people = ::personSources,
    birthdays = ::birthdaySources,
    cleanup = { WidgetKind.Cleanup in boundWidgets(context).values },
  )

  private val refresher = WidgetRefresher(
    sessions, store, photos, server, shelf, writer, synced = ::synced,
    picture = { photo, side -> images.loader.load(ImageRequest(ImageSubject.Photo.of(photo), ImagePurpose.Preview, side)).picture },
    problem = problem,
  )

  private val loader = images.loader

  private val shortcuts = ShortcutPublisher(context, open)

  private val cellPicture: suspend (AssetDetails, Int) -> Bitmap = { photo, side -> images.loader.load(ImageRequest(ImageSubject.Photo.of(photo), ImagePurpose.Cell, side)).picture }

  /**
   * The pictures of [ids] that are here, at [sideDp] a side at most, for a pulse's cells: each once for all its sizes. A photo that
   * cannot be drawn is left out, and its cell stays empty.
   */
  internal suspend fun cells(ids: Collection<RemoteId>, sideDp: Int): Map<RemoteId, Bitmap> {
    if (ids.isEmpty()) return emptyMap()
    val side = (sideDp * context.resources.displayMetrics.density).toInt()
    return photos.among(ids.toList()).mapNotNull { photo ->
      val id = photo.ref.remote ?: return@mapNotNull null
      try {
        id to cellPicture(photo, side)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        problem(e)
        null
      }
    }.toMap()
  }

  private suspend fun synced() = sync.status.value.completedAt != null || (withTimeoutOrNull(5.seconds) { sync.counts.first() }?.albums ?: 0) > 0

  internal fun view(id: Int): WidgetView = widgetView(session.value, store[id])

  /** False: there is no such widget any more. */
  internal suspend fun refresh(id: Int, kind: WidgetKind, again: Boolean): Boolean {
    val bound = boundWidgets(context)
    store.keepOnly(bound.keys)
    recheck()
    if (bound[id] != kind) return false
    when (kind) {
      WidgetKind.Random, WidgetKind.Memories -> {
        reach()
        refresher.refresh(id, kind, boxOf(id), again, familyOf(id))
      }
      // What a mosaic shows is the shelf's too, its photos asked of the server first.
      WidgetKind.Mosaic -> {
        val account = accountKey
        val written = (shelf.contents.value.of(account ?: "") as? ShelfContents.Ready)?.shelf
        val source = (session.value as? SessionState.Active)?.session?.account?.let { store[id].settingsOf(it).choice.source }
        if (account != null && (written == null || source != null && written.facts[source.identity]?.newest == null)) write()
        check(mapOf(id to kind))
      }
      // What a person widget shows is the shelf's too: written first where it has nothing of the person yet.
      WidgetKind.Person -> {
        val account = accountKey
        val written = (shelf.contents.value.of(account ?: "") as? ShelfContents.Ready)?.shelf
        val source = (session.value as? SessionState.Active)?.session?.account?.let { store[id].settingsOf(it).choice.source }
        if (account != null && (written == null || source != null && written.facts[source.identity]?.recent == null)) write()
        check(mapOf(id to kind))
        draw(setOf(id))
        midnight()
        return true
      }
      // Who a Birthdays widget shows is the shelf's: written first where it has no list of theirs yet.
      WidgetKind.Birthdays -> {
        val account = accountKey
        val written = (shelf.contents.value.of(account ?: "") as? ShelfContents.Ready)?.shelf
        val source = (session.value as? SessionState.Active)?.session?.account?.let { store[id].settingsOf(it).choice.source }
        val list = (source as? WidgetSource.Birthdays)?.let(BirthdaysPlanner::listOf)
        if (account != null && (written == null || list != null && list !in written.birthdays)) write()
        draw(setOf(id))
        midnight()
        return true
      }
      // Four doors, the same for everyone: nothing to write.
      WidgetKind.Quick -> Unit
      // What it shows is the shelf's: the overview's figures are asked for first where the shelf has none yet.
      WidgetKind.Cleanup -> {
        val account = accountKey
        val written = (shelf.contents.value.of(account ?: "") as? ShelfContents.Ready)?.shelf
        if (account != null && written?.cleanup == null) write(cleanup = true)
      }
      // What they show is the shelf's: written first where there is none of this account's yet.
      WidgetKind.Pulse, WidgetKind.Backup -> {
        val account = accountKey
        // A shelf of backup alone has no Spaces yet.
        val written = (shelf.contents.value.of(account ?: "") as? ShelfContents.Ready)?.shelf
        if (account != null && (written == null || written.writtenAt == 0L && kind == WidgetKind.Pulse)) write()
      }
    }
    draw(setOf(id))
    return true
  }

  /** A Backup widget is placed, or the tile is in the quick settings. */
  private fun isBackupShown() = WidgetKind.Backup in boundWidgets(context).values || BackupTile.isAdded(context)

  private val backupShown = MutableStateFlow(false)

  /** Placed widgets or the tile changed: backup is followed while one of them is there. */
  internal fun recheck() {
    backupShown.value = isBackupShown()
  }

  private val accountKey: String? get() = (session.value as? SessionState.Active)?.session?.account?.local

  /**
   * A photo frame's previous, next or shuffle: its state moves, as on iOS, for every widget alike, and this one shows the photo the
   * state has now.
   */
  internal suspend fun step(id: Int, step: WidgetStep) {
    val kind = boundWidgets(context)[id] ?: return
    val account = (session.value as? SessionState.Active)?.session?.account ?: return
    if (kind != WidgetKind.Random) return
    val key = WidgetStateKey(kind.key, store[id].settingsOf(account).choice.source.identity, familyOf(id))
    val state = store.widgetState(key) ?: WidgetState(WidgetState.newSeed(), System.currentTimeMillis())
    store.moveState(key, state.stepped(step, WidgetState.newSeed()))
    refresh(id, kind, again = false)
  }

  internal suspend fun set(id: Int, settings: WidgetSettings) {
    (session.value as? SessionState.Active)?.let { store.set(id, it.session.account, settings) }
    val kind = boundWidgets(context)[id] ?: return
    draw(setOf(id))
    // A pulse is drawn when the shelf is written, not by a clock.
    if (kind == WidgetKind.Random || kind == WidgetKind.Memories) WidgetWork.schedule(context, id, kind)
    WidgetWork.now(context, id, kind)
  }

  /**
   * Writes the shelf for the widgets that are placed: when a sync completes, at sign-in, and in each background run. While none is
   * placed, only its Spaces and facts matter, to the app's shortcuts. [background]: a background run, which asks the server for the
   * Spaces list first while a pulse is placed, since no screen does. [cleanup]: the Cleanup overview's figures are asked for too, while
   * a Cleanup widget is placed. Then the widgets that draw the shelf's facts are drawn anew.
   */
  suspend fun write(background: Boolean = false, cleanup: Boolean = background) {
    val placed = boundWidgets(context)
    val account = (session.value as? SessionState.Active)?.session?.account ?: return
    // The app's shortcuts name the Space with the most new photos, from the shelf's facts.
    if (placed.isEmpty()) return writer.write(emptySet())
    val wanted = placed.flatMapTo(HashSet()) { (id, kind) ->
      when (kind) {
        WidgetKind.Random -> listOf(store[id].settingsOf(account).choice.source)
        WidgetKind.Memories -> listOf(WidgetSource.Memories)
        // The facts of every Space are written anyway; a pulse has no photos of its own, and a mosaic's are facts too.
        WidgetKind.Pulse, WidgetKind.Backup, WidgetKind.Mosaic, WidgetKind.Person, WidgetKind.Birthdays, WidgetKind.Quick, WidgetKind.Cleanup -> emptyList()
      }
    }
    val spaced = placed.any { (id, kind) -> kind == WidgetKind.Pulse || kind == WidgetKind.Mosaic && store[id].settingsOf(account).choice is PhotoChoice.Space }
    if (background && spaced) withTimeoutOrNull(20.seconds) { spacesList.refresh() }
    // The Cleanup overview's figures, only in a background run (no screen asks for them then) and while a Cleanup widget is placed.
    writer.write(wanted, cleanup = cleanup && WidgetKind.Cleanup in placed.values)
    check(placed)
    draw(placed.filterValues { it == WidgetKind.Pulse || it == WidgetKind.Mosaic || it == WidgetKind.Person || it == WidgetKind.Birthdays || it == WidgetKind.Cleanup }.keys)
    midnight()
  }

  /** The people and Space people the placed person widgets are set to. */
  private fun personSources(): Set<WidgetSource> {
    val account = (session.value as? SessionState.Active)?.session?.account ?: return emptySet()
    return boundWidgets(context).filterValues { it == WidgetKind.Person }.keys.mapTo(HashSet()) { store[it].settingsOf(account).choice.source }
  }

  /** Whose birthdays the placed Birthdays widgets show. */
  private fun birthdaySources(): Set<WidgetSource> {
    val account = (session.value as? SessionState.Active)?.session?.account ?: return emptySet()
    return boundWidgets(context).filterValues { it == WidgetKind.Birthdays }.keys.mapTo(HashSet()) { store[it].settingsOf(account).choice.source }
  }

  /**
   * Asks to be woken at the next local midnight while a placed widget's words change then: a Birthdays widget's always ("tomorrow"
   * becomes "today", and who is next moves on), a person widget's while their birthday is up to a week ahead. Otherwise nothing is asked.
   */
  private fun midnight() {
    val placed = boundWidgets(context).filterValues { it in Midnight.KINDS }
    val account = (session.value as? SessionState.Active)?.session?.account
    val contents = account?.let { shelf.contents.value.of(it.local) }
    val now = clock()
    val next = if (contents == null) {
      null
    } else {
      placed.mapNotNull { (id, kind) ->
        val source = store[id].settingsOf(account).choice.source
        when (kind) {
          WidgetKind.Person -> PersonPlanner.plan(source, contents, WidgetRefresher.SMALL, now).next
          WidgetKind.Birthdays -> BirthdaysPlanner.plan(source, contents, WidgetRefresher.SMALL, now).next
          else -> null
        }
      }.minOrNull()
    }
    Midnight.arm(context, next)
  }

  /** The albums and Spaces the placed mosaics are set to. */
  private fun mosaicSources(): Set<WidgetSource> {
    val account = (session.value as? SessionState.Active)?.session?.account ?: return emptySet()
    return boundWidgets(context).filterValues { it == WidgetKind.Mosaic }.keys.mapTo(HashSet()) { store[it].settingsOf(account).choice.source }
  }

  /**
   * The face of [source] (a person or a Space person, from the Space's endpoint), at [sideDp] a side at most; [face] is the shelf's name
   * of it, which says its version. Null where it cannot be drawn.
   */
  internal suspend fun face(source: WidgetSource, face: String, sideDp: Int): Bitmap? {
    val subject = when (source) {
      is WidgetSource.Person -> ImageSubject.Face(source.id, null, faceVersion(face))
      is WidgetSource.SpacePerson -> ImageSubject.Face(source.person, source.space, faceVersion(face))
      else -> return null
    }
    val side = (sideDp * context.resources.displayMetrics.density).toInt()
    return try {
      loader.load(ImageRequest(subject, ImagePurpose.Cell, side)).picture
    } catch (e: CancellationException) {
      throw e
    } catch (e: AppException) {
      // Offline, or a face the server has no more: the widget draws their initial.
      if (e.error is AppError.Bug) problem(e)
      null
    } catch (e: Exception) {
      problem(e)
      null
    }
  }

  /** When each photo a mosaic shows was last found showable by the server: asked again after [WidgetPlanner.STEP], as a frame's photo. */
  private val checked = HashMap<RemoteId, Long>()
  private val checking = Mutex()

  /**
   * The photos the [placed] mosaics, person widgets and Cleanup widgets show, asked of the server as a frame's one photo is (spec, "What may be shown"): one locked, hidden
   * or trashed on another device leaves the shelf, and the next photo takes its cell. Without the server they stay.
   */
  private suspend fun check(placed: Map<Int, WidgetKind>) = checking.withLock {
    val session = (session.value as? SessionState.Active)?.session ?: return@withLock
    val contents = shelf.contents.value.of(session.account.local) as? ShelfContents.Ready ?: return@withLock
    val now = clock()
    val shown = placed.entries.flatMapTo(LinkedHashSet()) { (id, kind) ->
      val source = store[id].settingsOf(session.account).choice.source
      when (kind) {
        WidgetKind.Mosaic -> MosaicPlanner.plan(source, contents, WidgetRefresher.LARGE, now).photoIds()
        // The medium size's photos, the first of which the small size draws blurred.
        WidgetKind.Person -> PersonPlanner.plan(source, contents, WidgetRefresher.MEDIUM, now).photoIds()
        // The queues' first photos the medium size shows.
        WidgetKind.Cleanup -> contents.shelf.cleanup?.queues.orEmpty().filter { it.picture != null }.mapNotNull { it.photo }
        else -> emptyList()
      }
    }
    val refused = HashSet<RemoteId>()
    for (photo in shown) {
      if ((checked[photo] ?: Long.MIN_VALUE) > now - WidgetPlanner.STEP) continue
      val may = try {
        server.mayShow(session, photo)
      } catch (e: CancellationException) {
        throw e
      } catch (e: AppException) {
        if (e.error is AppError.Bug) problem(e)
        return@withLock
      }
      if (may) checked[photo] = now else refused += photo
    }
    if (refused.isEmpty()) return@withLock
    refused.forEach(checked::remove)
    try {
      shelf.write(contents.shelf.without(refused))
    } catch (e: IOException) {
      problem(e)
    }
  }

  /**
   * While the app runs, widgets follow at once what the 20 minutes would bring later: a session that begins or ends, the first photos
   * of a new account, the server that is back, and a photo that may not be shown any longer.
   */
  fun start() {
    scope.launch {
      session.drop(1).collect { state ->
        if (state is SessionState.Active) {
          write()
          refreshAll { true }
        } else {
          redraw()
        }
      }
    }
    scope.launch {
      sync.status.map { it.completedAt }.distinctUntilChanged().filter { it != null }.collect {
        write()
        refreshAll { it.shown == null }
      }
    }
    scope.launch {
      link.map { it?.isAvailable == true }.distinctUntilChanged().drop(1).filter { it }
        .collect { refreshAll { it.shown == null && it.without == NoPhoto.Unreachable } }
    }
    recheck()
    // The alarm may be lost: a phone started, or an app updated, before any widget's work ran again.
    midnight()
    scope.launch { followBackup() }
    scope.launch { followShortcuts() }
    scope.launch {
      gone().collect { assets ->
        val ids = store.drop(assets)
        draw(ids)
        boundWidgets(context).forEach { (id, kind) -> if (id in ids) WidgetWork.now(context, id, kind) }
      }
    }
  }

  /**
   * Draws the Backup widgets and the tile as backup moves, while one of them is there and this process runs: at once when its state
   * changes, which includes the end of a run, and its counts at most once a [PROGRESS_MS] while the screen is on. Nothing is drawn per
   * upload, and nothing with the screen off but the state.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  private suspend fun followBackup() {
    var drawn: ShelfBackup? = null
    var drawnAt = 0L
    backupShown.flatMapLatest { shown -> if (shown) backup.filterNotNull() else emptyFlow() }.distinctUntilChanged().collect { next ->
      val at = clock()
      val moved = drawn?.stateName != next.stateName
      if (!moved && (at - drawnAt < PROGRESS_MS || !interactive())) return@collect
      drawn = next
      drawnAt = at
      writer.writeBackup(next)
      draw(boundWidgets(context).filterValues { it == WidgetKind.Backup }.keys)
      BackupTile.ask(context)
    }
  }

  /**
   * The app's shortcuts follow the shelf's facts of the account signed in (the Space with the most new photos), and go when nobody is
   * signed in.
   */
  private suspend fun followShortcuts() {
    combine(session, shelf.contents) { state, contents -> (state as? SessionState.Active)?.session?.account?.local?.let(contents::of) }
      .distinctUntilChanged().collect { contents ->
        try {
          if (contents == null) shortcuts.clear(strings()) else shortcuts.publish(QuickPlanner.shortcuts(contents), strings())
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // A launcher that refuses them: the app works without.
          problem(e)
        }
      }
  }

  /** Photos that are shown and may not be: locked, in the trash, deleted, or taken out of what the viewer sees. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private fun gone(): Flow<Set<RemoteId>> = combine(session, store.state) { session, widgets ->
    val account = (session as? SessionState.Active)?.session?.account?.local
    widgets.values.mapNotNullTo(HashSet()) { widget -> widget.shown?.takeIf { it.account == account }?.asset }
  }.distinctUntilChanged().transformLatest { shown -> if (shown.isNotEmpty()) emitAll(goneOf(shown)) }

  private fun goneOf(shown: Set<RemoteId>): Flow<Set<RemoteId>> = flow {
    val source = timelines.open(TimelineScope.RemoteAssets(shown.toList())) ?: return@flow
    source.use {
      emitAll(
        source.state.filterIsInstance<TimelineState.Ready>().map { (snapshot) ->
          shown - source.details(List(snapshot.size, snapshot::key)).mapNotNullTo(HashSet()) { photo -> photo.ref.remote.takeIf { mayShow(photo) } }
        }.filter { it.isNotEmpty() },
      )
    }
  }

  private operator fun TimelineState.Ready.component1() = snapshot

  private fun refreshAll(which: (StoredWidget) -> Boolean) =
    boundWidgets(context).forEach { (id, kind) -> if (which(store[id])) WidgetWork.now(context, id, kind) }

  private suspend fun redraw() = draw(boundWidgets(context).keys)

  private suspend fun draw(ids: Set<Int>) = draw(context, ids, problem)

  /** Its size as iOS names it, as it is held upright. */
  private fun familyOf(id: Int): String {
    val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
    fun dp(option: String) = options.getInt(option).takeIf { it > 0 } ?: LEAST_DP
    return WidgetRefresher.familyOf(dp(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), dp(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT))
  }

  private fun boxOf(id: Int): WidgetBox {
    val metrics = context.resources.displayMetrics
    val screen = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
    // A launcher that says nothing has drawn nothing yet: two cells.
    fun pixels(option: String) = ((options.getInt(option).takeIf { it > 0 } ?: LEAST_DP) * metrics.density).toInt()
    return WidgetBox(
      listOf(
        PixelSize(pixels(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), pixels(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)),
        PixelSize(pixels(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), pixels(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)),
      ),
      WidgetBox.maxBytes(PixelSize(screen.width(), screen.height())),
    )
  }

  companion object {
    private const val LEAST_DP = 180

    /** The intent action of a Backup widget's "Back up now": the app opens on backup and starts a run. */
    const val BACK_UP_NOW = "de.opennoodle.gallery.widget.BACK_UP_NOW"

    /** Of backup's counts while it runs. */
    const val PROGRESS_MS = 60_000L

    /** Draws every widget anew, before there are any. */
    suspend fun redraw(context: Context, problem: (Throwable) -> Unit) = draw(context, boundWidgets(context).keys, problem)

    private suspend fun draw(context: Context, ids: Set<Int>, problem: (Throwable) -> Unit) {
      val kinds = boundWidgets(context)
      val manager = AppWidgetManager.getInstance(context)
      for (id in ids) {
        val widget = widgetOf(kinds[id] ?: continue)
        // Taken away since, or not set up yet: there is nothing to draw.
        if (manager.getAppWidgetInfo(id) == null) continue
        try {
          widget.update(context, GlanceAppWidgetManager(context).getGlanceIdBy(id))
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // One launcher's refusal is not the next one's.
          problem(e)
        }
      }
    }
  }
}

/** What stands on home screens. */
internal fun boundWidgets(context: Context): Map<Int, WidgetKind> {
  // Null where a device has no widgets.
  val manager: AppWidgetManager = AppWidgetManager.getInstance(context) ?: return emptyMap()
  return WidgetKind.entries.flatMap { kind -> manager.getAppWidgetIds(ComponentName(context, receiverOf(kind))).map { it to kind } }.toMap()
}

internal fun receiverOf(kind: WidgetKind): Class<out GlanceAppWidgetReceiver> = when (kind) {
  WidgetKind.Random -> RandomWidgetReceiver::class.java
  WidgetKind.Memories -> MemoriesWidgetReceiver::class.java
  WidgetKind.Pulse -> PulseWidgetReceiver::class.java
  WidgetKind.Backup -> BackupWidgetReceiver::class.java
  WidgetKind.Mosaic -> MosaicWidgetReceiver::class.java
  WidgetKind.Person -> PersonWidgetReceiver::class.java
  WidgetKind.Birthdays -> BirthdaysWidgetReceiver::class.java
  WidgetKind.Quick -> QuickWidgetReceiver::class.java
  WidgetKind.Cleanup -> CleanupWidgetReceiver::class.java
}

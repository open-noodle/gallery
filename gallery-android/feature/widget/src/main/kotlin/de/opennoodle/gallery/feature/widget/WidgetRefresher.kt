package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.memories.DayMemory
import de.opennoodle.gallery.core.rest.memories.mayShow
import de.opennoodle.gallery.core.rest.memories.memoriesOn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap

/** What a widget asks the server for. Fails with an [AppException]. */
interface WidgetServer {
  suspend fun memories(session: Session, day: LocalDate): List<DayMemory>

  /** Whether the photo may still be seen: what was synced last may be old when nobody opened the app. */
  suspend fun mayShow(session: Session, asset: RemoteId): Boolean
}

class LiveWidgetServer(private val caller: (Session) -> ApiCaller) : WidgetServer {
  override suspend fun memories(session: Session, day: LocalDate) = memoriesOn(caller(session), day)
  override suspend fun mayShow(session: Session, asset: RemoteId) = mayShow(caller(session), asset)
}

/**
 * Shows a widget's next photo, from the shelf: the one its [WidgetState]'s order has now, as on iOS (`WidgetPlanner`), other than the
 * one that is shown. Only as part of a session: nothing is shown once it is over. The one photo about to be shown is asked of the
 * server first (owner, 2026-12-15): what was synced last may be old when nobody opened the app. Without the server it is a photo whose
 * picture is here, or else the one that is shown stays, as long as it may.
 */
class WidgetRefresher(
  private val sessions: SessionPort,
  private val store: WidgetStore,
  private val photos: WidgetPhotos,
  private val server: WidgetServer,
  private val shelf: WidgetShelf,
  private val writer: ShelfWriter,
  /** Something was synced: a collection that is not listed is gone, not on its way. */
  private val synced: suspend () -> Boolean,
  private val picture: suspend (AssetDetails, Int) -> Bitmap,
  private val today: () -> LocalDate = LocalDate::now,
  private val now: () -> Long = System::currentTimeMillis,
  private val seed: () -> Long = WidgetState::newSeed,
  private val problem: (Throwable) -> Unit = {},
) {
  private val running = ConcurrentHashMap<Int, Mutex>()

  private sealed interface Found {
    class Photo(val photo: ShownPhoto, val jpeg: ByteArray, val memories: List<ByteArray?> = emptyList()) : Found
    data object TheSame : Found
    class None(val reason: NoPhoto) : Found
  }

  /** What was found, the shelf that was written for it and the state that was made. */
  private class Result(val found: Found, val written: Shelf?, val made: Pair<WidgetStateKey, WidgetState>?)

  /** [again]: the photo stays, at the size the widget has now. [family]: its size, as iOS names it (`systemSmall`, ...). */
  suspend fun refresh(id: Int, kind: WidgetKind, box: WidgetBox, again: Boolean = false, family: String = SMALL) {
    running.computeIfAbsent(id) { Mutex() }.withLock {
      val session = (sessions.state.value as? SessionState.Active)?.session ?: return
      sessions.run(session, {
        val search = Search(session, id, kind, box, family)
        val found = try {
          search.found(again)
        } catch (e: Exception) {
          currentCoroutineContext().ensureActive()
          problem(e)
          Found.None(NoPhoto.Problem)
        }
        Result(found, search.written, search.made)
      }) { result ->
        result.made?.let { (key, state) ->
          try {
            store.keepState(key, state)
          } catch (e: IOException) {
            problem(e)
          }
        }
        result.written?.let { written ->
          try {
            shelf.write(written)
          } catch (e: IOException) {
            problem(e)
          }
        }
        when (val found = result.found) {
          is Found.Photo -> try {
            store.show(id, found.photo, found.jpeg, found.memories)
          } catch (e: IOException) {
            problem(e)
          }
          Found.TheSame -> Unit
          is Found.None -> store.clear(id, found.reason)
        }
      }
    }
  }

  private inner class Search(
    private val session: Session, private val id: Int, private val kind: WidgetKind, private val box: WidgetBox, private val family: String,
  ) {
    private val account: AccountKey get() = session.account
    private val day = today()
    private val at = now()
    private val shown = store[id].shown?.takeIf { it.account == account.local }

    /** The shelf written for this widget, which is kept with what it shows. */
    var written: Shelf? = null

    /** The state made for it, which is kept with what it shows. */
    var made: Pair<WidgetStateKey, WidgetState>? = null

    /** The server did not answer, so it is not asked again this time. */
    private var silent = false

    /** A picture could not be had that may be there another time. */
    private var missed = false

    /** What the server says may not be seen. */
    private val refused = HashSet<RemoteId>()

    suspend fun found(again: Boolean): Found {
      if (again && shown != null) photos.among(listOf(shown.asset)).firstOrNull()?.let { photo ->
        of(photo, same = false, photos.among(shown.memories.map { it.asset })) { shown }?.let { return it }
        if (silent || missed) return kept()
      }
      val found = when (kind) {
        WidgetKind.Random -> chosen()
        WidgetKind.Memories -> remembered()
        // They show no photo of their own: Widgets draws them from the shelf.
        WidgetKind.Pulse, WidgetKind.Backup, WidgetKind.Mosaic, WidgetKind.Person, WidgetKind.Birthdays, WidgetKind.Quick, WidgetKind.Cleanup -> null
      }
      return found ?: if (silent || missed) kept() else Found.None(NoPhoto.Empty)
    }

    /** The shelf as this account reads it, written first where what this widget needs is not on it, or [again]. */
    private suspend fun contents(again: Boolean, needs: (ShelfContents) -> Boolean): ShelfContents {
      val contents = shelf.contents.value.of(account.local)
      if (!again && !needs(contents)) return contents
      val before = (contents as? ShelfContents.Ready)?.shelf?.sets?.keys.orEmpty().map(WidgetSource::of)
      val next = writer.prepare(session, (before + wanted()).toSet())
      written = next
      return ShelfContents.Ready(next)
    }

    private fun wanted(): Set<WidgetSource> = when (kind) {
      WidgetKind.Random -> setOf(store[id].settingsOf(account).choice.source)
      WidgetKind.Memories -> setOf(WidgetSource.Memories)
      WidgetKind.Pulse, WidgetKind.Backup, WidgetKind.Mosaic, WidgetKind.Person, WidgetKind.Birthdays, WidgetKind.Quick, WidgetKind.Cleanup -> emptySet()
    }

    private fun state(source: WidgetSource): WidgetState {
      val key = WidgetStateKey(kind.key, source.identity, family)
      return store.widgetState(key) ?: WidgetState(seed(), at).also { made = key to it }
    }

    /**
     * What the shelf has, or else what the database has now: a shelf on which nothing can be shown may be older than the last sync, which
     * a background run did not follow.
     */
    private suspend fun twice(attempt: suspend (again: Boolean) -> Found?): Found? {
      val first = attempt(false)
      val nothing = first == null && !silent && !missed || (first as? Found.None)?.reason == NoPhoto.AlbumEmpty
      return if (nothing && written == null) attempt(true) else first
    }

    /**
     * A collection that yields nothing says why, and is never other photos (iOS `WidgetPlanner.random`). What is kept is all the
     * large size shows (`WidgetPlanner.frame`); a smaller one draws less of it.
     */
    private suspend fun chosen(): Found? {
      val settings = store[id].settingsOf(account)
      val source = settings.choice.source
      val caption = settings.shownCaption
      val state = state(source)
      fun plan(contents: ShelfContents) = WidgetPlanner.frame(source, caption, LARGE, contents, at, state)
      return twice { again ->
        val contents = contents(again) { contents -> contents !is ShelfContents.Ready || plan(contents).wish?.let { contents.shelf[it] == null } == true }
        shown(plan(contents), source) { _, entry ->
          when (caption) {
            Caption.Off -> null
            Caption.Name -> if (source == WidgetSource.Favorites) PhotoTitle.Favorites else entry.caption?.let { PhotoTitle.Album(ServerText.line(it)) }
            Caption.Place -> PhotoTitle.Place(entry.caption?.let(ServerText::line)?.takeIf { it.isNotBlank() }, entry.captionDate?.let(::epochDay))
          }
        }
      }
    }

    /** Today's memories in the server's order, one photo after the other, with the day's list; without any, a photo of all. */
    private suspend fun remembered(): Found? {
      val state = state(WidgetSource.Memories)
      return twice { again ->
        val contents = contents(again) { contents ->
          val shelf = (contents as? ShelfContents.Ready)?.shelf
          val memories = shelf?.get(WidgetSource.Memories)
          // The first look of a day asks for its memories, and so does each after the server did not answer.
          shelf == null || memories == null || memories.isIncomplete || writer.dayOf(shelf) != day
        }
        val set = (contents as? ShelfContents.Ready)?.shelf?.get(WidgetSource.Memories)?.photos.orEmpty()
        val next = set.indexOfFirst { it.id == shown?.asset && it.memory?.id == shown.memory } + 1
        val turn = (set.drop(next) + set.take(next)).map { PlanEntry(at, it, it.caption) }
        val listed = set.filter { it.memory != null }.distinctBy { it.memory!!.id }.take(MEMORIES).map { photo ->
          val memory = photo.memory!!
          ShownMemory(memory.id, photo.id, memory.yearsAgo, memory.count, photo.takenAt?.let(::epochDay))
        }
        pick(turn, listed) { photo, _ -> photo.memory?.yearsAgo?.takeIf { it > 0 }?.let { PhotoTitle.YearsAgo(it) } }
          ?: shown(WidgetPlanner.random(WidgetSource.All, false, contents, at, state), WidgetSource.All) { _, _ -> null }
      }
    }

    private suspend fun shown(plan: WidgetPlan, source: WidgetSource, title: (ShelfPhoto, PlanEntry) -> PhotoTitle?): Found? {
      val collection = source.family != null
      val message = plan.entries.firstOrNull()?.message
        ?: return pick(plan.entries, emptyList(), title) ?: if (collection && !silent && !missed) Found.None(NoPhoto.AlbumEmpty) else null
      return when (message) {
        WidgetMessage.Unreachable -> null.also { silent = true }
        WidgetMessage.NoPhotos -> null
        WidgetMessage.AlbumEmpty -> Found.None(NoPhoto.AlbumEmpty)
        WidgetMessage.AlbumMissing -> Found.None(if (collection && !synced()) NoPhoto.Waiting else NoPhoto.Missing)
        WidgetMessage.AlbumWaiting -> Found.None(if (collection) NoPhoto.Waiting else NoPhoto.Loading)
        WidgetMessage.SignedOut -> Found.None(NoPhoto.Loading)
      }
    }

    /** The first of [entries] that may be shown and whose picture is here: another than the one that is shown, if there is one. */
    private suspend fun pick(entries: List<PlanEntry>, memories: List<ShownMemory>, title: (ShelfPhoto, PlanEntry) -> PhotoTitle?): Found? {
      val some = entries.filter { it.photo != null }.distinctBy { it.photo!!.id }.take(TRIES)
      val here = photos.among(some.map { it.photo!!.id } + memories.map { it.asset }).associateBy { it.ref.remote }
      for (entry in some.sortedBy { it.photo!!.id == shown?.asset }) {
        val photo = here[entry.photo!!.id] ?: continue
        val within = WidgetSource.of(entry.photo.link.substringAfter("&in=", ""))
        val space = (within as? WidgetSource.Space)?.id ?: (within as? WidgetSource.SpacePerson)?.space
        of(photo, same = true, memories.mapNotNull { here[it.asset] }) {
          shownOf(photo, title(entry.photo, entry), entry.photo.memory?.id, (within as? WidgetSource.Album)?.id).copy(
            space = space, place = entry.photo.place?.let(ServerText::line), ownerName = entry.from?.let(ServerText::line),
            source = entry.badge?.let { it.copy(name = it.name?.let(ServerText::line)) },
            count = entry.photo.memory?.count, memories = memories,
          )
        }?.let { return it }
      }
      return null
    }

    /** [same]: the one that is shown is not drawn again. [listed]: the photos of the memories it lists, here. */
    private suspend fun of(photo: AssetDetails, same: Boolean, listed: List<AssetDetails> = emptyList(), shownAs: () -> ShownPhoto): Found? {
      if (!mayShow(photo)) return null
      val asset = checkNotNull(photo.ref.remote)
      if (!silent && asked { server.mayShow(session, asset) } == false) {
        refused += asset
        return null
      }
      val next = shownAs()
      if (same && shown != null && next.withoutPictures() == shown.withoutPictures()) return Found.TheSame
      return try {
        val jpeg = picture(photo, box.side).forWidget(box)
        val byAsset = listed.associateBy { it.ref.remote }
        // A memory without its picture is listed all the same.
        val small = next.memories.map { memory ->
          byAsset[memory.asset]?.let { details ->
            try {
              picture(details, MEMORY_SIDE).forWidget(WidgetBox(listOf(PixelSize(MEMORY_SIDE, MEMORY_SIDE)), box.maxBytes / (MEMORIES + 1)))
            } catch (_: ImageError) {
              null
            }
          }
        }
        Found.Photo(next, jpeg, small)
      } catch (e: ImageError) {
        if (e is ImageError.Unavailable) missed = true
        null
      }
    }

    private suspend fun <T> asked(question: suspend () -> T): T? = try {
      question()
    } catch (e: AppException) {
      if (e.error is AppError.Bug) problem(e)
      silent = true
      null
    }

    /** What is shown stays while the server does not answer, if it may and still says what is so. */
    private suspend fun kept(): Found =
      if (shown != null && shown.asset !in refused && isHere(shown) && (shown.memory == null || shown.day == day.toEpochDay())) Found.TheSame else Found.None(NoPhoto.Unreachable)

    private suspend fun isHere(photo: ShownPhoto) = photos.among(listOf(photo.asset)).isNotEmpty()

    private fun shownOf(photo: AssetDetails, title: PhotoTitle? = null, memory: RemoteId? = null, album: RemoteId? = null) = ShownPhoto(
      account.local, checkNotNull(photo.ref.remote), day.toEpochDay(),
      Instant.ofEpochMilli(photo.localDateTime ?: photo.createdAt).atOffset(ZoneOffset.UTC).toLocalDate().toEpochDay(), title, memory, album = album,
    )
  }

  companion object {
    /** Photos that are looked at before giving up: without the server, few of them have a picture here. */
    const val TRIES = 24

    /** Memories a widget lists at most: four years on the large one. */
    const val MEMORIES = 4

    /** Pixels of a listed memory's picture, a side. */
    const val MEMORY_SIDE = 240

    private fun epochDay(text: String): Long? = try {
      LocalDate.parse(text).toEpochDay()
    } catch (_: java.time.format.DateTimeParseException) {
      null
    }

    const val SMALL = "systemSmall"
    const val MEDIUM = "systemMedium"
    const val LARGE = "systemLarge"

    /** The iOS family an Android widget of this size is: two cells by two, four by two, four by four. */
    fun familyOf(widthDp: Int, heightDp: Int): String = when {
      widthDp < WIDE_DP -> SMALL
      heightDp < WIDE_DP -> MEDIUM
      else -> LARGE
    }

    private const val WIDE_DP = 200
  }
}

/** Its kind in the widget state's key, as iOS names it. */
val WidgetKind.key: String
  get() = when (this) {
    WidgetKind.Random -> "random"
    WidgetKind.Memories -> "memories"
    WidgetKind.Pulse -> "pulse"
    WidgetKind.Backup -> "backup"
    WidgetKind.Mosaic -> "mosaic"
    WidgetKind.Person -> "person"
    WidgetKind.Birthdays -> "birthdays"
    WidgetKind.Quick -> "quick"
    WidgetKind.Cleanup -> "cleanup"
  }

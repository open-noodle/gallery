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

/** What this phone knows of a chosen album. */
sealed interface AlbumHere {
  data class Named(val name: String) : AlbumHere

  /** Not in the list of albums any more. */
  data object Gone : AlbumHere

  /** Not here yet: nothing has been synced to say whether it is. */
  data object NotYet : AlbumHere
}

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
 * Chooses a widget's next photo. Only as part of a session: nothing is shown once it is over. Without the server it is a photo
 * whose picture is here, or else the one that is shown stays, as long as it may.
 */
class WidgetRefresher(
  private val sessions: SessionPort,
  private val store: WidgetStore,
  private val photos: WidgetPhotos,
  private val server: WidgetServer,
  private val album: suspend (RemoteId) -> AlbumHere,
  private val picture: suspend (AssetDetails, Int) -> Bitmap,
  private val today: () -> LocalDate = LocalDate::now,
  private val problem: (Throwable) -> Unit = {},
) {
  private val running = ConcurrentHashMap<Int, Mutex>()

  private sealed interface Found {
    class Photo(val photo: ShownPhoto, val jpeg: ByteArray) : Found
    data object TheSame : Found
    class None(val reason: NoPhoto) : Found
  }

  /** [again]: the photo stays, at the size the widget has now. */
  suspend fun refresh(id: Int, kind: WidgetKind, box: WidgetBox, again: Boolean = false) {
    running.computeIfAbsent(id) { Mutex() }.withLock {
      val session = (sessions.state.value as? SessionState.Active)?.session ?: return
      sessions.run(session, {
        try {
          Search(session, id, kind, box).found(again)
        } catch (e: Exception) {
          currentCoroutineContext().ensureActive()
          problem(e)
          Found.None(NoPhoto.Problem)
        }
      }) { found ->
        when (found) {
          is Found.Photo -> try {
            store.show(id, found.photo, found.jpeg)
          } catch (e: IOException) {
            problem(e)
          }
          Found.TheSame -> Unit
          is Found.None -> store.clear(id, found.reason)
        }
      }
    }
  }

  private inner class Search(private val session: Session, private val id: Int, private val kind: WidgetKind, private val box: WidgetBox) {
    private val account: AccountKey get() = session.account
    private val day = today()
    private val shown = store[id].shown?.takeIf { it.account == account.local }

    /** The server did not answer, so it is not asked again this time. */
    private var silent = false

    /** A picture could not be had that may be there another time. */
    private var missed = false

    /** What the server says may not be seen. */
    private val refused = HashSet<RemoteId>()

    suspend fun found(again: Boolean): Found {
      if (again && shown != null) photos.among(listOf(shown.asset)).firstOrNull()?.let { photo ->
        of(photo) { shown }?.let { return it }
        if (silent || missed) return kept()
      }
      val found = when (kind) {
        WidgetKind.Random -> chosen()
        WidgetKind.Memories -> remembered()
      }
      return found ?: if (silent || missed) kept() else Found.None(NoPhoto.Empty)
    }

    /** An album that yields nothing says why, and is never other photos (iOS `WidgetPlanner.random`). */
    private suspend fun chosen(): Found? {
      val settings = store[id].settingsOf(account)
      val album = when (val choice = settings.choice) {
        is PhotoChoice.Unknown -> return Found.None(NoPhoto.Missing)
        is PhotoChoice.Album -> when (val here = album(choice.id)) {
          AlbumHere.Gone -> return Found.None(NoPhoto.Missing)
          AlbumHere.NotYet -> return Found.None(NoPhoto.Waiting)
          is AlbumHere.Named -> here
        }
        PhotoChoice.All, PhotoChoice.Favorites -> null
      }
      val title = if (settings.showName) when (settings.choice) {
        PhotoChoice.Favorites -> PhotoTitle.Favorites
        else -> album?.let { PhotoTitle.Album(ServerText.line(it.name)) }
      } else null
      val found = first(photos.random(settings.choice, TRIES)) { shownOf(it, title) }
      return found ?: if (album != null && !silent && !missed) Found.None(NoPhoto.AlbumEmpty) else null
    }

    private suspend fun any(): Found? = first(photos.random(PhotoChoice.All, TRIES)) { shownOf(it) }

    /** Today's memories in the server's order, and in each its photos: the one after the one that is shown. */
    private suspend fun remembered(): Found? {
      val memories = asked { server.memories(session, day) }
      // What was said today still holds.
      if (memories == null && shown?.memory != null && kept() == Found.TheSame) return Found.TheSame
      val all = memories.orEmpty().flatMap { memory -> memory.assets.map { memory to it } }
      val here = photos.among(all.mapTo(LinkedHashSet()) { it.second }).associateBy { it.ref.remote }
      val next = all.indexOfFirst { (memory, asset) -> memory.id == shown?.memory && asset == shown.asset } + 1
      var tried = 0
      for ((memory, asset) in all.drop(next) + all.take(next)) {
        val photo = here[asset] ?: continue
        if (tried++ == TRIES) break
        val title = PhotoTitle.YearsAgo(day.year - memory.year).takeIf { it.years > 0 }
        of(photo) { shownOf(photo, title, memory.id) }?.let { return it }
      }
      return any()
    }

    /** Another than the one that is shown, if there is one. */
    private suspend fun first(some: List<AssetDetails>, shownAs: (AssetDetails) -> ShownPhoto): Found? {
      for (photo in some.sortedBy { it.ref.remote == shown?.asset }) of(photo) { shownAs(photo) }?.let { return it }
      return null
    }

    private suspend fun of(photo: AssetDetails, shownAs: () -> ShownPhoto): Found? {
      if (!mayShow(photo)) return null
      val asset = checkNotNull(photo.ref.remote)
      if (!silent && asked { server.mayShow(session, asset) } == false) {
        refused += asset
        return null
      }
      return try {
        Found.Photo(shownAs(), picture(photo, box.side).forWidget(box))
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

    private fun shownOf(photo: AssetDetails, title: PhotoTitle? = null, memory: RemoteId? = null) = ShownPhoto(
      account.local, checkNotNull(photo.ref.remote), day.toEpochDay(),
      Instant.ofEpochMilli(photo.localDateTime ?: photo.createdAt).atOffset(ZoneOffset.UTC).toLocalDate().toEpochDay(), title, memory,
    )
  }

  private companion object {
    /** Photos that are looked at before giving up: without the server, few of them have a picture here. */
    const val TRIES = 24
  }
}

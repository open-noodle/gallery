package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The shelf in the app's process (`specs/2026-12-15-native-widgets-design.md`, "What the app writes"): what the widgets may show, as
 * the writer last wrote it, and its file, so that a process that starts cold draws at once. Android has no folder shared with
 * another process, so there is nothing of iOS's pruning or wishes: the writer knows which widgets are placed.
 */
class WidgetShelf(
  private val folder: File,
  private val disk: CoroutineDispatcher = Dispatchers.IO,
  private val onProblem: (Exception) -> Unit = {},
) {
  private val file = File(folder, NAME)
  private val writing = Mutex()
  private val current = MutableStateFlow(load())

  val contents: StateFlow<ShelfContents> = current.asStateFlow()

  /** Fails when the phone is full; then what was there still is. */
  suspend fun write(shelf: Shelf) = writing.withLock {
    withContext(disk) {
      folder.mkdirs()
      val next = File(folder, "$NAME.new")
      RandomAccessFile(next, "rw").use {
        it.setLength(0)
        it.write(ShelfFile.write(shelf).encodeToByteArray())
        it.fd.sync()
      }
      Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      current.value = ShelfContents.Ready(shelf)
    }
  }

  /** The account's: nothing of it stays. */
  suspend fun clear() = writing.withLock {
    withContext(disk) {
      current.value = ShelfContents.SignedOut
      folder.listFiles()?.forEach { it.delete() }
    }
  }

  private fun load(): ShelfContents = try {
    when {
      !file.exists() -> ShelfContents.SignedOut
      file.length() > ShelfFile.LARGEST -> ShelfContents.Waiting
      else -> ShelfFile.read(file.readText())
    }
  } catch (e: IOException) {
    onProblem(e)
    ShelfContents.Waiting
  }

  private companion object {
    const val NAME = "shelf.json"
  }
}

/** The shelf as one account may read it: another account's is not there yet. */
fun ShelfContents.of(account: String): ShelfContents = if (this is ShelfContents.Ready && shelf.account != account) ShelfContents.Waiting else this

/**
 * Fills the shelf's sets from what this phone has synced, for the sources of the widgets that are placed: all photos, favorites, the
 * chosen albums, and today's memories, which only the server knows. In the app's process, when a sync completes, in background runs
 * and at sign-in; a widget's work writes it too when what it needs is not there.
 */
class ShelfWriter(
  private val sessions: SessionPort,
  private val shelf: WidgetShelf,
  private val photos: WidgetPhotos,
  private val server: WidgetServer,
  /** Every album, by id and name; null where they cannot be read now. */
  private val albums: suspend () -> List<Pair<RemoteId, String>>?,
  /** A memory's title, in the app's language. */
  private val memoryTitle: (yearsAgo: Int) -> String,
  private val today: () -> LocalDate = LocalDate::now,
  private val now: () -> Long = System::currentTimeMillis,
  private val zone: () -> ZoneId = ZoneId::systemDefault,
  private val problem: (Throwable) -> Unit = {},
) {
  private val preparing = Mutex()

  /** Writes it now for [wanted], as part of the session; nothing once the session is over. */
  suspend fun write(wanted: Set<WidgetSource>) {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return
    sessions.run(session, { prepare(session, wanted) }) { prepared ->
      try {
        shelf.write(prepared)
      } catch (e: IOException) {
        problem(e)
      }
    }
  }

  /** The day a shelf was written on, here. */
  fun dayOf(written: Shelf): LocalDate = Instant.ofEpochMilli(written.writtenAt).atZone(zone()).toLocalDate()

  /** What [session]'s shelf holds for [wanted]; all photos and favorites always, since they cost nothing but the database. */
  suspend fun prepare(session: Session, wanted: Set<WidgetSource>): Shelf = preparing.withLock {
    val account = session.account
    val day = today()
    val before = (shelf.contents.value.of(account.local) as? ShelfContents.Ready)?.shelf
    val sets = LinkedHashMap<String, ShelfSet>()
    for (source in listOf(WidgetSource.All, WidgetSource.Favorites) + wanted.filter { it.hasPhotoSet }) {
      if (source.identity in sets) continue
      val choice = when (source) {
        WidgetSource.All -> PhotoChoice.All
        WidgetSource.Favorites -> PhotoChoice.Favorites
        is WidgetSource.Album -> PhotoChoice.Album(source.id)
        WidgetSource.Memories -> {
          sets[source.identity] = memories(session, day, before)
          continue
        }
        // Spaces and people: Batch 1.
        else -> continue
      }
      sets[source.identity] = ShelfSet(allowed(photos.random(choice, PER_SET * 2), source, session).take(PER_SET).map { shelfPhoto(it, source) })
    }
    val listed = albums()?.take(LISTED)?.map { (id, name) -> ShelfCollection(WidgetSource.Album(id).identity, name, ShelfCollection.ALBUM, "albums") }
    Shelf(writtenAt = now(), account = account.local, sets = sets, collections = listed ?: before?.collections.orEmpty())
  }

  /** Today's, in the server's order, and in each its photos in turn. Without the server, what was there today stays. */
  private suspend fun memories(session: Session, day: LocalDate, before: Shelf?): ShelfSet {
    val today = try {
      server.memories(session, day)
    } catch (e: AppException) {
      currentCoroutineContext().ensureActive()
      if (e.error is AppError.Bug) problem(e)
      val kept = before?.get(WidgetSource.Memories)?.takeIf { dayOf(before) == day && !it.isIncomplete }
      // A memory's title is of its day: none of another.
      return kept ?: ShelfSet(emptyList(), isIncomplete = true)
    }
    val all = today.flatMap { memory -> memory.assets.map { memory to it } }
    val here = allowed(photos.among(all.mapTo(LinkedHashSet()) { it.second }), WidgetSource.Memories, session).associateBy { it.ref.remote }
    val shown = all.mapNotNull { (memory, asset) ->
      val photo = here[asset] ?: return@mapNotNull null
      val years = day.year - memory.year
      val title = memoryTitle(years)
      shelfPhoto(photo, WidgetSource.Memories, ShelfMemory(memory.id, title, years, memory.assets.size), caption = title)
    }
    return ShelfSet(shown.take(PER_SET))
  }

  private fun allowed(some: List<AssetDetails>, source: WidgetSource, session: Session) = some.filter { photo ->
    photo.ref.remote != null && ShelfRules.allows(
      ShelfCandidate(
        photo.ref.remote!!, photo.kind == AssetKind.Image, photo.visibility, photo.deletedAt != null, photo.owner == session.account.userId,
        photo.isFavorite,
      ),
      source,
    )
  }

  private fun shelfPhoto(photo: AssetDetails, source: WidgetSource, memory: ShelfMemory? = null, caption: String? = null): ShelfPhoto {
    val id = checkNotNull(photo.ref.remote)
    return ShelfPhoto(
      id = id,
      file = fileOf(id),
      link = linkOf(source, id, memory?.id),
      caption = caption,
      takenAt = Instant.ofEpochMilli(photo.localDateTime ?: photo.createdAt).atOffset(ZoneOffset.UTC).toLocalDate().toString(),
      memory = memory,
    )
  }

  companion object {
    /** Photos of one set: a widget shows one every 20 minutes, 12 of them, as on iOS. */
    const val PER_SET = 12

    /** Collections a widget can be set to. */
    const val LISTED = 500

    /** Where a tap on [photo] of [set] goes: a memory's to the memory, a collection's within the collection, so that one outside the main timeline opens. */
    fun linkOf(set: WidgetSource, photo: RemoteId, memory: RemoteId? = null): String = when {
      memory != null -> "memory?id=$memory"
      set.family != null -> "asset?id=$photo&in=${set.identity}"
      else -> "asset?id=$photo"
    }

    /** The photo's file as the shelf names it: Android draws each widget's picture itself, at its own size, so nothing is written. */
    fun fileOf(id: RemoteId) = "$id".replace("-", "") + ".jpg"
  }
}

/** What the widgets may show goes with the session, as their photos do. */
fun WidgetShelf.sessionEnd() = SessionEndHook { _, reason ->
  if (AccountData.WidgetCredentials in reason.clears || AccountData.Caches in reason.clears) clear()
}

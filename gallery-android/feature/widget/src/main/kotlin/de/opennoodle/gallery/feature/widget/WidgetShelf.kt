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
 * A Space the viewer is in, as the writer lists it, with what the Spaces list says of it (`specs/2026-12-15-native-widgets-design.md`,
 * "facts"): [newCount] since the viewer last looked and [lastContributor] who added the last of them, both null where the server does
 * not say; [recent] the photos it names, newest added first; [cover] the chosen one.
 */
data class ShelfSpace(
  val id: RemoteId,
  val name: String,
  val color: String? = null,
  val count: Int? = null,
  val newCount: Int? = null,
  val lastContributor: ShelfContributor? = null,
  /** Epoch milliseconds. */
  val lastActivityAt: Long? = null,
  val recent: List<RemoteId> = emptyList(),
  val cover: RemoteId? = null,
  val neverOpened: Boolean? = null,
) {
  companion object {
    /**
     * The Spaces list does not say when the viewer last looked. Before the first time every photo is new and nobody is named
     * (`shared-space.service.ts`, `getAll`); once the viewer has looked, new photos always come with who added them. Null: the server
     * says nothing of what is new.
     */
    fun neverOpened(newCount: Int?, assetCount: Int?, contributor: RemoteId?): Boolean? {
      if (newCount == null) return null
      return newCount > 0 && newCount == assetCount && contributor == null
    }
  }
}

/**
 * A person the People page shows: the viewer's own, or with [space] a Space's, [spaceName] its name. [photos]: how many the People page
 * counts, null where nobody has; [updatedAt]: of the picture of their face.
 */
data class ShelfPerson(
  val id: RemoteId,
  val name: String,
  val space: RemoteId? = null,
  val spaceName: String? = null,
  val birthDate: LocalDate? = null,
  val photos: Int? = null,
  val updatedAt: Long? = null,
  val isFavorite: Boolean = false,
  val isPet: Boolean = false,
)

/** What the writer puts beside a photo: where it was taken, and whose it is. */
data class ShelfPhotoFacts(val place: String? = null, val ownerName: String? = null)

/**
 * What the writer reads besides photos: the collections a widget can be set to, and what only the server knows. Each answer null:
 * it cannot be read now, and what the shelf had stays.
 */
interface ShelfLibrary {
  suspend fun spaces(): List<ShelfSpace>? = null

  /** Hidden ones are not among them. */
  suspend fun people(): List<ShelfPerson>? = null

  /** A Space's own people, as its People page lists them; hidden ones are not among them. */
  suspend fun spacePeople(space: RemoteId): List<ShelfPerson>? = null

  /** The photos of a Space's person, as the server names them: their faces are not synced. */
  suspend fun spacePersonPhotos(space: RemoteId, person: RemoteId): List<RemoteId>? = null

  suspend fun facts(asset: RemoteId): ShelfPhotoFacts? = null

  /** This phone's backup, as the Backup widget shows it. */
  suspend fun backup(): ShelfBackup? = null

  /** How many photos an album's page shows; null where it is not known. */
  suspend fun albumCount(album: RemoteId): Int? = null

  /** The Cleanup overview's figures, asked of the server now (`CleanupFetch`); null where it does not answer. */
  suspend fun cleanup(): ShelfCleanup? = null

  object None : ShelfLibrary
}

/**
 * Fills the shelf's sets from what this phone has synced, for the sources of the widgets that are placed: all photos, favorites, the
 * chosen albums, Spaces and people, the photos of a Space's person, which only the server knows, and today's memories, which it
 * fetches at the first write of a day. In the app's process, when a sync completes, in background runs and at sign-in; a widget's work
 * writes it too when what it needs is not there.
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
  private val library: ShelfLibrary = ShelfLibrary.None,
  /** The albums and Spaces mosaics are set to: each write gives them their newest photos, whoever writes. */
  private val mosaics: suspend () -> Set<WidgetSource> = { emptySet() },
  /** The people and Space people person widgets are set to: each write gives them their facts, whoever writes. */
  private val people: suspend () -> Set<WidgetSource> = { emptySet() },
  /** Whose birthdays the Birthdays widgets show: each write gives them their lists, whoever writes. */
  private val birthdays: suspend () -> Set<WidgetSource> = { emptySet() },
  /** Whether a Cleanup widget is placed: only then are its figures fetched and kept. */
  private val cleanup: suspend () -> Boolean = { false },
) {
  private val preparing = Mutex()

  /**
   * Writes it now for [wanted], as part of the session; nothing once the session is over. [cleanup]: the Cleanup overview's figures are
   * asked of the server too, where a Cleanup widget is placed (a background run, or the widget's first drawing).
   */
  suspend fun write(wanted: Set<WidgetSource>, cleanup: Boolean = false) {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return
    sessions.run(session, { prepare(session, wanted, cleanup) }) { prepared ->
      try {
        shelf.write(prepared)
      } catch (e: IOException) {
        problem(e)
      }
    }
  }

  /**
   * The backup section alone, as backup moves: the rest stays as it was, and so does when it was written, which says of the rest
   * how old it is. Before the first shelf of the account, a shelf of nothing else.
   */
  suspend fun writeBackup(backup: ShelfBackup) {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return
    sessions.run(session, {
      preparing.withLock {
        val before = (shelf.contents.value.of(session.account.local) as? ShelfContents.Ready)?.shelf
        (before ?: Shelf(writtenAt = 0, account = session.account.local)).copy(backup = backup)
      }
    }) { prepared ->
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
  suspend fun prepare(session: Session, wanted: Set<WidgetSource>, fetchCleanup: Boolean = false): Shelf = preparing.withLock {
    val account = session.account
    val day = today()
    val before = (shelf.contents.value.of(account.local) as? ShelfContents.Ready)?.shelf
    val spaces = library.spaces()
    val persons = people().filterTo(LinkedHashSet()) { it is WidgetSource.Person || it is WidgetSource.SpacePerson }
    // In one order, so that the same Spaces are asked for each time.
    val birthdaySources = birthdays().filterIsInstance<WidgetSource.Birthdays>().sortedBy { it.identity }
    val everyone = birthdaySources.any { it.of !is WidgetSource.Birthdays.Whose.Space }
    // The server's list of people is asked for only while a widget shows one of them, or everyone's birthdays.
    val people = if (everyone || persons.isNotEmpty() || wanted.any { it is WidgetSource.Person || it is WidgetSource.SpacePerson }) library.people() else null
    // A Space the viewer left, and its people, are gone at once (spec, "What may be shown").
    val inSpaces = spaces?.mapTo(HashSet()) { it.id }
    fun isIn(space: RemoteId) = inSpaces == null || space in inSpaces
    val sets = LinkedHashMap<String, ShelfSet>()
    var asked = 0
    val named = HashMap<WidgetSource.SpacePerson, List<RemoteId>?>()

    /** A Space person's photos as the server names them, asked once a write and of as many as pictures are written on iOS; null: not now. */
    suspend fun named(source: WidgetSource.SpacePerson): List<RemoteId>? = named.getOrPut(source) {
      if (asked++ < SERVER_SETS) library.spacePersonPhotos(source.space, source.person) else null
    }
    for (source in listOf(WidgetSource.All, WidgetSource.Favorites) + wanted.filter { it.hasPhotoSet }) {
      if (source.identity in sets) continue
      when (source) {
        WidgetSource.Memories -> {
          sets[source.identity] = memories(session, day, before)
          continue
        }
        is WidgetSource.Space -> if (!isIn(source.id)) continue
        is WidgetSource.SpacePerson -> {
          if (!isIn(source.space)) continue
          // The server is asked for as many as pictures are written on iOS; the others keep what they had.
          val kept = before?.get(source)
          val ids = named(source)
          if (ids == null) {
            sets[source.identity] = kept ?: ShelfSet(emptyList(), isIncomplete = true)
            continue
          }
          val some = allowed(photos.among(ids.shuffled().take(PER_SET * 2)), source, session).take(PER_SET)
          sets[source.identity] = ShelfSet(some.map { shelfPhoto(it, source, session) })
          continue
        }
        else -> Unit
      }
      val choice = source.choice ?: continue
      sets[source.identity] = ShelfSet(allowed(photos.random(choice, PER_SET * 2), source, session).take(PER_SET).map { shelfPhoto(it, source, session) })
    }
    val listedAlbums = albums()?.map { (id, name) -> ShelfCollection(WidgetSource.Album(id).identity, name, ShelfCollection.ALBUM, ALBUMS) }
      ?: before?.collections?.filter { it.family == ShelfCollection.ALBUM }.orEmpty()
    val listedSpaces = spaces?.map { ShelfCollection(WidgetSource.Space(it.id).identity, it.name, ShelfCollection.SPACE, SPACES) }
      ?: before?.collections?.filter { it.family == ShelfCollection.SPACE }.orEmpty()
    val listedPeople = people?.filter { it.name.isNotBlank() && (it.space == null || isIn(it.space)) }?.map { person ->
      val source = if (person.space == null) WidgetSource.Person(person.id) else WidgetSource.SpacePerson(person.space, person.id)
      ShelfCollection(source.identity, person.name, ShelfCollection.PERSON, PEOPLE)
    } ?: before?.collections?.filter { it.family == ShelfCollection.PERSON && (it.source as? WidgetSource.SpacePerson)?.space?.let(::isIn) != false }.orEmpty()
    val spaceFacts = spaces?.let { spaceFacts(it, session) } ?: before?.facts?.filterKeys { WidgetSource.of(it) is WidgetSource.Space }.orEmpty()
    val facts = spaceFacts + mosaicFacts(mosaics(), session, listedAlbums, spaceFacts, ::isIn) + personFacts(persons, session, people, before, ::isIn, ::named)
    Shelf(
      writtenAt = now(), account = account.local, sets = sets, collections = (listedAlbums + listedSpaces + listedPeople).take(LISTED), facts = facts,
      backup = library.backup() ?: before?.backup,
      birthdays = birthdayLists(birthdaySources, people, before, spaces?.associate { it.id to it.name }.orEmpty(), day, ::isIn),
      cleanup = cleanupSection(fetchCleanup, before, session),
    )
  }

  /**
   * The Cleanup overview's figures (spec, "9. Cleanup"), only while a Cleanup widget is placed: asked of the server when [fetch] says so,
   * else, or where it does not answer, what was fetched before, which says when that was. A queue's picture is kept for the three the
   * widget shows alone, and only where its photo may be one of all photos (the viewer's own still image in the timeline), checked again
   * at each write, as every shelf photo is: a cover locked, trashed or gone since leaves the widget.
   */
  private suspend fun cleanupSection(fetch: Boolean, before: Shelf?, session: Session): ShelfCleanup? {
    if (!cleanup()) return null
    val section = (if (fetch) library.cleanup() else null) ?: before?.cleanup ?: return null
    val shown = CleanupPlanner.shown(section.queues).take(CleanupPlanner.ROWS).mapTo(HashSet()) { it.id }
    val showable = allowed(photos.among(section.queues.filter { it.id in shown }.mapNotNull { it.photo }), WidgetSource.All, session)
      .mapNotNullTo(HashSet()) { it.ref.remote }
    return section.copy(
      queues = section.queues.map { queue ->
        val photo = queue.photo?.takeIf { queue.id in shown && it in showable }
        queue.copy(picture = photo?.let(::fileOf), photo = photo)
      },
    )
  }

  /**
   * The lists the placed Birthdays widgets read (spec, "birthdays"): everyone's the People page shows, favorites marked, when a widget
   * shows everyone's or the favorites'; each Space's own, asked of the server for as many Spaces as photo lists are, when a widget shows
   * that Space's. Only those with a birthday, those coming first, [BIRTHDAYS] at most. Without the server what was known stays; a Space
   * the viewer left has none, and the widget says it is not found.
   */
  private suspend fun birthdayLists(
    sources: List<WidgetSource.Birthdays>, people: List<ShelfPerson>?, before: Shelf?, spaceNames: Map<RemoteId, String>, day: LocalDate,
    isIn: (RemoteId) -> Boolean,
  ): Map<String, List<ShelfBirthday>> {
    val lists = LinkedHashMap<String, List<ShelfBirthday>>()
    if (sources.any { it.of !is WidgetSource.Birthdays.Whose.Space }) {
      val list = people?.filter { it.space == null || isIn(it.space) }?.let { birthdaysOf(it, day) }
        ?: before?.birthdays?.get(BirthdaysPlanner.EVERYONE)?.filter { (it.source as? WidgetSource.SpacePerson)?.space?.let(isIn) != false }
      list?.let { lists[BirthdaysPlanner.EVERYONE] = it }
    }
    var asked = 0
    for (source in sources) {
      val space = (source.of as? WidgetSource.Birthdays.Whose.Space)?.id ?: continue
      if (source.identity in lists || !isIn(space)) continue
      val read = if (asked++ < SERVER_SETS) library.spacePeople(space) else null
      val list = read?.let { listed -> birthdaysOf(listed.map { it.copy(space = space, spaceName = it.spaceName ?: spaceNames[space]) }, day) }
        ?: before?.birthdays?.get(source.identity)
      list?.let { lists[source.identity] = it }
    }
    return lists
  }

  /** Those of [people] with a name and a birthday, the next first, [BIRTHDAYS] at most. */
  private fun birthdaysOf(people: List<ShelfPerson>, day: LocalDate): List<ShelfBirthday> = people.mapNotNull { person ->
    val born = person.birthDate?.toString() ?: return@mapNotNull null
    val coming = NextBirthday.of(born, day) ?: return@mapNotNull null
    if (person.name.isBlank()) return@mapNotNull null
    val source = if (person.space == null) WidgetSource.Person(person.id) else WidgetSource.SpacePerson(person.space, person.id)
    coming.inDays to ShelfBirthday(source.identity, person.name, born, faceOf(person.id, person.updatedAt), person.spaceName, person.isPet, person.isFavorite)
  }.sortedWith(compareBy<Pair<Int, ShelfBirthday>> { it.first }.thenBy { it.second.identity }).take(BIRTHDAYS).map { it.second }

  /**
   * What a pulse shows of each Space (spec, "facts"): what is new and who added it, its newest photos by date taken, up to four, and
   * its cover, those of them that may be shown and are here. One look into the database for all of them.
   */
  private suspend fun spaceFacts(spaces: List<ShelfSpace>, session: Session): Map<String, ShelfFacts> {
    val here = photos.among(spaces.flatMapTo(LinkedHashSet()) { it.recent + listOfNotNull(it.cover) }).associateBy { it.ref.remote }
    return spaces.associate { space ->
      val source = WidgetSource.Space(space.id)
      fun cell(id: RemoteId) = here[id]?.let { allowed(listOf(it), source, session).firstOrNull() }?.let { cellPhoto(it, source) }
      val recent = space.recent.mapNotNull { id -> here[id]?.let { allowed(listOf(it), source, session).firstOrNull() } }
        .sortedByDescending { it.localDateTime ?: it.createdAt }.take(RECENT).map { cellPhoto(it, source) }
      source.identity to ShelfFacts(
        name = space.name, color = space.color, count = space.count, cover = space.cover?.let(::cell), newCount = space.newCount,
        lastContributor = space.lastContributor, lastActivityAt = space.lastActivityAt, recent = recent.ifEmpty { null }, neverOpened = space.neverOpened,
      )
    }
  }

  /**
   * What a mosaic shows of each album and Space it is set to (spec, "5. Album or Space mosaic"): their newest photos by upload time,
   * those that may be shown and are here, beside what is known of a Space; of an album its name and count. None for an album that is not
   * listed or a Space the viewer is not in: the widget says it is not found.
   */
  private suspend fun mosaicFacts(
    sources: Set<WidgetSource>, session: Session, albums: List<ShelfCollection>, spaces: Map<String, ShelfFacts>, isIn: (RemoteId) -> Boolean,
  ): Map<String, ShelfFacts> = sources.mapNotNull { source ->
    val base = when (source) {
      is WidgetSource.Album -> albums.firstOrNull { it.identity == source.identity }?.let { ShelfFacts(name = it.name, count = library.albumCount(source.id)) }
      is WidgetSource.Space -> if (isIn(source.id)) spaces[source.identity] ?: ShelfFacts() else null
      else -> null
    } ?: return@mapNotNull null
    val choice = source.choice ?: return@mapNotNull null
    val newest = allowed(photos.newest(choice, NEWEST * 2), source, session).take(NEWEST).map { cellPhoto(it, source) }
    source.identity to base.copy(newest = newest)
  }.toMap()

  /**
   * What a person widget shows of each person it is set to (spec, "6. Person"): their name, count, birthday and face as the People page
   * has them, their newest photos by date taken, those that may be shown and are here, and how many of them came in the last 7 days. A
   * person the People page no longer shows (hidden, or of a Space the viewer left) has none: the widget says they are not found.
   * Without the People list, or the server's list of a Space person's photos, what was known stays.
   */
  private suspend fun personFacts(
    sources: Set<WidgetSource>, session: Session, people: List<ShelfPerson>?, before: Shelf?, isIn: (RemoteId) -> Boolean,
    named: suspend (WidgetSource.SpacePerson) -> List<RemoteId>?,
  ): Map<String, ShelfFacts> = sources.mapNotNull { source ->
    val (id, space) = when (source) {
      is WidgetSource.Person -> source.id to null
      is WidgetSource.SpacePerson -> source.person to source.space
      else -> return@mapNotNull null
    }
    if (space != null && !isIn(space)) return@mapNotNull null
    val kept = before?.facts?.get(source.identity)
    val person = people?.let { listed -> listed.firstOrNull { it.id == id && it.space == space } ?: return@mapNotNull null }
    // Those of their most recently taken that one look reads, as a mosaic's; the server's whole list for a Space person.
    val read = when (source) {
      is WidgetSource.SpacePerson -> named(source)?.let { ids -> photos.among(ids) }
      else -> photos.newest(PhotoChoice.Person(id), WidgetPhotos.NEWEST_AMONG)
    }?.let { allowed(it, source, session) }
    val weekAgo = now() - WEEK
    val base = if (person == null) kept ?: ShelfFacts() else ShelfFacts(person.name, count = person.photos, birthDate = person.birthDate?.toString(), face = faceOf(id, person.updatedAt))
    source.identity to base.copy(
      recent = read?.sortedWith(byTaken)?.take(PERSON_PHOTOS)?.map { cellPhoto(it, source) } ?: kept?.recent,
      addedThisWeek = read?.count { (it.uploadedAt ?: Long.MIN_VALUE) >= weekAgo } ?: kept?.addedThisWeek,
    )
  }.toMap()

  /** A photo as a cell of a list draws it: where a tap goes and when it was taken, without asking anything of the server. */
  private fun cellPhoto(photo: AssetDetails, source: WidgetSource): ShelfPhoto {
    val id = checkNotNull(photo.ref.remote)
    return ShelfPhoto(id, fileOf(id), linkOf(source, id), takenAt = takenAt(photo))
  }

  private fun takenAt(photo: AssetDetails) = Instant.ofEpochMilli(photo.localDateTime ?: photo.createdAt).atOffset(ZoneOffset.UTC).toLocalDate().toString()

  /**
   * Today's, in the server's order, and in each its photos in turn: asked of the server at the first write of a day, and kept for the
   * rest of it. Without the server, what was there today stays.
   */
  private suspend fun memories(session: Session, day: LocalDate, before: Shelf?): ShelfSet {
    val kept = before?.get(WidgetSource.Memories)?.takeIf { dayOf(before) == day && !it.isIncomplete }
    if (kept != null) return kept
    val today = try {
      server.memories(session, day)
    } catch (e: AppException) {
      currentCoroutineContext().ensureActive()
      if (e.error is AppError.Bug) problem(e)
      // A memory's title is of its day: none of another.
      return ShelfSet(emptyList(), isIncomplete = true)
    }
    val all = today.flatMap { memory -> memory.assets.map { memory to it } }
    val here = allowed(photos.among(all.mapTo(LinkedHashSet()) { it.second }), WidgetSource.Memories, session).associateBy { it.ref.remote }
    val shown = all.mapNotNull { (memory, asset) ->
      val photo = here[asset] ?: return@mapNotNull null
      val years = day.year - memory.year
      val title = memoryTitle(years)
      shelfPhoto(photo, WidgetSource.Memories, session, ShelfMemory(memory.id, title, years, memory.assets.size, title), caption = title)
    }
    // Each memory keeps its first photo, so that every one of the day can be listed.
    val firsts = shown.distinctBy { it.memory?.id }
    return ShelfSet((firsts + (shown - firsts.toSet())).take(PER_SET).sortedBy { shown.indexOf(it) })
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

  private suspend fun shelfPhoto(photo: AssetDetails, source: WidgetSource, session: Session, memory: ShelfMemory? = null, caption: String? = null): ShelfPhoto {
    val id = checkNotNull(photo.ref.remote)
    val facts = library.facts(id)
    return ShelfPhoto(
      id = id,
      file = fileOf(id),
      link = linkOf(source, id, memory?.id),
      caption = caption,
      takenAt = takenAt(photo),
      place = facts?.place?.takeIf { it.isNotBlank() },
      ownerName = facts?.ownerName?.takeIf { it.isNotBlank() && photo.owner != session.account.userId },
      memory = memory,
    )
  }

  companion object {
    /** Photos of one set: a widget shows one every 20 minutes, 12 of them, as on iOS. */
    const val PER_SET = 12

    /** Collections a widget can be set to. */
    const val LISTED = 500

    /** A Space's newest photos a pulse shows, as the server names them. */
    const val RECENT = 4

    /** A mosaic's photos, three by three. */
    const val NEWEST = 9

    /** A person widget's recent photos: two beside the face, and some to spare for those the server refuses. */
    const val PERSON_PHOTOS = 4

    /** People of one birthdays list: a widget shows a month of them, and favorites are among these. */
    const val BIRTHDAYS = 100

    /** "New this week": uploaded in the last 7 days. */
    const val WEEK = 7 * 24 * 60 * 60 * 1000L

    private val byTaken = compareByDescending<AssetDetails> { it.localDateTime ?: it.createdAt }.thenBy { "${it.ref.remote}" }

    /** A person's face as the shelf names it; Android draws it from the person, so nothing is written. [updatedAt] is in it. */
    fun faceOf(person: RemoteId, updatedAt: Long?) = "face" + "$person".replace("-", "") + updatedAt?.let { "v$it" }.orEmpty() + ".jpg"

    /** Sets the server is asked for in one write: iOS writes the pictures of as many (`ShelfBounds.albums`). */
    const val SERVER_SETS = 4

    /** Sections of the collections, as the configure screens show them. */
    const val ALBUMS = "albums"
    const val SPACES = "spaces"
    const val PEOPLE = "people"

    /** Where a tap on [photo] of [set] goes: a memory's to the memory, a collection's within the collection, so that one outside the main timeline opens. */
    fun linkOf(set: WidgetSource, photo: RemoteId, memory: RemoteId? = null): String = when {
      memory != null -> "memory?id=$memory"
      set.family != null -> "asset?id=$photo&in=${set.identity}"
      else -> "asset?id=$photo"
    }

    /** The photo's file as the shelf names it: Android draws each widget's picture itself, at its own size, so nothing is written. */
    fun fileOf(id: RemoteId) = "$id".replace("-", "") + ".jpg"

    /** The photo a file of [fileOf] names; null for any other name. */
    fun idOfFile(file: String): RemoteId? {
      val hex = file.removeSuffix(".jpg").takeIf { it.length == 32 && file.endsWith(".jpg") } ?: return null
      return RemoteId.parse("${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}")
    }
  }
}

/** What the widgets may show goes with the session, as their photos do. */
fun WidgetShelf.sessionEnd() = SessionEndHook { _, reason ->
  if (AccountData.WidgetCredentials in reason.clears || AccountData.Caches in reason.clears) clear()
}

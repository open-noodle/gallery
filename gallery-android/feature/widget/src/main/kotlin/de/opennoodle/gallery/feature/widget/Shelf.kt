package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The widgets' shelf: what they may show, written by the app and read by the widgets, with the same content and field names as the
// iOS shelf (`gallery-ios/Sources/HomeWidgets/Shelf.swift`, format 2; `specs/2026-12-15-native-widgets-design.md`, "Shelf format 2").
// After format 2 only optional fields, sections and set keys are added, and an item a reader cannot read is skipped on its own,
// never the whole file. Formats are the shared fixtures' (`fixtures/widgets/shelf.json`).

/** A memory a photo is of. */
/** [yearsAgoText] and [countText] as the app that wrote it says them ("3 years ago", "24 photos"). */
data class ShelfMemory(
  val id: RemoteId,
  val title: String,
  val yearsAgo: Int? = null,
  val count: Int? = null,
  val yearsAgoText: String? = null,
  val countText: String? = null,
)

/**
 * One photo of a set. [file] is a plain name; on iOS the picture's in the shared folder. Android makes each widget's picture itself, at
 * that widget's size, so its writer names the photo's file without writing it. [link] is a deep link without its scheme
 * (`asset?id=…`, `memory?id=…`).
 */
data class ShelfPhoto(
  val id: RemoteId,
  val file: String,
  val link: String,
  /** A memory's title; null elsewhere. */
  val caption: String? = null,
  /** Its local date taken, `yyyy-MM-dd`. */
  val takenAt: String? = null,
  /** City, or city and country. */
  val place: String? = null,
  /** Whose it is, when not the viewer's. */
  val ownerName: String? = null,
  val memory: ShelfMemory? = null,
)

/** [isIncomplete]: some could not be fetched (the server did not answer); with none at all, the widget says so. */
data class ShelfSet(val photos: List<ShelfPhoto>, val isIncomplete: Boolean = false)

/** A source a widget may be set to: an album, a Space, a person. [family] of a later version is skipped by the reader. */
data class ShelfCollection(val identity: String, val name: String, val family: String, val section: String? = null) {
  val source: WidgetSource get() = WidgetSource.of(identity)

  companion object {
    const val ALBUM = "album"
    const val SPACE = "space"
    const val PERSON = "person"
    val families = setOf(ALBUM, SPACE, PERSON)
  }
}

/** Who last added to a Space, as the Spaces list says. */
data class ShelfContributor(val id: RemoteId, val name: String, val color: String? = null)

/** What is known of a collection besides its photos. Every field is optional: the widget shows less. */
data class ShelfFacts(
  val name: String? = null,
  val color: String? = null,
  val count: Int? = null,
  val cover: ShelfPhoto? = null,
  val newCount: Int? = null,
  val lastContributor: ShelfContributor? = null,
  /** Epoch milliseconds. */
  val lastActivityAt: Long? = null,
  val recent: List<ShelfPhoto>? = null,
  val neverOpened: Boolean? = null,
  /** `yyyy-MM-dd`. */
  val birthDate: String? = null,
  val addedThisWeek: Int? = null,
  /** An album's or a Space's newest photos by upload time, up to nine, for a mosaic set to it. */
  val newest: List<ShelfPhoto>? = null,
  /** A person's face, a plain file name as [ShelfPhoto.file] is; Android draws it from the person, at its own size. */
  val face: String? = null,
)

/**
 * Someone whose birthday a Birthdays widget may show, as the People page lists them: [identity] `person:` or `space-person:`, [birthDate]
 * `yyyy-MM-dd`, or `--MM-dd` without a year, [face] a plain file name as [ShelfFacts.face] is, [spaceName] the Space they are of.
 */
data class ShelfBirthday(
  val identity: String,
  val name: String,
  val birthDate: String,
  val face: String? = null,
  val spaceName: String? = null,
  val isPet: Boolean = false,
  val isFavorite: Boolean = false,
) {
  val source: WidgetSource get() = WidgetSource.of(identity)
}

/** This phone's backup. [state]: `running`, `idle`, `paused`, `failed`, `off`, or another of a later version, read as `unknown`. */
data class ShelfBackup(
  val total: Int,
  val done: Int,
  val waiting: Int,
  val state: String,
  val reason: String? = null,
  val lastUploadAt: Long? = null,
) {
  /** As a widget draws it. */
  val stateName: String get() = if (state in states) state else "unknown"

  companion object {
    val states = setOf("running", "idle", "paused", "failed", "off")
  }
}

/**
 * One quick win of the Cleanup overview as last fetched: [id] the server's queue name (`space_hogs`, `bursts`, `screenshots`,
 * `duplicates`, `blurry`), [count] and [bytes] its figures, [analysing] while the server still analyses it, [picture] its first photo's
 * file, a plain name as [ShelfPhoto.file] is, written for those a widget shows and only where that photo may be one of all photos, and
 * [photo] that photo, which each write checks again as it does every shelf photo, taking the picture off when it goes.
 */
data class ShelfCleanupQueue(
  val id: String,
  val count: Int,
  val bytes: Long = 0,
  val analysing: Boolean = false,
  val picture: String? = null,
  val photo: RemoteId? = null,
)

/**
 * What the Cleanup overview counted when the app last fetched it (`specs/2026-12-15-native-widgets-design.md`, "cleanup"): [bytes] its
 * "could still free", [fetchedAt] epoch milliseconds, which says how old the numbers are, [supported] false on a server without cleanup.
 */
data class ShelfCleanup(val fetchedAt: Long, val bytes: Long = 0, val queues: List<ShelfCleanupQueue> = emptyList(), val supported: Boolean = true) {
  companion object {
    /** The queues this version knows, in the overview's order (`CleanupQueue.quickWins`). */
    val known = listOf("space_hogs", "bursts", "screenshots", "duplicates", "blurry")
  }
}

/** All that is written, at once. [sets] by their source's identity. */
data class Shelf(
  /** Epoch milliseconds. */
  val writtenAt: Long,
  /** The signed-in account's key ([de.opennoodle.gallery.core.model.AccountKey.local]): nobody else's widget is given it. */
  val account: String? = null,
  val sets: Map<String, ShelfSet> = emptyMap(),
  val collections: List<ShelfCollection> = emptyList(),
  val facts: Map<String, ShelfFacts> = emptyMap(),
  val backup: ShelfBackup? = null,
  /** Who a Birthdays widget may show, by the list's identity: `birthdays` (everyone, favorites marked) or `birthdays:space:<id>`. */
  val birthdays: Map<String, List<ShelfBirthday>> = emptyMap(),
  /** The Cleanup overview's figures, while a Cleanup widget is placed. */
  val cleanup: ShelfCleanup? = null,
) {
  operator fun get(source: WidgetSource): ShelfSet? = if (source.hasPhotoSet) sets[source.identity] else null

  fun collection(source: WidgetSource): ShelfCollection? = collections.firstOrNull { it.identity == source.identity }

  /** Without [photos], wherever they are. */
  fun without(photos: Set<RemoteId>): Shelf = copy(
    sets = sets.mapValues { (_, set) -> set.copy(photos = set.photos.filter { it.id !in photos }) },
    facts = facts.mapValues { (_, facts) ->
      facts.copy(
        cover = facts.cover?.takeIf { it.id !in photos }, recent = facts.recent?.filter { it.id !in photos }, newest = facts.newest?.filter { it.id !in photos },
      )
    },
    // A Cleanup queue keeps its figures; its picture goes, and its symbol takes the place.
    cleanup = cleanup?.copy(queues = cleanup.queues.map { if (it.photo in photos) it.copy(picture = null, photo = null) else it }),
  )

  companion object {
    const val FORMAT = 2
  }
}

/** What a widget finds. */
sealed interface ShelfContents {
  /** No shelf: nobody is signed in, or the app has written nothing yet. */
  data object SignedOut : ShelfContents

  /** A shelf this version cannot read (a newer format, or a file half written): the app writes it again. */
  data object Waiting : ShelfContents

  data class Ready(val shelf: Shelf) : ShelfContents
}

/** The shelf file: read format first, then the shelf as that format; written always as the current one. */
object ShelfFile {
  /** Larger is not read. */
  const val LARGEST = 4_000_000

  /**
   * [text] null: there is no file. Anything there that is not a shelf this version reads (a newer format, no format, not JSON) is
   * waiting, never signed out: the app writes it again.
   */
  fun read(text: String?): ShelfContents {
    if (text == null) return ShelfContents.SignedOut
    if (text.length > LARGEST) return ShelfContents.Waiting
    val root = try {
      Json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
      null
    } ?: return ShelfContents.Waiting
    val format = int(root["format"])
    if (format == null || format !in 1..Shelf.FORMAT) return ShelfContents.Waiting
    val sets = (root["sets"] as? JsonObject ?: return ShelfContents.Waiting).mapNotNull { (name, set) -> set(set)?.let { name to it } }.toMap()
    val shelf = when (format) {
      1 -> Shelf(
        writtenAt = long(root["writtenAt"]) ?: 0,
        sets = sets,
        collections = (root["albums"] as? JsonArray ?: return ShelfContents.Waiting).map { album ->
          val fields = album as? JsonObject ?: return ShelfContents.Waiting
          val id = id(fields["id"]) ?: return ShelfContents.Waiting
          ShelfCollection(WidgetSource.Album(id).identity, string(fields["name"]) ?: return ShelfContents.Waiting, ShelfCollection.ALBUM)
        },
      )
      else -> Shelf(
        writtenAt = long(root["writtenAt"]) ?: 0,
        account = string(root["account"]),
        sets = sets,
        collections = (root["collections"] as? JsonArray).orEmpty().mapNotNull(::collection),
        facts = (root["facts"] as? JsonObject).orEmpty().mapNotNull { (identity, facts) -> facts(facts)?.let { identity to it } }.toMap(),
        backup = backup(root["backup"]),
        birthdays = (root["birthdays"] as? JsonObject).orEmpty().mapNotNull { (identity, list) ->
          (list as? JsonArray)?.let { people -> identity to people.mapNotNull(::birthday) }
        }.toMap(),
        cleanup = cleanup(root["cleanup"]),
      )
    }
    return ShelfContents.Ready(
      shelf.copy(
        sets = shelf.sets.mapValues { (_, set) -> set.copy(photos = set.photos.filter { isPlain(it.file) }) },
        facts = shelf.facts.mapValues { (_, facts) ->
          facts.copy(
            cover = facts.cover?.takeIf { isPlain(it.file) }, recent = facts.recent?.filter { isPlain(it.file) }, newest = facts.newest?.filter { isPlain(it.file) },
            face = facts.face?.takeIf(::isPlain),
          )
        },
        birthdays = shelf.birthdays.mapValues { (_, people) -> people.map { it.copy(face = it.face?.takeIf(::isPlain)) } },
        cleanup = shelf.cleanup?.let { it.copy(queues = it.queues.map { queue -> queue.copy(picture = queue.picture?.takeIf(::isPlain)) }) },
        // A family of a later version is not one a widget can be set to here.
        collections = shelf.collections.filter { it.family in ShelfCollection.families },
      ),
    )
  }

  fun write(shelf: Shelf): String = buildJsonObject {
    put("format", Shelf.FORMAT)
    put("writtenAt", shelf.writtenAt)
    shelf.account?.let { put("account", it) }
    put("sets", JsonObject(shelf.sets.mapValues { (_, set) -> set(set) }))
    put("collections", buildJsonArray { shelf.collections.forEach { add(collection(it)) } })
    if (shelf.facts.isNotEmpty()) put("facts", JsonObject(shelf.facts.mapValues { facts(it.value) }))
    shelf.backup?.let { put("backup", backup(it)) }
    if (shelf.birthdays.isNotEmpty()) put("birthdays", JsonObject(shelf.birthdays.mapValues { (_, people) -> buildJsonArray { people.forEach { add(birthday(it)) } } }))
    shelf.cleanup?.let { put("cleanup", cleanup(it)) }
  }.toString()

  /** A name of a file in the shelf's folder, and nothing else. */
  fun isPlain(name: String) = name.isNotEmpty() && name.length <= 80 && !name.startsWith(".") && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' }

  // Reading: an item that does not decode is null, and dropped alone where it is one of many.

  private fun string(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

  private fun long(e: JsonElement?): Long? {
    val number = (e as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull } ?: return null
    return number.content.toLongOrNull() ?: number.content.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 && Math.abs(it) < 9.0e15 }?.toLong()
  }

  private fun int(e: JsonElement?): Int? = long(e)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

  private fun bool(e: JsonElement?): Boolean? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

  private fun id(e: JsonElement?): RemoteId? = string(e)?.let(RemoteId::parse)

  private fun absent(e: JsonElement?) = e == null || e is JsonNull

  /** Absent or null: [absent]. Of another type: no value at all, which fails what holds it. */
  private class Wrong : Exception()

  private inline fun <T> optional(e: JsonElement?, read: (JsonElement) -> T?): T? = if (absent(e)) null else read(e!!) ?: throw Wrong()

  private inline fun <T> tolerant(read: () -> T?): T? = try {
    read()
  } catch (_: Wrong) {
    null
  }

  /** A deep link without its scheme, or format 1's `{"photo":{"_0":id}}` and `{"memory":{"_0":id}}`. */
  private fun link(e: JsonElement?): String? {
    string(e)?.let { return it.takeIf { path -> path.isNotEmpty() && "://" !in path } }
    val cases = e as? JsonObject ?: return null
    (cases["photo"] as? JsonObject)?.let { return id(it["_0"])?.let { id -> "asset?id=$id" } }
    (cases["memory"] as? JsonObject)?.let { return id(it["_0"])?.let { id -> "memory?id=$id" } }
    return null
  }

  private fun memory(e: JsonElement): ShelfMemory? = tolerant {
    val fields = e as? JsonObject ?: return@tolerant null
    ShelfMemory(
      id(fields["id"]) ?: return@tolerant null, string(fields["title"]) ?: return@tolerant null,
      optional(fields["yearsAgo"], ::int), optional(fields["count"], ::int), optional(fields["yearsAgoText"], ::string),
      optional(fields["countText"], ::string),
    )
  }

  /** What only adds to the picture is dropped alone when it cannot be read. */
  private fun photo(e: JsonElement?): ShelfPhoto? {
    val fields = e as? JsonObject ?: return null
    return ShelfPhoto(
      id = id(fields["id"]) ?: return null,
      file = string(fields["file"]) ?: return null,
      link = link(fields["link"]) ?: return null,
      caption = string(fields["caption"]),
      takenAt = string(fields["takenAt"]),
      place = string(fields["place"]),
      ownerName = string(fields["ownerName"]),
      memory = fields["memory"]?.let(::memory),
    )
  }

  private fun set(e: JsonElement): ShelfSet? {
    val fields = e as? JsonObject ?: return null
    val photos = fields["photos"] as? JsonArray ?: return null
    return ShelfSet(photos.mapNotNull(::photo), bool(fields["isIncomplete"]) ?: false)
  }

  private fun collection(e: JsonElement): ShelfCollection? = tolerant {
    val fields = e as? JsonObject ?: return@tolerant null
    ShelfCollection(
      string(fields["identity"]) ?: return@tolerant null, string(fields["name"]) ?: return@tolerant null,
      string(fields["family"]) ?: return@tolerant null, optional(fields["section"], ::string),
    )
  }

  private fun contributor(e: JsonElement): ShelfContributor? = tolerant {
    val fields = e as? JsonObject ?: return@tolerant null
    ShelfContributor(id(fields["id"]) ?: return@tolerant null, string(fields["name"]) ?: return@tolerant null, optional(fields["color"], ::string))
  }

  private fun facts(e: JsonElement): ShelfFacts? {
    val fields = e as? JsonObject ?: return null
    return ShelfFacts(
      name = string(fields["name"]),
      color = string(fields["color"]),
      count = int(fields["count"]),
      cover = photo(fields["cover"]),
      newCount = int(fields["newCount"]),
      lastContributor = fields["lastContributor"]?.let(::contributor),
      lastActivityAt = long(fields["lastActivityAt"]),
      recent = (fields["recent"] as? JsonArray)?.mapNotNull(::photo),
      neverOpened = bool(fields["neverOpened"]),
      birthDate = string(fields["birthDate"]),
      addedThisWeek = int(fields["addedThisWeek"]),
      newest = (fields["newest"] as? JsonArray)?.mapNotNull(::photo),
      face = string(fields["face"]),
    )
  }

  private fun birthday(e: JsonElement): ShelfBirthday? = tolerant {
    val fields = e as? JsonObject ?: return@tolerant null
    ShelfBirthday(
      string(fields["identity"]) ?: return@tolerant null, string(fields["name"]) ?: return@tolerant null, string(fields["birthDate"]) ?: return@tolerant null,
      optional(fields["face"], ::string), optional(fields["spaceName"], ::string), optional(fields["isPet"], ::bool) ?: false,
      optional(fields["isFavorite"], ::bool) ?: false,
    )
  }

  private fun backup(e: JsonElement?): ShelfBackup? = tolerant {
    val fields = e as? JsonObject ?: return@tolerant null
    ShelfBackup(
      int(fields["total"]) ?: return@tolerant null, int(fields["done"]) ?: return@tolerant null, int(fields["waiting"]) ?: return@tolerant null,
      string(fields["state"]) ?: return@tolerant null, optional(fields["reason"], ::string), optional(fields["lastUploadAt"], ::long),
    )
  }

  /** Without [ShelfCleanup.fetchedAt] there is none; a queue that does not decode, or of a name this version does not know, is skipped alone. */
  private fun cleanup(e: JsonElement?): ShelfCleanup? = tolerant {
    val fields = e as? JsonObject ?: return@tolerant null
    ShelfCleanup(
      long(fields["fetchedAt"]) ?: return@tolerant null, optional(fields["bytes"], ::long) ?: 0,
      (fields["queues"] as? JsonArray).orEmpty().mapNotNull(::cleanupQueue), optional(fields["supported"], ::bool) ?: true,
    )
  }

  private fun cleanupQueue(e: JsonElement): ShelfCleanupQueue? = tolerant {
    val fields = e as? JsonObject ?: return@tolerant null
    val id = string(fields["id"])?.takeIf { it in ShelfCleanup.known } ?: return@tolerant null
    ShelfCleanupQueue(
      id, int(fields["count"]) ?: return@tolerant null, optional(fields["bytes"], ::long) ?: 0, optional(fields["analysing"], ::bool) ?: false,
      optional(fields["picture"], ::string), optional(fields["photo"], ::id),
    )
  }

  // Writing: optional fields only where they are.

  private fun JsonObjectBuilder.maybe(key: String, value: String?) = value?.let { put(key, it) }
  private fun JsonObjectBuilder.maybe(key: String, value: Number?) = value?.let { put(key, it) }

  private fun photo(photo: ShelfPhoto) = buildJsonObject {
    put("id", "${photo.id}")
    put("file", photo.file)
    put("link", photo.link)
    maybe("caption", photo.caption)
    maybe("takenAt", photo.takenAt)
    maybe("place", photo.place)
    maybe("ownerName", photo.ownerName)
    photo.memory?.let { memory ->
      put(
        "memory",
        buildJsonObject {
          put("id", "${memory.id}")
          put("title", memory.title)
          maybe("yearsAgo", memory.yearsAgo)
          maybe("count", memory.count)
          maybe("yearsAgoText", memory.yearsAgoText)
          maybe("countText", memory.countText)
        },
      )
    }
  }

  private fun set(set: ShelfSet) = buildJsonObject {
    put("photos", buildJsonArray { set.photos.forEach { add(photo(it)) } })
    put("isIncomplete", set.isIncomplete)
  }

  private fun collection(collection: ShelfCollection) = buildJsonObject {
    put("identity", collection.identity)
    put("name", collection.name)
    put("family", collection.family)
    maybe("section", collection.section)
  }

  private fun facts(facts: ShelfFacts) = buildJsonObject {
    maybe("name", facts.name)
    maybe("color", facts.color)
    maybe("count", facts.count)
    facts.cover?.let { put("cover", photo(it)) }
    maybe("newCount", facts.newCount)
    facts.lastContributor?.let { who ->
      put(
        "lastContributor",
        buildJsonObject {
          put("id", "${who.id}")
          put("name", who.name)
          maybe("color", who.color)
        },
      )
    }
    maybe("lastActivityAt", facts.lastActivityAt)
    facts.recent?.let { recent -> put("recent", buildJsonArray { recent.forEach { add(photo(it)) } }) }
    facts.neverOpened?.let { put("neverOpened", it) }
    maybe("birthDate", facts.birthDate)
    maybe("addedThisWeek", facts.addedThisWeek)
    facts.newest?.let { newest -> put("newest", buildJsonArray { newest.forEach { add(photo(it)) } }) }
    maybe("face", facts.face)
  }

  private fun birthday(person: ShelfBirthday) = buildJsonObject {
    put("identity", person.identity)
    put("name", person.name)
    put("birthDate", person.birthDate)
    maybe("face", person.face)
    maybe("spaceName", person.spaceName)
    if (person.isPet) put("isPet", true)
    if (person.isFavorite) put("isFavorite", true)
  }

  private fun cleanup(cleanup: ShelfCleanup) = buildJsonObject {
    put("fetchedAt", cleanup.fetchedAt)
    put("bytes", cleanup.bytes)
    put(
      "queues",
      buildJsonArray {
        cleanup.queues.forEach { queue ->
          add(
            buildJsonObject {
              put("id", queue.id)
              put("count", queue.count)
              put("bytes", queue.bytes)
              if (queue.analysing) put("analysing", true)
              maybe("picture", queue.picture)
              maybe("photo", queue.photo?.toString())
            },
          )
        }
      },
    )
    if (!cleanup.supported) put("supported", false)
  }

  private fun backup(backup: ShelfBackup) = buildJsonObject {
    put("total", backup.total)
    put("done", backup.done)
    put("waiting", backup.waiting)
    put("state", backup.state)
    maybe("reason", backup.reason)
    maybe("lastUploadAt", backup.lastUploadAt)
  }
}

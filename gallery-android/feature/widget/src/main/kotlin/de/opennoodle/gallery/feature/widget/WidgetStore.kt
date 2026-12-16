package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Its name is in the work that waits on phones: names stay. */
enum class WidgetKind { Random, Memories, Pulse, Backup, Mosaic, Person, Birthdays, Quick, Cleanup }

/** Which photos a random widget shows. */
@Serializable(with = PhotoChoiceSerializer::class)
sealed interface PhotoChoice {
  data object All : PhotoChoice

  data object Favorites : PhotoChoice

  data class Album(val id: RemoteId) : PhotoChoice

  /** A Space the viewer is a member of. Older versions read it as [Unknown], and say it is not found. */
  data class Space(val id: RemoteId) : PhotoChoice

  /** Every Space the viewer is in: a Space pulse's. Older versions read it as [Unknown]. */
  data object Spaces : PhotoChoice

  /** A person of the viewer's own. */
  data class Person(val id: RemoteId) : PhotoChoice

  /** A person of a Space, while the viewer is in it. */
  data class SpacePerson(val space: RemoteId, val id: RemoteId) : PhotoChoice

  /** Whose birthdays a Birthdays widget shows: everyone's the People page shows (null), the favorites', or one Space's. */
  data class Birthdays(val of: WidgetSource.Birthdays.Whose?) : PhotoChoice

  /** Of a later version: kept as it was written, and shown as not found. */
  data class Unknown(val raw: JsonElement) : PhotoChoice
}

/** `{"type":"album","id":…}`. What this version does not know is [PhotoChoice.Unknown], never a failure. */
internal object PhotoChoiceSerializer : KSerializer<PhotoChoice> {
  override val descriptor = buildClassSerialDescriptor("PhotoChoice")

  override fun serialize(encoder: Encoder, value: PhotoChoice) = (encoder as JsonEncoder).encodeJsonElement(
    when (value) {
      PhotoChoice.All -> buildJsonObject { put(TYPE, "all") }
      PhotoChoice.Favorites -> buildJsonObject { put(TYPE, "favorites") }
      is PhotoChoice.Album -> buildJsonObject {
        put(TYPE, "album")
        put("id", value.id.toString())
      }
      is PhotoChoice.Space -> buildJsonObject {
        put(TYPE, "space")
        put("id", value.id.toString())
      }
      PhotoChoice.Spaces -> buildJsonObject { put(TYPE, "spaces") }
      is PhotoChoice.Person -> buildJsonObject {
        put(TYPE, "person")
        put("id", value.id.toString())
      }
      is PhotoChoice.SpacePerson -> buildJsonObject {
        put(TYPE, "space-person")
        put("space", value.space.toString())
        put("id", value.id.toString())
      }
      is PhotoChoice.Birthdays -> buildJsonObject {
        put(TYPE, "birthdays")
        when (val whose = value.of) {
          null -> Unit
          WidgetSource.Birthdays.Whose.Favorites -> put("of", "favorites")
          is WidgetSource.Birthdays.Whose.Space -> put("space", whose.id.toString())
        }
      }
      is PhotoChoice.Unknown -> value.raw
    },
  )

  override fun deserialize(decoder: Decoder): PhotoChoice {
    val raw = (decoder as JsonDecoder).decodeJsonElement()
    val fields = raw as? JsonObject ?: return PhotoChoice.Unknown(raw)
    fun id(key: String) = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(RemoteId::parse)
    return when ((fields[TYPE] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
      "all" -> PhotoChoice.All
      "favorites" -> PhotoChoice.Favorites
      "album" -> id("id")?.let { PhotoChoice.Album(it) }
      "space" -> id("id")?.let { PhotoChoice.Space(it) }
      "spaces" -> PhotoChoice.Spaces
      "person" -> id("id")?.let { PhotoChoice.Person(it) }
      "space-person" -> id("space")?.let { space -> id("id")?.let { PhotoChoice.SpacePerson(space, it) } }
      "birthdays" -> {
        val of = (fields["of"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        when {
          of == "favorites" && "space" !in fields -> PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Favorites)
          of != null -> null
          "space" in fields -> id("space")?.let { PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Space(it)) }
          else -> PhotoChoice.Birthdays(null)
        }
      }
      else -> null
    } ?: PhotoChoice.Unknown(raw)
  }

  private const val TYPE = "type"
}

/** What a photo frame writes on its photo. A later version's reads as not chosen. */
@Serializable
enum class Caption {
  @SerialName("off")
  Off,

  /** Where and when it was taken. */
  @SerialName("placeAndDate")
  Place,

  /** The name of what it is from. */
  @SerialName("collectionName")
  Name,
}

/**
 * What the user chose for one widget. [caption] null: not chosen, as by the versions before it, which had [showName] only; it is
 * kept beside the caption so that they show the name as before.
 */
@Serializable
data class WidgetSettings(val choice: PhotoChoice = PhotoChoice.All, val showName: Boolean = false, val caption: Caption? = null) {
  /** The caption chosen, or what [showName] said. */
  val shownCaption: Caption get() = caption ?: if (showName) Caption.Name else Caption.Off

  fun withCaption(caption: Caption) = copy(caption = caption, showName = caption == Caption.Name)
}

/** What is written on a photo, in whatever language it is read. */
@Serializable
sealed interface PhotoTitle {
  @Serializable
  @SerialName("favorites")
  data object Favorites : PhotoTitle

  @Serializable
  @SerialName("album")
  data class Album(val name: String) : PhotoTitle

  @Serializable
  @SerialName("years")
  data class YearsAgo(val years: Int) : PhotoTitle

  /**
   * Where it was taken, if known, and the month it was taken in ([takenOn], days since 1970), if known. Older versions read the photo
   * as none, and show the next.
   */
  @Serializable
  @SerialName("place")
  data class Place(val place: String? = null, val takenOn: Long? = null) : PhotoTitle
}

/**
 * A photo frame's badge, from medium up: [kind] `favorites`, `album`, `space` or `person`, a collection by its [name], a Space with its
 * [color] as the server names it (iOS `WidgetBadge`).
 */
@Serializable
data class ShownSource(val kind: String, val name: String? = null, val color: String? = null)

/** One of today's memories, as a list of them shows it: [picture] is the name of its first photo's file. */
@Serializable
data class ShownMemory(
  val memory: RemoteId,
  val asset: RemoteId,
  val yearsAgo: Int? = null,
  val count: Int? = null,
  /** Day taken, days since 1970. */
  val takenOn: Long? = null,
  val picture: String = "",
)

/** [takenOn] and [day], when it was chosen, are days since 1970. [memory] is the one it is from. */
@Serializable
data class ShownPhoto(
  val account: String,
  val asset: RemoteId,
  val day: Long,
  val takenOn: Long? = null,
  val title: PhotoTitle? = null,
  val memory: RemoteId? = null,
  /** Name of its file. */
  val picture: String = "",
  /** The album it is shown from, within which a tap opens it. */
  val album: RemoteId? = null,
  /** The Space it is shown from, within which a tap opens it. */
  val space: RemoteId? = null,
  /** City, or city and country. */
  val place: String? = null,
  /** Whose it is: someone else's photo of a Space, from medium up. */
  val ownerName: String? = null,
  /** Its source's badge, from medium up; null for none. */
  val source: ShownSource? = null,
  /** Of a memory: how many photos it has. */
  val count: Int? = null,
  /** Today's memories in their order, each with a picture of its own: a memories widget lists them. */
  val memories: List<ShownMemory> = emptyList(),
) {
  /** As it is, whatever files it is drawn from. */
  fun withoutPictures() = copy(picture = "", memories = memories.map { it.copy(picture = "") })

  /** The files it is drawn from. */
  val pictures: List<String> get() = listOf(picture) + memories.map { it.picture }
}

/**
 * Why there is no photo. [Empty]: none at all, or no favorites; [AlbumEmpty]: the chosen album has none; [Missing]: it is gone, or
 * was chosen by a later version; [Waiting]: nothing synced yet says whether it is there. A later version's reads as [Loading].
 */
enum class NoPhoto { Loading, Unreachable, Empty, Problem, AlbumEmpty, Missing, Waiting }

/** [settings] by the account they were made for, in [AccountKey.local]; nobody else is given them. */
@Serializable
data class StoredWidget(
  val settings: Map<String, WidgetSettings> = emptyMap(),
  val shown: ShownPhoto? = null,
  val without: NoPhoto = NoPhoto.Loading,
) {
  fun settingsOf(account: AccountKey) = settings[account.local] ?: WidgetSettings()
}

/**
 * What the widgets were set to and what they show. It holds neither a server's address nor a secret: a widget asks for a photo as
 * the app does, as part of the session. Photos and what is written on them go with the session; what was chosen waits for its account.
 *
 * Each widget is read on its own, so that one this version cannot read fails alone, and what a later version wrote stays as it was:
 * a widget is written back as it was read until it changes, and then with the fields this version does not know, a choice it made
 * here written as it is now.
 */
class WidgetStore(
  private val folder: File,
  private val disk: CoroutineDispatcher = Dispatchers.IO,
  private val onProblem: (Exception) -> Unit = {},
) {
  private val file = File(folder, "widgets.json")
  private val writing = Mutex()

  /** The widgets as they were read, by their key in the file; null where it could not be. */
  private class Read(val raw: JsonElement, val widget: StoredWidget?)

  private var read: Map<String, Read> = emptyMap()

  /** The file is there and could not be read at all: it is not written over with nothing. */
  private var unreadable = false

  /** Photo frames' states by [WidgetStateKey.text], as read; written back as they are. */
  private var states: Map<String, JsonElement> = emptyMap()

  private val current = MutableStateFlow(load())
  val state: StateFlow<Map<Int, StoredWidget>> = current.asStateFlow()

  /** The state of the photo frames of [key], kept per kind, source and size, as on iOS, so that two widgets alike share it. */
  fun widgetState(key: WidgetStateKey): WidgetState? = stateOf(key)

  /** Kept for [key] unless one is there by now; the oldest go past [MOST_STATES]. Fails when the phone is full. */
  suspend fun keepState(key: WidgetStateKey, state: WidgetState) = change(states = { all ->
    if (all[key.text]?.let(::stateOf) != null) {
      all
    } else {
      val next = all + (key.text to json.encodeToJsonElement(WidgetState.serializer(), state))
      next.entries.sortedByDescending { (_, raw) -> stateOf(raw)?.start ?: Long.MIN_VALUE }.take(MOST_STATES).associate { it.key to it.value }
    }
  }) { it }

  private fun stateOf(key: WidgetStateKey): WidgetState? = states[key.text]?.let(::stateOf)

  private fun stateOf(raw: JsonElement): WidgetState? = try {
    json.decodeFromJsonElement(WidgetState.serializer(), raw)
  } catch (_: SerializationException) {
    null
  } catch (_: IllegalArgumentException) {
    null
  }

  operator fun get(id: Int): StoredWidget = current.value[id] ?: StoredWidget()

  fun picture(photo: ShownPhoto) = File(folder, photo.picture)

  /** A memory's picture; null where it has none. */
  fun picture(memory: ShownMemory) = memory.picture.takeIf { it.isNotEmpty() }?.let { File(folder, it) }

  suspend fun set(id: Int, account: AccountKey, settings: WidgetSettings) = change { all ->
    val widget = all[id] ?: StoredWidget()
    all + (id to widget.copy(settings = widget.settings + (account.local to settings)))
  }

  /** Fails when the phone is full; then what was shown still is. [memories]: a picture for each of [photo]'s memories, or none. */
  suspend fun show(id: Int, photo: ShownPhoto, jpeg: ByteArray, memories: List<ByteArray?> = emptyList()) {
    // Never the name of one that may still be drawn.
    var shown = photo
    change(before = {
      folder.mkdirs()
      val names = generateSequence(0) { it + 1 }.map { "$id-$it.jpg" }.filter { !File(folder, it).exists() }.iterator()
      val name = names.next()
      write(File(folder, name), jpeg)
      shown = photo.copy(
        picture = name,
        memories = photo.memories.mapIndexed { at, memory ->
          memories.getOrNull(at)?.let { bytes -> memory.copy(picture = names.next().also { write(File(folder, it), bytes) }) } ?: memory.copy(picture = "")
        },
      )
    }) { all -> all + (id to (all[id] ?: StoredWidget()).copy(shown = shown, without = NoPhoto.Loading)) }
  }

  /** The state of [key] is [state] now: a photo frame's previous, next or shuffle. Fails when the phone is full. */
  suspend fun moveState(key: WidgetStateKey, state: WidgetState) = change(states = { all -> all + (key.text to json.encodeToJsonElement(WidgetState.serializer(), state)) }) { it }

  /** The photo of [id] goes, for [reason]. */
  suspend fun clear(id: Int, reason: NoPhoto) = change { all -> all + (id to (all[id] ?: StoredWidget()).copy(shown = null, without = reason)) }

  /** Widgets that show one of [assets] do not any more. Which these were. */
  suspend fun drop(assets: Set<RemoteId>): Set<Int> {
    val dropped = HashSet<Int>()
    change { all ->
      all.mapValues { (id, widget) ->
        if (widget.shown?.asset !in assets) widget
        else widget.copy(shown = null, without = NoPhoto.Loading).also { dropped += id }
      }
    }
    return dropped
  }

  /** The user took the others away, those that could not be read too. */
  suspend fun keepOnly(ids: Set<Int>) {
    val kept = ids.mapTo(HashSet()) { "$it" }
    if (current.value.keys.any { it !in ids } || read.keys.any { it !in kept }) change(keep = kept) { all -> all.filterKeys { it in ids } }
  }

  /** Nothing of the session's stays, not even when the phone is full: its photos, nor where its photo frames were. */
  suspend fun endSession() = change(after = { folder.listFiles { f -> f.name != file.name }?.forEach { it.delete() } }, states = { emptyMap() }) { all ->
    all.mapValues { (_, widget) -> widget.copy(shown = null, without = NoPhoto.Loading) }
  }

  private suspend fun change(
    before: () -> Unit = {}, after: () -> Unit = {}, keep: Set<String>? = null,
    states: (Map<String, JsonElement>) -> Map<String, JsonElement> = { it },
    edit: (Map<Int, StoredWidget>) -> Map<Int, StoredWidget>,
  ) = writing.withLock {
    withContext(disk) {
      before()
      val next = edit(current.value)
      current.value = next
      this@WidgetStore.states = states(this@WidgetStore.states)
      if (keep != null) read = read.filterKeys { it in keep }
      after()
      if (!unreadable || next.isNotEmpty()) {
        val document = mapOf(WIDGETS to document(next)) + (if (this@WidgetStore.states.isEmpty()) emptyMap() else mapOf(STATES to JsonObject(this@WidgetStore.states)))
        write(file, json.encodeToString(JsonObject.serializer(), JsonObject(document)).encodeToByteArray())
        unreadable = false
      }
      val kept = next.values.flatMapTo(HashSet()) { it.shown?.pictures.orEmpty() }
      folder.listFiles { f -> f.name != file.name && f.name !in kept }?.forEach { it.delete() }
    }
  }

  /** Those that could not be read as they were, then every widget: as it was read until it changed. */
  private fun document(widgets: Map<Int, StoredWidget>): JsonObject {
    val entries = LinkedHashMap<String, JsonElement>()
    for ((key, was) in read) if (was.widget == null) entries[key] = was.raw
    for ((id, widget) in widgets) entries["$id"] = entry(widget, read["$id"])
    return JsonObject(entries)
  }

  private fun entry(widget: StoredWidget, was: Read?): JsonElement {
    if (was?.widget == widget) return was.raw
    val now = json.encodeToJsonElement(StoredWidget.serializer(), widget).jsonObject
    val raw = was?.raw as? JsonObject ?: return now
    // The settings of an account that did not change are as they were, with what a later version wrote in them.
    val before = raw[SETTINGS] as? JsonObject
    val settings = JsonObject(
      now.getValue(SETTINGS).jsonObject.mapValues { (account, encoded) ->
        before?.get(account)?.takeIf { widget.settings[account] == was.widget?.settings?.get(account) } ?: encoded
      },
    )
    return JsonObject(raw + now + (SETTINGS to settings))
  }

  private fun load(): Map<Int, StoredWidget> {
    val entries = try {
      if (!file.exists()) return emptyMap()
      val root = json.parseToJsonElement(file.readText()).jsonObject
      states = (root[STATES] as? JsonObject).orEmpty()
      root[WIDGETS]?.jsonObject.orEmpty()
    } catch (e: IOException) {
      return failed(e)
    } catch (e: SerializationException) {
      return failed(e)
    } catch (e: IllegalArgumentException) {
      return failed(SerializationException(e))
    }
    read = entries.mapValues { (key, raw) -> Read(raw, if (key.toIntOrNull() == null) null else widgetOf(raw)) }
    return read.mapNotNull { (key, was) -> was.widget?.let { key.toInt() to it } }.toMap()
  }

  private fun failed(e: Exception): Map<Int, StoredWidget> {
    unreadable = true
    onProblem(e)
    return emptyMap()
  }

  /** Null when it cannot be read. A photo that cannot be read is none, and the widget's settings stay. */
  private fun widgetOf(raw: JsonElement): StoredWidget? = decoded(raw) ?: (raw as? JsonObject)?.let { decoded(JsonObject(it - SHOWN)) }

  private fun decoded(raw: JsonElement): StoredWidget? = try {
    json.decodeFromJsonElement(StoredWidget.serializer(), raw)
  } catch (e: SerializationException) {
    onProblem(e)
    null
  } catch (e: IllegalArgumentException) {
    onProblem(SerializationException(e))
    null
  }

  /** The old file or the new one, never a part. */
  private fun write(to: File, bytes: ByteArray) {
    folder.mkdirs()
    val next = File(folder, to.name + NEW)
    RandomAccessFile(next, "rw").use {
      it.setLength(0)
      it.write(bytes)
      it.fd.sync()
    }
    Files.move(next.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }

  private companion object {
    const val NEW = ".new"
    const val WIDGETS = "widgets"
    const val STATES = "states"

    /** More than widgets placed at once, as on iOS. */
    const val MOST_STATES = 64
    const val SETTINGS = "settings"
    const val SHOWN = "shown"
    val json = Json {
      ignoreUnknownKeys = true
      coerceInputValues = true
      // Every field this version knows is written, so that none of a later version's stands in for it.
      encodeDefaults = true
    }
  }
}

/** [changed] shows it. */
fun WidgetStore.sessionEnd(changed: suspend () -> Unit) = SessionEndHook { _, reason ->
  if (AccountData.WidgetCredentials in reason.clears || AccountData.Caches in reason.clears) {
    endSession()
    changed()
  }
}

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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class WidgetKind { Random, Memories }

/** Which photos a random widget shows. */
@Serializable
sealed interface PhotoChoice {
  @Serializable
  @SerialName("all")
  data object All : PhotoChoice

  @Serializable
  @SerialName("favorites")
  data object Favorites : PhotoChoice

  @Serializable
  @SerialName("album")
  data class Album(val id: RemoteId) : PhotoChoice
}

/** What the user chose for one widget. */
@Serializable
data class WidgetSettings(val choice: PhotoChoice = PhotoChoice.All, val showName: Boolean = false)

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
}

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
)

/** Why there is no photo. */
enum class NoPhoto { Loading, Unreachable, Empty, Problem }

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
 */
class WidgetStore(
  private val folder: File,
  private val disk: CoroutineDispatcher = Dispatchers.IO,
  private val onProblem: (Exception) -> Unit = {},
) {
  private val file = File(folder, "widgets.json")
  private val writing = Mutex()
  private val current = MutableStateFlow(read())
  val state: StateFlow<Map<Int, StoredWidget>> = current.asStateFlow()

  operator fun get(id: Int): StoredWidget = current.value[id] ?: StoredWidget()

  fun picture(photo: ShownPhoto) = File(folder, photo.picture)

  suspend fun set(id: Int, account: AccountKey, settings: WidgetSettings) = change { all ->
    val widget = all[id] ?: StoredWidget()
    all + (id to widget.copy(settings = widget.settings + (account.local to settings)))
  }

  /** Fails when the phone is full; then what was shown still is. */
  suspend fun show(id: Int, photo: ShownPhoto, jpeg: ByteArray) {
    // Never the name of one that may still be drawn.
    var name = ""
    change(before = {
      folder.mkdirs()
      name = generateSequence(0) { it + 1 }.map { "$id-$it.jpg" }.first { !File(folder, it).exists() }
      write(File(folder, name), jpeg)
    }) { all -> all + (id to (all[id] ?: StoredWidget()).copy(shown = photo.copy(picture = name), without = NoPhoto.Loading)) }
  }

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

  /** The user took the others away. */
  suspend fun keepOnly(ids: Set<Int>) {
    if (current.value.keys.any { it !in ids }) change { all -> all.filterKeys { it in ids } }
  }

  /** Nothing of the session's stays, not even when the phone is full. */
  suspend fun endSession() = change(after = { folder.listFiles { f -> f.name != file.name }?.forEach { it.delete() } }) { all ->
    all.mapValues { (_, widget) -> widget.copy(shown = null, without = NoPhoto.Loading) }
  }

  private suspend fun change(
    before: () -> Unit = {}, after: () -> Unit = {}, edit: (Map<Int, StoredWidget>) -> Map<Int, StoredWidget>,
  ) = writing.withLock {
    withContext(disk) {
      before()
      val next = edit(current.value)
      current.value = next
      after()
      write(file, json.encodeToString(Document(next)).encodeToByteArray())
      val kept = next.values.mapNotNullTo(HashSet()) { it.shown?.picture }
      folder.listFiles { f -> f.name != file.name && f.name !in kept }?.forEach { it.delete() }
    }
  }

  private fun read(): Map<Int, StoredWidget> = try {
    if (file.exists()) json.decodeFromString<Document>(file.readText()).widgets else emptyMap()
  } catch (e: IOException) {
    emptyMap<Int, StoredWidget>().also { onProblem(e) }
  } catch (e: SerializationException) {
    emptyMap<Int, StoredWidget>().also { onProblem(e) }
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

  @Serializable
  private class Document(val widgets: Map<Int, StoredWidget> = emptyMap())

  private companion object {
    const val NEW = ".new"
    val json = Json {
      ignoreUnknownKeys = true
      coerceInputValues = true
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

package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.Checkpoint
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.MediaRow
import de.opennoodle.gallery.core.api.MediaSource
import de.opennoodle.gallery.core.api.OriginalFile
import de.opennoodle.gallery.core.api.OriginalsNotAllowedException
import de.opennoodle.gallery.core.api.PlaybackStyle
import de.opennoodle.gallery.core.api.RowQuery
import de.opennoodle.gallery.core.model.DeviceKey
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * A phone with the media store's habits as they were measured on emulators and phones:
 * favorites, renames and moves keep the id and move the generation; an edit within the second that keeps the size moves nothing
 * on the row; trashed and pending rows disappear from queries; a reset renumbers everything and starts generations over; a photo
 * newly picked under partial access keeps its old generation.
 */
class Phone : MediaSource, DeviceOriginals {
  class File(
    var id: Long, val volume: String, var folder: String, var name: String, var content: String, var second: Long, var nanos: Long,
    var generation: Long,
  ) {
    var favorite = false
    var trashed = false
    var pending = false
    var onDisk = true
    var picked = false

    /** The app that saved it, as far as the store tells. */
    var owner: String? = null
    var size: Long? = null

    /** Instead of [content], where the bytes have to be a real photo's. */
    var bytes: ByteArray? = null
    val data get() = bytes ?: content.toByteArray()
    val storeSize get() = size ?: data.size.toLong()
    val path get() = "/$volume/$folder$name"
  }

  class Volume(val name: String) {
    var version = "$name-1"
    var resets = 1
    var generation = 1L
    var nextId = 100L
    var mounted = true
    val files = java.util.concurrent.CopyOnWriteArrayList<File>()
  }

  val volumes = linkedMapOf(PRIMARY to Volume(PRIMARY))
  var media = MediaAccess.Full
  var location = true

  /** The time, in seconds. Two edits without a step in between happen in one second. */
  var now = 1_000L
  private var ticks = 0L

  fun volume(name: String = PRIMARY) = volumes.getOrPut(name) { Volume(name) }
  private fun of(file: File) = volumes.getValue(file.volume)
  val files get() = volumes.values.flatMap { it.files }

  /** The rows a query sees, by the rules above. */
  fun visible(volume: String) = volumes[volume]?.takeIf { it.mounted }?.files.orEmpty()
    .filter { !it.trashed && !it.pending && (media == MediaAccess.Full || media == MediaAccess.Partial && it.picked) }

  // What happens to it

  @Synchronized
  fun add(name: String, folder: String = CAMERA, content: String = "bytes of $name", volume: String = PRIMARY): File {
    val store = volume(volume)
    val file = File(store.nextId++, volume, folder, name, content, now, ticks++, ++store.generation)
    store.files += file
    return file
  }

  @Synchronized
  private fun touch(file: File) {
    file.generation = ++of(file).generation
  }

  fun edit(file: File, content: String) {
    now++
    write(file, content)
  }

  /** In the same second as whatever happened last to it. With the same size nothing on the row shows it. */
  fun editWithinSecond(file: File, content: String) = write(file, content)

  fun edit(file: File, bytes: ByteArray) {
    now++
    write(file, file.content, bytes)
  }

  private fun write(file: File, content: String, bytes: ByteArray? = null) {
    val shows = (bytes?.size ?: content.length) != file.data.size || file.second != now
    file.content = content
    file.bytes = bytes
    file.second = now
    file.nanos = ticks++
    if (shows) touch(file) else of(file).generation++
  }

  fun rename(file: File, name: String) {
    file.name = name
    touch(file)
  }

  fun move(file: File, folder: String) {
    file.folder = folder
    touch(file)
  }

  fun favorite(file: File) {
    file.favorite = !file.favorite
    touch(file)
  }

  fun trash(file: File, trashed: Boolean = true) {
    file.trashed = trashed
    touch(file)
  }

  fun pending(file: File, pending: Boolean) {
    file.pending = pending
    touch(file)
  }

  @Synchronized
  fun delete(file: File) {
    of(file).files -= file
    of(file).generation++
  }

  /** The bytes are only in a cloud, or here again. The row tells nothing. */
  fun offload(file: File, gone: Boolean = true) {
    file.onDisk = !gone
  }

  fun reset(name: String = PRIMARY, order: (File) -> Int = { 0 }) {
    val store = volumes.getValue(name)
    store.version = "$name-${++store.resets}"
    store.generation = 1
    // The old ids are handed out again, to others.
    store.nextId = 100
    store.files.sortWith(compareBy(order).thenByDescending { it.id })
    for (file in store.files) {
      file.id = store.nextId++
      file.generation = ++store.generation
      file.picked = false
    }
  }

  fun unmount(name: String) {
    volumes.getValue(name).mounted = false
  }

  fun mount(name: String) {
    volumes.getValue(name).mounted = true
  }

  // Reading it

  private val readsSoFar = AtomicInteger()
  val reads get() = readsSoFar.get()

  /** Runs before the read with this number (from 0); throw to fail it. */
  var onRead: (Int) -> Unit = {}
  var largest = 0
    private set

  private fun reading() = onRead(readsSoFar.getAndIncrement())

  override fun access() = DeviceAccess(media, location)

  override suspend fun volumes(): Set<String> {
    reading()
    return volumes.values.filter { it.mounted }.map { it.name }.toSet()
  }

  override suspend fun head(volume: String): Checkpoint {
    reading()
    // Answers for a card that is out, too.
    val store = volumes[volume] ?: throw MediaReadException("no volume $volume")
    return synchronized(this) { Checkpoint(store.version, store.generation) }
  }

  override suspend fun rows(volume: String, query: RowQuery): List<MediaRow> {
    reading()
    if (volumes[volume]?.mounted != true) throw MediaReadException("no volume $volume")
    val rows = synchronized(this) { visible(volume) }.sortedByDescending { it.id }
    val found = when (query) {
      is RowQuery.Before -> rows.filter { it.id < query.id }.take(query.limit)
      is RowQuery.ChangedSince -> rows.filter { it.id < query.before && it.generation > query.generation }.take(query.limit)
      is RowQuery.Ids -> rows.filter { it.id in query.ids }
    }
    largest = maxOf(largest, found.size)
    return found.map { row(it) }
  }

  override suspend fun ids(volume: String): LongArray {
    reading()
    // A card being taken out: the rows are gone before anyone says so.
    if (volumes[volume] == null) throw MediaReadException("no volume $volume")
    return visible(volume).map { it.id }.sorted().toLongArray()
  }

  var row: (File) -> MediaRow = { file ->
    MediaRow(
      id = file.id, path = file.path, name = file.name, relativePath = file.folder, bucketId = bucket(file.folder),
      bucketName = file.folder.trimEnd('/').substringAfterLast('/').ifEmpty { null }, isVideo = file.name.endsWith(".mp4"),
      style = PlaybackStyle.Image, size = file.storeSize, dateTaken = null, dateAdded = file.second, dateModified = file.second,
      generation = file.generation, width = 4, height = 3, durationMs = null, orientation = 0, isFavorite = file.favorite,
      exists = file.onDisk, owner = file.owner,
    )
  }

  // Opening its files

  private val openedSoFar = AtomicInteger()
  val opened get() = openedSoFar.get()

  /** What opening or reading a file does instead. */
  val faults = java.util.concurrent.ConcurrentHashMap<String, (File) -> InputStream?>()

  /** Runs when a file's last byte was read and before its time is. */
  var onHashed: (File) -> Unit = {}

  override fun open(key: DeviceKey, type: DeviceFileType): OriginalFile {
    openedSoFar.incrementAndGet()
    if (!location || media == MediaAccess.None) throw OriginalsNotAllowedException()
    val file = visible(key.volume).firstOrNull { it.id == key.id && volumes.getValue(key.volume).version == key.storeVersion }
    if (file == null || !file.onDisk) throw FileNotFoundException(key.toString())
    val fault = faults[file.name]?.invoke(file)
    return object : OriginalFile {
      override val input = fault ?: object : java.io.ByteArrayInputStream(file.data) {
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it < 0) onHashed(file) }
      }

      override fun stat() = FileStat(file.data.size.toLong(), file.second * 1_000_000_000 + file.nanos, file.nanos)

      override fun close() = input.close()
    }
  }

  companion object {
    const val PRIMARY = "external_primary"
    const val CARD = "1a2b-3c4d"
    const val CAMERA = "DCIM/Camera/"
    fun bucket(folder: String) = folder.lowercase().hashCode().toString()
    val broken: (File) -> InputStream? = { throw IOException("broken") }
  }
}

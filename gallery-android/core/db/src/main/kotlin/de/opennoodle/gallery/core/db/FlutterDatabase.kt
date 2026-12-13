package de.opennoodle.gallery.core.db

import androidx.sqlite.SQLiteDriver
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.model.AccountKey
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Base64

/**
 * What the Flutter app knows of this phone, from a database it exported (Drift schema 42 or 43). Nothing is written to it. For
 * comparing the device index with Flutter's; the app that ships does not use it.
 */
class FlutterDatabase private constructor(private val sql: Sql) : AutoCloseable {
  val version: Int = sql.long("PRAGMA user_version").toInt()

  class Album(val bucketId: String, val name: String, val selection: AlbumSelection)

  class Asset(val id: Long, val name: String, val modifiedAt: Long?, val checksum: ByteArray?)

  init {
    for ((table, columns) in NEEDED) {
      val there = sql.query("SELECT name FROM pragma_table_info('$table')") { it.text(0) }
      require(there.containsAll(columns)) { "schema $version has no ${columns - there.toSet()} in $table" }
    }
  }

  fun albums(): List<Album> = sql.query("SELECT id, name, backup_selection FROM local_album_entity ORDER BY id") {
    Album(it.text(0), it.text(1), SELECTIONS.getOrElse(it.int(2)) { AlbumSelection.None })
  }

  fun assets(): List<Asset> = sql.query("SELECT id, name, updated_at, checksum FROM local_asset_entity") {
    Asset(it.text(0).toLongOrNull() ?: -1, it.text(1), instant(it.text(2)), it.textOrNull(3)?.let(Base64.getDecoder()::decode))
  }.filter { it.id >= 0 }

  override fun close() = sql.close()

  companion object {
    /** By the index of BackupSelection in local_album.model.dart. */
    private val SELECTIONS = listOf(AlbumSelection.Selected, AlbumSelection.None, AlbumSelection.Excluded)

    private val NEEDED = mapOf(
      "local_album_entity" to listOf("id", "name", "backup_selection"),
      "local_asset_entity" to listOf("id", "name", "updated_at", "checksum"),
    )

    /** [path] is a copy: opening a database in WAL mode may write files beside it. */
    fun open(driver: SQLiteDriver, path: String): FlutterDatabase {
      val sql = Sql(driver.open(path))
      try {
        sql.execute("PRAGMA query_only = ON")
        return FlutterDatabase(sql)
      } catch (e: Throwable) {
        sql.close()
        throw e
      }
    }

    /** Drift writes a date as text, UTC with a Z, local without. */
    private fun instant(text: String): Long? = try {
      (if (text.endsWith("Z")) Instant.parse(text) else OffsetDateTime.parse(text.replace(" ", "T")).toInstant()).toEpochMilli()
    } catch (_: DateTimeException) {
      null
    }
  }
}

/** [different] have the same version and other bytes: there must be none. The lists are cut at [FlutterComparison.SHOWN]. */
class FlutterComparison(
  val version: Int,
  val sameHash: Int,
  val changedSince: Int,
  val onlyFlutterHashed: Int,
  val onlyWeHashed: Int,
  val neitherHashed: Int,
  val different: List<String>,
  val onlyInFlutter: List<String>,
  val onlyHere: List<String>,
  val choices: Int,
  val otherChoices: List<String>,
) {
  val isEqual: Boolean get() = different.isEmpty() && onlyInFlutter.isEmpty() && onlyFlutterHashed == 0 && otherChoices.isEmpty()

  override fun toString() = buildString {
    appendLine(if (isEqual) "EQUAL" else "DIFFERENT")
    appendLine("flutter schema $version")
    appendLine("same checksum: $sameHash, changed since: $changedSince, hashed by neither: $neitherHashed")
    appendLine("hashed only by flutter: $onlyFlutterHashed, only here: $onlyWeHashed")
    appendLine("album choices equal: $choices")
    for ((what, list) in listOf(
      "other checksum" to different, "only in flutter" to onlyInFlutter, "only here" to onlyHere, "other choice" to otherChoices,
    )) if (list.isNotEmpty()) appendLine("$what: ${list.size}\n" + list.take(SHOWN).joinToString("\n") { "  $it" })
  }

  companion object {
    const val SHOWN = 20
  }
}

/**
 * Checksums by media id, which both apps take from the same store. A file that only one app has is a difference when Flutter
 * has it: this index must lack nothing.
 */
suspend fun CoreDatabase.compare(flutter: FlutterDatabase, account: AccountKey?): FlutterComparison {
  class Ours(val name: String, val modifiedAt: Long, val checksum: ByteArray?)

  val ours = read {
    query("SELECT media_id, name, modified_at, checksum FROM device_asset WHERE available = 1") { it.long(0) to Ours(it.text(1), it.long(2), it.blobOrNull(3)) }.toMap()
  }
  val choices = read {
    query(
      "SELECT c.bucket_id, c.selection FROM device_album_choice c JOIN account a ON a.id = c.account WHERE a.user_id = ?1 AND a.local = ?2",
      account?.userId, account?.local,
    ) { it.text(0) to albumSelection(it.text(1)) }.toMap()
  }
  var same = 0
  var changed = 0
  var onlyFlutter = 0
  var onlyWe = 0
  var neither = 0
  val different = ArrayList<String>()
  val theirs = flutter.assets()
  for (their in theirs) {
    val our = ours[their.id] ?: continue
    when {
      our.checksum == null && their.checksum == null -> neither++
      their.modifiedAt != null && their.modifiedAt != our.modifiedAt -> changed++
      our.checksum == null -> onlyFlutter++
      their.checksum == null -> onlyWe++
      our.checksum.contentEquals(their.checksum) -> same++
      else -> different += "${our.name} (${their.id})"
    }
  }
  val ids = theirs.mapTo(HashSet()) { it.id }
  val albums = flutter.albums()
  val other = albums.mapNotNull { album ->
    val our = choices[album.bucketId] ?: AlbumSelection.None
    "${album.name}: ${album.selection} there, $our here".takeIf { our != album.selection }
  }
  return FlutterComparison(
    flutter.version, same, changed, onlyFlutter, onlyWe, neither, different,
    theirs.filter { it.id !in ours }.map { "${it.name} (${it.id})" }, ours.filterKeys { it !in ids }.map { (id, our) -> "${our.name} ($id)" },
    albums.size - other.size, other,
  )
}

/** Takes over which albums the Flutter app backs up. It knows no volumes: an id on two of them is chosen on both. */
suspend fun CoreDatabase.takeChoices(flutter: FlutterDatabase, account: AccountKey) = write {
  for (album in flutter.albums()) {
    for (volume in query("SELECT volume FROM device_album WHERE bucket_id = ?1", album.bucketId) { it.text(0) }) {
      chooseAlbum(account, volume, album.bucketId, album.selection)
    }
  }
}

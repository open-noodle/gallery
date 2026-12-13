package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.model.DeviceKey
import java.security.MessageDigest

/** What is uploaded: a file of the media store, or one that another app shared and that is a copy of our own by now. */
sealed interface Source {
  data class Device(val key: DeviceKey) : Source

  /** Never a file of the media store, even if one has the same bytes. [request] is the manual request that brought it. */
  data class Shared(val request: Long) : Source
}

enum class AttemptPhase {
  /** On its way. In a new process it means that nobody knows how it ended. */
  Sending,

  /** The server may or may not have it: ask before it is sent again. */
  Checking,

  /** The server does not have it. */
  Failed,
}

enum class AttemptError { Changed, Gone, Unreadable, TooLarge, Rejected, Failed }

/** The last try to upload a version of a file. */
data class Attempt(
  val source: Source,
  val version: FileVersion,
  /** Null when the file could not even be read. */
  val sha1: Sha1?,
  val requestId: String,
  val phase: AttemptPhase,
  val tries: Int,
  /** How often in a row the file was not what it had just been. */
  val changes: Int,
  val failedAt: Long,
  val nextAt: Long,
  val error: AttemptError?,
  val detail: String?,
  /** The user leaves this version out. */
  val ignored: Boolean = false,
  /** Of those [ignored]: kept on this phone after the server deleted it, never failed. */
  val keptOff: Boolean = false,
  /** How often a job was stopped long into sending this version: past [CUTS], only a run that may take long sends it. */
  val cuts: Int = 0,
) {
  fun isOf(other: FileVersion) = version.size == other.size && version.modifiedAt == other.modifiedAt
}

/** Twenty bytes, equal by content. */
class Sha1(val bytes: ByteArray) {
  init {
    require(bytes.size == SIZE) { "a SHA-1 has $SIZE bytes, not ${bytes.size}" }
  }

  val hex: String by lazy(LazyThreadSafetyMode.PUBLICATION) { bytes.joinToString("") { "%02x".format(it) } }

  override fun equals(other: Any?) = other is Sha1 && other.bytes.contentEquals(bytes)
  override fun hashCode() = bytes.contentHashCode()
  override fun toString() = hex

  companion object {
    const val SIZE = 20
    fun digest(): MessageDigest = MessageDigest.getInstance("SHA-1")
  }
}

/** Jobs stopped long into sending a version: after so many, only a run that may take long sends it. */
const val CUTS = 2

/** A job stopped so far into sending a file was stopped by its minutes, not by a network that came and went. */
const val LONG_INTO_IT = 5 * 60_000L

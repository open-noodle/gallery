package de.opennoodle.gallery.core.rest.account

import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.util.Locale

/** `GET /users/me`, leniently: an older server lacks fields the current one always sends. */
@Serializable
data class AccountUser(
  val name: String = "",
  val email: String = "",
  val isAdmin: Boolean = false,
  val avatarColor: String = "primary",
  /** Empty without a picture. */
  val profileImagePath: String = "",
  val profileChangedAt: String = "",
  val quotaSizeInBytes: Long? = null,
  val quotaUsageInBytes: Long? = null,
)

/** `GET /server/storage`. The server has written the numbers out. */
@Serializable
data class ServerStorage(val diskUse: String = "", val diskSize: String = "", val diskUsagePercentage: Double = 0.0)

@Serializable
data class AccountFacts(val user: AccountUser? = null, val storage: ServerStorage? = null) {
  /** The user's quota, or else the server's disk (`app_bar_dialog.dart`). */
  val usage: Usage?
    get() {
      val quota = user?.quotaSizeInBytes ?: 0
      if (quota > 0) {
        val used = user?.quotaUsageInBytes ?: 0
        return Usage(formatBytes(used), formatBytes(quota), used.toFloat() / quota)
      }
      return storage?.takeIf { it.diskSize.isNotEmpty() }?.let { Usage(it.diskUse, it.diskSize, (it.diskUsagePercentage / 100).toFloat()) }
    }
}

data class Usage(val used: String, val total: String, private val part: Float) {
  /** More than everything is a full bar. */
  val fraction: Float get() = if (part.isNaN()) 0f else part.coerceIn(0f, 1f)
}

/** As the server writes sizes (`bytes_units.dart`), so a quota reads like the disk. */
fun formatBytes(bytes: Long): String {
  var value = bytes.toDouble()
  var unit = 0
  while (value >= 1024 && unit < UNITS.size - 1) {
    value /= 1024
    unit++
  }
  return String.format(Locale.ROOT, if (unit == 0) "%.0f %s" else "%.1f %s", value, UNITS[unit])
}

private val UNITS = listOf("B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB")

/** Keeps one picture per account across restarts. Called from any thread. */
interface PictureStore {
  /** Null when there is none of [version]. */
  fun read(version: String): ByteArray?

  /** The newest one kept, when its version is not known. */
  fun newest(): ByteArray?

  fun write(version: String, bytes: ByteArray)

  fun clear()
}

/** The signed-in user, as last known. */
interface Account {
  val facts: StateFlow<AccountFacts>

  /** The profile picture's file. Null without one. */
  val picture: StateFlow<ByteArray?>

  /** What is shown stays when the server cannot be reached. */
  suspend fun refresh()

  /** Null when the server has the picture now. */
  suspend fun setPicture(jpeg: ByteArray): AppError?
}

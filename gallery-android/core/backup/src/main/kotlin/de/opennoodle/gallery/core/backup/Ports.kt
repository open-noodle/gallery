package de.opennoodle.gallery.core.backup

import kotlinx.coroutines.flow.StateFlow

/** What the phone says about itself. */
interface BackupConditions {
  val network: StateFlow<NetworkKind>
  val batteryLow: StateFlow<Boolean>
  val charging: StateFlow<Boolean>

  /** A screen of the app is visible. */
  val foreground: StateFlow<Boolean>

  /** Android 17 asks before an app may reach the local network. True where it does not, or where the server is elsewhere. */
  val localNetworkAllowed: StateFlow<Boolean>
}

/** Called often, and not from the main thread. */
interface BackupNotifier {
  fun onProgress(progress: RunProgress) = Unit

  fun onStopped(result: RunResult) = Unit

  /** Nothing has been fully backed up since then, for days. [reason] is what is in the way, if it is known. */
  fun onStale(since: Long, reason: GlobalReason?) = Unit

  /** The server ended the session: nothing goes up until somebody signs in again, which the user is to be told of. */
  fun onSessionEnded() = Unit

  companion object {
    val None = object : BackupNotifier {}
  }
}

/** [uploading] are the files on their way. */
data class RunProgress(val uploaded: Int, val uploading: List<UploadingFile>)

/** [createdAt] is when the photo was taken, null where that is not known. */
data class UploadingFile(
  val source: Source, val name: String, val sent: Long, val size: Long, val kind: UploadKind, val isVideo: Boolean = false, val createdAt: Long? = null,
)

/** Why the uploader is asked to run. Only a [Job] heeds the battery: the others are the user's own doing. */
enum class RunReason { App, Transfer, Job }

/** When to begin nothing new any more. What is on its way goes on. */
data class Budget(val millis: Long? = null, val uploads: Int? = null) {
  companion object {
    val Unlimited = Budget()
  }
}

sealed interface Stop {
  /** Nothing is left to do now. See [RunResult.nextAt]. */
  data object Done : Stop

  data class Blocked(val reason: GlobalReason) : Stop

  /** There may be more to do. */
  data object Budget : Stop

  data object SessionOver : Stop
}

/** [nextAt] is when something that failed may be tried again. [failed] counts tries, not photos. */
data class RunResult(val stop: Stop, val uploaded: Int = 0, val failed: Int = 0, val nextAt: Long? = null) {
  val continues: Boolean get() = stop == Stop.Budget
}

/** What a tile of the timeline shows about the upload of its photo. The server's own state comes with sync. */
sealed interface TileUpload {
  data object Queued : TileUpload

  data class Sending(val fraction: Float) : TileUpload

  /** The server has it and sync has not said so yet. */
  data object Uploaded : TileUpload

  data object Failed : TileUpload
}

open class UploadLimits(
  /** How many at once. */
  val parallel: Int = 3,
  /** How many are asked about in one request. */
  val check: Int = 100,
  val page: Int = 500,
  /** After so many failures of the server's in a row it is left alone. */
  val trouble: Int = 5,
  /** A file that gives no bytes for so long is given up. */
  open val stallMillis: Long = 90_000,
  /** What was just found out about the server shows a moment later, or is not waited for any longer. */
  val settlesMillis: Long = 5_000,
)

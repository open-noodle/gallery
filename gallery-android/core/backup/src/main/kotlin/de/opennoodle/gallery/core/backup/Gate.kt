package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState

/** What the phone's connection costs. */
enum class NetworkKind { None, Metered, Unmetered }

/**
 * Why nothing is uploaded, for all photos at once. In the order they are asked: the first that holds is the reason, so that
 * the user is told of what has to be put right first.
 */
enum class GlobalReason {
  SignedOut,

  /** The server ended the session. Backup goes on when the same user signs in. */
  SignedOutByServer,
  Off,

  /** By the user, for a while. */
  Paused,
  NoPhotoAccess,

  /** Without `ACCESS_MEDIA_LOCATION` Android hands out other bytes than the file's. */
  NeedsLocation,

  /** The journal cannot be written. */
  DeviceFull,
  LocalNetworkNotAllowed,

  /** The server's address is a private one, and the user has not said that this network is the server's. */
  NetworkNotApproved,
  Offline,
  ServerUnreachable,

  /** Something else answers at the server's address. */
  NotThisServer,

  /** No complete sync in this session yet: every photo would look missing. */
  Checking,

  /** Part of what the server says about the user's photos cannot be read. Update the app. */
  CannotReadServer,

  /** The server fails at one photo after the other. */
  ServerTrouble,
  QuotaFull,
  NoUnmeteredNetwork,
  BatteryLow,

  /** The user wants it only while the phone charges, and no screen of the app is up. */
  NotCharging,
}

/** Who wants the upload. What the user asked for goes through where automatic backup waits; a [Shared] file is a copy of our own. */
enum class UploadKind { Automatic, Manual, Shared }

data class NetworkRules(val photosOnMobileData: Boolean = false, val videosOnMobileData: Boolean = false) {
  fun allow(type: DeviceFileType, network: NetworkKind): Boolean =
    network == NetworkKind.Unmetered || (if (type == DeviceFileType.Video) videosOnMobileData else photosOnMobileData)
}

enum class SignedIn { No, EndedByServer, Yes }

data class GateFacts(
  val signedIn: SignedIn,
  val enabled: Boolean,
  val access: DeviceAccess,
  val journalWritable: Boolean,
  val localNetworkAllowed: Boolean,
  val link: ServerLink?,
  val network: NetworkKind,
  val rules: NetworkRules,
  /** The core does not know yet what the server has. */
  val checking: Boolean,
  val held: Boolean,
  val serverTrouble: Boolean,
  val quotaFull: Boolean,
  /** The battery is low and no screen of the app is up. */
  val batteryLow: Boolean,
  val paused: Boolean = false,
  /** It should be charging and is not, and no screen of the app is up. */
  val notCharging: Boolean = false,
)

/** Null: nothing is in the way of a [kind] upload of [type]. */
fun globalReason(facts: GateFacts, kind: UploadKind, type: DeviceFileType): GlobalReason? {
  val automatic = kind == UploadKind.Automatic
  val fromLibrary = kind != UploadKind.Shared
  val link = facts.link
  return when {
    facts.signedIn == SignedIn.EndedByServer -> GlobalReason.SignedOutByServer
    facts.signedIn == SignedIn.No -> GlobalReason.SignedOut
    automatic && !facts.enabled -> GlobalReason.Off
    automatic && facts.paused -> GlobalReason.Paused
    fromLibrary && facts.access.media == MediaAccess.None -> GlobalReason.NoPhotoAccess
    fromLibrary && !facts.access.originals -> GlobalReason.NeedsLocation
    !facts.journalWritable -> GlobalReason.DeviceFull
    !facts.localNetworkAllowed -> GlobalReason.LocalNetworkNotAllowed
    link?.unverifiedNetwork != null -> GlobalReason.NetworkNotApproved
    facts.network == NetworkKind.None || link?.offline == true -> GlobalReason.Offline
    link?.notThisServer == true -> GlobalReason.NotThisServer
    link?.state == ServerState.Unreachable -> GlobalReason.ServerUnreachable
    automatic && facts.held -> GlobalReason.CannotReadServer
    automatic && facts.checking -> GlobalReason.Checking
    facts.serverTrouble -> GlobalReason.ServerTrouble
    facts.quotaFull -> GlobalReason.QuotaFull
    automatic && !facts.rules.allow(type, facts.network) -> GlobalReason.NoUnmeteredNetwork
    automatic && facts.batteryLow -> GlobalReason.BatteryLow
    automatic && facts.notCharging -> GlobalReason.NotCharging
    else -> null
  }
}

/** The same for everything: what neither photos nor videos get past. */
fun globalReason(facts: GateFacts, kind: UploadKind): GlobalReason? {
  val (photos, videos) = DeviceFileType.entries.map { globalReason(facts, kind, it) }
  return photos?.takeIf { videos != null }
}

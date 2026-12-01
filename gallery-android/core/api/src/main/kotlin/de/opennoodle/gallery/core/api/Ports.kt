package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.OutputStream

// The six ports of spec 4.1 and 4.10: operations and results, no rows, no SQL, no screen state. Each slice adds the
// operations it needs to the port it needs them on.

interface SessionPort {
  val state: StateFlow<SessionState>

  /** When [secret] cannot be kept, or the caller is cancelled, nobody is signed in. */
  suspend fun signIn(account: AccountKey, secret: SessionSecret): Session

  /**
   * Returns when the session's work has ended and every [SessionEndHook] has run. Fails when the token can neither be
   * removed nor destroyed; then the session goes on, rather than come back by itself at the next start.
   */
  suspend fun signOut()

  /**
   * The server answered 401 to a request of [session]. Does nothing unless [session] is the current one and the answer
   * came from a host already verified as this account's server: another machine at the local address proves nothing.
   */
  suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean)

  /**
   * Runs [work] as part of [session] and hands its result to [commit], which never starts once the session is over and
   * always finishes before sign-out wipes anything. What [work] sends goes through the server client, which sends nothing
   * to an address that has not answered as this account's server (`GET /users/me`) since it became the address.
   */
  suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome
}

enum class Outcome { Committed, Dropped }

@Serializable
enum class SessionEnd { SignedOut, Expired, Replaced }

/** What a session's end may clear (spec 4.4, rule 9). What the user chose is not in it, whoever signs in next. */
enum class AccountData {
  Token, Cookies, RemoteTables, Pin, WidgetCredentials, EndpointSwitching, BackupSwitch, Caches,

  /** Belong to the account and wait for it. */
  AlbumChoices, DeviceAlbumLinks, Journal,

  /** Belong to the device. */
  Hashes, ServerAddress, Headers, Certificate,
}

/** An [SessionEndHook] clears only what this says. After a 401 backup stays on, for the same account to resume. */
val SessionEnd.clears: Set<AccountData>
  get() = buildSet {
    addAll(listOf(AccountData.Token, AccountData.Cookies, AccountData.RemoteTables, AccountData.Pin, AccountData.WidgetCredentials, AccountData.Caches))
    if (this@clears != SessionEnd.Expired) addAll(listOf(AccountData.EndpointSwitching, AccountData.BackupSwitch))
  }

/**
 * Clears one thing that belongs to [account] after its work has stopped, if the reason [clears] it. May run again for the
 * same end.
 */
fun interface SessionEndHook {
  suspend fun onEnd(account: AccountKey, reason: SessionEnd)
}

/**
 * What a session needs to talk to its server. [endpoint] ends in `/api` and may hold the user name and password of a proxy.
 * [origins] are the servers the user confirmed as this account's; nothing else ever becomes its address. [verified] says
 * where one of them answered as this account's server: an origin alone for https, with the network for plain http.
 */
@Serializable
data class SessionSecret(
  val endpoint: String,
  val token: String,
  val user: SignedInUser,
  val origins: Set<String> = emptySet(),
  val verified: Set<String> = emptySet(),
) {
  override fun toString() = "SessionSecret(…)"
}

@Serializable
data class SignedInUser(val name: String, val email: String, val isAdmin: Boolean = false)

/** A header the user wants on every request to the server, for a proxy in front of it. */
@Serializable
data class CustomHeader(val name: String, val value: String) {
  override fun toString() = "CustomHeader($name)"
}

/**
 * How this device reaches servers. Survives sign-out and can be changed before sign-in. Headers and certificate belong to
 * one server each, by its origin (scheme, host and port), and are shown to no other.
 */
interface ConnectionSettings {
  /** Null for what is no address. */
  fun originOf(address: String): String?

  /** By origin. */
  val headers: StateFlow<Map<String, List<CustomHeader>>>

  suspend fun setHeaders(origin: String, headers: List<CustomHeader>)

  /** Null when the user has chosen none. */
  val certificate: StateFlow<ClientCertificate?>

  /** A PKCS12 file. False when it, or its password, is wrong. */
  suspend fun importCertificate(origin: String, pkcs12: ByteArray, password: String): Boolean

  /** One installed in Android, by the name Android's own picker returned. */
  suspend fun useInstalledCertificate(origin: String, alias: String)

  suspend fun removeCertificate()
}

@Serializable
data class ClientCertificate(val name: String, val installed: Boolean, val origin: String = "")

enum class LogLevel { Debug, Info, Warning, Error }

/** The app's own log. Every line is redacted before anyone sees it. */
interface AppLog {
  val level: StateFlow<LogLevel>

  suspend fun setLevel(level: LogLevel)

  /** The newest [limit] lines, oldest first. */
  suspend fun read(limit: Int): List<String>

  /** Everything, with the app, the device and why the app last ended on top. */
  suspend fun export(to: OutputStream)

  suspend fun clear()
}

/** Remembers the session across process death. A [load] that cannot read the secret leaves it out. */
interface SessionStore {
  suspend fun load(): StoredSession

  /** A session without a secret has none on disk either, before anything else is written. */
  suspend fun save(stored: StoredSession)

  /** Works where [save] does not, such as on a full disk. The next [load] knows that the session ended, and why. */
  suspend fun destroySecret(reason: SessionEnd)
}

/**
 * [lastGeneration] outlives the session, so a generation is never handed out twice. [unfinished] is a session whose hooks
 * have not all run; the process may have died between them.
 */
data class StoredSession(
  val state: SessionState = SessionState.SignedOut,
  val lastGeneration: Long = 0,
  val unfinished: UnfinishedEnd? = null,
  /** Null unless the session is active. */
  val secret: SessionSecret? = null,
)

@Serializable
data class UnfinishedEnd(val account: AccountKey, val reason: SessionEnd)

/** Whether the server answers. Being online without it is [Unreachable] too (spec 4.12). */
enum class ServerState { Unknown, Reachable, Unreachable }

/** The address behind the session, as screens may know it. */
data class ServerLink(
  val address: String,
  val state: ServerState = ServerState.Unknown,
  /** The device has no network at all. */
  val offline: Boolean = false,
  /** Something answers at the address, but not as this account's server. Nothing is sent to it. */
  val notThisServer: Boolean = false,
  /**
   * The address is a plain http one on a private network, and this network is new. Nothing is sent before the user says
   * yes, which counts for this network alone.
   */
  val unverifiedNetwork: UnverifiedNetwork? = null,
) {
  val isAvailable: Boolean get() = state != ServerState.Unreachable && !notThisServer && unverifiedNetwork == null
}

/** Which network a question is about. */
data class UnverifiedNetwork(val id: String) {
  override fun toString() = "UnverifiedNetwork"
}

/** Albums, spaces, people. Slice 17; spaces and what goes into them 18 and 19. */
interface CollectionsPort {
  /** Every photo has to be the viewer's, see [spaceTargets]. */
  suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>): MutationResult

  suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>): SpaceRemoval
}

/** What removing photos from a space did. [albums] hold those [kept]: empty when a library does, null when it is not known. */
class SpaceRemoval(val removed: List<RemoteId>, val kept: Int, val albums: List<String>?)

/** What is known to be here of what the server has. */
data class SyncStatus(
  val isRunning: Boolean = false,
  /** Lines stored by the running sync. */
  val received: Int = 0,
  /** When a whole stream had last arrived, in this session (epoch milliseconds). Null: what is missing may only not be here yet. */
  val completedAt: Long? = null,
  /** Parts of the server's data this version cannot read. They wait on the server for one that can: update the app. */
  val held: Set<String> = emptySet(),
  /** One of [held] decides which of the user's own photos the server has, so nothing is planned for backup. */
  val holdsBackup: Boolean = false,
  /** Why the last sync did not finish. Null while one runs and after one that did. */
  val error: AppError? = null,
)

interface SyncStatusPort {
  val status: StateFlow<SyncStatus>

  /** The signed-in user's preferences, as last synced. Null while nobody is signed in or none have arrived. */
  val preferences: Flow<UserPreferences?>

  /** Assets whose edit the server has finished, once that is stored. For the editor that waits for it. */
  val edited: Flow<RemoteId>

  /** Waits for the running sync, or for one it starts. True when a whole stream arrived, see [SyncStatus.held]. */
  suspend fun sync(): Boolean

  /** Something changed on the server. Syncs soon, and once more when a sync is running. */
  fun request()

  /** Everything again: the server and this device disagree. What is here stays visible meanwhile. */
  suspend fun resync(): Boolean
}

/** What the user chose on the server (4.4, rule 10). A part the server does not know has the server's default. */
data class UserPreferences(
  val folders: Boolean = false,
  val memories: Boolean = true,
  val people: Boolean = true,
  val minimumFaces: Int = 3,
  val ratings: Boolean = false,
  val sharedLinks: Boolean = true,
  val tags: Boolean = false,
  val avatarColor: String = "primary",
)

/** Small documents of the server's, kept across restarts, so that a start without it knows what it can do. */
interface ServerCache {
  suspend fun read(account: AccountKey, key: String): String?

  suspend fun write(account: AccountKey, key: String, value: String)

  suspend fun clear(account: AccountKey)
}

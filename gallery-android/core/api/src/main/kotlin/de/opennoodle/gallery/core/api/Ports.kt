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

  /** When [secret] cannot be kept, nobody is signed in and this fails. */
  suspend fun signIn(account: AccountKey, secret: SessionSecret): Session

  /** Returns when the session's work has ended and every [SessionEndHook] has run. */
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

/** Clears one thing that belongs to [account] (tables, token, widget credentials) after its work has stopped. */
fun interface SessionEndHook {
  suspend fun onEnd(account: AccountKey, reason: SessionEnd)
}

/**
 * What a session needs to talk to its server. [endpoint] ends in `/api` and may hold the user name and password of a proxy.
 * [verifiedOn] is the network on which [endpoint] last answered as this account's server, see `ServerConnection`.
 */
@Serializable
data class SessionSecret(
  val endpoint: String,
  val token: String,
  val user: SignedInUser,
  val verifiedOn: String? = null,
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

/** How this device reaches servers. Survives sign-out and can be changed before sign-in. */
interface ConnectionSettings {
  val headers: StateFlow<List<CustomHeader>>

  suspend fun setHeaders(headers: List<CustomHeader>)

  /** Null when the user has chosen none. */
  val certificate: StateFlow<ClientCertificate?>

  /** A PKCS12 file. False when it, or its password, is wrong. */
  suspend fun importCertificate(pkcs12: ByteArray, password: String): Boolean

  /** One installed in Android, by the name Android's own picker returned. */
  suspend fun useInstalledCertificate(alias: String)

  suspend fun removeCertificate()
}

@Serializable
data class ClientCertificate(val name: String, val installed: Boolean)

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

/** Remembers the session across process death. A [load] that cannot read the secret ends the session instead. */
interface SessionStore {
  suspend fun load(): StoredSession

  suspend fun save(stored: StoredSession)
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
) {
  val isAvailable: Boolean get() = state != ServerState.Unreachable && !notThisServer
}

/** Scopes, snapshots, details in batches. Slice 13. */
interface TimelinePort

/** Favorite, archive, trash and the rest. Slice 16. */
interface AssetMutationsPort

/** Albums, spaces, people. Slice 17. */
interface CollectionsPort

/** Device albums, rows and hashes. Slice 7. */
interface DeviceCatalogPort

/** What is known to be here of what the server has. */
data class SyncStatus(
  val isRunning: Boolean = false,
  /** Lines stored by the running sync. */
  val received: Int = 0,
  /** When everything had last arrived, in this session (epoch milliseconds). Null: what is missing may only not be here yet. */
  val completedAt: Long? = null,
  /** Why the last sync did not finish. Null while one runs and after one that did. */
  val error: AppError? = null,
)

interface SyncStatusPort {
  val status: StateFlow<SyncStatus>

  /** The signed-in user's preferences, as last synced. Null while nobody is signed in or none have arrived. */
  val preferences: Flow<UserPreferences?>

  /** Assets whose edit the server has finished, once that is stored. For the editor that waits for it. */
  val edited: Flow<RemoteId>

  /** Waits for the running sync, or for one it starts. False when that did not end with everything here. */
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

package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.ServerAddress
import de.opennoodle.gallery.core.http.forDisplay
import de.opennoodle.gallery.core.http.inAscii
import de.opennoodle.gallery.core.http.isLoopback
import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A server that answered. What is written of it holds no secret: a proxy's user name and password stay in memory, and are
 * [lost][isIncomplete] with it.
 */
@Serializable
class FoundServer internal constructor(
  internal val endpoint: String,
  val address: String,
  val isPlainHttp: Boolean,
  val facts: ServerFacts,
  private val hasUserInfo: Boolean = false,
  @Transient internal val secretEndpoint: String? = null,
) {
  /** For screens and their tests. [ServerSignIn] makes the ones that work. */
  constructor(endpoint: String, address: String, isPlainHttp: Boolean, facts: ServerFacts) :
    this(endpoint, address, isPlainHttp, facts, false, null)

  /** It came back from saved state without the proxy's password; the address has to be typed again. */
  val isIncomplete: Boolean get() = hasUserInfo && secretEndpoint == null

  /** With user name and password. */
  internal val url: HttpUrl get() = (secretEndpoint ?: endpoint).toHttpUrl()

  /**
   * Plain http that others on the network could read: not this device's own address, which nothing leaves (the warning used to say so for
   * 127.0.0.1).
   */
  val isExposed: Boolean get() = isPlainHttp && endpoint.toHttpUrlOrNull()?.isLoopback != true

  internal fun with(facts: ServerFacts) = FoundServer(endpoint, address, isPlainHttp, facts, hasUserInfo, secretEndpoint)

  companion object {
    internal fun of(url: HttpUrl, facts: ServerFacts = ServerFacts()): FoundServer {
      val clean = url.newBuilder().username("").password("").build()
      return FoundServer("$clean", url.forDisplay(), !url.isHttps, facts, url != clean, "$url")
    }
  }
}

sealed interface FindResult {
  data class Found(val server: FoundServer) : FindResult

  /** The address sends to [to]. Nothing was sent there. */
  data class Redirects(val from: String, val to: String) : FindResult

  data class Failed(val reason: Reason) : FindResult

  enum class Reason { InvalidAddress, Unreachable, Handshake, NotAServer }
}

sealed interface SignInResult {
  data object SignedIn : SignInResult

  /** Signed in only as far as to change the password, which ends at sign-in again. */
  class MustChangePassword(val pending: PendingPassword) : SignInResult

  /** The user stopped at the identity provider. */
  data object Cancelled : SignInResult

  /** The user is known from another address, and only the user can say whether it is the same server. */
  class SameServer(val pending: PendingAccount) : SignInResult

  /** An OAuth answer to something this app did not ask. Nothing happened. */
  data object NotOurs : SignInResult

  data class Failed(val error: AppError) : SignInResult
}

class PendingPassword(internal val server: FoundServer, internal val token: String, val name: String, internal val place: String? = null)

/** Signed in, and waiting to know whose data it is. */
class PendingAccount internal constructor(
  val address: String,
  val user: String,
  internal val complete: suspend (sameServer: Boolean) -> SignInResult,
  internal val forget: suspend () -> Unit,
) {
  /** For screens and their tests. */
  constructor(address: String, user: String) : this(address, user, { SignInResult.SignedIn }, { })
}

sealed interface OAuthStart {
  /** [url] is the page to open. The rest of the attempt is kept, sealed, until it ends. */
  data class Ready(val url: String) : OAuthStart

  data object Disabled : OAuthStart

  data class Failed(val error: AppError) : OAuthStart
}

/** Getting a session, and giving it back. Nothing here touches the session there is until a new one is complete. */
interface SignIn {
  val session: SessionPort

  /** Where the last sign-in went, to start from. */
  val lastServer: StateFlow<String?>

  fun isAddress(text: String): Boolean

  /** The address would carry the proxy's password or custom headers without encryption. */
  fun exposesSecrets(text: String): Boolean

  /** The address is on the network this phone is on, which Android 17 asks the user about. May ask a name server. */
  suspend fun isLocal(text: String): Boolean

  suspend fun find(text: String): FindResult

  /** Reads again what could not be read. */
  suspend fun refresh(server: FoundServer): FoundServer

  suspend fun findDemo(): FindResult

  suspend fun withPassword(server: FoundServer, email: String, password: String): SignInResult

  suspend fun withDemo(server: FoundServer): SignInResult

  suspend fun startOAuth(server: FoundServer): OAuthStart

  /**
   * An attempt is under way, perhaps since before this process; null until that is known. Whatever signs in or out ends it,
   * and its answer, if one still comes, is nobody's.
   */
  val awaitsBrowser: StateFlow<Boolean?>

  /** [callback] is the whole URL the browser came back with. */
  suspend fun finishOAuth(callback: String): SignInResult

  suspend fun cancelOAuth()

  suspend fun answerSameServer(pending: PendingAccount, same: Boolean): SignInResult

  /** Gives up [pending]; nobody is signed in. */
  suspend fun forget(pending: PendingAccount)

  /** Null when it worked. */
  suspend fun changePassword(pending: PendingPassword, current: String, new: String): AppError?

  /** Gives up [pending] without changing anything. */
  suspend fun forget(pending: PendingPassword)

  /** Works without the server; the server is told if it can be. False when the token could not be removed from this device. */
  suspend fun signOut(): Boolean

  companion object {
    /** [address] as it may be shown and saved, by the parser that decides where it goes. Empty for what is no address (yet). */
    fun withoutPassword(address: String): String {
      val url = ServerAddress.parse(address)?.url ?: return ""
      val isBare = url.username.isEmpty() && url.password.isEmpty()
      // "name:1234#word@host": what the parser took for a port may be a password with a "#", "/" or "?" in it.
      if (isBare && '@' in address && portlike.containsMatchIn(address)) return ""
      if (isBare && address.none { it == '?' || it == '#' }) return address
      return url.newBuilder().username("").password("").build().toString().removeSuffix("/")
    }

    /** [address] as a question names it, so that no letter in it is taken for another. Empty for what is no address. */
    fun inAscii(address: String): String = ServerAddress.parse(address)?.url?.inAscii().orEmpty()

    private val portlike = Regex("""^\s*([A-Za-z]+://)?[^/?#@\\]*:\d""")

    const val DEMO = "https://demo.opennoodle.de"

    /**
     * What every identity provider has registered. Branding also registers `de.opennoodle.gallery`, for the Flutter app
     * alone (`specs/2026-07-13-oauth-mobile-callback-dual-scheme.md`).
     */
    const val CALLBACK_SCHEME = "app.immich"
    const val CALLBACK = "$CALLBACK_SCHEME:///oauth-callback"
  }
}

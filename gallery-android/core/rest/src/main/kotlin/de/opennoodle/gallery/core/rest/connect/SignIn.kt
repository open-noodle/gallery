package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** A server that answered. Its endpoint may hold a proxy's password, so it never shows in text. */
@Serializable
class FoundServer internal constructor(internal val endpoint: String, val address: String, val isPlainHttp: Boolean, val facts: ServerFacts) {
  internal fun with(facts: ServerFacts) = FoundServer(endpoint, address, isPlainHttp, facts)

  override fun toString() = "FoundServer($facts)"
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

  data class Failed(val error: AppError) : SignInResult
}

class PendingPassword internal constructor(internal val server: FoundServer, internal val token: String, val name: String)

@Serializable
class OAuthRequest internal constructor(val url: String, internal val state: String, internal val verifier: String)

sealed interface OAuthStart {
  class Ready(val request: OAuthRequest) : OAuthStart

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

  suspend fun find(text: String): FindResult

  /** Reads again what could not be read. */
  suspend fun refresh(server: FoundServer): FoundServer

  suspend fun findDemo(): FindResult

  suspend fun withPassword(server: FoundServer, email: String, password: String): SignInResult

  suspend fun withDemo(server: FoundServer): SignInResult

  suspend fun startOAuth(server: FoundServer): OAuthStart

  /** [callback] is the whole URL the browser came back with. */
  suspend fun finishOAuth(server: FoundServer, request: OAuthRequest, callback: String): SignInResult

  /** Null when it worked. */
  suspend fun changePassword(pending: PendingPassword, current: String, new: String): AppError?

  /** Gives up [pending] without changing anything. */
  suspend fun forget(pending: PendingPassword)

  /** Works without the server; the server is told if it can be. */
  suspend fun signOut()

  companion object {
    /**
     * What every identity provider has registered. Branding also registers `de.opennoodle.gallery`, for the Flutter app
     * alone (`specs/2026-07-13-oauth-mobile-callback-dual-scheme.md`).
     */
    const val CALLBACK_SCHEME = "app.immich"
    const val CALLBACK = "$CALLBACK_SCHEME:///oauth-callback"
  }
}

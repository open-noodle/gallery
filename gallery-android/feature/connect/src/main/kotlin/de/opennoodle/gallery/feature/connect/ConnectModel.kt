package de.opennoodle.gallery.feature.connect

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.ServerKind as Kind
import de.opennoodle.gallery.core.rest.connect.AppVersions
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.FoundServer
import de.opennoodle.gallery.core.rest.connect.OAuthStart
import de.opennoodle.gallery.core.rest.connect.PendingAccount
import de.opennoodle.gallery.core.rest.connect.PendingPassword
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.core.rest.connect.SignIn
import de.opennoodle.gallery.core.rest.connect.SignInResult
import de.opennoodle.gallery.core.rest.connect.VersionMismatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** What the user is asked before going on. */
sealed interface Question {
  /** Null when nothing was typed yet but an address. */
  data class PlainHttp(val server: String) : Question

  /** Said before Android asks whether the app may reach the local network, where the server is. */
  data object LocalNetwork : Question

  data class Redirect(val from: String, val to: String) : Question

  /** [user] signed in at another address before. */
  data class SameServer(val address: String, val user: String) : Question
}

sealed interface Problem {
  data class Find(val reason: FindResult.Reason) : Problem
  data object EmptyAddress : Problem

  /** The server refused; [message] is its own wording. */
  data class Refused(val message: String?) : Problem
  data object Unreachable : Problem

  /** No answer, from a server on a network that Android keeps the app from. */
  data object LocalNetwork : Problem
  data object WrongPassword : Problem
  data object Demo : Problem
  data object OAuthOff : Problem
  data object OAuthUnreachable : Problem
  data class OAuth(val message: String?) : Problem
  data object NoBrowser : Problem
  data object NotSaved : Problem
  data class PasswordNotChanged(val message: String?) : Problem
}

enum class Busy { Find, Password, OAuth, Demo, ChangePassword }

enum class InvalidEmail { LeadingSpace, TrailingSpace, NoEmail }

/** What is worth knowing about a server before signing in to it. */
enum class ServerKind {
  Same,

  /** A Gallery that came before this app: it works, without what came later. */
  Older,

  /** Stock Immich: it works, without what only Gallery has. */
  Immich,
}

sealed interface Step {
  data object Address : Step

  data class Login(
    val address: String,
    val password: Boolean,
    /** The server's own wording for its button; null without OAuth. */
    val oauth: String?,
    val message: String?,
    val mismatch: VersionMismatch?,
    /** The server did not say how it signs in. */
    val unknown: Boolean,
    val kind: ServerKind = ServerKind.Same,
    val version: String? = null,
  ) : Step

  data class ChangePassword(val name: String) : Step
}

data class ConnectState(
  val address: String,
  val email: String,
  val step: Step = Step.Address,
  val busy: Busy? = null,
  val problem: Problem? = null,
  val question: Question? = null,
  val passwordChanged: Boolean = false,
)

/**
 * The sign-in form. Address, e-mail and step survive the process; no password does, neither the user's nor a proxy's. A
 * running OAuth attempt is [SignIn]'s to keep.
 */
class ConnectModel(
  private val saved: SavedStateHandle,
  private val signIn: Deferred<SignIn>,
  /** For the warning. */
  private val speaks: AppVersions,
  scope: CoroutineScope? = null,
  /** Android lets the app reach the local network. */
  private val localNetworkAllowed: () -> Boolean = { true },
) : ViewModel() {
  private val scope = scope ?: viewModelScope

  /** The page's intro plays once while the app runs: kept here through rotations, and not saved. */
  val intro = Intro()
  private var server: FoundServer? =
    saved.get<String>(SERVER)?.let { json.decodeFromString(FoundServer.serializer(), it) }?.takeUnless { it.isIncomplete }
  private var pending: PendingPassword? = null
  private var account: PendingAccount? = null
  private var work: Job? = null
  private var allowedPlain: String? = saved[PLAIN]
  private var whenAllowed: (() -> Unit)? = null

  private val current = MutableStateFlow(
    ConnectState(saved[ADDRESS] ?: "", saved[EMAIL] ?: "", server?.let(::login) ?: Step.Address),
  )
  val state: StateFlow<ConnectState> = current.asStateFlow()

  private val browser = Channel<String>(Channel.CONFLATED)

  /** An answer from a browser is waited for. Null until that is known. */
  val awaitsBrowser: Flow<Boolean?> = flow { emitAll(signIn.await().awaitsBrowser) }

  /** Pages to open for OAuth. */
  val pages: Flow<String> = browser.receiveAsFlow()

  init {
    if (saved.get<String>(ADDRESS) == null) {
      this.scope.launch {
        val last = signIn.await().lastServer.value ?: return@launch
        if (current.value.address.isEmpty()) setAddress(last)
      }
    }
  }

  fun setAddress(text: String) {
    saved[ADDRESS] = SignIn.withoutPassword(text)
    current.update { it.copy(address = text, problem = null) }
  }

  fun setEmail(text: String) {
    saved[EMAIL] = text
    current.update { it.copy(email = text, problem = null) }
  }

  fun emailError(): InvalidEmail? = emailError(current.value.email)

  fun find() {
    val text = current.value.address
    if (text.isBlank()) return problem(Problem.EmptyAddress)
    start(Busy.Find) { signIn ->
      if (!signIn.isAddress(text)) return@start problem(Problem.Find(FindResult.Reason.InvalidAddress))
      if (signIn.exposesSecrets(text) && allowedPlain != text) return@start ask(Question.PlainHttp(SignIn.inAscii(text))) {
        allow(text)
        find()
      }
      if (!localNetworkAllowed() && signIn.isLocal(text)) return@start ask(Question.LocalNetwork) { start(Busy.Find) { search(it, text, local = true) } }
      search(signIn, text, local = false)
    }
  }

  /** Also after a no: a VPN may lead there all the same. */
  private suspend fun search(signIn: SignIn, text: String, local: Boolean) {
    val result = signIn.find(text)
    val kept = result == FindResult.Failed(FindResult.Reason.Unreachable) && local && !localNetworkAllowed()
    if (kept) problem(Problem.LocalNetwork) else found(result)
  }

  fun password(password: String) {
    val server = server ?: return
    val email = current.value.email
    if (emailError() != null) return
    overHttp(server) {
      start(Busy.Password) { it.withPassword(server, email, password).let { result -> finish(result, Problem.WrongPassword) } }
    }
  }

  fun demo() = start(Busy.Demo) { signIn ->
    val server = (signIn.findDemo() as? FindResult.Found)?.server ?: return@start problem(Problem.Demo)
    when (val result = signIn.withDemo(server)) {
      SignInResult.SignedIn -> reset()
      is SignInResult.SameServer -> finish(result, Problem.Demo)
      else -> problem(Problem.Demo)
    }
  }

  fun oauth() {
    val server = server ?: return
    overHttp(server) {
      start(Busy.OAuth) { signIn ->
        when (val start = signIn.startOAuth(server)) {
          is OAuthStart.Ready -> {
            browser.send(start.url)
          }
          OAuthStart.Disabled -> problem(Problem.OAuthOff)
          is OAuthStart.Failed -> problem(if (start.error.isSilence) Problem.Unreachable else Problem.OAuthUnreachable)
        }
      }
    }
  }

  /**
   * [callback] is null when the browser was closed; the answer may still come. One that is not ours, whoever sent it,
   * changes nothing.
   */
  fun oauthAnswered(callback: String?) {
    if (callback == null) return
    scope.launch {
      val result = signIn.await().finishOAuth(callback)
      if (result == SignInResult.NotOurs) return@launch
      work?.cancel()
      current.update { it.copy(busy = null, problem = null) }
      finish(result, Problem.OAuth(null))
    }
  }

  fun noBrowser() {
    endOAuth()
    problem(Problem.NoBrowser)
  }

  private fun endOAuth() {
    scope.launch { signIn.await().run { if (awaitsBrowser.value == true) cancelOAuth() } }
  }

  /** Reads how the server signs in, if that failed. */
  fun retryOptions() {
    val server = server ?: return
    start(Busy.Find) { show(it.refresh(server)) }
  }

  fun changePassword(currentPassword: String, newPassword: String) {
    val pending = pending ?: return
    start(Busy.ChangePassword) { signIn ->
      when (val error = signIn.changePassword(pending, currentPassword, newPassword)) {
        null -> {
          this.pending = null
          current.update { it.copy(step = server?.let(::login) ?: Step.Address, passwordChanged = true) }
        }
        else -> problem(if (error.isSilence) Problem.Unreachable else Problem.PasswordNotChanged((error as? AppError.Validation)?.message))
      }
    }
  }

  /** False on the first step, where back leaves the app. */
  fun back(): Boolean {
    // What was asked is no question any more.
    if (current.value.question is Question.PlainHttp || current.value.question == Question.LocalNetwork) {
      dismiss()
      return true
    }
    work?.cancel()
    when (current.value.step) {
      Step.Address -> return false
      is Step.Login -> {
        server = null
        saved.remove<String>(SERVER)
        endOAuth()
        current.update { it.copy(step = Step.Address, busy = null, problem = null, passwordChanged = false) }
      }
      is Step.ChangePassword -> {
        pending?.let { given -> scope.launch { signIn.await().forget(given) } }
        pending = null
        current.update { it.copy(step = server?.let(::login) ?: Step.Address, busy = null, problem = null) }
      }
    }
    return true
  }

  /** To [Question.LocalNetwork] the answer is Android's, and the search goes on after either. */
  fun answer(yes: Boolean) {
    val question = current.value.question ?: return
    current.update { it.copy(question = null) }
    val then = whenAllowed.also { whenAllowed = null }
    if (question is Question.SameServer) {
      val given = account ?: return
      account = null
      return start(Busy.Password) { finish(it.answerSameServer(given, yes), Problem.NotSaved) }
    }
    if (question == Question.LocalNetwork) return then?.invoke() ?: Unit
    if (!yes) return
    when (question) {
      is Question.PlainHttp -> then?.invoke()
      is Question.Redirect -> {
        setAddress(question.to)
        find()
      }
      Question.LocalNetwork, is Question.SameServer -> Unit
    }
  }

  /** Neither yes nor no. */
  fun dismiss() {
    whenAllowed = null
    current.update { it.copy(question = null) }
    account?.let { given -> scope.launch { signIn.await().forget(given) } }
    account = null
  }

  private fun overHttp(server: FoundServer, then: () -> Unit) {
    if (!server.isExposed || allowedPlain == server.address) return then()
    ask(Question.PlainHttp(SignIn.inAscii(server.address))) {
      allow(server.address)
      then()
    }
  }

  private fun allow(address: String) {
    allowedPlain = address
    saved[PLAIN] = SignIn.withoutPassword(address)
  }

  private fun ask(question: Question, then: (() -> Unit)? = null) {
    whenAllowed = then
    current.update { it.copy(question = question) }
  }

  private fun found(result: FindResult) = when (result) {
    is FindResult.Found -> show(result.server)
    is FindResult.Redirects -> ask(Question.Redirect(result.from, result.to))
    is FindResult.Failed -> problem(Problem.Find(result.reason))
  }

  private fun show(found: FoundServer) {
    server = found
    saved[SERVER] = json.encodeToString(FoundServer.serializer(), found)
    current.update { it.copy(step = login(found), passwordChanged = false) }
  }

  private fun login(server: FoundServer): Step.Login {
    val features = server.facts.features
    val config = server.facts.config
    return Step.Login(
      address = server.address,
      // Not read is not off: a password can always be tried.
      password = features?.passwordLogin ?: true,
      oauth = if (features?.oauth == true) config?.shownOAuthButton?.ifEmpty { null } ?: "OAuth" else null,
      message = config?.shownLoginMessage?.ifEmpty { null },
      mismatch = VersionMismatch.of(server.facts, speaks),
      unknown = features == null,
      kind = kind(server),
      version = server.facts.version?.toString().takeIf { kind(server) == ServerKind.Older },
    )
  }

  private fun kind(server: FoundServer): ServerKind {
    val version = server.facts.version
    val mine = speaks.of(server.facts)
    return when {
      server.facts.features == null || version == null -> ServerKind.Same
      server.facts.kind == Kind.Stock -> ServerKind.Immich
      version < mine && version.differenceTo(mine) in setOf(ServerVersion.Part.Major, ServerVersion.Part.Minor) -> ServerKind.Older
      else -> ServerKind.Same
    }
  }

  private fun finish(result: SignInResult, refused: Problem) {
    // Only one can wait; the token of the other is given back.
    if (result is SignInResult.SignedIn || result is SignInResult.SameServer || result is SignInResult.MustChangePassword) giveBack()
    when (result) {
      SignInResult.SignedIn -> reset()
      SignInResult.Cancelled, SignInResult.NotOurs -> Unit
      is SignInResult.SameServer -> {
        account = result.pending
        ask(Question.SameServer(result.pending.address, result.pending.user))
      }
      is SignInResult.MustChangePassword -> {
        pending = result.pending
        current.update { it.copy(step = Step.ChangePassword(result.pending.name), passwordChanged = false) }
      }
      is SignInResult.Failed -> problem(
        when (val error = result.error) {
          AppError.Unauthorized -> refused
          is AppError.Validation -> if (refused is Problem.OAuth) Problem.OAuth(error.message) else Problem.Refused(error.message)
          is AppError.Bug -> Problem.NotSaved
          else -> if (error.isSilence) Problem.Unreachable else refused
        },
      )
    }
  }

  private fun giveBack() {
    val (first, second) = account to pending
    account = null
    pending = null
    first?.let { scope.launch { signIn.await().forget(it) } }
    second?.let { scope.launch { signIn.await().forget(it) } }
  }

  private val AppError.isSilence get() = this == AppError.Offline || this == AppError.Unreachable || this == AppError.LocalNetworkNotAllowed

  /** Signed in: the next time this form is needed it starts over. */
  private fun reset() {
    server = null
    pending = null
    account = null
    listOf(SERVER, EMAIL, ADDRESS, PLAIN).forEach { saved.remove<String>(it) }
    current.value = ConnectState(SignIn.withoutPassword(current.value.address), "")
  }

  private fun problem(problem: Problem) = current.update { it.copy(problem = problem) }

  /** One thing at a time; a second tap does nothing. */
  private fun start(busy: Busy, block: suspend (SignIn) -> Unit) {
    if (current.value.busy != null) return
    current.update { it.copy(busy = busy, problem = null) }
    work = scope.launch {
      try {
        block(signIn.await())
      } finally {
        current.update { if (it.busy == busy) it.copy(busy = null) else it }
      }
    }
  }

  companion object {
    private const val ADDRESS = "connect.address"
    private const val EMAIL = "connect.email"
    private const val SERVER = "connect.server"
    private const val PLAIN = "connect.plain"
    private val json = Json { ignoreUnknownKeys = true }

    fun emailError(email: String): InvalidEmail? = when {
      email.isEmpty() -> null
      email.endsWith(' ') -> InvalidEmail.TrailingSpace
      email.startsWith(' ') -> InvalidEmail.LeadingSpace
      ' ' in email || '@' !in email -> InvalidEmail.NoEmail
      else -> null
    }
  }
}

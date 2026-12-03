package de.opennoodle.gallery.core.rest.locked

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.http.ServerJson
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.bool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** [hasPassword]: the account has one, and only that resets a forgotten PIN. */
data class PinFacts(val hasPin: Boolean, val hasPassword: Boolean)

sealed interface PinAnswer {
  data object Done : PinAnswer

  /** The PIN, or the password, is another one. The server takes any number of tries and says nothing else about them. */
  data object Wrong : PinAnswer

  /** There is none (any more): it was reset elsewhere. */
  data object NoPin : PinAnswer

  /** There is one already: it was made elsewhere. */
  data object HasPin : PinAnswer

  data class Failed(val error: AppError) : PinAnswer
}

/**
 * The photos that only the PIN shows. Open is a thing of this process: it begins closed, also where the server still takes the
 * session for elevated, and only the PIN opens it.
 */
interface LockedFolder {
  val isOpen: StateFlow<Boolean>

  /** Fails with [AppException]; [AppError.Unsupported] for a server that has no such folder. */
  suspend fun facts(): PinFacts

  suspend fun create(pin: String): PinAnswer
  suspend fun change(pin: String, to: String): PinAnswer

  /** Takes the PIN away, with the password of the account, and locks every session of the user's. */
  suspend fun reset(password: String): PinAnswer

  /** Goes on whatever becomes of the caller. [isOpen] when it is done, unless it was [close]d meanwhile. */
  suspend fun open(pin: String): PinAnswer

  /** At once here. The server is told as soon as it can be, also after this process has died. */
  fun close()

  /** Somebody is using it. */
  fun touched()

  /** Something in it could not be had: the server may have closed it. */
  fun check()

  /** The server is told to lock when this has ended, or a while later. */
  fun during(work: Job)
}

const val PIN_LENGTH = 6

/** What the server takes for one. */
fun isPin(text: String) = text.length == PIN_LENGTH && text.all { it in '0'..'9' }

/** Outlives the process: the server may take the session for elevated. Holds no secret. */
interface OpenMark {
  suspend fun isSet(): Boolean
  suspend fun set(open: Boolean)
}

class LockedTiming(
  /** As long as the server elevates a session, which every later request may prolong: here nobody has touched the folder for this long. */
  val idle: Duration = 15.minutes,
  /** The server ends it by itself when it was asked for nothing. While the folder is in use, it is. */
  val check: Duration = 4.minutes,
  val retry: Duration = 30.seconds,
  /** For what was begun inside. */
  val hold: Duration = 10.seconds,
)

/** [call] answers with the body or fails with [AppException]. [now] in milliseconds that only go on. */
class LiveLockedFolder(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  link: Flow<ServerLink?>,
  private val mark: OpenMark,
  private val now: () -> Long,
  private val timing: LockedTiming = LockedTiming(),
  private val log: (String, AppError) -> Unit = { _, _ -> },
  private val call: suspend (Session, ApiRequest) -> String,
) : LockedFolder {
  private val opened = MutableStateFlow(false)
  override val isOpen: StateFlow<Boolean> = opened.asStateFlow()

  private val lock = Any()

  /** Counts closings: what was asked for before one does not open after it. Guarded by [lock]. */
  private var closings = 0L

  @Volatile private var touchedAt = now()

  /** One at a time, so that the server hears them in the order they were meant. */
  private val talk = Mutex()

  /** Whose elevation the server has to be told to end. */
  private val owed = MutableStateFlow<Session?>(null)
  private val busy = MutableStateFlow(0)

  init {
    scope.launch {
      var before: Session? = null
      sessions.state.map { (it as? SessionState.Active)?.session }.distinctUntilChanged().collect { session ->
        if (before != null) shut()
        before = session
        if (session != null && mark.isSet() && !opened.value) owed.value = session
      }
    }
    val isAvailable = link.map { it?.isAvailable == true }.distinctUntilChanged()
    // What cannot be loaded is not kept either, so there is nothing to see in it (4.12).
    scope.launch { isAvailable.filter { !it }.collect { close() } }
    scope.launch {
      combine(owed, isAvailable) { session, available -> session.takeIf { available } }.distinctUntilChanged().collectLatest { if (it != null) lockServer(it) }
    }
    scope.launch {
      opened.collectLatest { open ->
        while (open) {
          val rest = touchedAt + timing.idle.inWholeMilliseconds - now()
          if (rest <= 0) return@collectLatest close()
          delay(rest)
        }
      }
    }
    scope.launch {
      opened.collectLatest { open ->
        while (open) {
          delay(timing.check)
          ask()
        }
      }
    }
  }

  override suspend fun facts(): PinFacts {
    val session = active() ?: throw AppException(AppError.Unauthorized)
    val began = synchronized(lock) { closings }
    val answer = run(session, status()) { ServerJson.parseOrNull(it) as? JsonObject }
    // An elevation nobody here knows of, such as one of a process that died.
    if (answer.bool("isElevated") == true) synchronized(lock) { if (!opened.value && closings == began && owed.value == null) owed.value = session }
    return PinFacts(answer.bool("pinCode") ?: throw AppException(AppError.Unsupported), answer.bool("password") ?: false)
  }

  override suspend fun create(pin: String): PinAnswer = said("POST", PIN, "pinCode" to pin)

  override suspend fun change(pin: String, to: String): PinAnswer = said("PUT", PIN, "pinCode" to pin, "newPinCode" to to)

  override suspend fun reset(password: String): PinAnswer = scope.async {
    talk.withLock {
      tell("DELETE", PIN, "password" to password).also { answer ->
        if (answer != PinAnswer.Done) return@also
        shut()
        forget()
      }
    }
  }.await()

  override suspend fun open(pin: String): PinAnswer = scope.async {
    // Not even asked: the server would call it a mistake and not a wrong PIN.
    if (!isPin(pin)) return@async PinAnswer.Wrong
    val began = synchronized(lock) { closings }
    talk.withLock {
      val session = active() ?: return@async PinAnswer.Failed(AppError.Unauthorized)
      val wasMarked = mark.isSet()
      mark.set(true)
      val answer = tell("POST", listOf("auth", "session", "unlock"), "pinCode" to pin)
      when (answer) {
        PinAnswer.Done -> if (!opening(session, began)) owed.value = session
        // It may have heard it and only its answer was lost.
        is PinAnswer.Failed -> owed.value = session
        else -> if (!wasMarked) mark.set(false)
      }
      answer
    }
  }.await()

  private fun opening(session: Session, began: Long): Boolean = synchronized(lock) {
    if (closings != began || active() != session) return false
    touchedAt = now()
    owed.value = null
    opened.value = true
    true
  }

  override fun close() {
    if (shut()) owed.value = active()
  }

  /** True when it was open. */
  private fun shut(): Boolean = synchronized(lock) {
    closings++
    opened.value.also { opened.value = false }
  }

  override fun touched() {
    touchedAt = now()
  }

  override fun check() {
    if (opened.value) scope.launch { ask() }
  }

  override fun during(work: Job) {
    busy.update { it + 1 }
    work.invokeOnCompletion { busy.update { it - 1 } }
  }

  private suspend fun ask() {
    val session = active() ?: return
    val began = synchronized(lock) { closings }
    val elevated = try {
      run(session, status()) { body -> (ServerJson.parseOrNull(body) as? JsonObject)?.bool("isElevated") }
    } catch (e: AppException) {
      return log("status", e.error)
    }
    if (elevated == false && synchronized(lock) { closings == began }) close()
  }

  private suspend fun lockServer(session: Session) {
    withTimeoutOrNull(timing.hold) { busy.first { it == 0 } }
    while (true) {
      talk.withLock {
        if (opened.value || owed.value != session) return
        val answer = tell("POST", listOf("auth", "session", "lock"))
        if (answer !is PinAnswer.Failed) return forget()
        log("lock", answer.error)
      }
      delay(timing.retry)
    }
  }

  private suspend fun forget() {
    mark.set(false)
    owed.value = null
  }

  private fun active() = (sessions.state.value as? SessionState.Active)?.session

  private fun status() = ApiRequest("GET", listOf("auth", "status"), most = Most.ONE)

  private suspend fun said(method: String, path: List<String>, vararg body: Pair<String, String>): PinAnswer =
    scope.async { talk.withLock { tell(method, path, *body) } }.await()

  private suspend fun tell(method: String, path: List<String>, vararg body: Pair<String, String>): PinAnswer {
    val session = active() ?: return PinAnswer.Failed(AppError.Unauthorized)
    val text = if (body.isEmpty()) null else JsonObject(body.associate { (name, value) -> name to JsonPrimitive(value) }).toString()
    return try {
      run(session, ApiRequest(method, path, body = text, most = Most.ONE)) { PinAnswer.Done }
    } catch (e: AppException) {
      val message = (e.error as? AppError.Validation)?.message.orEmpty()
      // Its words, in English on every server: a refusal has no other name.
      when {
        message.startsWith("Wrong ") -> PinAnswer.Wrong
        message == "User does not have a PIN code" -> PinAnswer.NoPin
        message == "User already has a PIN code" -> PinAnswer.HasPin
        else -> PinAnswer.Failed(e.error)
      }
    }
  }

  private suspend fun <T : Any> run(session: Session, request: ApiRequest, of: (String) -> T?): T {
    var found: T? = null
    val outcome = try {
      sessions.run(session, { call(session, request) }) { found = of(it) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: AppException) {
      throw e
    } catch (e: Exception) {
      throw AppException(AppError.Bug(e))
    }
    if (outcome == Outcome.Dropped) throw AppException(AppError.Unauthorized)
    return found ?: throw AppException(AppError.Unreachable)
  }

  private companion object {
    val PIN = listOf("auth", "pin-code")
  }
}

package de.opennoodle.gallery.core.rest.account

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.ApiFile
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException

/** Read whenever the server starts to answer and when asked; until then what was known last. Nothing of one account's outlives it. */
class LiveAccount(
  scope: CoroutineScope,
  private val sessions: SessionPort,
  link: Flow<ServerLink?>,
  private val transport: (Session) -> HttpTransport,
  private val download: suspend (Session, List<String>, List<Pair<String, String>>) -> ByteArray,
  private val cache: ServerCache,
  private val pictures: (AccountKey) -> PictureStore,
) : Account {
  private val current = MutableStateFlow(AccountFacts())
  override val facts: StateFlow<AccountFacts> = current.asStateFlow()
  private val image = MutableStateFlow<ByteArray?>(null)
  override val picture: StateFlow<ByteArray?> = image.asStateFlow()
  private var of: AccountKey? = null

  init {
    scope.launch {
      combine(sessions.state, link.map { it != null && it.state == ServerState.Reachable && it.isAvailable }.distinctUntilChanged()) { state, reachable ->
        (state as? SessionState.Active)?.session to reachable
      }.distinctUntilChanged().collectLatest { (session, reachable) ->
        if (session?.account != of) {
          current.value = session?.let { remembered(it) } ?: AccountFacts()
          image.value = session?.let { pictures(it.account).newest() }.takeIf { hasPicture() }
        }
        of = session?.account
        if (session != null && reachable) read(session)
      }
    }
  }

  override suspend fun refresh() {
    active()?.let { read(it) }
  }

  override suspend fun setPicture(jpeg: ByteArray): AppError? {
    val session = active() ?: return AppError.Unauthorized
    return try {
      val file = ApiFile("file", "profile-picture.jpg", "image/jpeg", jpeg)
      val sent = sessions.run(session, { transport(session).execute(ApiRequest("POST", listOf("users", "profile-image"), file = file)) }) { }
      if (sent == Outcome.Dropped) return AppError.Unauthorized
      read(session)
      null
    } catch (e: AppException) {
      e.error
    }
  }

  private fun active() = (sessions.state.value as? SessionState.Active)?.session

  private fun hasPicture() = current.value.user?.profileImagePath.orEmpty().isNotEmpty()

  private suspend fun read(session: Session) {
    sessions.run(session, {
      coroutineScope {
        val user = async { transport(session).read(listOf("users", "me"), AccountUser.serializer()) }
        val storage = async { transport(session).read(listOf("server", "storage"), ServerStorage.serializer()) }
        AccountFacts(user.await()?.plain(), storage.await()?.plain())
      }
    }) { read ->
      current.value = AccountFacts(read.user ?: current.value.user, read.storage ?: current.value.storage)
      cache.write(session.account, FACTS, ApiCaller.json.encodeToString(current.value))
      if (!hasPicture()) {
        image.value = null
        pictures(session.account).clear()
      }
    }
    val user = current.value.user ?: return
    if (!hasPicture()) return
    val store = pictures(session.account)
    sessions.run(session, { store.read(user.profileChangedAt) ?: fetched(session, user) }) { bytes ->
      if (bytes == null) return@run
      store.write(user.profileChangedAt, bytes)
      image.value = bytes
    }
  }

  private fun AccountUser.plain() = copy(name = ServerText.line(name), email = ServerText.line(email))

  private fun ServerStorage.plain() = copy(diskUse = ServerText.line(diskUse), diskSize = ServerText.line(diskSize))

  /** A picture that cannot be read now leaves the one there is. */
  private suspend fun fetched(session: Session, user: AccountUser): ByteArray? = try {
    download(session, listOf("users", "${session.account.userId}", "profile-image"), listOf("d" to user.profileChangedAt))
  } catch (_: AppException) {
    null
  }

  private suspend fun <T> HttpTransport.read(path: List<String>, form: DeserializationStrategy<T>): T? = try {
    ApiCaller.json.decodeFromString(form, execute(ApiRequest("GET", path, most = Most.ONE)))
  } catch (_: AppException) {
    null
  } catch (_: SerializationException) {
    null
  }

  private suspend fun remembered(session: Session): AccountFacts? = try {
    cache.read(session.account, FACTS)?.let { ApiCaller.json.decodeFromString<AccountFacts>(it) }
  } catch (_: SerializationException) {
    null
  }

  private companion object {
    const val FACTS = "account"
  }
}

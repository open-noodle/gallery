package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.AddressCheck
import de.opennoodle.gallery.core.api.AddressSettings
import de.opennoodle.gallery.core.api.KnownAddress
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.ServerAddresses
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.WifiName
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.http.ServerConnection.Asked
import de.opennoodle.gallery.core.http.ServerConnection.Standing
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** [address] is as it was typed, with a proxy's password in it. [endpoint]: where this account's server answered, up to `/api`. */
@Serializable
data class StoredAddress(val id: Int, val address: String, val endpoint: String? = null) {
  override fun toString() = "StoredAddress($id)"
}

/** [home] is the address of the sign-in with the generation [homeOf]. */
@Serializable
data class StoredAddresses(
  val enabled: Boolean = false,
  val disclosed: Boolean = false,
  val wifi: String? = null,
  val local: StoredAddress? = null,
  val external: List<StoredAddress> = emptyList(),
  val home: String? = null,
  val homeOf: Long = 0,
  val nextId: Int = 1,
) {
  val all: List<StoredAddress> get() = listOfNotNull(local) + external

  override fun toString() = "StoredAddresses(…)"
}

/** Signing out takes the addresses, the name of the Wi-Fi and the consent with it. */
fun clearAddresses(settings: NetworkSettings) = SessionEndHook { _, reason ->
  if (AccountData.EndpointSwitching in reason.clears) settings.update { it.copy(addresses = StoredAddresses()) }
}

/**
 * Moves the session to the address that fits the network: when the app starts, with or without a screen, when it comes
 * to the front, when the network changes, and when the address in use does not answer.
 *
 * Nothing secret goes to an address because of a Wi-Fi's name, which anybody can give theirs. What [connection] knows as the
 * account's is moved to by its rules; an address that was only typed is found and asked by itself where https proves who answers,
 * and waits for the user's [check] otherwise.
 */
class AddressSwitcher(
  private val scope: CoroutineScope,
  private val sessions: SessionManager,
  private val connection: ServerConnection,
  private val stored: NetworkSettings,
  private val network: NetworkState,
  foreground: StateFlow<Boolean>,
  private val wifi: WifiName,
  private val redactor: Redactor,
  private val log: FileLog,
) : ServerAddresses {
  private val now get() = stored.state.value.addresses

  override val settings: StateFlow<AddressSettings> =
    stored.state.map { it.addresses.shown() }.stateIn(scope, SharingStarted.Eagerly, now.shown())

  private val results = MutableStateFlow<Map<Int, AddressCheck>>(emptyMap())
  override val checks: StateFlow<Map<Int, AddressCheck>> = results.asStateFlow()

  private val session: Flow<Session?> = sessions.state.map { (it as? SessionState.Active)?.session }.distinctUntilChanged()
  private val choosing = Mutex()
  private val asked = Channel<Unit>(Channel.CONFLATED)

  /** Which check of an address is its last. */
  private val turn = AtomicInteger()
  private val running = ConcurrentHashMap<Int, Int>()

  /** Where an address sends, whole. */
  private val targets = ConcurrentHashMap<Int, HttpUrl>()

  private val isOn get() = now.enabled && now.disclosed

  init {
    now.all.forEach(::redact)
    scope.launch { asked.receiveAsFlow().collectLatest { choose() } }
    // What was said of an address that is gone is not said of the next one with its number: numbers start again after a sign-out.
    scope.launch {
      stored.state.map { state -> state.addresses.all.map { it.id }.toSet() }.distinctUntilChanged().collect { ids ->
        results.update { it.filterKeys(ids::contains) }
        targets.keys.retainAll(ids)
        running.keys.retainAll(ids)
      }
    }
    scope.launch { network.changes.collect { asked.trySend(Unit) } }
    scope.launch {
      // A process without a screen looks once, when it starts.
      combine(session, foreground) { session, up -> session to up }.distinctUntilChanged().collect { (session, _) ->
        if (session != null) asked.trySend(Unit)
      }
    }
    val lost = connection.link.map { it != null && !it.isAvailable && !it.offline }.distinctUntilChanged()
    scope.launch {
      combine(session, lost, foreground, ::Triple).distinctUntilChanged().collectLatest { (session, lost, up) ->
        if (session == null || !lost) return@collectLatest
        var pause = FIRST_PAUSE
        do {
          if (choose()) break
          delay(pause)
          pause = minOf(pause * 2, LONGEST_PAUSE)
        } while (up)
      }
    }
  }

  /** True when the session is at an address that answers now. */
  suspend fun choose(): Boolean = choosing.withLock {
    val session = sessions.active?.session ?: return false
    if (!isOn || !network.isConnected()) return false
    keepHome()
    val addresses = now
    val before = sessions.active?.secret?.endpoint
    for (candidate in candidates(addresses)) {
      if (!isOn) return false
      if (!moveTo(session, candidate)) continue
      if (sessions.active?.secret?.endpoint != before) log.write(LogLevel.Info, "address", "now ${nameOf(candidate, addresses)}")
      connection.check()
      return true
    }
    false
  }

  private suspend fun candidates(addresses: StoredAddresses): List<StoredAddress> = buildList {
    // Asked for only where it decides something.
    if (addresses.local != null && addresses.wifi != null && wifi.read() == addresses.wifi) add(addresses.local)
    addAll(addresses.external)
    addresses.home?.let { home -> if (none { it.endpoint == home }) add(StoredAddress(HOME, home, home)) }
  }

  private fun nameOf(one: StoredAddress, of: StoredAddresses) = when (one.id) {
    HOME -> "where the sign-in was"
    of.local?.id -> "the local one"
    else -> "number ${of.external.indexOfFirst { it.id == one.id } + 1} of the others"
  }

  private suspend fun moveTo(session: Session, one: StoredAddress): Boolean {
    val known = one.endpoint?.toHttpUrlOrNull()
    val standing = known?.let { connection.standing(session, it) } ?: Standing.Unconfirmed
    val found = when (standing) {
      Standing.Usable -> known!!
      Standing.NewNetwork -> {
        say(one, AddressCheck.NewNetwork)
        return false
      }
      Standing.Unconfirmed -> confirm(session, one) ?: return false
    }
    val answer = connection.move(session, found)
    say(one, result(answer))
    return answer == Asked.Yes
  }

  /** Typed, and never asked: by itself only where the answer proves who gave it. */
  private suspend fun confirm(session: Session, one: StoredAddress): HttpUrl? {
    val url = parse(one.address)?.takeIf { it.isHttps } ?: return null
    val found = (connection.discovery.resolve(ServerAddress(url)) as? Discovered.Found)?.endpoint
    if (found == null || !found.isHttps) {
      say(one, AddressCheck.Unreachable)
      return null
    }
    val answer = connection.allow(session, found)
    if (answer == Asked.Yes) keep(one, found) else say(one, result(answer))
    return found.takeIf { answer == Asked.Yes }
  }

  private fun result(answer: Asked) = when (answer) {
    Asked.Yes -> AddressCheck.Works
    Asked.AnotherServer -> AddressCheck.AnotherServer
    Asked.NoAnswer -> AddressCheck.Unreachable
  }

  private fun say(one: StoredAddress, check: AddressCheck) {
    // It may have been changed, or removed, meanwhile.
    if (now.all.any { it.id == one.id && it.address == one.address }) results.update { it + (one.id to check) }
  }

  private suspend fun keep(one: StoredAddress, endpoint: HttpUrl) {
    redactor.remember(endpoint)
    change { all -> all.edit(one.id) { if (it.address == one.address) it.copy(endpoint = "$endpoint") else it } }
  }

  private suspend fun change(edit: (StoredAddresses) -> StoredAddresses) = stored.update { it.copy(addresses = edit(it.addresses)) }

  private fun StoredAddresses.edit(id: Int, edit: (StoredAddress) -> StoredAddress) =
    copy(local = local?.let { if (it.id == id) edit(it) else it }, external = external.map { if (it.id == id) edit(it) else it })

  /** The address the user gave when signing in is one of the server's, also when others are used. */
  private suspend fun keepHome() {
    val active = sessions.active ?: return
    if (now.homeOf != active.session.generation) change { it.copy(home = active.secret.endpoint, homeOf = active.session.generation) }
  }

  override suspend fun setEnabled(on: Boolean) {
    if (on) keepHome()
    val home = now.home
    change { it.copy(enabled = on) }
    if (on) asked.trySend(Unit) else if (home != null) goHome(home)
  }

  private suspend fun goHome(home: String) {
    val url = home.toHttpUrlOrNull() ?: return
    choosing.withLock {
      val active = sessions.active ?: return
      if (!now.enabled && active.secret.endpoint != home && connection.use(active.session, url)) connection.check()
    }
  }

  override suspend fun lookAgain() {
    asked.trySend(Unit)
    val local = now.local ?: return
    // Also one that is being asked: it began before, and will have had no answer.
    if (results.value[local.id].let { it == AddressCheck.Unreachable || it == AddressCheck.Checking }) check(local.id, null)
  }

  override suspend fun disclose() {
    change { it.copy(disclosed = true) }
    asked.trySend(Unit)
  }

  override suspend fun setWifi(name: String) {
    change { it.copy(wifi = name.trim().ifEmpty { null }) }
    asked.trySend(Unit)
  }

  override fun addressOf(text: String): String? = parse(text)?.forDisplay()

  override fun savable(address: String): String = parse(address)?.let { url ->
    val isBare = url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null && '@' !in address
    if (isBare) address else url.newBuilder().username("").password("").query(null).fragment(null).build().toString().removeSuffix("/")
  } ?: address.takeIf { text -> text.none { it in "@?#" } && text.length <= LONGEST }.orEmpty()

  override fun originOf(id: Int): String? = now.all.firstOrNull { it.id == id }?.let { it.endpoint?.toHttpUrlOrNull() ?: parse(it.address) }?.origin

  override suspend fun setLocal(text: String?): Int? {
    if (text == null) {
      val gone = now.local?.id
      change { it.copy(local = null) }
      gone?.let { id -> results.update { it - id } }
      return null
    }
    val url = parse(text) ?: return null
    now.local?.let { if (isSame(url, it)) return it.id }
    return put(text, url) { all, one -> all.copy(local = one) }
  }

  override suspend fun addExternal(text: String): Int? = parse(text)?.let { url -> put(text, url) { all, one -> all.copy(external = all.external + one) } }

  override suspend fun changeExternal(id: Int, text: String): Boolean {
    val url = parse(text) ?: return false
    val before = now.external.firstOrNull { it.id == id } ?: return false
    if (isSame(url, before)) return true
    redactor.remember(url)
    results.update { it - id }
    change { all -> all.edit(id) { StoredAddress(id, text.trim()) } }
    asked.trySend(Unit)
    return true
  }

  /** The address as it was shown, which hides a proxy's password, keeps the one that was saved; a password typed is new. */
  private fun isSame(url: HttpUrl, one: StoredAddress) =
    url.forDisplay() == one.shown().address && (url.password.isEmpty() || parse(one.address)?.password == url.password)

  private suspend fun put(text: String, url: HttpUrl, into: (StoredAddresses, StoredAddress) -> StoredAddresses): Int {
    redactor.remember(url)
    var id = 0
    change { all ->
      id = all.nextId
      into(all.copy(nextId = id + 1), StoredAddress(id, text.trim()))
    }
    asked.trySend(Unit)
    return id
  }

  override suspend fun removeExternal(id: Int) {
    change { all -> all.copy(external = all.external.filterNot { it.id == id }) }
    results.update { it - id }
  }

  override suspend fun moveExternal(id: Int, to: Int) = change { all ->
    val one = all.external.firstOrNull { it.id == id } ?: return@change all
    val others = all.external - one
    val at = to.coerceIn(0, others.size)
    all.copy(external = others.take(at) + one + others.drop(at))
  }

  override suspend fun check(id: Int, yes: AddressCheck.Question?) {
    var one = now.all.firstOrNull { it.id == id } ?: return
    if (yes is AddressCheck.Redirect) {
      // What was asked about, and nothing that another answer named since.
      if (results.value[id] != yes) return
      val to = targets[id]?.takeIf { it.inAscii() == yes.to } ?: return
      change { all -> all.edit(id) { if (it.address == one.address) StoredAddress(id, "$to") else it } }
      one = now.all.firstOrNull { it.id == id && it.address == "$to" } ?: return
    }
    val mine = turn.incrementAndGet()
    running[id] = mine
    fun tell(check: AddressCheck) {
      if (running[id] == mine) say(one, check)
    }
    tell(AddressCheck.Checking)
    try {
      tell(ask(one, yes is AddressCheck.PlainHttp))
    } catch (e: CancellationException) {
      tell(AddressCheck.Unchecked)
      throw e
    } catch (e: Exception) {
      log.write(LogLevel.Warning, "address", "could not be checked", e)
      tell(AddressCheck.Unreachable)
    }
  }

  private suspend fun ask(one: StoredAddress, plainIsFine: Boolean): AddressCheck {
    val session = sessions.active?.session ?: return AddressCheck.Unreachable
    val known = one.endpoint?.toHttpUrlOrNull()
    if (known != null && connection.standing(session, known) == Standing.Usable) {
      val answer = connection.allow(session, known)
      // Over https its API may have moved, which the search finds out.
      if (answer != Asked.NoAnswer || !known.isHttps) return if (answer == Asked.Yes) works() else result(answer)
    }
    val url = parse(one.address) ?: return AddressCheck.NotAServer
    fun isExposed(url: HttpUrl) = !plainIsFine && !url.isHttps && !url.isLoopback
    // The search already sends this server's headers and a proxy's password.
    if (isExposed(url)) return AddressCheck.PlainHttp(url.inAscii())
    return when (val found = connection.discovery.resolve(ServerAddress(url))) {
      is Discovered.Found -> when {
        isExposed(found.endpoint) -> AddressCheck.PlainHttp(found.endpoint.inAscii())
        else -> {
          val answer = connection.allow(session, found.endpoint)
          if (answer == Asked.Yes) keep(one, found.endpoint)
          if (answer == Asked.Yes) works() else result(answer)
        }
      }
      is Discovered.Elsewhere -> {
        // An API's path is part of where the server is; a page's is not.
        val to = found.to.newBuilder().username("").password("").query(null).fragment(null)
          .apply { if (!found.to.encodedPath.endsWith("/api")) encodedPath("/") }.build()
        redactor.remember(to)
        targets[one.id] = to
        AddressCheck.Redirect(url.inAscii(), to.inAscii())
      }
      Discovered.Unreachable -> AddressCheck.Unreachable
      Discovered.Handshake -> AddressCheck.Handshake
      Discovered.NotAServer -> AddressCheck.NotAServer
    }
  }

  private suspend fun works(): AddressCheck {
    asked.trySend(Unit)
    return AddressCheck.Works
  }

  override suspend fun useCurrent(): Boolean {
    if (!now.disclosed) return false
    val endpoint = sessions.active?.secret?.endpoint ?: return false
    val name = wifi.read()
    change { all ->
      val same = all.local?.takeIf { it.endpoint == endpoint }
      all.copy(
        wifi = name ?: all.wifi, local = same ?: StoredAddress(all.nextId, endpoint.removeSuffix("/api"), endpoint),
        nextId = if (same == null) all.nextId + 1 else all.nextId,
      )
    }
    return name != null
  }

  private fun redact(one: StoredAddress) {
    listOfNotNull(parse(one.address), one.endpoint?.toHttpUrlOrNull()).forEach(redactor::remember)
  }

  private fun StoredAddresses.shown() = AddressSettings(enabled, disclosed, wifi, local?.shown(), external.map { it.shown() })

  private fun StoredAddress.shown() = KnownAddress(id, parse(address)?.forDisplay().orEmpty())

  companion object {
    private const val HOME = 0
    private const val LONGEST = 2_000
    private const val FIRST_PAUSE = 30_000L
    private const val LONGEST_PAUSE = 300_000L

    /** With http or https in front, or a bare host. A user name needs the scheme, or it is taken for one. */
    private val form = Regex("""(https?://[^\s/?#]\S*)|((\[[0-9a-fA-F:.]+]|[^\s/:?#@\[\]]+)(:\d+)?(/\S*)?)""", RegexOption.IGNORE_CASE)

    internal fun parse(text: String): HttpUrl? =
      text.trim().takeIf { it.length <= LONGEST && form.matches(it) }?.let { ServerAddress.parse(it)?.url }
  }
}

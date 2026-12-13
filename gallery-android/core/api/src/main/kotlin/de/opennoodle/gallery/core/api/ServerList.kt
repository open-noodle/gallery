package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** [value] stays while it is read again, and when that fails. */
class ServerListState<out T>(
  /** Null when it was never read for this account. */
  val value: T? = null,
  /** When [value] was read, in epoch milliseconds: how old it is. */
  val readAt: Long? = null,
  val isRefreshing: Boolean = false,
  /** Why the last try did not succeed. Null after one that did, and while there was none. */
  val error: AppError? = null,
  /** [ServerList.loadMore] brings more. */
  val hasMore: Boolean = false,
) {
  /** "Needs the server": there is nothing to show instead. */
  val isMissing: Boolean get() = value == null && !isRefreshing && error != null

  internal fun copy(
    value: @UnsafeVariance T? = this.value, readAt: Long? = this.readAt, isRefreshing: Boolean = this.isRefreshing,
    error: AppError? = this.error, hasMore: Boolean = this.hasMore,
  ) = ServerListState(value, readAt, isRefreshing, error, hasMore)
}

/**
 * Something only the server knows. Not reactive: it is read when somebody looks at it and it may have changed, see
 * [ServerLists.invalidate], when the server answers again, and when asked.
 */
interface ServerList<T> {
  val state: StateFlow<ServerListState<T>>

  /** The user asks. Null when it was read. */
  suspend fun refresh(): AppError?

  /** The next page, after what is here. Does nothing when there is none. */
  suspend fun loadMore(): AppError?

  /**
   * What the server has confirmed, shown before it is read again. Nothing to a list that was never read; a read that began before
   * this shows nothing and is done again.
   */
  suspend fun patch(change: (T) -> T)
}

/** [hasMore]: there is another page after this. */
class Page<T>(val value: T, val hasMore: Boolean = false)

/**
 * The one registry of them: they are found by [key][get], belong to the account, and are invalidated by topic, such as `spaces`
 * or `members:<id>`. A list nobody looks at is read when somebody does.
 */
class ServerLists(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  link: Flow<ServerLink?>,
  private val cache: ServerCache,
  private val log: (String, Throwable) -> Unit = { _, _ -> },
  private val now: () -> Long = System::currentTimeMillis,
) {
  private val lists = HashMap<String, Live<*>>()

  /** Null while there is nobody whose lists these are. */
  @Volatile private var session: Session? = (sessions.state.value as? SessionState.Active)?.session
  @Volatile private var isAvailable = true
  private val owner = MutableStateFlow(session?.account)

  init {
    scope.launch {
      combine(sessions.state, link.map { it?.isAvailable ?: false }.distinctUntilChanged()) { state, available ->
        (state as? SessionState.Active)?.session to available
      }.distinctUntilChanged().collect { (next, available) ->
        val another = next?.account != session?.account
        session = next
        isAvailable = available
        // Nothing of one account's outlives it, and what a screen still holds starts over.
        synchronized(lists) { lists.values.toList() }.forEach { if (another) it.forget() else it.look() }
        owner.value = next?.account
      }
    }
  }

  /**
   * [list] as it is for [account]: until the lists are that account's, as one that could not be read. Whoever follows the account
   * on its own may see it change before the last account's lists are forgotten, and what they held is not the next one's to see.
   */
  fun <T> stateOf(list: ServerList<T>, account: AccountKey): Flow<ServerListState<T>> =
    combine(list.state, owner) { state, of -> if (of == account) state else ServerListState(error = AppError.Unauthorized) }

  /** The lists are [account]'s now, see [stateOf]. */
  fun isOf(account: AccountKey): Boolean = owner.value == account

  /**
   * For a sign-out hook: nothing of the account that ends is held once it returns, before the next one can sign in. The account
   * change is also seen in [init], but later, and a reader that follows the account by itself may see the next one first.
   */
  fun forgetAll() {
    session = null
    owner.value = null
    synchronized(lists) { lists.values.toList() }.forEach { it.forget() }
  }

  /**
   * The list of this [key], made when it is first asked for. [read] brings all of it, or its first page; [more] the whole of what
   * was there and the next page. One whose server has no such thing ([isSupported]) is never asked for; null is not
   * known yet, see [reconsider]. [eachVisit]: it is read
   * whenever somebody comes to look, because what it says can change without the app knowing.
   */
  @Suppress("UNCHECKED_CAST")
  fun <T : Any> get(
    key: String,
    topics: Set<String>,
    form: KSerializer<T>,
    isSupported: () -> Boolean? = { true },
    more: (suspend (Session, T) -> Page<T>)? = null,
    eachVisit: Boolean = false,
    read: suspend (Session) -> Page<T>,
  ): ServerList<T> = synchronized(lists) { lists.getOrPut(key) { Live(key, topics, form, isSupported, more, eachVisit, read) } } as ServerList<T>

  /** What they show may have changed on the server. A read that is under way is done again: it may be from before. */
  fun invalidate(vararg topics: String) = invalidate(topics.toSet())

  fun invalidate(topics: Set<String>) {
    synchronized(lists) { lists.values.filter { list -> list.topics.any { it in topics } } }.forEach { it.invalidate() }
  }

  /** What the server can do is known better now. */
  fun reconsider() = synchronized(lists) { lists.values.toList() }.forEach { it.look() }

  private inner class Live<T : Any>(
    private val key: String,
    val topics: Set<String>,
    private val form: KSerializer<T>,
    private val isSupported: () -> Boolean?,
    private val more: (suspend (Session, T) -> Page<T>)?,
    private val eachVisit: Boolean,
    private val read: suspend (Session) -> Page<T>,
  ) : ServerList<T> {
    private val current = MutableStateFlow(ServerListState<T>())
    override val state: StateFlow<ServerListState<T>> = current.asStateFlow()

    private val lock = Any()

    /** Counts what may have changed it; what was read is of [seen]. */
    private var wanted = 1L
    private var seen = 0L
    private var patches = 0L
    private var job: Job? = null
    private var waiting = ArrayList<CompletableDeferred<AppError?>>()
    private var remembered: AccountKey? = null

    init {
      scope.launch { current.subscriptionCount.map { it > 0 }.distinctUntilChanged().collect { if (it && eachVisit) invalidate() else if (it) look() } }
    }

    fun forget() {
      synchronized(lock) {
        job?.cancel()
        job = null
        wanted++
        remembered = null
        current.value = ServerListState()
        waiting.forEach { it.complete(AppError.Unauthorized) }
        waiting.clear()
      }
      look()
    }

    fun invalidate() {
      synchronized(lock) { wanted++ }
      look()
    }

    /** Reads what is to be read, if anybody looks. */
    fun look() {
      if (current.subscriptionCount.value > 0) begin(null)
    }

    override suspend fun refresh(): AppError? {
      val answer = CompletableDeferred<AppError?>()
      synchronized(lock) { wanted++ }
      begin(answer)
      return answer.await()
    }

    private fun begin(answer: CompletableDeferred<AppError?>?) {
      synchronized(lock) {
        if (answer != null) waiting += answer
        if (job?.isActive == true) return
        lateinit var mine: Job
        mine = scope.launch(start = CoroutineStart.LAZY) {
          do {
            val isRead = readOnce()
            val goesOn = synchronized(lock) {
              // Somebody asked meanwhile, or it changed under way. A failure waits for a reason to try again.
              (waiting.isNotEmpty() || isRead && seen < wanted).also { if (!it && job === mine) job = null }
            }
          } while (goesOn)
        }
        job = mine
        mine.start()
      }
    }

    /** False when it could not be read. */
    private suspend fun readOnce(): Boolean {
      val session = session ?: return false.also { answer(AppError.Unauthorized) }
      if (synchronized(lock) { remembered != session.account }) remember(session.account)
      val want = synchronized(lock) {
        if (seen == wanted && waiting.isEmpty() && current.value.error == null) return true
        wanted
      }
      val isSupported = isSupported() ?: return false.also { answer(AppError.Unreachable) }
      val error = when {
        !isSupported -> AppError.Unsupported
        !isAvailable -> AppError.Unreachable
        else -> read(session)
      }
      synchronized(lock) {
        // Forgotten meanwhile, see [forget]: what is waiting now is the next account's.
        if (this@ServerLists.session?.account != session.account) return false
        if (error == null) seen = want
        current.value = current.value.copy(isRefreshing = false, error = error)
      }
      if (error != null || synchronized(lock) { wanted == want }) answer(error)
      return error == null
    }

    private fun answer(error: AppError?) {
      val all = synchronized(lock) { waiting.also { waiting = ArrayList() } }
      all.forEach { it.complete(error) }
    }

    private suspend fun read(session: Session): AppError? {
      val before = synchronized(lock) { patches }
      current.value = current.value.copy(isRefreshing = true)
      return asking(session, { read.invoke(session) }) { page -> if (synchronized(lock) { patches == before }) show(session, page) }
    }

    override suspend fun patch(change: (T) -> T) {
      val session = session ?: return
      if (synchronized(lock) { remembered != session.account }) remember(session.account)
      val (value, at, more) = synchronized(lock) {
        // Forgotten meanwhile: what is here is the next account's.
        if (this@ServerLists.session?.account != session.account) return
        patches++
        wanted++
        val state = current.value
        val value = state.value?.let(change) ?: return@synchronized null
        current.value = state.copy(value = value)
        Triple(value, state.readAt, state.hasMore)
      } ?: return look()
      keep(session, value, at ?: now(), more)
      look()
    }

    override suspend fun loadMore(): AppError? {
      val more = more ?: return null
      val session = session ?: return AppError.Unauthorized
      val (value, of) = synchronized(lock) {
        val state = current.value
        if (!state.hasMore || state.isRefreshing || state.value == null) return null
        current.value = state.copy(isRefreshing = true)
        state.value to wanted
      }
      val error = asking(session, { more(session, value) }) { page ->
        // Read from the start meanwhile: this is the continuation of something else.
        if (synchronized(lock) { wanted == of && current.value.value === value }) show(session, page)
      }
      synchronized(lock) { if (this@ServerLists.session?.account == session.account) current.value = current.value.copy(isRefreshing = job?.isActive == true, error = error) }
      return error
    }

    private suspend fun asking(session: Session, ask: suspend () -> Page<T>, commit: suspend (Page<T>) -> Unit): AppError? = try {
      if (sessions.run(session, ask, commit) == Outcome.Committed) null else AppError.Unauthorized
    } catch (e: CancellationException) {
      throw e
    } catch (e: AppException) {
      // It is not there any more, or not for this viewer. What was shown is not theirs to see either.
      if (e.error == AppError.Gone || e.error == AppError.Forbidden) drop(session)
      e.error
    } catch (e: Exception) {
      log("$key: ${e.javaClass.simpleName}", e)
      AppError.Bug(e)
    }

    private suspend fun show(session: Session, page: Page<T>) {
      val at = now()
      synchronized(lock) {
        // The session may be ending while this is written: what is here then is the next one's.
        if (this@ServerLists.session?.account != session.account) return
        current.value = ServerListState(page.value, at, isRefreshing = false, error = null, hasMore = page.hasMore)
      }
      keep(session, page.value, at, page.hasMore)
    }

    private suspend fun keep(session: Session, value: T, at: Long, hasMore: Boolean) = cache.write(
      session.account, KEPT + key,
      JsonObject(mapOf("at" to JsonPrimitive(at), "more" to JsonPrimitive(hasMore), "value" to json.encodeToJsonElement(form, value))).toString(),
    )

    private suspend fun drop(session: Session) {
      synchronized(lock) {
        if (this@ServerLists.session?.account != session.account) return
        current.value = ServerListState()
      }
      cache.write(session.account, KEPT + key, "")
    }

    private suspend fun remember(account: AccountKey) {
      val text = cache.read(account, KEPT + key)
      val kept = try {
        text?.takeIf { it.isNotEmpty() }?.let { json.parseToJsonElement(it).jsonObject }?.let { whole ->
          whole["value"]?.let { whole to json.decodeFromJsonElement(form, it) }
        }
      } catch (_: SerializationException) {
        null
      } catch (_: IllegalArgumentException) {
        null
      }
      synchronized(lock) {
        remembered = account
        if (kept == null || session?.account != account || current.value.value != null) return
        val (whole, value) = kept
        current.value = ServerListState(
          value, whole["at"]?.jsonPrimitive?.longOrNull, hasMore = whole["more"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
      }
    }
  }

  private companion object {
    const val KEPT = "list:"
    val json = Json { ignoreUnknownKeys = true }
  }
}

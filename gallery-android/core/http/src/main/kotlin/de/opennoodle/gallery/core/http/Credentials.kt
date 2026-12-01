package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * What one request may carry, and to which server. Set as the request's tag, so a token can neither change under a request
 * nor follow a redirect to another host.
 */
class RequestScope(val server: HttpUrl, val headers: List<CustomHeader> = emptyList(), val token: String? = null) {
  internal fun covers(url: HttpUrl) =
    url.sameOrigin(server) || (url.host == server.host && url.isHttps && url.port == 443 && !server.isHttps && server.port == 80)

  internal fun apply(request: Request): Request {
    val builder = request.newBuilder()
    for (header in headers) if (!header.name.equals("Cookie", ignoreCase = true)) builder.header(header.name, header.value)
    if (server.username.isNotEmpty()) builder.header("Authorization", Credentials.basic(server.username, server.password, Charsets.UTF_8))
    val cookies = listOfNotNull(
      request.header("Cookie"),
      headers.firstOrNull { it.name.equals("Cookie", ignoreCase = true) }?.value,
      token?.let { "immich_access_token=$it; immich_auth_type=password; immich_is_authenticated=true" },
    )
    if (cookies.isNotEmpty()) builder.header("Cookie", cookies.joinToString("; "))
    return builder.build()
  }
}

/** Runs once per hop, redirects included. */
internal object CredentialsInterceptor : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val scope = request.tag(RequestScope::class.java)
    return chain.proceed(if (scope != null && scope.covers(request.url)) scope.apply(request) else request)
  }
}

/** A failure or a redirect is never kept: the next request asks again. */
internal object NoStoredFailures : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val response = chain.proceed(chain.request())
    return if (response.isRedirect || response.code >= 400) response.newBuilder().header("Cache-Control", "no-store").build() else response
  }
}

/**
 * Cookies of proxies in front of the server, kept across restarts until sign-out. The server's own are left out: which
 * token is sent is the session's decision ([RequestScope]).
 */
class ProxyCookies(
  private val storage: SealedFile<List<StoredCookie>>,
  private val now: () -> Long = System::currentTimeMillis,
  private val run: (() -> Unit) -> Unit = { it() },
) : CookieJar {
  @Serializable
  data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val expiresAt: Long,
    val secure: Boolean,
    val httpOnly: Boolean,
    val hostOnly: Boolean,
  ) {
    override fun toString() = "StoredCookie($name)"
  }

  private var loaded: MutableList<Cookie>? = null

  private val cookies: MutableList<Cookie>
    get() = loaded ?: storage.read().orEmpty().map(::cookie).toMutableList().also { loaded = it }

  @Synchronized
  override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
    val foreign = cookies.filterNot { it.name.startsWith("immich_") }
    if (foreign.isEmpty()) return
    val kept = this.cookies
    kept.removeAll { old -> foreign.any { it.name == old.name && it.domain == old.domain && it.path == old.path } }
    kept += foreign.filter { it.expiresAt > now() }
    while (kept.size > MAX) kept.removeAt(0)
    save()
  }

  @Synchronized
  override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.filter { it.matches(url) && it.expiresAt > now() }

  @Synchronized
  fun clear() {
    loaded = mutableListOf()
    save()
  }

  private fun save() {
    val content = cookies.map { StoredCookie(it.name, it.value, it.domain, it.path, it.expiresAt, it.secure, it.httpOnly, it.hostOnly) }
    run {
      try {
        storage.write(content)
      } catch (_: Exception) {
        // They are asked for again after the next start.
      }
    }
  }

  private fun cookie(stored: StoredCookie): Cookie = Cookie.Builder().name(stored.name).value(stored.value).path(stored.path)
    .expiresAt(stored.expiresAt)
    .apply {
      if (stored.hostOnly) hostOnlyDomain(stored.domain) else domain(stored.domain)
      if (stored.secure) secure()
      if (stored.httpOnly) httpOnly()
    }
    .build()

  companion object {
    private const val MAX = 100
    val serializer = ListSerializer(StoredCookie.serializer())
  }
}

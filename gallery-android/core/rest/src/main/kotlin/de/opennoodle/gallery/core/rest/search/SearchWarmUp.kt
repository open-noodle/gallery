package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * The unfiltered options of a scope, read before its first search so that search opens with its counts (iOS `SearchFeature.warm`):
 * when the Photos tab first shows, what the server can do, then the scope's availability, then every list at once. A list that fails
 * is marked failed, not left out; the search that opens asks again. A server that cannot be asked warms nothing, so that the next
 * showing tries again. Warming a scope again asks nothing.
 */
class SearchWarmUp(
  private val server: SearchServer,
  private val today: () -> LocalDate = LocalDate::now,
  private val zone: ZoneId = ZoneId.systemDefault(),
) {
  private val warmed = ConcurrentHashMap<SearchScope, Options>()
  private val warming = ConcurrentHashMap.newKeySet<SearchScope>()

  /** What the server said it can do, when it was warmed. Search reads it again when it opens. */
  @Volatile var capabilities: SearchCapabilities? = null
    private set

  /** The scope's unfiltered options, once warmed. */
  fun warmed(scope: SearchScope): Options? = warmed[scope]

  /** Reads [scope]'s options, to their end, unless they are read or being read. */
  suspend fun warm(scope: SearchScope) {
    if (warmed.containsKey(scope) || !warming.add(scope)) return
    try {
      val capabilities = try {
        server.capabilities()
      } catch (_: AppException) {
        return
      }
      this.capabilities = capabilities
      warmed[scope] = read(scope, capabilities)
    } finally {
      warming.remove(scope)
    }
  }

  private suspend fun read(scope: SearchScope, capabilities: SearchCapabilities): Options {
    if (!capabilities.isGallery) return Options.Unsupported.copy(forState = SearchState())
    val params = paramsOf(scope, SearchState(), capabilities, today(), zone)
    if (!capabilities.searchOptions) {
      val start = Options(hasCounts = false, forState = SearchState())
      return try {
        start.merge(server.fallbackOptions(params), SearchDimension.entries - SearchDimension.Time)
      } catch (e: AppException) {
        start.withError(e)
      }
    }
    // Availability first, then every list on its own, as a search asks for them.
    var options = Options(forState = SearchState())
    options = try {
      options.merge(server.options(params))
    } catch (e: AppException) {
      options.withError(e)
    }
    val parts = coroutineScope {
      SearchDimension.entries.map { dimension ->
        async {
          dimension to try {
            server.options(params, setOf(dimension))
          } catch (e: AppException) {
            e
          }
        }
      }.awaitAll()
    }
    for ((dimension, part) in parts) {
      options = when (part) {
        is OptionsPart -> options.merge(part, listOf(dimension))
        else -> options.withError(part as Throwable, listOf(dimension))
      }
    }
    return options
  }
}

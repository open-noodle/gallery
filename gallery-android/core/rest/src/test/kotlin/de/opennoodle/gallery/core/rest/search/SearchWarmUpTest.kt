package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Collections

/** The warm-up of iOS `SearchFeatureTests`: when the Photos tab first shows, a scope's options are read once. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchWarmUpTest {
  private val day = LocalDate.of(2026, 12, 5)
  private val availability = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true)

  private class Fake(var capabilities: SearchCapabilities?) : SearchServer {
    val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var failing: SearchDimension? = null

    override suspend fun capabilities(): SearchCapabilities {
      asked += "capabilities"
      return capabilities ?: throw AppException(AppError.Unreachable)
    }

    override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
      val dimension = dimensions.singleOrNull()
      asked += dimension?.wire ?: "availability"
      if (dimension != null && dimension == failing) throw AppException(AppError.Unreachable)
      return when (dimension) {
        null -> OptionsPart(availability = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true))
        SearchDimension.Total -> OptionsPart(total = 12)
        SearchDimension.Places -> OptionsPart(countries = listOf(CountryOption("Japan", 3, emptyList())))
        else -> OptionsPart()
      }
    }

    override suspend fun fallbackOptions(params: SearchParams) = OptionsPart(countries = listOf(CountryOption("Japan"))).also { asked += "suggestions" }
    override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()
    override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean) = emptyList<SearchBucket>()
    override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean) = emptyList<SearchHit>()
    override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
    override suspend fun statistics(params: SearchParams): Int? = null
  }

  private val gallery = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true)

  @Test
  fun `the Library's options are read once, capabilities then availability, then every list`() = runTest {
    val server = Fake(gallery)
    val warm = SearchWarmUp(server, { day })
    val work = CoroutineScope(StandardTestDispatcher(testScheduler))
    work.launch { warm.warm(SearchScope.Photos()) }
    work.launch { warm.warm(SearchScope.Photos()) }
    advanceUntilIdle()
    val asked = server.asked.toList()
    assertEquals(listOf("capabilities", "availability"), asked.take(2))
    assertEquals(SearchDimension.entries.map { it.wire }.toSet(), asked.drop(2).toSet())
    assertEquals(2 + SearchDimension.entries.size, asked.size)
    val warmed = warm.warmed(SearchScope.Photos())!!
    assertEquals(12, warmed.total)
    assertEquals("Japan", warmed.countries!!.single().country)
    assertTrue(warmed.isSettled)
    assertEquals(gallery, warm.capabilities)
    warm.warm(SearchScope.Photos())
    assertEquals("warming the same scope again asks nothing", asked.size, server.asked.size)
  }

  @Test
  fun `a list that fails is marked failed, not left out`() = runTest {
    val server = Fake(gallery).apply { failing = SearchDimension.People }
    val warm = SearchWarmUp(server, { day })
    warm.warm(SearchScope.Photos())
    val warmed = warm.warmed(SearchScope.Photos())!!
    assertTrue(warmed.hasFailed(SearchDimension.People))
    assertEquals(12, warmed.total)
  }

  @Test
  fun `a server that cannot be asked warms nothing, and the next showing asks again`() = runTest {
    val server = Fake(null)
    val warm = SearchWarmUp(server, { day })
    warm.warm(SearchScope.Photos())
    assertNull(warm.warmed(SearchScope.Photos()))
    server.capabilities = gallery
    warm.warm(SearchScope.Photos())
    assertEquals(12, warm.warmed(SearchScope.Photos())!!.total)
    assertEquals(2, server.asked.count { it == "capabilities" })
  }

  @Test
  fun `an older Gallery gives its lists without counts, and stock Immich asks nothing more`() = runTest {
    val older = Fake(gallery.copy(searchOptions = false))
    SearchWarmUp(older, { day }).also { it.warm(SearchScope.Photos()) }.let { warm ->
      assertEquals(listOf("capabilities", "suggestions"), older.asked)
      assertEquals(false, warm.warmed(SearchScope.Photos())!!.hasCounts)
      assertEquals("Japan", warm.warmed(SearchScope.Photos())!!.countries!!.single().country)
    }
    val stock = Fake(SearchCapabilities.Stock)
    val warm = SearchWarmUp(stock, { day }).also { it.warm(SearchScope.Photos()) }
    assertEquals(listOf("capabilities"), stock.asked)
    assertEquals(false, warm.warmed(SearchScope.Photos())!!.facetsSupported)
  }

  @Test
  fun `the first search opens with the warmed counts, before its own round answers`() = runTest {
    val server = Fake(gallery)
    val warm = SearchWarmUp(server, { day })
    warm.warm(SearchScope.Photos())
    val core = SearchCore(SearchScope.Photos(), server, CoroutineScope(StandardTestDispatcher(testScheduler)), today = { day }, warmed = warm.warmed(SearchScope.Photos()))
    assertEquals(12, core.options.value.total)
    assertEquals(availability, core.scopeAvailability.value)
    advanceUntilIdle()
    assertEquals("capabilities are read again when a search opens", 2, server.asked.count { it == "capabilities" })
    core.close()
  }
}

package de.opennoodle.gallery.feature.sharing

import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.links.LinkDraft
import de.opennoodle.gallery.feature.sharing.links.Expiry
import de.opennoodle.gallery.feature.sharing.links.ExpiryPreset
import de.opennoodle.gallery.feature.sharing.links.LinkWarning
import de.opennoodle.gallery.feature.sharing.links.timeOf
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class TimesTest {
  private val minute = 60_000L

  @Test
  fun `how long a link is good for`() {
    fun of(left: Long) = Expiry.of(NOW + left, NOW)
    assertEquals(Expiry.Never, Expiry.of(null, NOW))
    assertEquals(listOf(Expiry.Expired, Expiry.Expired), listOf(of(0), of(-DAY)))
    assertEquals(Expiry.Seconds(1), of(1))
    assertEquals(Expiry.Seconds(59), of(59_999))
    assertEquals(Expiry.Minutes(1), of(minute))
    assertEquals(Expiry.Minutes(59), of(HOUR - 1))
    assertEquals(Expiry.Hours(1), of(HOUR))
    assertEquals(Expiry.Hours(23), of(DAY - 1))
    assertEquals(Expiry.Days(1), of(DAY))
    assertEquals("not more than half a day more", Expiry.Days(1), of(DAY + 12 * HOUR + 59 * minute))
    assertEquals(Expiry.Days(2), of(DAY + 13 * HOUR))
    assertEquals(Expiry.Days(365), of(365 * DAY))
  }

  @Test
  fun `the choices of when it expires`() {
    assertEquals(
      listOf(null, 30 * minute, HOUR, 6 * HOUR, DAY, 7 * DAY, 30 * DAY, 90 * DAY, 365 * DAY), ExpiryPreset.entries.map { preset -> preset.expiresAt(NOW)?.let { it - NOW } },
    )
  }

  @Test
  fun `a time that is chosen is the wall's, and never past`() {
    val zone = ZoneId.of("Europe/Berlin")
    val day = Instant.parse("2026-12-24T00:00:00Z").toEpochMilli()
    assertEquals(Instant.parse("2026-12-24T17:30:00Z").toEpochMilli(), timeOf(day, 18, 30, NOW, zone))
    val today = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli()
    assertEquals(NOW, timeOf(today, 3, 0, NOW, zone))
  }

  @Test
  fun `how long ago`() {
    fun of(since: Long) = Ago.of(NOW - since, NOW)
    assertEquals(listOf(Ago.Now, Ago.Now), listOf(of(-HOUR), of(minute - 1)))
    assertEquals(Ago.Minutes(1), of(minute))
    assertEquals(Ago.Minutes(59), of(HOUR - 1))
    assertEquals(Ago.Hours(1), of(HOUR))
    assertEquals(Ago.Days(1), of(DAY))
    assertEquals(Ago.Days(6), of(7 * DAY - 1))
    assertEquals(Ago.Date, of(7 * DAY))
  }

  @Test
  fun `what is shown of a list`() {
    assertEquals(Content.Loading, ServerListState<Int>().content())
    assertEquals(Content.Loading, ServerListState<Int>(isRefreshing = true, error = AppError.Unreachable).content())
    assertEquals(Content.Missing(AppError.Unreachable), ServerListState<Int>(error = AppError.Unreachable).content())
    assertEquals(Content.Shown(1), ServerListState(1, 7).content())
    assertEquals(Content.Shown(1), ServerListState(1, 7, isRefreshing = true).content())
    assertEquals(Content.Shown(1, 7), ServerListState(1, 7, error = AppError.Unreachable).content())
    assertEquals("the server is gone since", Content.Shown(1, 7), ServerListState(1, 7).content(isOnline = false))
  }

  /** `shared_link_edit_consent_test.dart`, and servers that know no such links. */
  @Test
  fun `what is said before a link of a space is made`() {
    fun warning(space: Boolean = true, contributed: Int = 0, album: Boolean = false, knows: Boolean = true, photos: Int = 3) =
      LinkWarning.of(LinkDraft(if (album) emptyList() else List(photos) { RemoteId(1, it.toLong()) }, id("album").takeIf { album }, id("space").takeIf { space }, contributed), knows)
    assertEquals(LinkWarning.Contributed, warning(contributed = 3))
    assertEquals("all one's own", null, warning())
    assertEquals(LinkWarning.ContributedToAlbum, warning(album = true))
    assertEquals("outside a space", null, warning(space = false, contributed = 3))
    assertEquals(null, warning(space = false, album = true))
    assertEquals(LinkWarning.OthersLeftOut, warning(contributed = 2, knows = false))
    assertEquals(LinkWarning.NothingOwned, warning(contributed = 3, knows = false))
    assertEquals(null, warning(knows = false))
    assertEquals(null, warning(album = true, knows = false))
  }
}

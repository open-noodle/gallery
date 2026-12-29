package de.opennoodle.gallery.feature.cleanup

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.cleanup.CalendarDay
import de.opennoodle.gallery.core.rest.cleanup.CleanupActions
import de.opennoodle.gallery.core.rest.cleanup.CleanupCalendar
import de.opennoodle.gallery.core.rest.cleanup.CleanupFilters
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CleanupSeries
import de.opennoodle.gallery.core.rest.cleanup.CleanupServer
import de.opennoodle.gallery.core.rest.cleanup.CommitResult
import de.opennoodle.gallery.core.rest.cleanup.PhotoDetails
import de.opennoodle.gallery.core.rest.cleanup.QueueCount
import de.opennoodle.gallery.core.rest.cleanup.QueuePage
import de.opennoodle.gallery.core.rest.cleanup.ResolveGroup
import de.opennoodle.gallery.core.rest.cleanup.RewindYear
import de.opennoodle.gallery.core.rest.cleanup.TrashLookup
import de.opennoodle.gallery.core.rest.cleanup.TrashTotal
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy

val Phone = DpSize(412.dp, 915.dp)
val Tablet = DpSize(1280.dp, 800.dp)

@Composable
fun Window(size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
      DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
        GalleryTheme { Box(Modifier.testTag("window")) { content() } }
      }
    }
  }
}

fun rid(n: Int) = RemoteId(5, n.toLong())

fun photo(n: Int, year: Int = 2020, city: String? = "Lisbon", size: Long = 2_000_000) =
  CleanupPhoto(rid(n), false, "IMG_$n.jpg", "$year-08-15T10:00:00.000Z", 4000, 3000, null, size, false, n % 3 == 0, city, false)

/**
 * Marks kept in [folder], read and written on the thread that asks. With the store's own IO thread a session became ready whenever that
 * thread got to run, which Compose's idling does not wait for: on a busy machine a test looked before the page had loaded.
 */
fun marks(folder: java.io.File) = de.opennoodle.gallery.core.rest.cleanup.MarksStore({ folder }, kotlinx.coroutines.Dispatchers.Unconfined)

/** A server that answers as the test says and remembers what it was asked. */
class FakeServer : CleanupServer {
  val calls = mutableListOf<String>()
  val commits = mutableListOf<List<Any?>>()
  var calendarDays = (1..12).flatMap { m -> (1..de.opennoodle.gallery.core.rest.cleanup.daysIn(m)).map { d -> CalendarDay(m * 100 + d, if (d % 4 == 0) 0 else d, m * 100 + d == 814) } }
  var years: Map<Int, List<RewindYear>> = emptyMap()
  var photos: Map<Pair<Int, Int>, List<CleanupPhoto>> = emptyMap()
  var pages: Map<CleanupQueue, List<CleanupPhoto>> = emptyMap()
  var bursts: List<CleanupSeries> = emptyList()
  var duplicates: List<CleanupSeries> = emptyList()
  var counts: Map<CleanupQueue, QueueCount> = emptyMap()
  var inSpaces: Set<RemoteId> = emptySet()
  var refuseCalendar: AppError? = null

  /** While set, a commit waits for it: the server is slow. */
  var hold: kotlinx.coroutines.CompletableDeferred<Unit>? = null

  override suspend fun calendar(): CleanupCalendar {
    calls += "calendar"
    refuseCalendar?.let { throw AppException(it) }
    return CleanupCalendar(calendarDays, 5, calendarDays.count { it.reviewed })
  }

  override suspend fun rewindYears(monthDay: Int) = years[monthDay].orEmpty().also { calls += "years $monthDay" }
  override suspend fun rewindPhotos(monthDay: Int, year: Int) = photos[monthDay to year].orEmpty().also { calls += "photos $monthDay/$year" }
  override suspend fun page(queue: CleanupQueue, cursor: String?, limit: Int, filters: CleanupFilters?): QueuePage {
    calls += "page ${queue.wire} $limit"
    return QueuePage(if (limit == 1) pages[queue].orEmpty().take(1) else pages[queue].orEmpty(), if (queue == CleanupQueue.Bursts) bursts else emptyList(), null)
  }

  override suspend fun count(queue: CleanupQueue, filters: CleanupFilters?) = (counts[queue] ?: QueueCount(pages[queue].orEmpty().size, pages[queue].orEmpty().sumOf { it.fileSize })).also { calls += "count ${queue.wire}" }
  override suspend fun trash() = TrashTotal(4, 9_000_000).also { calls += "trash" }
  override suspend fun commit(queue: CleanupQueue, trash: List<RemoteId>, favorite: List<RemoteId>, keep: List<RemoteId>, completeMonthDay: Int?): CommitResult {
    calls += "commit"
    hold?.await()
    commits += listOf(queue, trash, favorite, keep, completeMonthDay)
    return CommitResult(trash, favorite.size, keep.size, emptyList())
  }

  override suspend fun lookup(ids: List<RemoteId>) = TrashLookup(ids.filter { it in inSpaces }.toSet(), emptySet()).also { calls += "lookup" }
  override suspend fun duplicates() = duplicates.also { calls += "duplicates" }
  override suspend fun resolve(groups: List<ResolveGroup>) = groups.map { it.id }.toSet().also { calls += "resolve" }
  override suspend fun dismiss(group: RemoteId) {
    calls += "dismiss"
  }

  override suspend fun details(id: RemoteId) = PhotoDetails(camera = "Pixel 8", fileName = "IMG.jpg").also { calls += "details" }
  override suspend fun albumsOf(id: RemoteId) = listOf("Summer").also { calls += "albums" }
}

/** Plays nothing, and remembers what it was told. [listener] says what a player would. */
class FakeClip : CardClip {
  val calls = mutableListOf<String>()
  lateinit var listener: CardClip.Listener

  override fun start(into: android.view.TextureView, listener: CardClip.Listener) {
    calls += "start"
    this.listener = listener
  }

  override fun play() {
    calls += "play"
    listener.onPlaying(true)
  }

  override fun pause() {
    calls += "pause"
    listener.onPlaying(false)
  }

  override fun release() {
    calls += "release"
  }
}

/** No pictures, and the videos in [clips]; another has nothing to play. */
class FakeVideos(private val clips: Map<RemoteId, CardClip>) : CleanupPictures by CleanupPictures.None {
  val asked = mutableListOf<RemoteId>()
  override suspend fun video(photo: CleanupPhoto): CardClip? = clips[photo.id].also { asked += photo.id }
}

class FakeActions : CleanupActions {
  val restored = mutableListOf<List<RemoteId>>()
  val stacked = mutableListOf<List<RemoteId>>()
  override suspend fun restore(ids: List<RemoteId>): AppError? = null.also { restored += ids }
  override suspend fun stack(ids: List<RemoteId>): AppError? = null.also { stacked += ids }
}

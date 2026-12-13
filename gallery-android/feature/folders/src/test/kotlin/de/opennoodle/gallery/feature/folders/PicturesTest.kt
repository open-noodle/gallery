package de.opennoodle.gallery.feature.folders

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.FolderOrder
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.folderTree
import de.opennoodle.gallery.core.model.AppError
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.TimeZone

/** Every state of the folder page, light and dark, right to left, at twice the font, on a tablet and lying. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  @Before fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
    compose.setContent { Window(size, dark, fontScale, language, content) }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private val tree = folderTree(
    listOf(
      "/mnt/photos/2023", "/mnt/photos/2024/Holidays in the mountains with the whole family and the dog", "/mnt/photos/2024/Berlin", "/mnt/photos/2024",
      "/mnt/photos/2024/北京", "/mnt/photos/2024/Berlin/raw", "/upload/library/admin",
    ),
    FolderOrder.Ascending,
  )
  private val timelines = FakeTimelines()

  private fun photos(size: Int, notHere: Int = 0, staleSince: Long? = null) =
    FolderPhotos.Shown(timelines.open(TimelineScope.RemoteAssets(emptyList())), snapshot(size), notHere, staleSince)

  @Composable
  private fun Page(path: String, content: FolderContent? = null, photos: FolderPhotos = FolderPhotos.None, order: FolderOrder = FolderOrder.Ascending) = FolderScreen(
    FolderState(path, order, content ?: FolderContent.Shown(tree.find(path)!!, null), photos), StillPictures(), FolderActions({ }, { }, { }), { }, { }, { },
  )

  @Test fun top() = picture("top") { Page("") }
  @Test fun folders() = picture("folders") { Page("mnt/photos") }
  @Test fun foldersDark() = picture("folders-dark", dark = true) { Page("mnt/photos") }
  @Test fun foldersRightToLeft() = picture("folders-rtl", language = "ar") { Page("mnt/photos/2024") }
  @Test fun foldersLargestFont() = picture("folders-font-200", fontScale = 2f, language = "de") { Page("mnt/photos/2024", photos = FolderPhotos.Loading) }
  @Test fun foldersTablet() = picture("folders-tablet", Tablet) { Page("mnt/photos/2024") }
  @Test fun foldersLying() = picture("folders-lying", DpSize(915.dp, 412.dp)) { Page("mnt/photos") }
  @Test fun offline() = picture("offline") { Page("mnt/photos", FolderContent.Shown(tree.find("mnt/photos")!!, NOW)) }
  @Test fun needsServer() = picture("needs-server") { Page("", FolderContent.Missing(AppError.Unreachable)) }
  @Test fun failed() = picture("failed", dark = true) { Page("", FolderContent.Missing(AppError.Bug(IllegalStateException()))) }
  @Test fun loading() = picture("loading") { Page("", FolderContent.Loading) }
  @Test fun gone() = picture("gone") { Page("mnt/x", FolderContent.Gone) }
  @Test fun empty() = picture("empty") { Page("upload/library/admin", photos = photos(0)) }
  @Test fun photosMissing() = picture("photos-missing") { Page("mnt/photos/2023", photos = FolderPhotos.Missing(AppError.Offline)) }
  @Test fun grid() = picture("grid") { Page("mnt/photos/2023", photos = photos(40)) }
  @Test fun gridWithFolders() = picture("grid-with-folders") { Page("mnt/photos/2024", photos = photos(40, notHere = 3), order = FolderOrder.Descending) }
  @Test fun gridDarkRightToLeft() = picture("grid-dark-rtl", dark = true, language = "ar") { Page("mnt/photos/2024/Berlin", photos = photos(40, staleSince = NOW)) }
  @Test fun gridTablet() = picture("grid-tablet", Tablet) { Page("mnt/photos/2024", photos = photos(120)) }
}

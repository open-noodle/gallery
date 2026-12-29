package de.opennoodle.gallery.feature.backup

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupItem
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.backup.BackupGroup
import de.opennoodle.gallery.core.backup.BackupPhoto
import de.opennoodle.gallery.core.backup.BackupPhotos
import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.core.backup.PhotoReason
import de.opennoodle.gallery.core.backup.VerifyGroup
import de.opennoodle.gallery.core.backup.VerifyProgress
import de.opennoodle.gallery.core.backup.VerifyResult
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.awaitCancellation

/** Plain colors instead of photos. */
internal val PlainPictures = DevicePictures { picture, side ->
  val bitmap = createBitmap(side.coerceAtLeast(1), side.coerceAtLeast(1))
  bitmap.eraseColor(Color.hsv(((picture.key.id * 47) % 360 + 360) % 360f, .35f, .8f).toArgb())
  bitmap.asImageBitmap()
}

internal fun photo(id: Long, name: String = "IMG_$id.jpg", reason: PhotoReason? = PhotoReason.Next, remote: RemoteId? = RemoteId(0, id), hashed: Boolean = true) = BackupPhoto(
  BackupItem(
    RowKey(0, id), DeviceKey("external_primary", "v1", id), name, if (hashed) ByteArray(20) { (id + it).toByte() } else null, null, 4_200_000, NOW, 1, NOW - id * 3_600_000,
    DeviceFileType.Image, ".jpg", null, false, DeviceAlbumId("external_primary", "Camera"),
  ),
  reason, remote,
)

/** Every page in every state, with nothing behind its buttons. For the gallery of states and for the pictures of the tests. */
internal object Pages {
  private val nothing = object : StatusActions, AlbumActions, OptionsActions, VerifyActions, IntroActions {
    override fun open(part: BackupPart) = Unit
    override fun remedy(remedy: Remedy) = Unit
    override fun fix(problem: Problem) = Unit
    override fun back() = Unit
    override fun choose(choices: Map<DeviceAlbumId, AlbumSelection>) = Unit
    override fun view(album: DeviceAlbum) = Unit
    override fun done() = Unit
    override fun setEnabled(on: Boolean) = Unit
    override fun setPhotosOnMobileData(on: Boolean) = Unit
    override fun setVideosOnMobileData(on: Boolean) = Unit
    override fun setChargingOnly(on: Boolean) = Unit
    override fun setDelay(seconds: Int) = Unit
    override fun setStaleNotice(on: Boolean) = Unit
    override fun openAlbums() = Unit
    override fun setSyncAlbums(on: Boolean) = Unit
    override fun organizeNow() = Unit
    override fun setSkipShared(on: Boolean) = Unit
    override fun allowNotifications() = Unit
    override fun openChannel(channel: NoticeChannel) = Unit
    override fun start() = Unit
    override fun open(group: VerifyGroup) = Unit
    override fun upload(files: List<DeviceKey>) = Unit
    override fun askPhotos() = Unit
    override fun askNotifications(then: () -> Unit) = Unit
    override fun askLocation(then: () -> Unit) = Unit
    override fun suggest() = Unit
    override fun finish(backup: Boolean) = Unit
  }

  private class Photos(private val photos: List<BackupPhoto>?) : PhotoActions {
    override suspend fun load(after: BackupCursor?): BackupPhotos = photos?.let { BackupPhotos(it, null) } ?: awaitCancellation()
    override fun retry(photos: List<BackupPhoto>) = Unit
    override fun leaveOut(photo: BackupPhoto) = Unit
    override fun upload(photo: BackupPhoto) = Unit
    override fun restore(photo: BackupPhoto) = Unit
    override fun back() = Unit
  }

  val status: Map<String, @Composable () -> Unit> = States.mapValues { (name, state) ->
    { BackupScreen(StatusState(state.first, state.second, if (name == "uploading") 2_400_000 else null, canBackUpNow = true), nothing) }
  }

  private val tooLong = "A very long name of a file that somebody gave to it on another computer.jpg"

  private val lists: Map<String, PhotosState> = (BackupGroup.entries - BackupGroup.Shared).associate { "list-$it".lowercase() to PhotosState(it, 0, SomeAlbums, NOW, false) }

  private fun photos(group: BackupGroup): List<BackupPhoto> = when (group) {
    BackupGroup.Failed -> listOf(
      photo(1, "VID_20251128.mp4", PhotoReason.TooLarge(0)), photo(2, tooLong, PhotoReason.Rejected("Unsupported file type", 0)), photo(3, reason = PhotoReason.Unreadable),
      photo(4, reason = PhotoReason.Changed(0)), photo(5, reason = PhotoReason.Failed(0)),
    )
    BackupGroup.Waiting -> listOf(photo(1), photo(2, tooLong, PhotoReason.NoRoom), photo(3, reason = PhotoReason.Hashing, hashed = false)) + List(8) { photo(10L + it) }
    BackupGroup.NeedsAttention -> listOf(photo(1), photo(2))
    BackupGroup.LeftOut -> listOf(photo(1, reason = PhotoReason.TooLarge(0)), photo(2, reason = PhotoReason.Unreadable), photo(3, reason = null))
    BackupGroup.KeptOff -> listOf(photo(1, reason = null), photo(2, reason = null))
    else -> listOf(photo(1, reason = null), photo(2, tooLong, reason = null), photo(3, reason = null, remote = null))
  }

  private val some = VerifyResult(
    mapOf(
      VerifyGroup.BackedUp to 1_224, VerifyGroup.BackedUpNotCheckable to 8, VerifyGroup.Missing to 2, VerifyGroup.KeptAsDuplicate to 12, VerifyGroup.InServerTrash to 2,
      VerifyGroup.NotHashed to 3, VerifyGroup.Unreadable to 1, VerifyGroup.NeedsAttention to 1, VerifyGroup.Shared to 5, VerifyGroup.NotSupported to 4,
    ),
    emptyMap(), NOW, resynced = true,
  )

  private fun verify(state: VerifyState, away: Boolean = false): @Composable () -> Unit = { VerifyScreen(VerifyPage(state, 1_248, away, NOW, NOW - 28 * DAY), nothing) }

  private fun intro(media: MediaAccess, asked: Boolean, originals: Boolean = false, notifications: Boolean = false): @Composable () -> Unit =
    { IntroScreen(IntroState(DeviceAccess(media, originals), notifications, SomeAlbums, asked, arriving = true), nothing) }

  private val options = BackupOptions(true, false, false, BackgroundRules(false, 30), "Camera", staleNotice = true, notifications = true)

  val others: Map<String, @Composable () -> Unit> = buildMap {
    put("albums") { AlbumsScreen(AlbumsState(SomeAlbums, turnsOn = false), nothing) }
    put("albums-first") { AlbumsScreen(AlbumsState(SomeAlbums.map { it.copy(selection = if (it.isCamera) AlbumSelection.Selected else AlbumSelection.None) }, turnsOn = true), nothing) }
    put("albums-many") { AlbumsScreen(AlbumsState(SomeAlbums.map { it.copy(selection = AlbumSelection.Selected) }, turnsOn = false), nothing) }
    put("albums-none") { AlbumsScreen(AlbumsState(emptyList(), turnsOn = true), nothing) }
    put("albums-loading") { AlbumsScreen(AlbumsState(null, turnsOn = true), nothing) }
    for ((name, state) in lists) put(name) { PhotosScreen(state, Photos(photos(state.group))) }
    put("list-empty") { PhotosScreen(PhotosState(BackupGroup.Failed, 0, SomeAlbums, NOW, false), Photos(emptyList())) }
    put("list-loading") { PhotosScreen(PhotosState(BackupGroup.Waiting, 0, SomeAlbums, NOW, false), Photos(null)) }
    put("list-offline") { PhotosScreen(PhotosState(BackupGroup.InServerTrash, 0, SomeAlbums, NOW, true), Photos(photos(BackupGroup.InServerTrash))) }
    put("list-trying") { PhotosScreen(PhotosState(BackupGroup.Failed, 0, SomeAlbums, NOW, false, busy = setOf(RowKey(0, 1))), Photos(photos(BackupGroup.Failed))) }
    put("verify", verify(VerifyState.Idle))
    put("verify-offline", verify(VerifyState.Idle, away = true))
    put("verify-syncing", verify(VerifyState.Running(VerifyProgress.Syncing)))
    put("verify-running", verify(VerifyState.Running(VerifyProgress.Checking(500))))
    put("verify-again", verify(VerifyState.Running(VerifyProgress.LoadingAgain)))
    put("verify-some", verify(VerifyState.Done(some)))
    put("verify-all", verify(VerifyState.Done(VerifyResult(mapOf(VerifyGroup.BackedUp to 1_248), emptyMap(), NOW, false))))
    put("verify-refused", verify(VerifyState.Refused(GlobalReason.Offline)))
    put("options") { OptionsScreen(options, nothing) }
    put("options-albums") { OptionsScreen(options.copy(syncAlbums = true), nothing) }
    put("options-organizing") { OptionsScreen(options.copy(syncAlbums = true, organizing = Organizing.Running), nothing) }
    put("options-organized") { OptionsScreen(options.copy(syncAlbums = true, organizing = Organizing.Done(12)), nothing) }
    put("options-organize-offline") { OptionsScreen(options.copy(syncAlbums = true, organizing = Organizing.Failed(away = true)), nothing) }
    put("options-off") { OptionsScreen(options.copy(enabled = false), nothing) }
    put("options-silent") { OptionsScreen(options.copy(notifications = false, background = null), nothing) }
    put("notifications") { NotificationsScreen(staleNotice = true, notifications = true, nothing) }
    put("intro-photos", intro(MediaAccess.None, asked = false))
    put("intro-photos-none", intro(MediaAccess.None, asked = true))
    put("intro-photos-some", intro(MediaAccess.Partial, asked = true))
    put("intro-notifications", intro(MediaAccess.Full, asked = true))
    put("intro-location", intro(MediaAccess.Full, asked = true, notifications = true))
    put("intro-albums", intro(MediaAccess.Full, asked = true, originals = true, notifications = true))
    // What is new goes last: a page's place decides which setups draw it.
    put("list-shared") { PhotosScreen(PhotosState(BackupGroup.Shared, 0, SomeAlbums, NOW, false), Photos(photos(BackupGroup.Shared))) }
  }
}

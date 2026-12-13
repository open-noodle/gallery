package de.opennoodle.gallery.app

import android.graphics.Bitmap
import android.os.Process
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.core.content.FileProvider
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.app.platform.AndroidBiometrics
import de.opennoodle.gallery.app.platform.LockedShareProvider
import de.opennoodle.gallery.app.platform.shareIntent
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SharedFile
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DatabaseLockedPhotos
import de.opennoodle.gallery.core.db.DatabaseTimelines
import de.opennoodle.gallery.core.db.RemoteAssetRow
import de.opennoodle.gallery.core.db.patchVisibility
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.upsertAssets
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.image.ServerImages
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.locked.BiometricsState
import de.opennoodle.gallery.feature.locked.SavedPin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.crypto.SecretKeyFactory

/** What of a locked photo stays on a real device: nothing. */
class LockedOnDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val dir = File(context.cacheDir, "locked-test").apply { deleteRecursively(); mkdirs() }
  private val pictures = File(context.cacheDir, "pictures").apply { deleteRecursively() }
  private val outgoing = File(context.cacheDir, "outgoing-locked/test")
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val me = RemoteId(1, 1)

  @After
  fun remove() {
    scope.cancel()
    dir.deleteRecursively()
    pictures.deleteRecursively()
    outgoing.deleteRecursively()
  }

  private object Settings : ImageSettings {
    override val preferRemote = MutableStateFlow(false)
    override val thumbnailBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override val previewBytes = MutableStateFlow(ImageSettings.CACHE_BYTES)
    override suspend fun setPreferRemote(value: Boolean) = Unit
    override suspend fun setCacheBytes(thumbnails: Long, previews: Long) = Unit
  }

  private fun kept() = listOf("thumbnails", "previews").sumOf { File(pictures, it).walk().count { file -> file.isFile } }

  private val png = ByteArrayOutputStream().also { Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

  @Test
  fun a_photo_that_is_locked_leaves_nothing_in_the_caches_and_is_shown_by_its_folder_alone() = runBlocking {
    val db = CoreDatabase.open(BundledSQLiteDriver(), File(dir, "core.sqlite").path)
    val session = Session(AccountKey(me, "here"), 1)
    val open = MutableStateFlow(false)
    val timelines = DatabaseTimelines(scope, db, flowOf(SessionState.Active(session)), MutableStateFlow(ZoneId.of("UTC")), lockedFolder = open)
    val images = Images(context, scope, Settings, ServerImages { png }, flowOf<ServerLink?>(null))
    scope.forgetLocked(DatabaseLockedPhotos(db), images::forget)
    db.write {
      startSession(session)
      upsertAssets(
        List(2) { i ->
          RemoteAssetRow(
            RemoteId(5, i.toLong()), me, byteArrayOf(i.toByte()), "IMG_$i.jpg", "image", "timeline", 0, 0, 0, 0, null, 300, 300, null, false, false, null, null, null, ByteArray(25) { 7 },
          )
        }, me, 0, ZoneId.of("UTC"),
      )
    }
    val main = timelines.open(TimelineScope.Main())!!
    suspend fun ready(size: Int) = withTimeout(10_000) { main.state.filterIsInstance<TimelineState.Ready>().first { it.snapshot.size == size }.snapshot }
    val both = ready(2)
    for (photo in main.details(List(2, both::key)).map(ImageSubject.Photo::of)) {
      images.loader.load(ImageRequest(photo, ImagePurpose.Cell, 200))
      images.loader.load(ImageRequest(photo, ImagePurpose.Preview, 900))
    }
    assertEquals(4, kept())
    val square = ImageSubject.Photo.of(main.details(List(2, both::key)).single { it.ref.remote == RemoteId(5, 0) })
    images.squares.put(square, Bitmap.createBitmap(64, 64, Bitmap.Config.RGB_565))
    withTimeout(10_000) { while (!images.squares.has(square)) kotlinx.coroutines.delay(20) }

    db.write(urgent = true) { patchVisibility(listOf(RemoteId(5, 0)), "locked", 1) }
    ready(1)
    withTimeout(10_000) { while (kept() > 2) kotlinx.coroutines.delay(20) }
    assertEquals("the other photo's", 2, kept())
    images.squares.clear()
    assertFalse("nor its small copy, which was on the disk", images.squares.has(square))

    val locked = timelines.open(TimelineScope.Locked)!!
    open.value = true
    val row = withTimeout(10_000) { locked.state.filterIsInstance<TimelineState.Ready>().first { it.snapshot.size == 1 } }.snapshot.key(0)
    val shown = lockedPictures(images.loader).photo(locked.details(listOf(row)).single(), 200)
    assertTrue(shown != null)
    assertEquals("seen, and kept nowhere", 2, kept())
    open.value = false
    assertEquals(0, locked.details(listOf(row)).size)
    db.close()
  }

  @Test
  fun locked_photos_are_handed_out_by_their_own_provider() {
    outgoing.mkdirs()
    val file = File(outgoing, "secret.png").apply { writeBytes(png) }
    val intent = shareIntent(context, listOf(SharedFile.Copy(file, "image/png")), isLocked = true)
    val uri = intent.clipData!!.getItemAt(0).uri
    assertEquals(LockedShareProvider.AUTHORITY, uri.authority)
    assertEquals("image/png", intent.type)
    assertEquals(null, intent.clipData!!.description.label)
    assertEquals("the app it is shared with reads it", png.size, context.contentResolver.openInputStream(uri)!!.use { it.readBytes().size })
    assertEquals("image/png", context.contentResolver.getType(uri))
    assertTrue("who draws the list of apps is known", Process.SYSTEM_UID in LockedShareProvider.previewers(context))
    assertFalse(Process.myUid() in LockedShareProvider.previewers(context))
    assertTrue("the other provider has none of them", runCatching { FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", file) }.isFailure)
  }

  @Test
  fun the_mark_outlives_the_object() = runBlocking {
    val file = File(dir, "deep/open")
    assertFalse(MarkFile(file).isSet())
    MarkFile(file).set(true)
    MarkFile(file).set(true)
    assertTrue(MarkFile(file).isSet())
    MarkFile(file).set(false)
    assertFalse(MarkFile(file).isSet())
  }

  private fun biometrics(account: () -> String? = { "here" }) =
    AndroidBiometrics(context, File(dir, "pin"), account, { error("no question is asked") }, { })

  @Test
  fun without_fingers_nothing_is_offered_or_kept() = runBlocking {
    val biometrics = biometrics()
    biometrics.refresh()
    if (biometrics.state.value != BiometricsState.None) return@runBlocking
    assertEquals(SavedPin.Unavailable, biometrics.save("123456"))
    assertEquals(0, File(dir, "pin").listFiles().orEmpty().size)
    assertEquals(SavedPin.Failed, biometrics { null }.save("123456"))
  }

  /** Only where a finger is enrolled: elsewhere the Keystore makes no such key. */
  @Test
  fun the_key_is_released_by_a_finger_alone_and_is_tied_to_those_there_are() {
    val key = try {
      KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(AndroidBiometrics.spec()) }.generateKey()
    } catch (_: java.security.GeneralSecurityException) {
      return
    }
    val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java) as KeyInfo
    assertTrue(info.isUserAuthenticationRequired && info.isInvalidatedByBiometricEnrollment)
    assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, info.userAuthenticationType)
    assertEquals("each time", 0, info.userAuthenticationValidityDurationSeconds.coerceAtLeast(0))
  }
}

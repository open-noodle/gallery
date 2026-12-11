package de.opennoodle.gallery.bench

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Rect
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.regex.Pattern
import kotlin.random.Random

/**
 * Backup through the screens of the build that ships: the first run, a photo that arrives on a real server, the process killed, the
 * server away and back. Run like [ConnectTest]. Makes pictures in a folder of its own and deletes them.
 */
class BackupScreensTest {
  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val arguments = InstrumentationRegistry.getArguments()
  private val forwarder = Forwarder(FRONT, SERVER + (arguments.getString("offset")?.toInt() ?: 0))

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  @Before
  fun fresh() {
    assumeTrue("not asked for", "gallery" in arguments.getString("servers").orEmpty().split(','))
    device.wakeUp()
    shell("wm dismiss-keyguard")
    shell("pm clear $APP")
    shell("mkdir -p $FOLDER")
    forwarder.mode = Forwarder.Mode.Forward
  }

  @After
  fun stop() {
    forwarder.close()
    shell("pm clear $APP")
    shell("rm -r $FOLDER")
    scan()
  }

  private fun scan() = shell("content call --uri content://media/external/file --method scan_volume --arg external_primary")

  /** Another one every time: two pictures of the same screen are one photo to a server. */
  private fun photo(name: String) {
    val resolver = InstrumentationRegistry.getInstrumentation().context.contentResolver
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
      put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
      put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/gna-s10")
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    val picture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
    for (x in 0 until 64) for (y in 0 until 64) picture.setPixel(x, y, Random.nextInt() or (0xFF shl 24))
    checkNotNull(resolver.openOutputStream(uri)).use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  private fun launch() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $ACTIVITY")

  private fun find(selector: BySelector, timeout: Long = TIMEOUT): UiObject2 {
    val found = device.wait(Until.findObject(selector), timeout)
    if (found == null) fail("$selector, but ${device.findObjects(By.res(Pattern.compile("(case|intro|verify):.*"))).mapNotNull { runCatching { it.resourceName }.getOrNull() }}")
    return found
  }

  private fun tag(tag: String, timeout: Long = TIMEOUT) = find(By.res(tag), timeout)

  /** Where it is once it has come to rest: cards and the keyboard move what is below them. */
  private fun tap(tag: String) {
    device.waitForIdle()
    var before: Rect? = null
    repeat(20) {
      try {
        val found = tag(tag)
        val now = found.visibleBounds
        if (now == before) return found.click()
        before = now
      } catch (_: StaleObjectException) {
        // The page was drawn anew between finding and tapping.
        before = null
      }
      Thread.sleep(150)
    }
    tag(tag).click()
  }

  /** Only into a field that has the focus: the keyboard moves it while it comes, and its own key acts on the one that has it. */
  private fun type(tag: String, text: String) {
    for (attempt in 1..4) {
      try {
        tap(tag)
        if (device.wait(Until.hasObject(By.res(tag).focused(true)), 3_000) != true) continue
        device.waitForIdle()
        tag(tag).text = text
        return
      } catch (e: StaleObjectException) {
        if (attempt == 4) throw e
      }
    }
    fail("$tag does not take the focus")
  }

  private fun signIn() {
    launch()
    type("address", "http://127.0.0.1:$FRONT")
    // The keyboard's own key: the button moves while the keyboard comes.
    device.pressEnter()
    type("email", "alice@test.local")
    type("password", "password")
    device.pressEnter()
    tap("confirm")
  }

  private fun grant(vararg permissions: String) {
    for (permission in permissions) shell("pm grant $APP android.permission.$permission")
  }

  private val sdk = android.os.Build.VERSION.SDK_INT

  private fun allowPhotos() {
    if (sdk >= 33) grant("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO") else grant("READ_EXTERNAL_STORAGE")
    grant("ACCESS_MEDIA_LOCATION")
  }

  private fun openBackup() {
    tap("account")
    tap("backup")
  }

  private fun leave() {
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    Thread.sleep(2_000)
  }

  private fun sentence() = tag("sentence").contentDescription

  @Test
  fun fromTheFirstRunToEverythingBackedUp() {
    photo("one")
    allowPhotos()
    if (sdk >= 33) grant("POST_NOTIFICATIONS")
    signIn()
    tag("intro:Albums", 30_000)
    // The camera is suggested; here it is a folder of the test's own.
    for (choice in device.findObjects(By.res(Pattern.compile("choice:.*:Off")))) choice.click()
    tap("choice:$BUCKET:On")
    tap("albums-done")
    tag("signed-in")
    openBackup()
    // An emulator may be on a network that costs: the sentence says so, and the option helps.
    if (find(By.res(Pattern.compile("case:(Unmetered|Done)")), 60_000).resourceName == "case:Unmetered") {
      assertEquals("1 photo is waiting for an unmetered network", sentence())
      tap("remedy:Options")
      tap("mobile-photos")
      find(By.res("mobile-photos").checked(true))
      device.pressBack()
    }
    tag("case:Done", 90_000)
    assertEquals("Your photo is backed up", sentence())

    // The process ends and the page is still there.
    leave()
    shell("am kill $APP")
    launch()
    tag("case:Done", 30_000)

    // A photo is taken while the server is away.
    forwarder.mode = Forwarder.Mode.Refuse
    leave()
    photo("two")
    launch()
    tag("case:AwayWaiting", 30_000)
    assertEquals("1 photo is waiting for your server", sentence())
    forwarder.mode = Forwarder.Mode.Forward
    tap("remedy:TryNow")
    tag("case:Done", 90_000)
    assertEquals("All 2 photos are backed up", sentence())

    // Every one, as the server itself says.
    device.findObject(By.res("body"))?.let { tap("verify") }
    tap("start")
    val result = tag("result", 60_000).contentDescription
    assertEquals("All 2 photos are on your server", result)
    device.pressBack()

    // Turned off and on again.
    tap("options")
    tap("enabled")
    device.pressBack()
    tag("case:Off")
    tap("remedy:TurnOn")
    tag("case:Done", 30_000)
  }

  @Test
  fun declinedPhotosAreSaidAndCanBeAllowedLater() {
    signIn()
    tag("intro:Photos", 30_000)
    tap("allow")
    val dialog = device.wait(Until.hasObject(By.pkg(Pattern.compile(".*permissioncontroller.*"))), TIMEOUT)
    assertTrue("Android asks", dialog == true)
    device.pressBack()
    tag("none")
    tap("go-on")
    tag("signed-in")
    openBackup()
    tag("case:NotSetUp")
    tap("remedy:ChooseAlbums")
    tag("no-albums")
  }

  private companion object {
    const val APP = "de.opennoodle.gallery.preview"
    const val ACTIVITY = "$APP/de.opennoodle.gallery.app.MainActivity"
    const val FRONT = 24_800
    const val SERVER = 24_811
    const val TIMEOUT = 15_000L
    const val FOLDER = "/sdcard/Pictures/gna-s10"
    /** What the media store makes of the folder's path. */
    val BUCKET = "/storage/emulated/0/Pictures/gna-s10".lowercase().hashCode().toString()
  }
}

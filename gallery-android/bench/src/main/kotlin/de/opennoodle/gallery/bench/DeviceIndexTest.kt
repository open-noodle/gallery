package de.opennoodle.gallery.bench

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/**
 * The index in the app that ships, through its diagnostics page: permission given in Android's own dialogs, photos taken by
 * another app while it is open, away and dead. Nobody is signed in and no server exists. It empties the camera folder.
 */
@RunWith(AndroidJUnit4::class)
class DeviceIndexTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val device = UiDevice.getInstance(instrumentation)
  private val activity = "$APP/de.opennoodle.gallery.app.MainActivity"

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  /** With quotes, pipes or redirections. */
  private fun script(text: String) {
    // Where the shell of every version of Android can read.
    @Suppress("DEPRECATION")
    val file = File(instrumentation.context.externalMediaDirs.first(), "script.sh")
    file.writeText(text)
    shell("sh ${file.path}")
  }

  private fun take(name: String) {
    script(
      "mkdir -p /sdcard/DCIM/Camera; echo $JPEG | base64 -d > /sdcard/DCIM/Camera/$name; echo $name >> /sdcard/DCIM/Camera/$name; " +
        "content call --uri content://media --method scan_file --arg /storage/emulated/0/DCIM/Camera/$name",
    )
  }

  @Before
  fun fresh() {
    device.wakeUp()
    shell("wm dismiss-keyguard")
    // Other photos would be counted too.
    script("rm -rf /sdcard/DCIM/* /sdcard/Pictures/*; content delete --uri content://media/external/file --where 'media_type IN (1,3)'")
    shell("pm clear $APP")
    for (permission in PERMISSIONS) shell("pm revoke $APP android.permission.$permission")
  }

  @After
  fun clean() = script("rm -rf /sdcard/DCIM/Camera")

  private fun find(selector: BySelector): UiObject2 = checkNotNull(device.wait(Until.findObject(selector), TIMEOUT)) { "no $selector" }

  private fun tap(tag: String) = find(By.res(tag)).click()

  private fun open() {
    shell("am start -W -n $activity")
    device.wait(Until.hasObject(By.pkg(APP)), TIMEOUT)
  }

  private fun openIndex() {
    open()
    tap("settings")
    tap("device-index")
  }

  private fun assertFact(fact: String, within: Long = TIMEOUT) =
    assertNotNull("$fact; ${device.findObjects(By.textContains(": ")).map { it.text }}", device.wait(Until.findObject(By.text(fact)), within))

  private fun allow(vararg buttons: String) {
    tap("grant")
    val button = device.wait(Until.findObject(By.res(Pattern.compile(".*:id/(${buttons.joinToString("|")})"))), TIMEOUT)
    checkNotNull(button) { "no dialog" }.click()
  }

  private fun allowAll() {
    allow("permission_allow_all_button", "permission_allow_button")
    // Android 11 to 13 ask for the location of photos apart.
    device.wait(Until.findObject(By.res(Pattern.compile(".*:id/permission_allow_button"))), 2_000)?.click()
  }

  @Test
  fun photosAreIndexedAsTheyAreTakenWithTheAppOpenAwayAndDead() {
    take("1.jpg")
    take("2.jpg")
    openIndex()
    assertFact("access: None")
    assertFact("index: NoAccess")
    allowAll()
    assertFact("access: Full")
    assertFact("originals: true")
    assertFact("files: 2")
    assertFact("album: Camera 2 None camera shown")
    assertFact("hashing: SignedOut")
    take("3.jpg")
    assertFact("files: 3", SOON)
    script("rm /sdcard/DCIM/Camera/1.jpg")
    assertFact("files: 2", SOON)

    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    take("4.jpg")
    open()
    assertFact("files: 3", SOON)

    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (shell("pidof $APP").isNotEmpty() && System.currentTimeMillis() < deadline) {
      shell("am kill $APP")
      Thread.sleep(200)
    }
    assertEquals("", shell("pidof $APP"))
    take("5.jpg")
    open()
    assertFact("files: 4", SOON)
  }

  @Test
  fun photosThatAreTakenAwayStayAndPhotosThatArePickedAppear() {
    assumeTrue(Build.VERSION.SDK_INT >= 34)
    for (i in 1..3) take("$i.jpg")
    openIndex()
    allow("permission_allow_selected_button")
    // Android's picker, which lies in the media provider.
    pick(1)
    assertFact("access: Partial")
    assertFact("files: 1")
    allow("permission_allow_selected_button")
    pick(2)
    assertFact("files: 2", SOON)
    // Only with everything in sight is what is missing gone.
    shell("pm grant $APP android.permission.READ_MEDIA_IMAGES")
    shell("pm grant $APP android.permission.READ_MEDIA_VIDEO")
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    open()
    assertFact("access: Full")
    assertFact("files: 3")
    shell("pm revoke $APP android.permission.READ_MEDIA_IMAGES")
    shell("pm revoke $APP android.permission.READ_MEDIA_VIDEO")
    shell("pm revoke $APP android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
    // Which killed it.
    shell("am force-stop $APP")
    openIndex()
    assertFact("access: None")
    assertFact("files: 3")
  }

  private fun pick(which: Int) {
    val photos = checkNotNull(device.wait(Until.findObjects(By.descStartsWith("Photo taken")), TIMEOUT)) { "no picker" }
    photos[which - 1].click()
    find(By.text(Pattern.compile("(Add|Allow|Done).*"))).click()
  }

  private companion object {
    const val APP = "de.opennoodle.gallery.preview"
    const val TIMEOUT = 15_000L

    /** Section 9: 2 s, and what it takes to read the screen. */
    const val SOON = 4_000L
    val PERMISSIONS = listOf("READ_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_VISUAL_USER_SELECTED", "ACCESS_MEDIA_LOCATION")

    /** A JPEG of one pixel. */
    const val JPEG = "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAAMCAgICAgMCAgIDAwMDBAYEBAQEBAgGBgUGCQgKCgkICQkKDA8MCgsOCwkJDRENDg8QEBEQCgwSExIQEw8QEBD/yQALCAABAAEBAREA/8wABgAQEAX/2gAIAQEAAD8A0s8g/9k="
  }
}

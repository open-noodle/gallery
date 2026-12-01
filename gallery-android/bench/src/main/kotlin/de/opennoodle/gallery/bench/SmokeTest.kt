package de.opennoodle.gallery.bench

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The build that ships, from outside: a link opened before sign-in goes through the parser, the session and the saved state
 * to the screen, and is still there after a rotation and after Android killed the process.
 */
@RunWith(AndroidJUnit4::class)
class SmokeTest {
  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val activity = "$APP/de.opennoodle.gallery.app.MainActivity"
  private val id = "0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9"
  private val pending = "pending:Asset(id=$id, album=null)"

  private fun shell(command: String) = device.executeShellCommand(command).trim()

  @Before
  fun stopped() {
    device.wakeUp()
    shell("wm dismiss-keyguard")
    shell("pm clear $APP") // signed out
  }

  @After
  fun portrait() {
    device.setOrientationNatural()
    device.unfreezeRotation()
    shell("cmd locale set-app-locales $APP --locales ''")
  }

  private fun assertShown(text: String) =
    assertTrue("$text is shown", device.wait(Until.hasObject(By.pkg(APP).text(text)), TIMEOUT))

  private fun assertPending() =
    assertTrue("the link is still pending", device.wait(Until.hasObject(By.res(pending)), TIMEOUT))

  @Test
  fun launchesRotatesAndSurvivesBeingKilled() {
    shell("am start -W -n $activity")
    assertShown("Gallery Preview")
    assertTrue("no link yet", device.findObjects(By.res(pending)).isEmpty())

    shell("am start -W -n $activity -a android.intent.action.VIEW -d immich://asset?id=$id")
    assertPending()

    device.setOrientationLandscape()
    assertPending()
    device.setOrientationNatural()

    val before = shell("pidof $APP")
    device.pressHome()
    device.wait(Until.gone(By.pkg(APP)), TIMEOUT)
    val deadline = System.currentTimeMillis() + TIMEOUT
    while (shell("pidof $APP").isNotEmpty() && System.currentTimeMillis() < deadline) {
      shell("am kill $APP")
      Thread.sleep(200)
    }
    assertEquals("killed", "", shell("pidof $APP"))

    shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $activity")
    assertPending()
    assertNotNull(before)
    assertTrue("a new process", shell("pidof $APP") != before)
  }

  @Test
  fun aLinkNothingHandlesOpensTheApp() {
    shell("am start -W -n $activity -a android.intent.action.VIEW -d immich://asset?id=not-an-id")
    assertShown("Gallery Preview")
    assertTrue(device.findObjects(By.res(java.util.regex.Pattern.compile("pending:.*"))).isEmpty())
  }

  @Test
  fun arabicIsTranslatedAndMirrored() {
    if (android.os.Build.VERSION.SDK_INT < 33) return
    shell("cmd locale set-app-locales $APP --locales ar")
    shell("am start -W -n $activity")
    assertShown("Gallery Preview")
    val title = device.findObject(By.pkg(APP).text("Gallery Preview")).visibleBounds
    assertTrue("$title is on the right", title.centerX() > device.displayWidth / 2)
    assertTrue("no English", device.findObjects(By.pkg(APP).text("App Version")).isEmpty())
  }

  private companion object {
    const val APP = "de.opennoodle.gallery.preview"
    const val TIMEOUT = 10_000L
  }
}

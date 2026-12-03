package de.opennoodle.gallery.app

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.app.platform.AndroidBiometrics
import de.opennoodle.gallery.feature.locked.BiometricsState
import de.opennoodle.gallery.feature.locked.ReadPin
import de.opennoodle.gallery.feature.locked.SavedPin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The PIN under a real finger. On an emulator with one enrolled, while `adb emu finger touch 1` is sent again and again, with the argument
 * `finger`: `save`, then `read` in another process, then, with a second finger enrolled, `changed`.
 */
class BiometricsOnDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val phase = InstrumentationRegistry.getArguments().getString("finger")
  private val folder = File(context.noBackupFilesDir, "biometrics-test")
  private val problems = ArrayList<Throwable>()

  private fun <T> asked(block: suspend AndroidBiometrics.() -> T): T {
    // The system asks only for an app that is in front.
    InstrumentationRegistry.getInstrumentation().startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val strings = (context.applicationContext as GalleryApp).graph::stringsNow
    val biometrics = AndroidBiometrics(context.applicationContext, folder, { "here" }, strings) { problems += it }
    return runBlocking { withTimeout(60_000) { biometrics.refresh(); biometrics.block() } }
  }

  @Test
  fun save() {
    assumeTrue(phase == "save")
    folder.deleteRecursively()
    asked {
      assertEquals(BiometricsState.Off, state.value)
      assertEquals("$problems", SavedPin.Done, save("123456"))
      assertEquals(BiometricsState.On, state.value)
    }
    assertFalse("sealed", "123456" in folder.listFiles()!!.single().readBytes().decodeToString())
  }

  @Test
  fun read() {
    assumeTrue(phase == "read")
    asked {
      assertEquals(BiometricsState.On, state.value)
      assertEquals("123456", (read() as ReadPin.Pin).pin)
    }
  }

  @Test
  fun changed() {
    assumeTrue(phase == "changed")
    asked {
      assertEquals("no finger is even asked for", ReadPin.Changed, read())
      assertEquals(BiometricsState.Off, state.value)
    }
    assertEquals(0, folder.listFiles().orEmpty().size)
  }
}

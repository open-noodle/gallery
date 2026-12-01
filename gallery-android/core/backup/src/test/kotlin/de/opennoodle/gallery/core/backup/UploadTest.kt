package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.device.Phone
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UploadTest {
  @get:Rule val folder = TemporaryFolder()
  private val cloud = Cloud().start()
  private val me = cloud.user("me")
  private val install by lazy { Install(folder.newFolder()) }

  @After
  fun stop() = cloud.close()

  private fun app(killAt: (String) -> Boolean = { false }, limits: UploadLimits = UploadLimits(parallel = 1), block: suspend App.() -> Unit) = runBlocking {
    App(install, cloud.address, killAt, limits).use { withTimeout(60_000) { it.block() } }
  }

  @Test
  fun `a photo is uploaded`() = app {
    phone.add("a.jpg")
    setUp(me)
    val result = backUp()
    println(logged.joinToString("\n"))
    println(steps)
    println(cloud.requests)
    assertEquals(RunResult(Stop.Done, 1), result)
    assertEquals(listOf("a.jpg"), cloud.of(me).map { it.name })
    println(status())
  }
}

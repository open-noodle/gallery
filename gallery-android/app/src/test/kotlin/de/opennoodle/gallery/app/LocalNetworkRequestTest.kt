package de.opennoodle.gallery.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(AndroidJUnit4::class)
@Config(application = android.app.Application::class)
class LocalNetworkRequestTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val asked = mutableListOf<Int>()
  private val answers = mutableListOf<Boolean?>()
  private lateinit var request: () -> Unit
  private val registry = object : ActivityResultRegistry() {
    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
      asked += requestCode
    }
  }

  private fun show() = compose.setContent {
    val owner = object : ActivityResultRegistryOwner {
      override val activityResultRegistry = registry
    }
    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { request = rememberLocalNetworkRequest(compose.activity) { answers += it } }
  }

  private fun ask() = compose.runOnIdle { request() }
  private fun answer(granted: Boolean, after: Long) = compose.runOnIdle {
    ShadowSystemClock.advanceBy(Duration.ofMillis(after))
    registry.dispatchResult(asked.last(), granted)
  }

  @Test
  fun `a second tap asks nothing while Android is asking, and the next question is put again`() {
    show()
    ask()
    ask()
    assertEquals(1, asked.size)
    answer(granted = false, after = 2_000)
    assertEquals(listOf<Boolean?>(false), answers)
    ask()
    assertEquals(2, asked.size)
    answer(granted = true, after = 2_000)
    assertEquals(listOf<Boolean?>(false, true), answers)
  }

  @Test
  fun `a refusal nobody can have read opens the settings`() {
    show()
    ask()
    answer(granted = false, after = 10)
    assertEquals(listOf<Boolean?>(null), answers)
    assertEquals("package:${compose.activity.packageName}", shadowOf(compose.activity).nextStartedActivity?.dataString)
  }
}

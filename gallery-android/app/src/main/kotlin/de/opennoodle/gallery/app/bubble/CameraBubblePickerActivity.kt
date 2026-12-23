package de.opennoodle.gallery.app.bubble

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import de.opennoodle.gallery.app.AppCore
import de.opennoodle.gallery.app.GalleryApp
import de.opennoodle.gallery.app.platform.LanguageSetting
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.feature.collections.pick.TargetsPicker
import de.opennoodle.gallery.feature.settings.themeSettings
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.motion.rememberHaptics
import kotlinx.coroutines.launch

/**
 * The bubble's picker: a sheet over the camera, in a task of its own so the app's own screens stay as they were. What is chosen
 * applies as it closes, however it closes (Done, a swipe, Home), so one visit is one change of where photos go.
 */
class CameraBubblePickerActivity : ComponentActivity() {
  private val graph by lazy { (application as GalleryApp).graph }
  private var core: AppCore? = null
  private var chosen by mutableStateOf<List<CollectionTarget>?>(null)
  private var applied = false

  override fun attachBaseContext(base: Context) = super.attachBaseContext(LanguageSetting.wrap(base))

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    // Opened from the notification, the process may be starting just now.
    lifecycleScope.launch {
      val core = runCatching { graph.core.await() }.getOrNull()?.takeIf { it.cameraBubble.isSignedIn } ?: return@launch finish()
      this@CameraBubblePickerActivity.core = core
      core.cameraBubble.pickerOpen.value = true
      if (chosen == null) chosen = core.cameraBubble.chosen.value
      show(core)
    }
  }

  @OptIn(ExperimentalMaterial3Api::class)
  private fun show(core: AppCore) {
    setContent {
      val settings by core.appSettings.state.collectAsStateWithLifecycle()
      val context by core.collectionContext.collectAsStateWithLifecycle(null)
      ProvideStrings(graph.strings) {
        ProvideMotionPolicy {
          CompositionLocalProvider(LocalHaptics provides rememberHaptics(remember { { core.appSettings.state.value.haptics } })) {
            GalleryTheme(settings.themeSettings) {
              val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
              val scope = rememberCoroutineScope()
              val close: () -> Unit = { scope.launch { sheet.hide() }.invokeOnCompletion { finish() } }
              Sheet(tr(S.camera_bubble_picker_title), { finish() }, state = sheet) {
                val now = chosen.orEmpty()
                context?.let { context ->
                  TargetsPicker(now, core.collections, context, core.collectionPictures, { chosen = it }, Modifier.weight(1f, fill = false).heightIn(min = 120.dp))
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                  SecondButton(tr(S.clear), { chosen = emptyList() }, Modifier.weight(1f), enabled = now.isNotEmpty())
                  MainButton(tr(S.done), close, Modifier.weight(1f))
                }
              }
            }
          }
        }
      }
    }
  }

  override fun onStart() {
    super.onStart()
    applied = false
    core?.cameraBubble?.pickerOpen?.value = true
  }

  override fun onStop() {
    apply()
    core?.cameraBubble?.pickerOpen?.value = false
    // Home or the camera's own button: the sheet would be left behind under the next app.
    if (!isChangingConfigurations) finish()
    super.onStop()
  }

  private fun apply() {
    if (applied) return
    applied = true
    val core = core ?: return
    chosen?.let(core.cameraBubble::choose)
  }

  companion object {
    fun intent(context: Context): Intent =
      Intent(context, CameraBubblePickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
  }
}

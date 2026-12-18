package de.opennoodle.gallery.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import de.opennoodle.gallery.app.platform.LanguageSetting
import de.opennoodle.gallery.feature.backup.BackupGallery
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.motion.rememberHaptics

/** See [BackupGallery]. */
class BackupGalleryActivity : ComponentActivity() {
  override fun attachBaseContext(base: Context) = super.attachBaseContext(LanguageSetting.wrap(base))

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    setContent {
      ProvideStrings((application as GalleryApp).graph.strings) {
        ProvideMotionPolicy {
          CompositionLocalProvider(LocalHaptics provides rememberHaptics()) {
            GalleryTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { BackupGallery() } }
          }
        }
      }
    }
  }
}

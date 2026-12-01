package de.opennoodle.gallery.app

import android.content.Intent
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.opennoodle.gallery.core.http.LogLevel
import de.opennoodle.gallery.feature.connect.ConnectScreen
import de.opennoodle.gallery.feature.connect.ConnectState
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.motion.rememberHaptics

class MainActivity : ComponentActivity() {
  private val graph by lazy { (application as GalleryApp).graph }
  private val model: MainViewModel by viewModels {
    viewModelFactory {
      initializer {
        MainViewModel(createSavedStateHandle(), graph.session) {
          graph.log.write(LogLevel.Info, "link", "a link nothing handles")
        }
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    if (savedInstanceState == null) open(intent)
    keepSplashUntilReady()
    setContent {
      val state by model.state.collectAsStateWithLifecycle()
      ProvideStrings(graph.strings) {
        ProvideMotionPolicy {
          CompositionLocalProvider(LocalHaptics provides rememberHaptics()) {
            GalleryTheme {
              state?.let {
                ConnectScreen(
                  ConnectState(getString(R.string.app_name), BuildConfig.VERSION_NAME, pending = it.pending),
                  Modifier.semantics { testTagsAsResourceId = true },
                )
              }
            }
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    open(intent)
  }

  private fun open(intent: Intent) {
    if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let(model::open)
  }

  private fun keepSplashUntilReady() {
    val content = findViewById<android.view.View>(android.R.id.content)
    content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
      override fun onPreDraw(): Boolean {
        if (model.state.value == null) return false
        content.viewTreeObserver.removeOnPreDrawListener(this)
        return true
      }
    })
  }
}

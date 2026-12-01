package de.opennoodle.gallery.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.opennoodle.gallery.app.platform.LanguageSetting
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.feature.connect.ConnectModel
import de.opennoodle.gallery.feature.connect.OAuthBrowser
import de.opennoodle.gallery.feature.connect.Step
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.motion.rememberHaptics
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  private val graph by lazy { (application as GalleryApp).graph }
  private val model: MainViewModel by viewModels {
    viewModelFactory {
      initializer {
        MainViewModel(createSavedStateHandle(), graph.scope.async { graph.core.await().sessions }) {
          graph.log.write(LogLevel.Info, "link", "a link nothing handles")
        }
      }
    }
  }
  private val connect: ConnectModel by viewModels {
    viewModelFactory {
      initializer {
        ConnectModel(
          createSavedStateHandle(),
          graph.scope.async { graph.core.await().signIn },
          checkNotNull(ServerVersion.parse(BuildConfig.GALLERY_VERSION)),
        )
      }
    }
  }
  private lateinit var browser: OAuthBrowser

  override fun attachBaseContext(base: Context) = super.attachBaseContext(LanguageSetting.wrap(base))

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    browser = OAuthBrowser(this, this, ComponentName(this, OAuthCallbackActivity::class.java), ::answered)
    lifecycleScope.launch { connect.pages.collect { if (!browser.open(it)) connect.noBrowser() } }
    // No server is chosen, so no sign-in is under way.
    lifecycleScope.launch { connect.state.map { it.step == Step.Address }.distinctUntilChanged().collect { if (it) browser.done() } }
    if (savedInstanceState == null) open(intent)
    keepSplashUntilReady()
    setContent {
      val state by model.state.collectAsStateWithLifecycle()
      val failure by graph.startup.failure.collectAsStateWithLifecycle()
      ProvideStrings(graph.strings) {
        ProvideMotionPolicy {
          CompositionLocalProvider(LocalHaptics provides rememberHaptics()) {
            GalleryTheme {
              failure?.let { Failure(it) } ?: state?.let { main ->
                AppContent(graph, model, connect, main, this, Modifier.semantics { testTagsAsResourceId = true })
              }
            }
          }
        }
      }
    }
  }

  @Composable
  private fun Failure(failure: Exception) = StartupFailureScreen(
    failure, graph.startup::retry, { copyDetails(this, failure) }, { lifecycleScope.launch { shareLog(this@MainActivity) { graph.log.export(it) } } },
    { clearAppData(this) }, Modifier.semantics { testTagsAsResourceId = true },
  )

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    open(intent)
  }

  private fun open(intent: Intent) {
    when (intent.action) {
      Intent.ACTION_VIEW -> intent.dataString?.let(model::open)
      OAuthCallbackActivity.ACTION -> answered(intent.dataString)
    }
  }

  private fun answered(callback: String?) {
    browser.done()
    connect.oauthAnswered(callback)
  }

  private fun keepSplashUntilReady() {
    val content = findViewById<android.view.View>(android.R.id.content)
    content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
      override fun onPreDraw(): Boolean {
        if (model.state.value == null && graph.startup.failure.value == null) return false
        content.viewTreeObserver.removeOnPreDrawListener(this)
        return true
      }
    })
  }
}

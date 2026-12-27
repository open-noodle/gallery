package de.opennoodle.gallery.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import de.opennoodle.gallery.ui.design.shell.SystemBarLooks
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.opennoodle.gallery.app.background.AndroidHealth
import de.opennoodle.gallery.app.background.BackupNotices
import de.opennoodle.gallery.app.platform.LanguageSetting
import de.opennoodle.gallery.app.platform.aboutDevice
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.backup.BackupGroup
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.connect.ConnectModel
import de.opennoodle.gallery.feature.connect.OAuthBrowser
import de.opennoodle.gallery.feature.settings.themeSettings
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.motion.rememberHaptics
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import de.opennoodle.gallery.app.platform.ExternalEditSessions

class MainActivity : ComponentActivity() {
  private lateinit var editLauncher: ActivityResultLauncher<Intent>
  private var editResult: ((Intent?) -> Unit)? = null

  private fun reconcileExternalEdits() {
    lifecycleScope.launch(Dispatchers.IO) {
      val sessions = ExternalEditSessions(applicationContext)
      repeat(12) {
        sessions.reconcile()
        if (!sessions.pending()) return@launch
        delay(5_000)
      }
    }
  }

  fun edit(intent: Intent, result: (Intent?) -> Unit): Boolean {
    editResult = result
    return try {
      editLauncher.launch(intent)
      true
    } catch (_: SecurityException) {
      if (intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0) {
        intent.flags = intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION.inv()
        try {
          editLauncher.launch(intent)
          true
        } catch (_: SecurityException) {
          editResult = null
          false
        }
      } else {
        editResult = null
        false
      }
    }
  }

  private val graph by lazy { (application as GalleryApp).graph }
  private val model: MainViewModel by viewModels {
    viewModelFactory {
      initializer {
        MainViewModel(
          createSavedStateHandle(), graph.scope.async { graph.core.await().sessions }, Registry::canOpen,
          { graph.coreNow()?.appSettings?.state?.value?.readOnly == true },
        ) { graph.log.write(LogLevel.Info, "link", "opened nothing: $it") }
      }
    }
  }
  private val connect: ConnectModel by viewModels {
    viewModelFactory {
      initializer {
        ConnectModel(
          createSavedStateHandle(),
          graph.scope.async { graph.core.await().signIn },
          APP_VERSIONS,
          localNetworkAllowed = { AndroidHealth.mayReachLocalNetwork(application) },
        )
      }
    }
  }
  private lateinit var browser: OAuthBrowser

  override fun attachBaseContext(base: Context) = super.attachBaseContext(LanguageSetting.wrap(base))

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    editLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      editResult?.invoke(it.data)
      editResult = null
      reconcileExternalEdits()
    }
    reconcileExternalEdits()
    browser = OAuthBrowser(this, this, ComponentName(this, OAuthCallbackActivity::class.java), ::answered)
    // Android's question before photos of this phone are deleted. Registered with every activity, so an answer that comes to a new
    // one after a rotation still arrives.
    val asks = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { graph.questions.answered(it.resultCode == RESULT_OK) }
    graph.questions.attach(asks)
    lifecycle.addObserver(object : DefaultLifecycleObserver {
      override fun onDestroy(owner: LifecycleOwner) = graph.questions.detach(asks)
    })
    lifecycleScope.launch { connect.pages.collect { if (!browser.open(it)) connect.noBrowser() } }
    // Only the end of the attempt ends the claim on the scheme, not whoever sends an answer.
    lifecycleScope.launch { connect.awaitsBrowser.collect { if (it == false) browser.done() } }
    lifecycleScope.launch { graph.core.await().locked.leaves.collect { model.navigate { it.withoutLocked() } } }
    if (savedInstanceState == null) open(intent)
    keepSplashUntilReady()
    setContent {
      val state by model.state.collectAsStateWithLifecycle()
      val failure by graph.startup.failure.collectAsStateWithLifecycle()
      // Ready before the splash goes, so no frame has another theme.
      val core = remember(state) { if (state != null) graph.coreNow() else null }
      val settings by remember(core) { core?.appSettings?.state ?: MutableStateFlow(AppSettings()) }.collectAsStateWithLifecycle()
      val theme = remember(settings) { settings.themeSettings }
      SystemBars(theme.isDark(isSystemInDarkTheme()))
      ProvideStrings(graph.strings) {
        ProvideMotionPolicy {
          val haptics = remember { { currentHaptics() } }
          CompositionLocalProvider(LocalHaptics provides rememberHaptics(haptics)) {
            GalleryTheme(theme) {
              val main = state
              if (failure != null) Failure(failure!!)
              else if (main != null && core != null) AppContent(graph, core, model, connect, main, settings, this, Modifier.semantics { testTagsAsResourceId = true })
            }
          }
        }
      }
    }
  }

  private fun currentHaptics() = graph.coreNow()?.appSettings?.state?.value?.haptics ?: true

  /** Their icons follow the app's theme, which may not be the system's, where no page says what lies behind them. */
  @Composable
  private fun SystemBars(dark: Boolean) {
    LaunchedEffect(dark) { SystemBarLooks.of(window).theme(dark) }
  }

  @Composable
  private fun Failure(failure: Exception) = StartupFailureScreen(
    failure, graph.startup::retry, { copyDetails(this, failure) },
    { lifecycleScope.launch { shareLog(this@MainActivity) { exportFailure(graph.log, failure, aboutDevice(this@MainActivity), it) } } },
    { clearAppData(this) }, Modifier.semantics { testTagsAsResourceId = true },
  )

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    open(intent)
  }

  private fun open(intent: Intent) {
    // Recents start the app again with what started it: a link is not followed twice, and nothing is uploaded or shown twice.
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 && intent.action in FROM_OTHERS) return
    when (intent.action) {
      Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> receive(intent)
      Intent.ACTION_VIEW -> if (intent.data?.scheme.equals("content", ignoreCase = true)) receive(intent) else intent.dataString?.let(model::open)
      OAuthCallbackActivity.ACTION -> answered(intent.dataString)
      BackupNotices.SHOW -> model.open(Route.Backup)
      BackupNotices.SHOW_FAILED -> model.open(Route.BackupPhotos(BackupGroup.Failed.name))
    }
  }

  /**
   * Files of another app: read out of the intent now, copied while the sender still allows it, shown at once, after a sign-in where
   * nobody is signed in. Somebody else has the phone in read-only mode: nothing is read.
   */
  private fun receive(intent: Intent) {
    lifecycleScope.launch {
      val core = graph.core.await()
      if (core.appSettings.state.value.readOnly) return@launch model.tell(LinkNotice.ReadOnly)
      val received = core.incoming.read(intent) ?: return@launch model.tell(LinkNotice.Unsupported)
      graph.scope.launch { core.incoming.receive(received, model::open) }
    }
  }

  private fun answered(callback: String?) = connect.oauthAnswered(callback)

  private companion object {
    val FROM_OTHERS = setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)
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

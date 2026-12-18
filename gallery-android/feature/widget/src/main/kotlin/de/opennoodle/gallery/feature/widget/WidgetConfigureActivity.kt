package de.opennoodle.gallery.feature.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.motion.rememberHaptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** What the launcher opens for a photo frame, a Space pulse, a mosaic, a person or a Birthdays widget, when it is added and from its menu. */
class WidgetConfigureActivity : ComponentActivity() {
  override fun attachBaseContext(base: Context) = super.attachBaseContext((base.applicationContext as? WidgetHost)?.localized(base) ?: base)

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
    // Whoever leaves by going back has added nothing.
    result(id, Activity.RESULT_CANCELED)
    // Any app may start it, and for a widget that is not ours there is nothing to set.
    val kind = boundWidgets(this)[id]?.takeIf { it == WidgetKind.Random || it == WidgetKind.Pulse || it == WidgetKind.Mosaic || it == WidgetKind.Person || it == WidgetKind.Birthdays } ?: return finish()
    setContent {
      val widgets by produceState<Result<Widgets>?>(null) {
        value = try {
          Result.success((application as WidgetHost).widgets())
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Result.failure(e)
        }
      }
      val ready = widgets?.getOrNull()
      val theme = ready?.theme?.collectAsStateWithLifecycle()?.value ?: ThemeSettings()
      SystemBars(theme.isDark(isSystemInDarkTheme()))
      val strings = remember(ready) { (application as WidgetHost).strings() }
      CompositionLocalProvider(LocalStrings provides strings, LocalHaptics provides rememberHaptics { true }) {
        ProvideMotionPolicy {
          GalleryTheme(theme) {
            if (widgets?.isFailure == true) LaunchedEffect(Unit) { finish() }
            if (ready == null) ConfigureScreen(ConfigureState.Loading, WidgetSettings(), {}, {}, ::finish, kind = kind) else Configure(ready, id, kind)
          }
        }
      }
    }
  }

  @Composable
  private fun Configure(widgets: Widgets, id: Int, kind: WidgetKind) {
    val session by widgets.session.collectAsStateWithLifecycle()
    val account = (session as? SessionState.Active)?.session?.account
    val albums by remember(account) { widgets.albums }.collectAsState(null)
    val spaces by remember(account) { widgets.spaces }.collectAsState(null)
    // The server's, as the People page shows them; until they are read a person that was chosen stays chosen.
    val people by remember(account) { widgets.people }.collectAsState(null)
    // What was chosen and not kept yet is still there after the screen was turned.
    var edited by rememberSaveable { mutableStateOf<String?>(null) }
    // A pulse shows All Spaces until one is chosen, a Birthdays widget everyone's.
    val fresh = when (kind) {
      WidgetKind.Pulse -> WidgetSettings(choice = PhotoChoice.Spaces)
      WidgetKind.Birthdays -> WidgetSettings(choice = PhotoChoice.Birthdays(null))
      else -> WidgetSettings()
    }
    val settings = edited?.let { Json.decodeFromString<WidgetSettings>(it) } ?: account?.let { widgets.store[id].settings[it.local] } ?: fresh
    val state = configureState(account != null, albums, spaces, people?.takeIf { it.origin != PeopleOrigin.Nowhere }?.people)
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    ConfigureScreen(
      state, settings, { edited = Json.encodeToString(it) },
      onDone = {
        if (!saving) {
          saving = true
          scope.launch {
            val kept = when {
              state !is ConfigureState.Ready -> settings
              kind == WidgetKind.Pulse -> settings.amongSpaces(state)
              kind == WidgetKind.Mosaic -> settings.amongCollections(state) ?: return@launch run { saving = false }
              kind == WidgetKind.Person -> settings.amongPeople(state) ?: return@launch run { saving = false }
              kind == WidgetKind.Birthdays -> settings.amongBirthdays(state)
              else -> settings
            }
            widgets.set(id, kept)
            result(id, Activity.RESULT_OK)
            finish()
          }
        }
      },
      onBack = ::finish,
      kind = kind,
    )
  }

  private fun result(id: Int, code: Int) = setResult(code, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))

  @Composable
  private fun SystemBars(dark: Boolean) {
    LaunchedEffect(dark) {
      WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = !dark
        isAppearanceLightNavigationBars = !dark
      }
    }
  }
}

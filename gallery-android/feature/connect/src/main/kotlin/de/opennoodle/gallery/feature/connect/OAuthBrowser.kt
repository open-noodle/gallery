package de.opennoodle.gallery.feature.connect

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.result.ActivityResultCaller
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import de.opennoodle.gallery.core.rest.connect.SignIn

/**
 * Opens the identity provider's page. An Auth Tab hands the redirect back to this app alone, with no scheme claimed. A
 * browser without Auth Tabs opens the page in a Custom Tab; the redirect then comes back through [callback], an activity
 * that claims `app.immich` and is enabled only meanwhile. The Flutter app and Immich claim the same scheme, so Android may
 * ask which app to use.
 */
class OAuthBrowser(
  private val context: Context,
  caller: ActivityResultCaller,
  private val callback: ComponentName,
  /** The redirect, or null when the browser was closed. */
  private val onAnswer: (String?) -> Unit,
) {
  private val authTab = AuthTabIntent.registerActivityResultLauncher(caller) { result ->
    onAnswer(result.resultUri?.toString().takeIf { result.resultCode == AuthTabIntent.RESULT_OK })
  }

  /** False without a browser. */
  fun open(url: String): Boolean {
    val browser = CustomTabsClient.getPackageName(context, emptyList())
    return try {
      if (browser != null && CustomTabsClient.isAuthTabSupported(context, browser)) {
        AuthTabIntent.Builder().build().launch(authTab, url.toUri(), SignIn.CALLBACK_SCHEME)
      } else {
        listen(true)
        CustomTabsIntent.Builder().build().launchUrl(context, url.toUri())
      }
      true
    } catch (_: ActivityNotFoundException) {
      listen(false)
      false
    }
  }

  /** Stops claiming the scheme. */
  fun done() = listen(false)

  private fun listen(on: Boolean) {
    val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    if (context.packageManager.getComponentEnabledSetting(callback) != state) {
      context.packageManager.setComponentEnabledSetting(callback, state, PackageManager.DONT_KILL_APP)
    }
  }
}

package de.opennoodle.gallery.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Where a Custom Tab returns from the identity provider. Disabled except while one is open ([OAuthBrowser]). */
class OAuthCallbackActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    startActivity(
      Intent(this, MainActivity::class.java).setAction(ACTION).setData(intent.data)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )
    finish()
  }

  companion object {
    const val ACTION = "de.opennoodle.gallery.OAUTH_CALLBACK"
  }
}

package de.opennoodle.gallery.app

import android.app.Application
import android.content.Context
import android.os.StrictMode
import android.util.Log
import androidx.work.Configuration
import de.opennoodle.gallery.app.platform.LanguageSetting
import de.opennoodle.gallery.app.platform.LinkClaim
import de.opennoodle.gallery.feature.widget.WidgetHost
import de.opennoodle.gallery.feature.widget.Widgets
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class GalleryApp : Application(), WidgetHost, Configuration.Provider {
  lateinit var graph: AppGraph
    private set

  override fun onCreate() {
    super.onCreate()
    if (BuildConfig.DEBUG) strictMode()
    graph = AppGraph(this)
    graph.scope.launch(Dispatchers.IO) { LinkClaim.settle(this@GalleryApp) }
  }

  override suspend fun widgets(): Widgets = graph.core.await().widgets
  override fun strings(): Strings = graph.stringsNow()
  override fun localized(base: Context): Context = LanguageSetting.wrap(base)

  /** Made when a widget wants it, not at every start. Its jobs' numbers are not those of `AndroidJobs`. */
  override val workManagerConfiguration: Configuration
    get() = Configuration.Builder().setJobSchedulerJobIdRange(100_000, 199_999).setMinimumLoggingLevel(Log.WARN).build()

  private fun strictMode() {
    StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
    StrictMode.setVmPolicy(
      // Not detectAll: plain http to a home server is allowed, and the platform itself uses non-SDK interfaces.
      StrictMode.VmPolicy.Builder()
        .detectActivityLeaks()
        .detectLeakedClosableObjects()
        .detectLeakedRegistrationObjects()
        .detectLeakedSqlLiteObjects()
        .detectFileUriExposure()
        .detectContentUriWithoutPermission()
        .detectCredentialProtectedWhileLocked()
        .detectImplicitDirectBoot()
        .penaltyLog()
        .build(),
    )
  }
}

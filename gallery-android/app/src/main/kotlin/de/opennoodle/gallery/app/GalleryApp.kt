package de.opennoodle.gallery.app

import android.app.Application
import android.os.StrictMode

class GalleryApp : Application() {
  lateinit var graph: AppGraph
    private set

  override fun onCreate() {
    super.onCreate()
    if (BuildConfig.DEBUG) strictMode()
    graph = AppGraph(this)
  }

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

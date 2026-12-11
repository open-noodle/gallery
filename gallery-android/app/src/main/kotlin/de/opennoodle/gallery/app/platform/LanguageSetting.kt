package de.opennoodle.gallery.app.platform

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.os.StrictMode
import androidx.core.content.edit
import de.opennoodle.gallery.ui.design.strings.AppLocale

/** The app's own language. Android keeps it from 13 on and offers it in its settings; before that it is kept here. */
class LanguageSetting(private val context: Context, private val shipped: () -> List<AppLocale>) {
  /** Null while the device's languages are followed. */
  fun current(): AppLocale? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return stored(context)
    val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
    return if (locales.isEmpty) null else AppLocale.choose(List(locales.size()) { locales[it].toLanguageTag() }, shipped())
  }

  fun choose(locale: AppLocale?, activity: Activity) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      context.getSystemService(LocaleManager::class.java).applicationLocales =
        if (locale == null) LocaleList.getEmptyLocaleList() else LocaleList(locale.locale)
    } else {
      preferences(context).edit { if (locale == null) remove(KEY) else putString(KEY, locale.tag) }
      activity.recreate()
    }
  }

  companion object {
    private const val KEY = "language"

    /** For [Activity.attachBaseContext]. */
    fun wrap(base: Context): Context {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
      val locale = stored(base) ?: return base
      return base.createConfigurationContext(Configuration().apply { setLocales(LocaleList(locale.locale)) })
    }

    private fun stored(context: Context): AppLocale? {
      // Wanted before the first frame, and a few bytes.
      val policy = StrictMode.allowThreadDiskReads()
      try {
        return preferences(context).getString(KEY, null)?.let(::AppLocale)
      } finally {
        StrictMode.setThreadPolicy(policy)
      }
    }

    private fun preferences(context: Context) = context.getSharedPreferences("app", Context.MODE_PRIVATE)
  }
}

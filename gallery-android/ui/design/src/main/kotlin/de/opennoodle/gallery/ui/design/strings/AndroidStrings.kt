package de.opennoodle.gallery.ui.design.strings

import android.content.Context
import android.content.res.Configuration
import android.icu.text.MessageFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

object AndroidMessageFormats : MessageFormats {
  override fun compile(pattern: String, locale: java.util.Locale): MessageFormats.Message {
    val format = MessageFormat(pattern, locale)
    // MessageFormat is not thread-safe, and strings are read from workers as well as screens.
    return MessageFormats.Message { arguments -> synchronized(format) { format.format(arguments) } }
  }
}

/** Reads catalogs from the assets. English is kept; a locale is loaded when it is first wanted. */
class StringsLoader(private val context: Context) {
  val shipped: List<AppLocale> by lazy { read("locales.txt").decodeToString().lines().map(::AppLocale) }

  private val english by lazy { StringCatalog(read("en.bin")) }
  private var last: Strings? = null

  fun load(configuration: Configuration): Strings {
    val wanted = List(configuration.locales.size()) { configuration.locales[it].toLanguageTag() }
    return load(AppLocale.choose(wanted, shipped))
  }

  @Synchronized
  fun load(locale: AppLocale): Strings {
    last?.let { if (it.locale == locale) return it }
    val translated = if (locale == AppLocale.English) null else StringCatalog(read("${locale.tag}.bin"))
    return Strings(locale, translated, english, AndroidMessageFormats).also { last = it }
  }

  private fun read(name: String) = context.assets.open("strings/$name").use { it.readBytes() }
}

val LocalStrings = staticCompositionLocalOf<Strings> { error("no strings provided") }

@Composable
fun ProvideStrings(loader: StringsLoader, content: @Composable () -> Unit) {
  val configuration = LocalConfiguration.current
  val strings = remember(loader, configuration) { loader.load(configuration) }
  CompositionLocalProvider(LocalStrings provides strings, content = content)
}

@Composable
fun rememberStringsLoader(): StringsLoader {
  val context = LocalContext.current.applicationContext
  return remember(context) { StringsLoader(context) }
}

@Composable
fun tr(key: StringKey, vararg arguments: Pair<String, Any>): String = LocalStrings.current.get(key, *arguments)

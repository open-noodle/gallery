package de.opennoodle.gallery.buildlogic

import groovy.json.JsonSlurper
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

/** Turns locale JSON into catalogs loaded at runtime: plurals, nested selects and tags exceed Android resources. */
object Translations {
  /** `admin` is the web's administration pages. Nothing in the app reads it, and it is a fifth of every file. */
  private val webOnly = setOf("admin")

  /** The locales the Flutter app offers, as (file name, BCP-47 tag), read from its own list so the two stay equal. */
  fun locales(localesDart: String): List<Pair<String, String>> {
    val subtags = Regex("""Locale\.fromSubtags\(languageCode: '(\w+)', scriptCode: '(\w+)'\)""")
    val plain = Regex("""(?<!const )Locale\('(\w+)'(?:, '(\w+)')?\)""")
    val map = localesDart.substringAfter("locales = {").substringBefore("};")
    return map.lines().mapNotNull { line ->
      val match = subtags.find(line) ?: plain.find(line) ?: return@mapNotNull null
      val parts = match.groupValues.drop(1).filter { it.isNotEmpty() }
      parts.joinToString("_") to parts.joinToString("-")
    }
  }

  fun flatten(json: String): Map<String, String> {
    val out = sortedMapOf<String, String>()
    fun walk(prefix: String, node: Any?) {
      when (node) {
        is Map<*, *> -> node.forEach { (key, value) -> walk(if (prefix.isEmpty()) "$key" else "$prefix.$key", value) }
        is String -> out[prefix] = node
        else -> error("$prefix is neither a string nor a group of strings")
      }
    }
    walk("", JsonSlurper().parseText(json))
    return out.filterKeys { it.substringBefore('.') !in webOnly }
  }

  fun identifier(key: String): String = key.replace(Regex("[^A-Za-z0-9_]"), "_").let { if (it[0].isDigit()) "_$it" else it }

  /** Values by position in [keys]: a count, a length per key (-1 where the locale has none), then UTF-8. */
  fun catalog(keys: List<String>, values: Map<String, String>): ByteArray {
    val texts = keys.map { values[it]?.toByteArray() }
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
      out.writeInt(texts.size)
      texts.forEach { out.writeInt(it?.size ?: -1) }
      texts.forEach { if (it != null) out.write(it) }
    }
    return bytes.toByteArray()
  }

  fun keysSource(packageName: String, keys: List<String>): String {
    val names = keys.map { identifier(it) }
    val clashes = keys.groupBy { identifier(it) }.filterValues { it.size > 1 }.values
    require(clashes.isEmpty()) { "keys that differ only in punctuation: $clashes" }
    return buildString {
      append("// Generated from i18n/en.json by build-logic's Translations.\n")
      append("@file:Suppress(\"ObjectPropertyName\", \"unused\")\n\npackage $packageName\n\n")
      append("/** Every translated string. A key that is gone from en.json does not compile. */\nobject S {\n")
      names.forEachIndexed { index, name -> append("  val `$name` get() = StringKey($index)\n") }
      append("\n  const val COUNT = ${keys.size}\n}\n")
    }
  }

  /**
   * Android's own resources, for the few strings the system reads from the manifest before the app runs, such as a widget's name
   * in the launcher. Every locale has every one of them, so that none is missing to a check or a launcher.
   */
  fun resources(strings: Map<String, String>): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n")
    for ((key, text) in strings) append("  <string name=\"${identifier(key)}\">${escaped(text)}</string>\n")
    append("</resources>\n")
  }

  private fun escaped(text: String): String {
    require('{' !in text && '<' !in text) { "a string of the system's takes neither arguments nor tags: $text" }
    val plain = text.replace("\\", "\\\\").replace("'", "\\'").replace("\"", "\\\"").replace("&", "&amp;").replace(">", "&gt;")
    return if (plain.startsWith('@') || plain.startsWith('?')) "\\$plain" else plain
  }

  fun compile(
    branded: File, localesDart: File, assets: File, res: File, kotlin: File, packageName: String, systemStrings: List<String> = emptyList(),
  ) {
    val english = flatten(branded.resolve("en.json").readText())
    val keys = english.keys.toList()
    val locales = locales(localesDart.readText())
    require(locales.size >= 50) { "read only ${locales.size} locales from $localesDart" }
    listOf(assets, res, kotlin).forEach { it.deleteRecursively() }
    val strings = assets.resolve("strings").apply { mkdirs() }
    for ((file, tag) in locales) {
      val values = flatten(branded.resolve("$file.json").readText())
      strings.resolve("$tag.bin").writeBytes(catalog(keys, values))
      val system = systemStrings.associateWith { key -> values[key] ?: requireNotNull(english[key]) { "$key is not in en.json" } }
      if (system.isNotEmpty()) {
        val folder = if (tag == "en") "values" else "values-b+${tag.replace('-', '+')}"
        res.resolve(folder).apply { mkdirs() }.resolve("system_strings.xml").writeText(resources(system))
      }
    }
    strings.resolve("locales.txt").writeText(locales.joinToString("\n") { it.second })
    res.resolve("xml").apply { mkdirs() }.resolve("locales_config.xml").writeText(
      buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<locale-config xmlns:android=\"http://schemas.android.com/apk/res/android\">\n")
        for ((_, tag) in locales) append("  <locale android:name=\"$tag\" />\n")
        append("</locale-config>\n")
      },
    )
    val folder = kotlin.resolve(packageName.replace('.', '/')).apply { mkdirs() }
    folder.resolve("S.kt").writeText(keysSource(packageName, keys))
  }
}

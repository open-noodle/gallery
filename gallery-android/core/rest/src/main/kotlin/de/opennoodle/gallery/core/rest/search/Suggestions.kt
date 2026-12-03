package de.opennoodle.gallery.core.rest.search

import java.text.Normalizer

// What typing offers (`search_suggestion_matcher.dart`). Matched here against the lists already loaded for the chips, so with Kyoto
// picked `@a` offers only people in Kyoto, and typing asks the server nothing.

/** Where the typed words are looked for, besides the picture itself. */
enum class WordsIn { Photo, FileName, Description }

sealed interface Suggestion {
  data class Person(val person: PersonOption) : Suggestion
  data class Tag(val tag: TagOption) : Suggestion
  /** A whole country ([city] null), or a city of it. */
  data class Place(val country: String, val city: String?, val count: Int?) : Suggestion
  data class Date(val date: DateFilter, val count: Int?) : Suggestion
  /** "Photos that look like …". */
  data class Smart(val text: String) : Suggestion
  /** Text written in the photo, in its file name or its description. */
  data class Words(val where: WordsIn, val text: String) : Suggestion
}

data class Suggestions(
  val people: List<Suggestion.Person> = emptyList(),
  val tags: List<Suggestion.Tag> = emptyList(),
  val places: List<Suggestion.Place> = emptyList(),
  val dates: List<Suggestion.Date> = emptyList(),
  /** Plain text only, and only where the server has smart search. */
  val smart: Suggestion.Smart? = null,
  val words: List<Suggestion.Words> = emptyList(),
  /** A list the text is matched against is on its way: more may come. */
  val loading: Boolean = false,
  val failed: Boolean = false,
) {
  val isEmpty: Boolean get() = people.isEmpty() && tags.isEmpty() && places.isEmpty() && dates.isEmpty() && smart == null && words.isEmpty()

  /** In the order shown: the look-alike line first, since it is what Enter does. */
  val all: List<Suggestion> get() = listOfNotNull(smart) + people + tags + places + dates + words
}

val englishMonths = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

/**
 * [months] are twelve names in the language shown (January first); English ones match too. [quick] are the names of Today, This
 * week, This month and This year in that language. [smartSearch], [ocr]: what the server can do.
 */
class SuggestionMatcher(
  private val months: List<String> = englishMonths,
  private val quick: Map<QuickRange, String> = emptyMap(),
  private val smartSearch: Boolean = true,
  private val ocr: Boolean = true,
) {
  fun match(raw: String, options: Options, query: Boolean = false): Suggestions {
    val text = raw.trimStart()
    fun loading(vararg needed: SearchDimension) = needed.any(options::isPending)
    fun failed(vararg needed: SearchDimension) = needed.any(options::hasFailed)
    if (text.startsWith("@")) return Suggestions(people = people(text.drop(1), options, PREFIX), loading = loading(SearchDimension.People), failed = failed(SearchDimension.People))
    if (text.startsWith("#")) return Suggestions(tags = tags(text.drop(1), options, PREFIX), loading = loading(SearchDimension.Tags), failed = failed(SearchDimension.Tags))
    val q = text.trim()
    if (q.isEmpty()) return Suggestions()
    val plain = arrayOf(SearchDimension.People, SearchDimension.Tags, SearchDimension.Places, SearchDimension.Time)
    return Suggestions(
      people = people(q, options, GROUP), tags = tags(q, options, GROUP), places = places(q, options), dates = dates(q, options),
      smart = if (smartSearch) Suggestion.Smart(q) else null,
      words = if (q.length < 2) emptyList() else buildList {
        if (ocr) add(Suggestion.Words(WordsIn.Photo, q))
        // Smart search has neither, so they would rest while a query is on.
        if (!query) {
          add(Suggestion.Words(WordsIn.FileName, q))
          add(Suggestion.Words(WordsIn.Description, q))
        }
      },
      loading = loading(*plain), failed = failed(*plain),
    )
  }

  /** Names as they are compared, kept: a key press compares every name of the lists again, and folding is most of that work. */
  private val folded = object : LinkedHashMap<String, String>(256, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > FOLDED
  }

  private fun folding(text: String): String = synchronized(folded) { folded.getOrPut(text) { fold(text) } }

  private fun people(q: String, o: Options, limit: Int) = rank(o.people.orEmpty(), q, { listOf(it.name) }, { it.count }, ::folding).take(limit).map(Suggestion::Person)

  private fun tags(q: String, o: Options, limit: Int) = rank(o.tags.orEmpty(), q, { listOf(it.value) }, { it.count }, ::folding).take(limit).map(Suggestion::Tag)

  /** A city or a country, across all countries ("lis" finds Lisbon, Portugal). */
  private fun places(q: String, o: Options): List<Suggestion.Place> {
    val all = o.countries.orEmpty().flatMap { c -> listOf(Suggestion.Place(c.country, null, c.count)) + c.cities.orEmpty().map { Suggestion.Place(c.country, it.city, it.count) } }
    return rank(all, q, { listOf(it.city ?: it.country) }, { it.count }, ::folding).take(GROUP)
  }

  private fun dates(q: String, o: Options): List<Suggestion.Date> {
    val months = o.months.orEmpty()
    val years = months.groupBy { it.year }.mapValues { (_, m) -> m.sumOf { it.count } }
    val newest = years.keys.sortedDescending()
    val lower = q.lowercase()
    decade(lower)?.let { start ->
      val count = years.filterKeys { it in start until start + 10 }.values.sum()
      return if (count == 0) emptyList() else listOf(Suggestion.Date(DateFilter.Decade(start), count))
    }
    if (lower.matches(Regex("\\d{1,4}"))) return newest.filter { it.toString().startsWith(lower) }.take(GROUP).map { Suggestion.Date(DateFilter.Year(it), years.getValue(it)) }
    month(lower)?.let { m ->
      return months.filter { it.month == m && it.count > 0 }.sortedByDescending { it.year }.take(GROUP).map { Suggestion.Date(DateFilter.Month(it.year, it.month), it.count) }
    }
    if (lower.length >= 3) {
      val typed = fold(lower)
      quick.entries.firstOrNull { folding(it.value).startsWith(typed) }?.let { return listOf(Suggestion.Date(DateFilter.Quick(it.key), null)) }
    }
    return emptyList()
  }

  /** `2020s` is 2020; `20s` is 2020, as the When picker reads two digits. */
  private fun decade(q: String): Int? {
    Regex("^(\\d{3}0)s$").find(q)?.let { return it.groupValues[1].toInt() }
    Regex("^(\\d)0s$").find(q)?.let { return 2000 + it.groupValues[1].toInt() * 10 }
    return null
  }

  /** Two letters or more of a month's name, in the language shown or in English. */
  private fun month(q: String): Int? {
    if (q.length < 2 || !q.all(Char::isLetter)) return null
    val typed = fold(q)
    for (names in listOf(months, englishMonths)) {
      names.take(12).forEachIndexed { i, name -> if (folding(name).startsWith(typed)) return i + 1 }
    }
    return null
  }

  companion object {
    /** Per group, for plain text. */
    const val GROUP = 3

    /** For `@` and `#`. */
    const val PREFIX = 8

    /** Names kept folded: more than a large library's people, tags and places. */
    private const val FOLDED = 20_000

    private val words = Regex("[\\s\\-_/]+")
    private val marks = Regex("\\p{Mn}+")

    /** Case and accents ignored. */
    fun fold(text: String): String = marks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()

    /** The name starts with it, then a word of it does, then it is inside; then most photos; then as listed. */
    fun <T> rank(items: List<T>, query: String, names: (T) -> List<String>, count: (T) -> Int?, folding: (String) -> String = ::fold): List<T> {
      val q = fold(query.trim())
      return items.mapIndexedNotNull { index, item ->
        val best = names(item).map(folding).mapNotNull { name ->
          when {
            q.isEmpty() || name.startsWith(q) -> 0
            name.split(words).any { it.startsWith(q) } -> 1
            q in name -> 2
            else -> null
          }
        }.minOrNull() ?: return@mapIndexedNotNull null
        Triple(item, best, index)
      }.sortedWith(compareBy<Triple<T, Int, Int>> { it.second }.thenByDescending { count(it.first) ?: 0 }.thenBy { it.third }).map { it.first }
    }
  }
}

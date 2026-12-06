package de.opennoodle.gallery.core.rest.search

// What the earlier search field offers (`search_suggestion_matcher.dart`), until the typing panel (21g) replaces it. Matched here
// against the lists already loaded for the chips, so with Kyoto picked `@a` offers only people in Kyoto, and typing asks the server
// nothing. Names are ranked by the fuzzy rule (Android search spec 6.1, D9) with the iOS build's limits: three of each group, eight
// under `@` and `#`, the most photos first while nothing follows them.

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
  /** False until the server said it has it: a look-alike on a server without it only fails. */
  private val smartSearch: Boolean = false,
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

  private fun people(q: String, o: Options, limit: Int) = ranked(o.people.orEmpty(), q, { it.name }, { it.count }, limit).map(Suggestion::Person)

  private fun tags(q: String, o: Options, limit: Int) = ranked(o.tags.orEmpty(), q, { it.value }, { it.count }, limit).map(Suggestion::Tag)

  /** A city or a country, across all countries ("lis" finds Lisbon, Portugal). */
  private fun places(q: String, o: Options): List<Suggestion.Place> {
    val all = o.countries.orEmpty().flatMap { c -> listOf(Suggestion.Place(c.country, null, c.count)) + c.cities.orEmpty().map { Suggestion.Place(c.country, it.city, it.count) } }
    return ranked(all, q, { it.city ?: it.country }, { it.count }, GROUP)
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
    if (lower.all { it in '0'..'9' }) return newest.filter { it.toString().startsWith(lower) }.take(GROUP).map { Suggestion.Date(DateFilter.Year(it), years.getValue(it)) }
    month(lower, this.months)?.let { m ->
      return months.filter { it.month == m && it.count > 0 }.sortedByDescending { it.year }.take(GROUP).map { Suggestion.Date(DateFilter.Month(it.year, it.month), it.count) }
    }
    if (lower.length >= 3) {
      val typed = fold(lower)
      quick.entries.firstOrNull { fold(it.value).startsWith(typed) }?.let { return listOf(Suggestion.Date(DateFilter.Quick(it.key), null)) }
    }
    return emptyList()
  }

  companion object {
    /** Per group, for plain text. */
    const val GROUP = 3

    /** For `@` and `#`. */
    const val PREFIX = 8

    /** Case and accents ignored: Dart's `removeDiacritics` and lower case (`Fuzzy.fold`). */
    fun fold(text: String): String = Fuzzy.fold(text)

    /** `2020s` is 2020; `20s` is 2020, as the When picker reads two digits. */
    internal fun decade(q: String): Int? {
      Regex("^(\\d{3}0)s$").find(q)?.let { return it.groupValues[1].toInt() }
      Regex("^(\\d)0s$").find(q)?.let { return 2000 + it.groupValues[1].toInt() * 10 }
      return null
    }

    /** Two letters or more of a month's name, in the language shown ([names], January first) or in English. */
    internal fun month(q: String, names: List<String>): Int? {
      if (q.length < 2 || !q.all(Char::isLetter)) return null
      val typed = fold(q)
      for (list in listOf(names, englishMonths)) {
        list.take(12).forEachIndexed { i, name -> if (fold(name).startsWith(typed)) return i + 1 }
      }
      return null
    }

    /** By the fuzzy rule (6.1): best match, then the most photos, then as listed. With nothing typed, the most photos first. */
    private fun <T> ranked(items: List<T>, query: String, name: (T) -> String, count: (T) -> Int?, limit: Int): List<T> {
      if (Fuzzy.isBlank(query)) {
        return items.withIndex().sortedWith(compareByDescending<IndexedValue<T>> { count(it.value) ?: 0 }.thenBy { it.index }).map { it.value }.take(limit)
      }
      return Fuzzy.ranked(items, query, name, count).take(limit)
    }

    /**
     * Those of [items] one of whose [names] matches [query] by the fuzzy rule (6.1, which replaces the old order of starts, words, then
     * inside): the best match first, then the most photos, then as listed. With nothing typed, all of them as listed.
     */
    fun <T> rank(items: List<T>, query: String, names: (T) -> List<String>, count: (T) -> Int?): List<T> {
      if (Fuzzy.isBlank(query)) return items
      return items.mapIndexedNotNull { index, item ->
        names(item).mapNotNull { Fuzzy.score(it, query) }.maxOrNull()?.let { Triple(item, it, index) }
      }.sortedWith(compareByDescending<Triple<T, FuzzyScore, Int>> { it.second }.thenByDescending { count(it.first) ?: 0 }.thenBy { it.third }).map { it.first }
    }
  }
}

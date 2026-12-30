package de.opennoodle.gallery.core.rest.search

// Typing's Filters section: each widget suggests its own options, so the typing panel names
// none. Ported from the iOS build's `SearchWidget.suggest` (`SearchWidgets.swift`) and `SuggestionMatcher.typedDates`
// (`SearchSuggestions.swift`).

/** An option typing found, by the name it was found by and how well. */
data class TypedOption(val option: WidgetOption, val name: String, val score: FuzzyScore)

/**
 * Its options that match what was typed, as typing's Filters rows: each adds the option. Server lists match by the fuzzy rule; fixed
 * choices and toggles by their name in the reader's language, from three letters typed; a widget with its own way (When) by that.
 * Ratings and texts are never typed.
 */
fun SearchWidget.suggest(text: String, options: Options, words: TypingWords, filters: Filters = Filters()): List<TypingItem> {
  if (Fuzzy.isBlank(text)) return emptyList()
  val typing = typing
  val found: List<TypedOption> = when {
    typing != null -> typing(text, options, words)
    optionsFrom == SearchWidget.OptionsFrom.Server ->
      options(options).orEmpty().mapNotNull { option ->
        // A country answers to the name shown and to the one stored.
        val names = if (option.label is WidgetText.Country) listOf(words.name(option.label), option.name) else listOf(option.name)
        names.mapNotNull { name -> Fuzzy.score(name, text)?.let { TypedOption(option, name, it) } }.maxByOrNull { it.score }
      }
    optionsFrom == SearchWidget.OptionsFrom.Fixed || kind == SearchWidget.Kind.Toggle -> {
      if (!Fuzzy.has(text, 3)) return emptyList()
      options(options).orEmpty().mapNotNull { option ->
        if (option.label is WidgetText.Stars) return@mapNotNull null
        val name = words.name(option.label)
        Fuzzy.score(name, text)?.let { TypedOption(option, name, it) }
      }
    }
    else -> emptyList()
  }
  return found.map { row(it, filters) }
}

/** Every option, unranked: what `@` and `#` list before a name follows them. */
fun SearchWidget.suggestAll(options: Options, filters: Filters = Filters()): List<TypingItem> =
  options(options).orEmpty().map { row(TypedOption(it, it.name, FuzzyScore.None), filters) }

private fun SearchWidget.row(typed: TypedOption, filters: Filters): TypingItem {
  val option = typed.option
  val icon = if (faces) TypingIcon.Face(option.face, isPet = option.symbol == SearchSymbol.Pets) else TypingIcon.Widget(option.symbol ?: symbol)
  val chosen = option.id in selected(filters)
  return TypingItem(
    id = "${id.wire}:${option.id}", title = TypingText.Plain(option.label), subtitle = option.parent?.let { TypingText.Plain(parentText(it)) }, icon = icon,
    count = option.count, primary = TypingEffect.AddFilter(id, option), isChosen = chosen, isGreyed = option.count == 0 && !chosen,
    name = typed.name, score = typed.score,
  )
}

/** The largest number of months a month's name offers. */
const val TYPED_MONTHS = 3

/**
 * Typing's dates, as When's options: a decade ("2020s", "20s") when it has photos; the years whose number matches the digits
 * typed (by its start or its end), newest first; or a month by its name (two letters or more, in [monthNames] or in English), the
 * latest three with photos.
 */
fun typedDates(raw: String, months: List<MonthCount>, monthNames: List<String>): List<TypedOption> {
  val query = dartTrim(raw).lowercase()
  val years = months.groupBy { it.year }.mapValues { (_, of) -> of.sumOf { it.count } }
  SuggestionMatcher.decade(query)?.let { decade ->
    val count = years.filterKeys { it in decade until decade + 10 }.values.sum()
    if (count <= 0) return emptyList()
    return listOf(TypedOption(WidgetOption("${decade}s", WidgetText.Date(DateFilter.Decade(decade)), count), "${decade}s", FuzzyScore(1, 2)))
  }
  if (query.isNotEmpty() && query.all { it in '0'..'9' }) {
    return years.keys.sortedDescending().mapNotNull { year ->
      Fuzzy.score("$year", query)?.let { TypedOption(WidgetOption("$year", WidgetText.Date(DateFilter.Year(year)), years.getValue(year)), "$year", it) }
    }
  }
  val month = SuggestionMatcher.month(query, monthNames) ?: return emptyList()
  return months.filter { it.month == month && it.count > 0 }.sortedByDescending { it.year }.take(TYPED_MONTHS).map {
    TypedOption(WidgetOption("${it.year}-${it.month}", WidgetText.Date(DateFilter.Month(it.year, it.month)), it.count), "", FuzzyScore(1, 0))
  }
}

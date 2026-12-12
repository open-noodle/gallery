package de.opennoodle.gallery.core.rest.search

// List search (Android search spec 4.5, 4.7 table 2; iOS 6.9), for slice 21j: on the Albums, Spaces, People and Places lists the
// field filters the list by fuzzy matching (6.1) in the list's own order, so its sort is kept, and `@` offers the people whose tokens
// narrow it (an album's owner, a space's member). Ported from the iOS build's `CoreModel/Search/ListSearch.swift`.

/** A person a list can be narrowed to, with how many of the list's items are theirs. */
data class ListPerson(val id: String, val name: String, val count: Int)

/** A person's token in a list's field. */
data class ListToken(val id: String, val name: String)

/** What a list's field holds: its tokens, then the text. */
data class ListQuery(val text: String = "", val tokens: List<ListToken> = emptyList()) {
  /** `@` typed first: what follows names people to pick, and the list is not matched by it. */
  val people: String? get() = if (text.startsWith("@")) text.substring(1) else null

  /** What the list's names are matched with. */
  val words: String get() = if (people == null) text else ""

  /** Nothing narrows the list. */
  val isEmpty: Boolean get() = tokens.isEmpty() && Fuzzy.isBlank(words)

  /** The person's token, once; the `@…` that found them goes. */
  fun add(person: ListPerson): ListQuery = copy(
    tokens = if (tokens.any { it.id == person.id }) tokens else tokens + ListToken(person.id, person.name),
    text = if (people != null) "" else text,
  )

  fun remove(id: String): ListQuery = copy(tokens = tokens.filter { it.id != id })
}

object ListMatch {
  /**
   * Those whose names [typed] matches, in the list's own order: matching never re-sorts the list. With nothing typed, every one. A
   * typed text must match within one of the names: an item is kept if one of its names holds every typed word.
   */
  fun <T> kept(items: List<T>, typed: String, names: (T) -> List<String>): List<T> {
    if (Fuzzy.isBlank(typed)) return items
    return items.filter { item -> names(item).any { Fuzzy.score(it, typed) != null } }
  }

  /**
   * `@`: the people not chosen yet whose name matches what follows it: with nothing after `@`, the most items first; a name typed ranks
   * by the match, then the count, then the list's place. Nothing without `@`.
   */
  fun people(all: List<ListPerson>, query: ListQuery): List<ListPerson> {
    val typed = query.people ?: return emptyList()
    val chosen = query.tokens.map { it.id }.toSet()
    val left = all.filter { it.id !in chosen }
    val byCount = left.withIndex().sortedWith(compareByDescending<IndexedValue<ListPerson>> { it.value.count }.thenBy { it.index }).map { it.value }
    return Fuzzy.ranked(byCount, typed, { it.name }, { it.count })
  }

  /** Each person once, with how many items are theirs, by name (lower case), then id. */
  fun <T> people(items: List<T>, whose: (T) -> List<ListToken>): List<ListPerson> {
    val names = LinkedHashMap<String, String>()
    val counts = HashMap<String, Int>()
    for (item in items) {
      for (token in whose(item).distinct()) {
        names[token.id] = token.name
        counts[token.id] = (counts[token.id] ?: 0) + 1
      }
    }
    return names.map { (id, name) -> ListPerson(id, name, counts[id] ?: 0) }
      .sortedWith(compareBy<ListPerson> { it.name.lowercase() }.thenBy { it.id })
  }

  /**
   * What `@` shows above the field: the people to pick, as typing's rows, each adding its token; [counted] is the string key that says
   * how many of the list are theirs ("3 albums"). Nothing without `@`, or with nobody left.
   */
  fun sections(all: List<ListPerson>, query: ListQuery, counted: String): List<TypingSection> {
    val picked = people(all, query)
    if (picked.isEmpty()) return emptyList()
    val items = picked.map { person ->
      TypingItem(
        "list-person-${person.id}", TypingText.verbatim(person.name), TypingText.Counted(counted, person.count), TypingIcon.Symbol("Person"),
        primary = TypingEffect.AddFilter(SearchWidgetId.People, WidgetOption(person.id, WidgetText.Verbatim(person.name), person.count)),
      )
    }
    return listOf(TypingSection("list-people", TypingText.key("people"), TypingSection.Style.List, items))
  }
}

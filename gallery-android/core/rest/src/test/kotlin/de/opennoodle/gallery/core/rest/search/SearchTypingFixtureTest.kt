package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
import de.opennoodle.gallery.testing.check
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/search_typing`: the iOS build's typing, typing actions and widget suggestion tests. */
@RunWith(Parameterized::class)
class SearchTypingFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = SearchTypingRunner.check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("search_typing")
  }
}

/** How the fixtures write texts, effects, scopes, icons and searches (fixtures/README.md, "Search typing"). */
object TypingRender {
  fun scope(scope: SearchScope): String = scope.rowKey

  fun scope(text: String): SearchScope {
    val kind = text.substringBefore(':')
    val id = text.substringAfter(':', "")
    return when (kind) {
      "photos" -> SearchScope.Photos()
      "album" -> SearchScope.Album(id)
      "spaceAlbum" -> SearchScope.SpaceAlbum(id)
      "space" -> SearchScope.Space(id)
      "person" -> SearchScope.PersonalPerson(id)
      "favorites" -> SearchScope.Favorites
      "archive" -> SearchScope.Archive("me")
      "videos" -> SearchScope.Videos
      else -> error("no scope '$text'")
    }
  }

  fun date(date: DateFilter): String = when (date) {
    is DateFilter.Year -> "year ${date.year}"
    is DateFilter.Month -> "month ${date.year}-${date.month}"
    is DateFilter.Decade -> "decade ${date.start}"
    is DateFilter.Quick -> "quick ${date.range}"
    is DateFilter.Custom -> "custom ${date.from} ${date.to}"
  }

  fun raw(text: WidgetText): String = when (text) {
    is WidgetText.Verbatim -> "verbatim ${text.text}"
    is WidgetText.Country -> "country ${text.name}"
    is WidgetText.Key -> "key ${text.key}"
    is WidgetText.Stars -> "stars ${text.stars}"
    is WidgetText.Date -> "date ${date(text.date)}"
  }

  /** A section title or a subtitle, as the model has it. */
  fun raw(text: TypingText?): String? = when (text) {
    null -> null
    is TypingText.Plain -> raw(text.text)
    is TypingText.Joined -> "joined " + text.texts.joinToString(" · ") { raw(it) }
    is TypingText.Counted -> "counted ${text.key} ${text.count}"
    is TypingText.LooksLike -> "looksLike ${text.text}"
    is TypingText.BackTo -> "backTo ${raw(text.name)}"
    is TypingText.Named -> "named ${text.key} ${text.name}"
  }

  /** A row's title, in the test's words. */
  fun title(text: TypingText, words: TypingWords): String = when (text) {
    is TypingText.Plain -> words.name(text.text)
    is TypingText.Joined -> text.texts.joinToString(" · ") { words.name(it) }
    is TypingText.Counted -> "${words.name(WidgetText.Key(text.key))} ${text.count}"
    is TypingText.LooksLike -> "looks like ${text.text}"
    is TypingText.BackTo -> "Back to ${words.name(text.name)}"
    is TypingText.Named -> "${words.name(WidgetText.Key(text.key))} “${text.name}”"
  }

  fun effect(effect: TypingEffect?): String? = when (effect) {
    null -> null
    is TypingEffect.AddFilter -> "addFilter ${effect.widget.wire} ${effect.option.id}"
    is TypingEffect.LookLike -> "lookLike ${effect.text}"
    is TypingEffect.FileName -> "fileName ${effect.text}"
    is TypingEffect.Recall -> "recall"
    is TypingEffect.MoveScope -> "moveScope ${scope(effect.scope)}"
    TypingEffect.Back -> "back"
    is TypingEffect.Open -> "open ${effect.page.wire}"
    is TypingEffect.Action -> "action ${effect.id}"
    is TypingEffect.Subpanel -> "subpanel ${effect.id}"
    is TypingEffect.Type -> "type ${effect.text}"
    is TypingEffect.AddTo -> "addTo ${scope(effect.scope)}"
    is TypingEffect.Create -> "create ${effect.name}"
    TypingEffect.ClosePanel -> "closePanel"
  }

  /** Effects the fixture names, with options by their id alone. */
  fun effect(text: String): TypingEffect {
    val parts = text.split(' ', limit = 3)
    return when (parts[0]) {
      "addFilter" -> TypingEffect.AddFilter(requireNotNull(SearchWidgetId.of(parts[1])), WidgetOption(parts[2], WidgetText.Verbatim(parts[2])))
      "lookLike" -> TypingEffect.LookLike(text.substringAfter(' '))
      "moveScope" -> TypingEffect.MoveScope(scope(parts[1]))
      "action" -> TypingEffect.Action(parts[1])
      else -> error("no effect '$text'")
    }
  }

  fun icon(icon: TypingIcon): String = when (icon) {
    is TypingIcon.Symbol -> "symbol"
    is TypingIcon.Widget -> "widget"
    is TypingIcon.Face -> if (icon.isPet) "pet" else "face"
    is TypingIcon.Cover -> if (icon.isSpace) "cover space" else "cover album"
  }

  /** A search's filters and query, without its defaults. */
  fun state(state: SearchState): JsonObject = buildJsonObject {
    val f = state.filters
    if (f.people.isNotEmpty()) put("people", strings(f.people.map { it.filterId }))
    if (f.tags.isNotEmpty()) put("tags", strings(f.tags.map { it.id }))
    f.place?.let { put("place", strings(listOfNotNull(it.country, it.city))) }
    f.date?.let { put("date", date(it)) }
    if (f.favoritesOnly) put("favoritesOnly", true)
    if (f.sharedFavorites) put("sharedFavorites", true)
    f.minRating?.let { put("minRating", it) }
    when (val q = state.query) {
      is Query.Text -> put("query", q.text)
      is Query.SimilarTo -> put("similar", q.assetId)
      Query.None -> Unit
    }
    if (state.order != SearchOrder.Newest) put("order", state.order.name.lowercase())
  }

  /** A search the fixture describes, as a user would have made it. */
  fun state(o: JsonObject): SearchState {
    var s = SearchState()
    o["people"]?.jsonArray?.forEach { p ->
      val a = p.jsonArray
      s = s.togglePerson(PersonPick(a[0].text(), a[1].text(), a.getOrNull(2)?.text(), a.getOrNull(2)?.let { "user-person" }))
    }
    o["tags"]?.jsonArray?.forEach { t -> s = s.toggleTag(TagPick(t.jsonArray[0].text(), t.jsonArray[1].text())) }
    o["place"]?.jsonArray?.let { s = s.place(PlacePick(it[0].text(), city = it.getOrNull(1)?.text())) }
    o["favoritesOnly"]?.let { s = s.favoritesOnly(it.jsonPrimitive.boolean) }
    o["query"]?.let { s = s.submit(it.text()) }
    return s
  }
}

/** Maps a `search_typing` step onto the Kotlin code; the formats are the fixture's notes and `fixtures/README.md`. */
object SearchTypingRunner : SuiteRunner {
  override val suite = "search_typing"
  override val functions = setOf("sectionIds", "section", "sections", "returnEffect", "prefixes", "apply", "submit", "asks", "suggest")

  private val registry = TypingRegistry.standard

  private fun words(e: JsonElement?): TypingWords {
    val names = e?.jsonObject?.mapValues { it.value.text() }.orEmpty()
    return TypingWords({ text ->
      when (text) {
        is WidgetText.Verbatim -> text.text
        is WidgetText.Country -> names[text.name] ?: text.name
        is WidgetText.Key -> names[text.key] ?: text.key
        is WidgetText.Stars -> "${text.stars} stars"
        is WidgetText.Date -> TypingRender.date(text.date)
      }
    })
  }

  private fun availability(name: String): SearchAvailability = when (name) {
    "everything" -> SearchAvailability(true, true, true, true, true, true, true, true, true, true, true)
    "everythingShared" -> availability("everything").copy(hasSharedFavorites = true)
    else -> error("no availability '$name'")
  }

  private fun part(o: JsonObject) = OptionsPart(
    availability = o["availability"]?.let { availability(it.text()) },
    total = o["total"]?.jsonPrimitive?.int,
    months = o["months"]?.jsonArray?.map { m -> m.jsonArray.let { MonthCount(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int, it[2].jsonPrimitive.int) } },
    people = o["people"]?.jsonArray?.map { p ->
      val x = p.jsonObject
      val profile = x["profile"]?.text()
      PersonOption(
        x.getValue("filterId").text(), x.getValue("name").text(), x["count"]?.jsonPrimitive?.intOrNull, profileId = profile,
        profileType = profile?.let { "user-person" }, isPet = x["isPet"]?.jsonPrimitive?.boolean,
      )
    },
    tags = o["tags"]?.jsonArray?.map { t -> t.jsonObject.let { TagOption(it.getValue("id").text(), it.getValue("value").text(), it["count"]?.jsonPrimitive?.intOrNull) } },
    countries = o["countries"]?.jsonArray?.map { c ->
      val x = c.jsonObject
      CountryOption(
        x.getValue("country").text(), x["count"]?.jsonPrimitive?.intOrNull,
        x["cities"]?.jsonArray?.map { it.jsonObject.let { y -> CityOption(y.getValue("city").text(), y["count"]?.jsonPrimitive?.intOrNull) } },
      )
    },
    cameras = o["cameras"]?.jsonArray?.map { c ->
      val x = c.jsonObject
      CameraMakeOption(
        x.getValue("make").text(), x["count"]?.jsonPrimitive?.intOrNull,
        x["models"]?.jsonArray?.map { it.jsonObject.let { y -> CameraModelOption(y.getValue("model").text(), y["count"]?.jsonPrimitive?.intOrNull) } },
      )
    },
    ratings = o["ratings"]?.jsonArray?.map { it.jsonArray.let { r -> RatingOption(r[0].jsonPrimitive.int, r[1].jsonPrimitive.int) } },
    mediaTypes = o["mediaTypes"]?.jsonArray?.map {
      it.jsonArray.let { m -> MediaTypeOption(if (m[0].text() == "VIDEO") SearchKind.Video else SearchKind.Image, m[1].jsonPrimitive.int) }
    },
  )

  private fun options(e: JsonElement?, merge: JsonElement?): Options {
    if (e == null || (e is JsonPrimitive && e.text() == "none")) return Options()
    val base = Options().merge(part(e.jsonObject))
    return if (merge == null) base else base.merge(part(merge.jsonObject))
  }

  private fun target(e: JsonElement): TypingTarget = e.jsonArray.let {
    val n = it[1].jsonPrimitive.int
    if (it[0].text() == "results") TypingTarget.Results(n) else TypingTarget.Selection(n)
  }

  private fun actions(e: JsonElement?, offer: JsonElement?): List<TypingAction> {
    val listed = e?.jsonArray?.map { a ->
      val o = a.jsonObject
      val title = o.getValue("title").text()
      val kind = title.substringBefore(' ')
      val key = title.substringAfter(' ')
      TypingAction(
        o.getValue("id").text(),
        { c -> if (kind == "counted") TypingText.Counted(key, c.total ?: 0) else TypingText.key(key) },
        "Symbol",
        when (o.getValue("target").text()) {
          "selection" -> TypingAction.Target.Selection
          "results" -> TypingAction.Target.Results
          else -> TypingAction.Target.None
        },
        isDestructive = o["destructive"]?.jsonPrimitive?.boolean == true,
        isOffered = if (o["offered"]?.text() == "notReadOnly") ({ !it.isReadOnly }) else ({ true }),
        effect = o["effect"]?.text()?.let { TypingEffect.Open(GoToPage.entries.first { p -> p.wire == it.substringAfter(' ') }) },
      )
    }.orEmpty()
    if (offer == null) return listed
    val entries = offer.jsonArray.map { x ->
      val o = x.jsonObject
      SelectionActionEntry(
        o.getValue("id").text(), WidgetText.Verbatim(o.getValue("title").text()), "Symbol", o["destructive"]?.jsonPrimitive?.boolean == true,
        o["needsServer"]?.jsonPrimitive?.boolean ?: true,
      )
    }
    return TypingAction.selection(entries) + listed.filter { it.target != TypingAction.Target.Selection }
  }

  private fun recents(e: JsonElement?): SearchRecents {
    var r = SearchRecents()
    for (op in e?.jsonObject?.get("ops")?.jsonArray.orEmpty()) {
      val o = op.jsonObject
      o["record"]?.let { r = r.record(TypingRender.state(it.jsonObject)) }
      o["opened"]?.let { r = r.opened(TypingRender.scope(it.text())) }
      if (o["clear"] != null) r = r.clear()
    }
    return r
  }

  private fun context(c: JsonObject): TypingContext {
    val selected = c["selected"]?.jsonPrimitive?.int ?: 0
    val actions = actions(c["actions"], c["selectionOffer"])
    val runnable = c["runnable"]?.jsonArray?.flatMap {
      when (val r = it.text()) {
        "*actions" -> actions.map { a -> a.id }
        "*panels" -> TypingSubpanel.all.toList()
        else -> listOf(r)
      }
    }?.toSet().orEmpty()
    val scope = c["scope"]?.let { TypingRender.scope(it.text()) } ?: SearchScope.Photos()
    return TypingContext(
      scope = scope,
      words = words(c["words"]),
      state = c["state"]?.let { TypingRender.state(it.jsonObject) } ?: SearchState(),
      // The fixture's server has smart search, as iOS assumes; Android offers the look-alike only where the server says so
      // (TypingSmartOffTest).
      server = if (c["server"]?.text() == "none") null else SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = true),
      options = options(c["options"], c["merge"]),
      scopes = c["scopes"]?.jsonArray?.map { s ->
        val o = s.jsonObject
        SearchScopeEntry(TypingRender.scope(o.getValue("scope").text()), o.getValue("name").text(), o.getValue("count").jsonPrimitive.int, canAdd = o["canAdd"]?.jsonPrimitive?.boolean == true)
      }.orEmpty(),
      recents = recents(c["recents"]),
      selected = selected,
      adds = c["adds"]?.text()?.let { a -> AddsTo.entries.first { it.name.equals(a, ignoreCase = true) } } ?: AddsTo.None,
      panel = c["panel"]?.jsonObject?.let { TypingSubpanel(it.getValue("id").text(), target(it.getValue("target"))) },
      total = c["total"]?.jsonPrimitive?.int,
      isOffline = c["isOffline"]?.jsonPrimitive?.boolean == true,
      isReadOnly = c["isReadOnly"]?.jsonPrimitive?.boolean == true,
      actions = actions,
      runnable = runnable,
      back = c["back"]?.let { TypingRender.scope(it.text()) },
      backName = c["backName"]?.text(),
    )
  }

  private fun field(row: TypingItem, name: String, words: TypingWords): JsonElement = when (name) {
    "title" -> JsonPrimitive(TypingRender.title(row.title, words))
    "subtitle" -> JsonPrimitive(TypingRender.raw(row.subtitle))
    "primary" -> JsonPrimitive(TypingRender.effect(row.primary))
    "secondary" -> JsonArray(row.secondary.map { JsonPrimitive(TypingRender.effect(it)) })
    "count" -> JsonPrimitive(row.count)
    "icon" -> JsonPrimitive(TypingRender.icon(row.icon))
    "name" -> JsonPrimitive(row.name)
    "greyed" -> JsonPrimitive(row.isGreyed)
    "chosen" -> JsonPrimitive(row.isChosen)
    "here" -> JsonPrimitive(row.isHere)
    "return" -> JsonPrimitive(row.isReturn)
    "destructive" -> JsonPrimitive(row.isDestructive)
    else -> error("no row field '$name'")
  }

  /** One field alone is written bare; several as an object without their empty values (null, false, []). */
  private fun rows(items: List<TypingItem>, fields: List<String>, words: TypingWords): JsonArray = JsonArray(
    items.map { row ->
      if (fields.size == 1) {
        field(row, fields[0], words)
      } else {
        JsonObject(
          fields.associateWith { field(row, it, words) }.filterValues {
            it !is JsonNull && it != JsonPrimitive(false) && !(it is JsonArray && it.isEmpty())
          },
        )
      }
    },
  )

  private fun section(s: TypingSection, input: JsonObject, words: TypingWords): JsonObject = buildJsonObject {
    for (f in input["show"]?.jsonArray.orEmpty().map { it.text() }) {
      when (f) {
        "id" -> put("id", s.id)
        "title" -> put("title", TypingRender.raw(s.title))
        "style" -> put("style", s.style.name.lowercase())
        "canClear" -> put("canClear", s.canClear)
        "canClose" -> put("canClose", s.canClose)
        else -> error("no section field '$f'")
      }
    }
    input["rows"]?.jsonArray?.map { it.text() }?.let { put("rows", rows(s.items, it, words)) }
  }

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "sectionIds" -> buildJsonObject {
      put("ids", strings(registry.sections(input.getValue("text").text(), context(input.getValue("context").jsonObject)).map { it.id }))
    }
    "section" -> buildJsonObject {
      val c = context(input.getValue("context").jsonObject)
      val list = registry.sections(input.getValue("text").text(), c)
      val only = input.getValue("only").text()
      val s = if (only == "last") list.lastOrNull() else list.firstOrNull { it.id == only }
      put("section", s?.let { section(it, input, c.words) } ?: JsonNull)
    }
    "sections" -> buildJsonObject {
      val c = context(input.getValue("context").jsonObject)
      put("sections", JsonArray(registry.sections(input.getValue("text").text(), c).map { section(it, input, c.words) }))
    }
    "returnEffect" -> buildJsonObject {
      put("effect", TypingRender.effect(registry.returnEffect(input.getValue("text").text(), context(input.getValue("context").jsonObject))))
    }
    "prefixes" -> buildJsonObject {
      put("chars", strings(registry.prefixes.map { "${it.char}" }))
      put("labels", strings(registry.prefixes.map { it.label }))
    }
    "apply" -> buildJsonObject {
      val fixed = input["fixed"]?.text()?.let { PersonPick(it, "") }
      var state = SearchState()
      val applied = mutableListOf<Boolean>()
      val states = mutableListOf<JsonObject>()
      for (e in input.getValue("effects").jsonArray) {
        val o = e.jsonObject
        val effect = o["recall"]?.let { TypingEffect.Recall(SearchRecent.of(TypingRender.state(it.jsonObject))) } ?: TypingRender.effect(o.getValue("effect").text())
        val next = state.apply(effect, fixed)
        applied += next != null
        if (next != null) state = next
        states += TypingRender.state(state)
      }
      put("applied", JsonArray(applied.map(::JsonPrimitive)))
      put("states", JsonArray(states))
    }
    "submit" -> buildJsonObject { put("query", (SearchState().submit(input.getValue("text").text()).query as? Query.Text)?.text) }
    "asks" -> buildJsonObject { put("asks", target(input.getValue("target")).asks) }
    "suggest" -> buildJsonObject {
      val words = words(input["words"])
      val options = options(input.getValue("options"), null)
      val text = input.getValue("text").text()
      val widget = input.getValue("widget").text()
      val widgets = if (widget == "all") SearchWidget.all else listOf(requireNotNull(SearchWidgetId.of(widget)).descriptor)
      put("rows", rows(widgets.flatMap { it.suggest(text, options, words) }, input.getValue("rows").jsonArray.map { it.text() }, words))
    }
    else -> error("no function $fn")
  }
}

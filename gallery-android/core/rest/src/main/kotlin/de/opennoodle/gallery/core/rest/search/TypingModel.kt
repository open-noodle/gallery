package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.AssetRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

// Typing in the field: what is typed, the panel's list over what is already loaded, the
// recent searches, and what a row does. The open search's filters belong to the session; a row changes them through `change`. Ported
// from the iOS build's `FeatureSearch/TypingModel.swift`; the UI draws it, App wires its hooks.

/** What an action on photos came to, in words: the toast says it; done, the selection clears and the picker closes. */
data class SearchActOutcome(val text: String, val isDone: Boolean)

/**
 * What runs actions on photos from the field: App's, through the same ports the album and
 * space pickers use. Without one, what needs it is greyed.
 */
class SearchActs(
  /** The photos of a target: the selection's, or every result ("Add all" reads them all). */
  val photos: (suspend (TypingTarget) -> List<AssetRef>)? = null,
  /** Into a named album or space; a new album with a name. */
  val addToAlbum: (suspend (List<AssetRef>, album: String) -> SearchActOutcome)? = null,
  val addToSpace: (suspend (List<AssetRef>, space: String) -> SearchActOutcome)? = null,
  val createAlbum: (suspend (List<AssetRef>, name: String) -> SearchActOutcome)? = null,
  /** Above [TypingTarget.ASK_ABOVE] results, before reading them all: true to go on (`search_add_all_ask`). */
  val ask: suspend (Int) -> Boolean = { true },
  /** The search's toast. */
  val say: (String) -> Unit = {},
  /** What to say of selected photos that could not be read, and so were not acted on: never skipped in silence. */
  val missing: (Int) -> String? = { null },
  /** Done with the selection: it clears. */
  val done: () -> Unit = {},
)

/** A search as it stands: where it is open and what it asks. */
data class OpenSearch(val scope: SearchScope, val state: SearchState)

/** What moving filters into a scope kept and dropped (the people translation). */
data class FiltersMove(val kept: Filters, val dropped: Filters = Filters())

/**
 * [work] runs what typing follows while it is open. One model per account's search; the UI calls [open] when the panel shows and
 * [close] when it goes, and nothing else starts or stops a collector.
 */
class TypingModel(private val work: CoroutineScope) {
  private val _text = MutableStateFlow("")

  /** What is in the field, after its tokens. */
  val text: StateFlow<String> = _text.asStateFlow()

  private val _recents = MutableStateFlow(SearchRecents())
  val recents: StateFlow<SearchRecents> = _recents.asStateFlow()

  private val _panel = MutableStateFlow<TypingSubpanel?>(null)

  /** A picker or the new album's name stands in for the list. */
  val panel: StateFlow<TypingSubpanel?> = _panel.asStateFlow()

  private val _scopes = MutableStateFlow<List<SearchScopeEntry>>(emptyList())

  /** The albums and spaces search can move to, as [lists] last said while typing was open. */
  val scopes: StateFlow<List<SearchScopeEntry>> = _scopes.asStateFlow()

  private val _wayBack = MutableStateFlow<SearchScope?>(null)

  /** The page the search moved on from, which `/` offers as "Back to …"; the session keeps it. */
  val wayBack: StateFlow<SearchScope?> = _wayBack.asStateFlow()

  private val _isOpen = MutableStateFlow(false)
  val isOpen: StateFlow<Boolean> = _isOpen.asStateFlow()

  /** Where the sources and prefixes come from; features add theirs here. */
  var registry: TypingRegistry = TypingRegistry.standard

  /** The actions offered with nothing selected: App registers the results actions and Go to (`TypingAction.standard`). */
  var actions: List<TypingAction> = emptyList()

  /**
   * The albums and spaces search can move to, as App lists them: followed only while typing is open, by one collector at a time, so
   * that an album made meanwhile is there to find. Each opening on iOS used to leave both lists followed for good, and every leftover
   * read each album and space again at every change of the database, slowing every page opened after it.
   */
  var lists: Flow<List<SearchScopeEntry>> = emptyFlow()

  /** The reader's names of string keys and months, for matching. */
  var words: TypingWords = TypingWords.Plain

  /** Writes the recents to the user's settings (`SearchSettings.withRecents`). */
  var keep: (SearchRecents) -> Unit = {}

  /** The session's: what a row changes in the search. */
  var change: ((SearchState) -> SearchState) -> Unit = {}

  /** The people of a recent, translated into the scope as a move would; by default kept as they are. */
  var translate: (filters: Filters, into: SearchScope, isQuery: Boolean) -> FiltersMove = { filters, _, _ -> FiltersMove(filters) }

  /** A recent's people this scope cannot take were dropped: App says so in a toast, as on a move. */
  var dropped: (Filters, SearchScope) -> Unit = { _, _ -> }

  // The effects a row asks of App. Null: not wired yet, and the row is greyed.

  /** Moves the search into an album or a space, or to the Library. */
  var moveScope: ((SearchScope) -> Unit)? = null

  /** Back to the page the search moved on from ("Back to …"). */
  var back: (() -> Unit)? = null

  /** Goes to a page; the search ends. */
  var open: ((GoToPage) -> Unit)? = null

  /** Runs an action or opens its subpanel, by id. */
  var runs: Map<String, () -> Unit> = emptyMap()

  /** The selection's actions, as its bar offers them now (`TypingAction.selection`). */
  var selectionActions: () -> List<TypingAction> = { emptyList() }

  /** Runs one of the selection's actions by its entry's id, as its bar does. */
  var runSelection: ((String) -> Unit)? = null

  /** Where the selection may go. */
  var adds: () -> AddsTo = { AddsTo.None }

  /** Puts the photos of a target into an album, a space; creates an album with a name. Each one wired makes its picker run. */
  var acts: SearchActs = SearchActs()

  private val _isActing = MutableStateFlow(false)

  /** An add or a create is on its way: the panel waits for it. */
  val isActing: StateFlow<Boolean> = _isActing.asStateFlow()

  private val _finished = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** Typing is done for now: the keyboard goes and the results show (an action ran, or an add was done). */
  val finished: Flow<Unit> = _finished.asSharedFlow()

  private val _wanted = MutableStateFlow(false)

  /** Typing is asked to open (the dock's Search, the selection bar's): the field takes the focus once it shows, and says so with [opened]. */
  val wanted: StateFlow<Boolean> = _wanted.asStateFlow()

  private var following: Job? = null

  fun type(text: String) {
    _text.value = text
  }

  /** Typing opened: the lists it moves to are followed until it closes. Opening again while open follows nothing more. */
  fun open() {
    _isOpen.value = true
    if (following?.isActive == true) return
    following = work.launch { lists.collect { _scopes.value = it } }
  }

  /** Typing closed: the lists are let go. */
  fun close() {
    _isOpen.value = false
    following?.cancel()
    following = null
  }

  /** The recents kept for the user, read when they sign in. Recents recorded before they came are newer, and stand. */
  fun restore(kept: SearchRecents) {
    if (_recents.value == SearchRecents()) _recents.value = kept
  }

  /**
   * The session went from [was] to [now]: a search that ended or moved is a recent. The field empties when it ends or moves;
   * [back] is the page it moved on from.
   */
  fun follow(was: OpenSearch?, now: OpenSearch?, back: SearchScope? = null) {
    _wayBack.value = back.takeIf { now != null }
    if (was != null) remember(_recents.value.follow(was.scope, was.state, now?.scope))
    if (now == null || (was != null && was.scope != now.scope)) {
      _text.value = ""
      _panel.value = null
    }
  }

  /** An album or a space was opened: "Recently opened". */
  fun opened(scope: SearchScope) = remember(_recents.value.opened(scope))

  fun clearRecents() = remember(_recents.value.clear(), always = true)

  private fun remember(recents: SearchRecents, always: Boolean = false) {
    if (!always && recents == _recents.value) return
    _recents.value = recents
    keep(recents)
  }

  /** The keyboard went: a picker gives way to the list for next time. */
  fun closePanel() {
    _panel.value = null
  }

  /** An action is done: the picker closes and the field empties. */
  fun done() {
    _panel.value = null
    _text.value = ""
  }

  /** The keyboard goes, and the results show. */
  fun finish() {
    _finished.tryEmit(Unit)
  }

  /** A finger scrolls the photos, or one of them opens: the keyboard makes way for them. What is typed and every filter stay. */
  fun scrolled() {
    if (_isOpen.value) finish()
  }

  /** Opens typing as soon as the field shows (the dock's Search, the selection bar's). */
  fun want() {
    _wanted.value = true
  }

  /** The field took the focus it was asked to. */
  fun opened() {
    _wanted.value = false
  }

  /** What the sources match against now. */
  fun context(
    search: OpenSearch,
    options: Options,
    server: SearchCapabilities?,
    selected: Int = 0,
    total: Int? = null,
    fixed: PersonPick? = null,
    isOffline: Boolean = false,
    isReadOnly: Boolean = false,
    back: SearchScope? = _wayBack.value,
    backName: String? = null,
  ): TypingContext {
    val actions = (if (selected > 0) selectionActions() else emptyList()) + actions
    val hooks = listOfNotNull(
      moveScope?.let { "moveScope" }, this.back?.let { "back" }, open?.let { "open" },
    ) + if (acts.photos == null) emptyList() else listOfNotNull(
      acts.addToAlbum?.let { TypingSubpanel.PICK_ALBUM }, acts.addToSpace?.let { TypingSubpanel.PICK_SPACE }, acts.createAlbum?.let { TypingSubpanel.CREATE_ALBUM },
    )
    val selection = if (runSelection != null) actions.map { it.id }.filter { it.startsWith(SELECTION_ACTION) } else emptyList()
    return TypingContext(
      scope = search.scope, words = words, state = search.state, server = server, options = options, scopes = _scopes.value,
      recents = _recents.value, selected = selected, adds = if (selected > 0) adds() else AddsTo.None, panel = _panel.value, total = total,
      isOffline = isOffline, isReadOnly = isReadOnly, fixed = fixed, actions = actions, runnable = runs.keys + hooks + selection,
      back = back, backName = backName,
    )
  }

  fun sections(context: TypingContext): List<TypingSection> = registry.sections(_text.value, context)

  /**
   * A row was tapped. A filter, a recent or "Photos that look like" changes the search and empties the field; the keyboard stays for
   * more. A picker opens on the photos [context] acts on; adding and creating run on them, and the job returned ends when the toast
   * has said how it went.
   */
  fun perform(effect: TypingEffect, context: TypingContext): Job? {
    val target = _panel.value?.target ?: context.target
    when (effect) {
      is TypingEffect.AddFilter, is TypingEffect.LookLike, is TypingEffect.FileName -> {
        change { it.apply(effect, context.fixed) ?: it }
        _text.value = ""
      }
      is TypingEffect.Recall -> {
        // A recent keeps no scope: its people are translated to this one, as a move would.
        var lost = Filters()
        change { state ->
          val recalled = state.apply(effect, context.fixed) ?: state
          val move = translate(recalled.filters, context.scope, recalled.isQueryMode)
          lost = move.dropped
          recalled.copy(filters = move.kept)
        }
        _text.value = ""
        if (lost.people.isNotEmpty()) dropped(lost, context.scope)
      }
      is TypingEffect.Type -> _text.value = effect.text
      is TypingEffect.MoveScope -> moveScope?.invoke(effect.scope)
      TypingEffect.Back -> back?.invoke()
      is TypingEffect.Open -> open?.invoke(effect.page)
      is TypingEffect.Action -> {
        _text.value = ""
        val run = runSelection
        if (effect.id.startsWith(SELECTION_ACTION) && run != null) run(effect.id.removePrefix(SELECTION_ACTION)) else runs[effect.id]?.invoke()
      }
      is TypingEffect.Subpanel -> {
        if (effect.id !in TypingSubpanel.all) {
          runs[effect.id]?.invoke()
          return null
        }
        // From the album picker, "New album…" keeps what was typed as the name; from the list, the text found the action.
        if (_panel.value == null) _text.value = ""
        _panel.value = TypingSubpanel(effect.id, target)
      }
      TypingEffect.ClosePanel -> {
        _panel.value = null
        _text.value = ""
      }
      is TypingEffect.AddTo -> {
        val id = effect.scope.addId ?: return null
        val add = (if (effect.scope is SearchScope.Space) acts.addToSpace else acts.addToAlbum) ?: return null
        return act(target) { add(it, id) }
      }
      is TypingEffect.Create -> {
        val create = acts.createAlbum ?: return null
        return act(target) { create(it, effect.name) }
      }
    }
    return null
  }

  /**
   * Puts the photos of [target] somewhere: more than [TypingTarget.ASK_ABOVE] results are asked about first. The toast says how it
   * went; done, the picker closes, the field empties, the selection clears, the keyboard goes and the search stays. Otherwise all
   * stays, to try again. One at a time.
   */
  private fun act(target: TypingTarget, run: suspend (List<AssetRef>) -> SearchActOutcome): Job? {
    val photos = acts.photos ?: return null
    if (!_isActing.compareAndSet(false, true)) return null
    val acts = acts
    return work.launch {
      try {
        if (target.asks && !acts.ask(target.count)) return@launch
        val refs = photos(target)
        val unread = if (target is TypingTarget.Selection) maxOf(0, target.count - refs.size) else 0
        val left = if (unread > 0) acts.missing(unread) else null
        if (refs.isEmpty()) {
          left?.let(acts.say)
          return@launch
        }
        val outcome = run(refs)
        acts.say(listOfNotNull(outcome.text, left).joinToString(". "))
        if (!outcome.isDone) return@launch
        done()
        if (target is TypingTarget.Selection) acts.done()
        finish()
      } finally {
        _isActing.value = false
      }
    }
  }

  /**
   * Return: the one exact suggestion, else "Photos that look like". True when something ran, so that the keyboard goes and the
   * results show; on a prefix with nothing exact, nothing runs. Adding and creating keep the keyboard until they are done.
   */
  fun returnKey(context: TypingContext): Boolean {
    val effect = registry.returnEffect(_text.value, context) ?: return false
    if (_isActing.value) return false
    perform(effect, context)
    return effect !is TypingEffect.AddTo && effect !is TypingEffect.Create
  }
}

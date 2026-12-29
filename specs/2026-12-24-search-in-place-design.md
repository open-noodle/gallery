# Search in place: the magnifier opens a field beside Years / Months / All

Status: built for the web, 2026-12-24. Depends on the search-results viewer change (`?q=` results grid).

## The problem

The magnifier beside Years / Months / All (Photos, an album, a space, a space's album) opened the large central search window.
That window is the general search: it never said it would search only the album, and its suggestions came from the whole library.

## What it does now

- The results keep the page's own side margins: the title and the photos do not move sideways when a search is run or cleared.
- An album's title and description stay above the results of a text search. Years / Months / All is hidden until the text is cleared: the results are sorted by relevance, not by date, so there is nothing to group.
- The magnifier grows in place, beside Years / Months / All, into a search field. Desktop only: below `md` the magnifier stays hidden, as in the official version. The phone gets its own change (filters left, magnifier right, in a bottom bar).
- On a computer Photos has no magnifier beside Years / Months / All any more: the page is the whole library, which the search bar at the top already searches.
- The placeholder names the scope: `Search in "Summer trip"` (album or space name). The same text is the field's accessible name.
- Typing shows suggestions right under the field, in a list box. Only what the page itself can narrow to is shown:

  | Suggestion | Source | Applying it |
  | --- | --- | --- |
  | People (named) | `getFilterSuggestions` with the page's scope (`albumId` or `spaceId`) | adds the person filter |
  | Places (countries) | same call | sets the country filter |
  | Tags | same call | adds the tag filter |

  They are the page's own filter options (the same call the filter panel makes), so nothing from outside the album or space appears,
  and there is no "search everywhere" row. Albums, spaces, photos, navigation and commands are not shown: they search the whole
  library and the API has no scope for them. Cities and cameras are not shown either; they would need one more call each.
  No server change.
- Enter with no suggestion highlighted runs the page's search (`?q=`), as before. Enter on a highlighted suggestion applies it as a filter.
  Arrow keys move the highlight (`aria-activedescendant`).
- Escape, or a click outside, closes the field and keeps a search already run. Escape returns focus to the magnifier.
- Ctrl+K and the top bar are unchanged: they open the general search.
- A screen reader hears the number of suggestions through a polite status region.

## How

- `scoped-search.svelte` holds the closed state (the existing `ScopedSearchButton`) and the open state (the field and its list). It knows
  nothing about the page: it gets the scope name, the current query, a function that loads suggestions, and two callbacks.
- `FilteredTimelineController` supplies them: `loadScopedSuggestions` reads the page's browse config, `submitSearch` goes to
  `buildSearchablePageUrl`, and `applyScopedSuggestion` changes the filters the way the panel does.
- `FilterToolbar` and the space album page use `ScopedSearch` instead of calling `globalSearchManager.open()`. The magnifier stays desktop-only
  (`hidden md:flex`), as before; this change does nothing on a phone.
- New strings: `search_in_scope`, `search_scope_suggestion_count`, in every language of `i18n/gallery`.

## Tests

Unit tests for the component and the controller methods; Playwright (mock server): the field opens in place and names the scope,
the suggestion requests carry the album id and nothing else is requested, Enter, Escape (search kept, focus back) and Ctrl+K still opens the general search.

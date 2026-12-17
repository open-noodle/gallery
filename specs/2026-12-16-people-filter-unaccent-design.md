# People filters match names without diacritics

**Status:** implemented · **Scope:** web only, fork files only

## Problem

A name typed without diacritics finds nothing. A teacher types `roz` and expects `Róza`; the people
suggestions stay empty. Czech, Slovak, Polish, German and Scandinavian names make this a daily
annoyance: people type without diacritics.

## Why

The server's person search (`PersonRepository.getByName`, `SearchService.searchPerson`) already runs
through Postgres `unaccent`, so `roz` finds `Róza` there. Four fork-owned web surfaces then narrow the
rows again with `name.toLowerCase().includes(query.toLowerCase())`, which is accent-sensitive, and
drop her:

| surface | file | effect before |
|---|---|---|
| palette typed search, live `person:` suggestions | `web/src/lib/utils/typed-search/typed-search-live-suggestions.ts` | server returned Róza for `person:roz`, the dropdown showed nothing |
| palette typed search, submit without picking a suggestion | `web/src/lib/utils/typed-search/typed-search-resolver.ts` | `person:roz` resolved to "no match" |
| filter panel, people list | `web/src/lib/components/filter-panel/people-filter.svelte` | typing `roz` hid Róza |
| merge selector, offline search (no `searchPeople` callback) | `web/src/lib/components/people/people-merge-selector.svelte` | same |

## Change

Each spot compares `normalizeSearchString(name)` with `normalizeSearchString(query)` from
`web/src/lib/utils/string-utils.ts` (NFD, strip combining marks, lowercase, trim). The album lists
already use it. Behaviour is otherwise unchanged: empty query keeps every row, ordering is the
server's, the merge selector still sends the raw query to its remote `searchPeople` callback. The
resolver's shared `matchesValue` stays as it is for tags and camera makes.

## Not in this change

- `ł`, `ø`, `đ`, `ß`, `æ` do not decompose under NFD, so `lukasz` still misses `Łukasz` while the
  server finds him. A small fold map in `string-utils.ts` would close that; separate change.
- Tag, country and city suggestions in `typed-search-live-suggestions.ts`, `tags-filter.svelte`, and
  the admin face-cleanup lane (`ReviewFirstLane.svelte`) filter the same way. Different data, same
  fix if wanted.
- Upstream's `search-bar/` directory has the same pattern in `SearchPeopleSection.svelte`. It is
  dormant and kept byte-identical to upstream (`DORMANT.md`), so it is left alone.

## Tests

- `typed-search-live-suggestions.spec.ts`: global path keeps the server's `Róza` for `person:roza`;
  space path matches `person:ROZA` against `Róza`, not `Běta`.
- `typed-search-resolver.spec.ts`: `person:roza` resolves to the server's `Róza`.
- `filter-panel/__tests__/filter-sections.spec.ts`: `ROZA` shows `Róza`, hides `Běta`.
- `people-merge-selector.spec.ts`: offline search for `roza` shows `Róza`, hides `Běta`.

All red before the change, green after.

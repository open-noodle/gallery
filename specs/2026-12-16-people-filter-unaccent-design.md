# People filters match names without diacritics

**Status:** implemented · **Scope:** server and web, fork files only

## Problem

A name typed without diacritics finds nothing. A user types `roz` and expects `Róza`; the people
suggestions stay empty. Czech, Slovak, Polish, German and Scandinavian names make this a daily
annoyance: people type without diacritics.

## Why

Two layers each drop her.

**Server.** Upstream's person search (`PersonRepository.getByName`, behind `SearchService.searchPerson`
without `withSharedSpaces`) compares through `f_unaccent`, so `roz` finds `Róza` there. The fork's own
people queries compared with a plain `ILIKE`, which is accent-sensitive (`'Róza' ILIKE '%roz%'` is
false):

| query | file | feeds |
|---|---|---|
| `queryAccessiblePeopleByName`, `queryAccessiblePeoplePage` (person name and space-person name or the viewer's alias) | `server/src/repositories/face-identity.repository.ts` | `searchPerson` with `withSharedSpaces` (palette live suggestions, Cmd-K, People page search, the merge selectors' remote search), the People page list |
| `getPersonsBySpaceId`, `countPersonsBySpaceId`, `getPeopleFaceStatisticsBySpaceId` | `server/src/repositories/shared-space.repository.ts` | a space's People page search and its header figures |
| `searchOwnerPeople` | `server/src/repositories/face-repair.repository.ts` | the admin face-repair person picker |

**Web.** Five fork-owned surfaces narrow rows again with
`name.toLowerCase().includes(query.toLowerCase())`, which is accent-sensitive, and drop her even when
the server returned her:

| surface | file | effect before |
|---|---|---|
| palette typed search, live `person:` suggestions | `web/src/lib/utils/typed-search/typed-search-live-suggestions.ts` | inside a space (local list) typing `roz` hid Róza |
| palette typed search, submit without picking a suggestion | `web/src/lib/utils/typed-search/typed-search-resolver.ts` | `person:roz` resolved to "no match" |
| filter panel, people list | `web/src/lib/components/filter-panel/people-filter.svelte` | typing `roz` hid Róza |
| merge selector, offline search (no `searchPeople` callback) | `web/src/lib/components/people/people-merge-selector.svelte` | same |
| admin face cleanup, review lane search | `web/src/routes/admin/face-cleanup/scan/ReviewFirstLane.svelte` | same, for person and suspected-owner names |

## Change

**Server.** Each fork query compares `f_unaccent(name) ILIKE f_unaccent(pattern)`, as upstream's
`getByName` does. The escaping is unchanged: `shared-space` and `face-repair` still escape `%`, `_`
and `\` before the pattern reaches `f_unaccent`, and `face-identity` still lets them act as wildcards
(pinned by `people-name-search-equivalence.medium.spec.ts`). `f_unaccent(person.name)` is the
expression `idx_person_name_trigram` indexes. Cost: `f_unaccent` on both sides adds about 0.45 µs per
compared row (200,000 rows: 68 ms with a plain `ILIKE`, 155 ms with the fold, PostgreSQL 14 with
VectorChord 0.4.3), small beside the name-first page times in
`specs/2026-12-01-people-name-search-performance-design.md`. With an empty term the general query's
`'' = ''` test comes first in the `OR`, which Postgres folds or short-circuits, so the unfiltered
People page does not pay it.

`unaccent` turns six characters into pattern characters (`∖ ﹨ ＼` into `\`, `﹪ ％` into `%`, `＿`
into `_`) and deletes the combining marks (U+0300-U+0362 and some of U+20DD-U+20E4), so a term of
only marks becomes `'%%'`. `isNameFirstSearchTerm` treats all of them like `%`: a term made only of
spaces, pattern characters and marks (any `\p{M}`, the safe superset) keeps the general query.
Otherwise it would take the name-first path, match blank names there, and skip the face-count gate
the two paths must agree on.

The fold also makes the rename merge check work as written. `PeoplePage`, the person page and
`findSpacePersonNamed` already compare the server's candidates with `normalizeSearchString` equality
("case- and accent-insensitive"), as upstream does, but the server never returned `Róza` for `Roza`.
Renaming someone `Roza` now offers to merge with an existing `Róza`, as upstream Immich does.

**Web.** Each spot compares `normalizeSearchString(name)` with `normalizeSearchString(query)` from
`web/src/lib/utils/string-utils.ts` (NFD, strip combining marks, lowercase, trim). The album lists,
`PeoplePickerModal`, `FaceEditor` and `SpacePersonSidePanel` already use it. Behaviour is otherwise
unchanged: empty query keeps every row, ordering is the server's, the merge selector still sends the
raw query to its remote `searchPeople` callback. The resolver's shared `matchesValue` stays as it is
for tags and camera makes.

One visible difference: the resolver now treats `person:Róza` and `person:Roza` alike, so with both a
`Róza` and a `Roza` in the library a submitted `person:Róza` offers both instead of picking `Róza`.
That is the server's answer too.

## Not in this change

- `ł`, `ø`, `đ`, `ß`, `æ` do not decompose under NFD, so the web drops `Łukasz` for `lukasz` although
  the server now returns him. A fold map in `normalizeSearchString` would close that, but that is an
  upstream file (rule 5) whose callers include upstream people code (`searchNameLocal`, `FaceEditor`);
  separate change.
- Full-width `％ ＿ ＼` typed in the space or face-repair search become wildcards after `f_unaccent`,
  because they are escaped before it. The description and filename filters
  (`gallery/utils/time-bucket-filter.ts`, `utils/database.ts`) behave the same way.
- Tag, country and city suggestions in `typed-search-live-suggestions.ts` and `tags-filter.svelte`
  filter the same accent-sensitive way. Different data, same fix if wanted.
- Upstream's `search-bar/` directory has the same pattern in `SearchPeopleSection.svelte`. It is
  dormant and kept byte-identical to upstream (`DORMANT.md`), so it is left alone.
- The mobile people lists already fold with `removeDiacritics()`; the native apps search people on
  the server, so they get the server change without a client change.

## Tests

Web:

- `typed-search-live-suggestions.spec.ts`: global path keeps the server's `Róza` for `person:roza`;
  space path matches `person:ROZA` against `Róza`, not `Běta`.
- `typed-search-resolver.spec.ts`: `person:roza` resolves to the server's `Róza`.
- `filter-panel/__tests__/filter-sections.spec.ts`: `ROZA` shows `Róza`, hides `Běta`.
- `people-merge-selector.spec.ts`: offline search for `roza` shows `Róza`, hides `Běta`.
- `ReviewFirstLane.spec.ts`: `ROZA` finds person `Róza`, `sarka` finds suspected owner `Šárka`.

Server:

- `test/medium/specs/gallery/people-name-search-unaccent.medium.spec.ts`: every query above finds
  `Róza` for `roz` and `ROZA`, `Běta` for `beta`, `Łukasz` for `lukasz`, `Zofie` for `Zófie`/`žof`,
  and a member's alias `Šárka` for `sarka`, on both the name-first and the general face-identity
  query; the space and face-repair searches still escape `%` and `_`.
- `people-name-search-equivalence.medium.spec.ts`: marked terms (`ánn`, `ÁNNÁ`) and `％ ＿ ＼` join the
  term matrix, so the name-first and general queries still return the same rows.
- `people-name-search-equivalence.medium.spec.ts`, "keeps blank and pattern-only terms on the
  general query": `％ ＿ ＼` and mark-only terms route to the general query, compared with a limit past
  the whole world at face thresholds 3 and 5, so the blank-name row is on the page.
- `face-identity.repository.spec.ts` (unit): `isNameFirstSearchTerm` keeps the six `unaccent`
  pattern characters and mark-only terms on the general path.

Each new assertion is red before the change and green after, except the new matrix terms, which
guard the two queries staying equal and pass either way. Removing the full-width characters or `\p{M}`
from `isNameFirstSearchTerm` turns both the unit spec and the medium routing test red.

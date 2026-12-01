# People name search, name first

Part of #1234 (the name search; the People page is separate): on a large library, every keystroke in a people name
field takes seconds. The web app asks for people including shared spaces (`GET /search/person?withSharedSpaces=true`)
in the people picker, the face name field and the global search, so the library owner and space members alike go
through the identity search, while the owner-only search (`withSharedSpaces=false`) answers the same full name in
milliseconds.

## Problem

`SearchService.searchPerson` (`server/src/services/search.service.ts`) sends a `withSharedSpaces` search to
`FaceIdentityRepository.searchAccessiblePeople`, which pages identities through `getAccessiblePeopleIdentityPage` and
then hydrates them (`server/src/repositories/face-identity.repository.ts`). The page query is
`queryAccessiblePeoplePage`, the same query that lists the People page. In order it builds:

1. `timeline_spaces`: the viewer's spaces with `showInTimeline`.
2. `accessible_faces`: every `face_identity_face` row whose face is visible and not deleted, on an asset that is not
   deleted, not offline, on the timeline, and passes `accessibleTimelineAssetPredicate` (owner, or reachable through a
   timeline space by space asset, space library or space album).
3. `embedded_pet_identities`, then `accessible_profiles`: the viewer's own persons and the space persons of their
   timeline spaces (with a visible profile face, named by the viewer's alias when set), each kept only when its
   identity has a row in `accessible_faces`, and the pet rule (a pet profile needs an embedding).
4. `eligible_profiles`: hidden filter and `name ILIKE '%term%'`.
5. `identity_counts` (`COUNT(DISTINCT assetId)` per eligible identity), `best_profiles`, `identity_favorites`,
   `identity_types`, and `page_rows`: the face-count gate (a named best profile, a pet, or at least `minimumFaceCount`
   assets), ordered by favourite, named before unnamed, lower-cased best name, asset count for unnamed identities only,
   identity id; `LIMIT 50`.

The name filter is step 4, after step 2 has read every accessible face of the library. A search therefore costs as much
as listing everyone, whatever the term: on a restored copy of a large production library the page query took about the
same time for a one-letter term, a full name and a term without any match (protocol under Performance). The plan shows
the time in `accessible_faces` and the aggregate over all its identities; the name filter then keeps a few hundred
profiles.

Face recognition in videos (5.11) adds many new unnamed faces, so these fields are used even more.

This is the case `specs/2026-05-01-global-face-identities-design.md` warns about ("avoid `COUNT(DISTINCT ...)` across an
unbounded identity set in hot paths").

## Design

`getAccessiblePeopleIdentityPage` takes a new private query, `queryAccessiblePeopleByName`, when the term passes
`isNameFirstSearchTerm`; every other call keeps `queryAccessiblePeoplePage` unchanged.

### When the name-first query runs

`isNameFirstSearchTerm(term)` is true when the term has a character other than a space, `%`, `_` or `\`. Every name
that matches `ILIKE '%term%'` then contains that character literally (`ILIKE` folds case, it never matches a letter or
digit with a space), so `BTRIM(name)` is not empty. Terms made only of those four characters can match a blank name
(`'%'` matches everything, `'_'` any single space), which brings the face-count gate back into play, so they keep the
general query. So do the empty term (the filter suggestions, `getAccessiblePersonFilterSuggestions`) and the People page
(`getAccessiblePeoplePageWithTotals`), which this change does not touch.

### Query shape

1. `timeline_spaces` and `embedded_pet_identities` as today.
2. `candidate_profiles`: the two profile branches with the same expressions (identity, name with the viewer's alias,
   favourite through `identityFavorite`, profile rank, the space profile-face check, the pet rule), with the hidden
   filter and the name filter applied here, and without the `EXISTS accessible_faces` test.
3. `best_profiles` (the same `DISTINCT ON` order) and `identity_favorites` (the same `bool_or`) over the candidates.
4. `ordered_identities`: one row per candidate identity, sorted by favourite, lower-cased best name, identity id.
   `OFFSET 0` keeps the planner from moving the access test below the sort.
5. `page_rows`: `WHERE EXISTS` one face of the identity with exactly the conditions of `accessible_faces` (through
   `face_identity_face_identityId_assetFaceId_idx`, stopping at the first accessible face), `LIMIT`/`OFFSET`. With
   the candidates already sorted, the limit ends the access tests once the page is full.
6. The visible asset count, `COUNT(DISTINCT asset_face."assetId")` with the same conditions, as a subquery per page
   row only (at most 50 identities).

`searchAccessiblePeople` passes the page counts to `hydrateAccessiblePeople` as today; hydrate is unchanged.

### Why the result is the same

- Profiles, aliases, the hidden filter, the pet rule and favourites use the same expressions; only their place in the
  query moves.
- A profile was accessible when its identity had a row in `accessible_faces`; the new query asks the same question once
  per identity, with the same conditions. An identity reaches the page exactly when it did before.
- With a name-first term every best name is non-blank, so the face-count gate always passes and the count term of the
  order (unnamed identities only) never applies. Neither depends on `minimumFaceCount` on this path, which is also why
  the admin threshold the search passes and the user threshold the People page uses cannot differ here.
- The search sends no type filter, so the general query's `type` clause is always true; the new query omits it.
- Ties fall to the identity id in both queries. The counts are the same aggregate over the same conditions.
- Accents and the pattern characters `%`, `_` and `\` inside a longer term behave as today, because the same
  `ILIKE '%term%'` is applied to the same name expression.

### Authorization

No access path is added or widened. Which identities a viewer can find is still decided by the `accessible_faces`
conditions (`accessibleTimelineAssetPredicate`), now evaluated per identity instead of as a set. The access and RBAC
oracles (`server/test/medium/specs/utils/access-oracle.medium.spec.ts`, `rbac-oracle.medium.spec.ts`) do not cover this
read and do not change. The equivalence test below runs the old and the new query for the owner, a member without own
assets, a member with `showInTimeline` off, a non-member and a server admin who is not a member, and pins their
outcomes in a truth table.

## Compatibility

No API, DTO or response change. Old and new apps get the same rows in the same order. No migration: the access test
uses the existing `face_identity_face_identityId_assetFaceId_idx`. Stock Immich is unaffected (fork query only).

## Upstream impact

Fork files only: `server/src/repositories/face-identity.repository.ts` (fork-only since #495), its unit spec, and the
fork medium tests. No upstream file changes, so the upstream diff does not grow.

## Performance

Measured read-only on 2026-12-01 on a restored copy of a production library (not the live system): PostgreSQL 14.19,
VectorChord 0.4.3, JIT off as the fork sets it, 4 CPUs and 6 GB. Two viewers: the admin who owns the assets, and a
space member who owns none and reaches almost all of them through timeline spaces. The SQL is the exact text the server
sends, captured through the repositories with a dummy driver, for the v5.9.0 release and for this change; parameters
are inlined as literals (the server binds them, so plans are comparable, not byte-identical). One substitution in the
new query (and in the general query the oracle compares it with), on the copy and on the production database alike:
its `EXISTS` on `face_identity_favorite` (from #1332) was
replaced by `false`, because that table does not exist in a v5.9.0 database and an empty table gives the same answer.
Each statement ran as
`EXPLAIN (ANALYZE, BUFFERS)` in one read-only transaction ending in `ROLLBACK`: one warm-up, then three runs, old and
new interleaved; the table gives the median page query in milliseconds (script `people-perf-v2.sql`, not committed).

| Term | Admin, v5.9.0 | Admin, name first | Member, v5.9.0 | Member, name first |
| --- | ---: | ---: | ---: | ---: |
| one letter (50 rows) | 5,067 | 1,015 | 3,547 | 623 |
| two letters (50 rows) | 3,655 | 616 | 3,365 | 649 |
| a full name (1 row) | 3,714 | 355 | 3,562 | 334 |
| no match (0 rows) | 3,447 | 143 | 3,206 | 136 |

Both shapes returned the same identities in the same order in all eight cases (compared by hash). Hydrate is unchanged
and is not part of the table.

The same protocol on the live production database an hour later (2026-12-01, read-only transaction ending in
`ROLLBACK`, no scan or face job queued, PostgreSQL 14.19, JIT off, no CPU or memory limit on the database container,
script `people-perf-v3.sql`; another client read the same database during the window, so the figures may carry some
noise):

| Term | Admin, v5.9.0 | Admin, name first | Member, v5.9.0 | Member, name first |
| --- | ---: | ---: | ---: | ---: |
| one letter (50 rows) | 6,800 | 1,058 | 3,758 | 675 |
| two letters (50 rows) | 4,034 | 737 | 3,673 | 629 |
| a full name (1 row) | 3,986 | 345 | 3,844 | 333 |
| no match (0 rows) | 3,796 | 125 | 3,515 | 118 |

Again the same identities in the same order in all eight cases. The plan of the one-letter case shows the intended
shape: the access test ran for 50 identities only (`Limit` over the `EXISTS` filter on the sorted candidates) and the
page was known after about 130 ms; most of the remaining time is the 50 per-row counts (about 11 ms each) and the
`embedded_pet_identities` set (about 60 ms).

A real-data oracle on the same copy ran the general query and the name-first query (same build) for every letter and
the first two-letter terms, per viewer, and compared rows, order and counts: 0 differences (a to z: 26 terms per
viewer; two-letter terms `aa` to `dz`: 104 for the admin (54 matched some name, 50 matched none) and `aa` to `cz`: 78
for the member (43 and 35); for a term that matches no name only the empty new result was checked, because the general
query reads its rows from name-matching profiles only). On the production database the oracle ran eight terms per
viewer (four letters, four two-letter terms): 0 differences. Two-letter terms beyond those, and profile names, were not run on the copy.

Why v5.9.0 and not main: the production system has not been updated to the current release yet, and the slowness only
shows at this size. The part this change removes is the same on main: in
`server/src/queries/face.identity.repository.sql`, the `searchAccessiblePeople` query on main still builds
`timeline_spaces` and `accessible_faces` before the name filter, unchanged from v5.9.0; main only adds per-profile checks
after that (pet rule, embedded faces, favourites). The new query is this branch's query, run against the v5.9.0 schema
with the one substitution above.

## Testing

- `server/src/repositories/face-identity.repository.spec.ts`: `isNameFirstSearchTerm`, and which query each term
  reaches (the filter suggestions keep the general one).
- `server/test/medium/specs/gallery/people-name-search-equivalence.medium.spec.ts`: one world with a space, five actors
  and the edge cases (own and space profiles, the viewer's alias, another user's alias, an empty alias, hidden with
  `withHidden` false and true, an identity whose matching profile is hidden while a visible one does not match, a pet
  bucket without embedding and a recognised pet, favourites through an owned person and through
  `face_identity_favorite`, faces only on deleted, offline, locked or archived assets, a blank name, more than 50
  matches with tied names, `%`, `_` and `\` in terms). It compares the old and the new query for every actor, term,
  hidden setting and face threshold, the second page, and the truth table outcomes.
- `server/test/medium/specs/repositories/face-identity-query-shape.spec.ts`: the name query filters names first, has no
  library-wide face set and counts per page row.

## Open question for the maintainer

The owner-only search (`PersonRepository.getByName`) matches with `f_unaccent` and word similarity, the identity search
with plain `ILIKE`, so "Jose" finds "José" only in the owner-only search (`withSharedSpaces=false`). Should the identity
search follow `f_unaccent`? Out of scope here, because it changes results.

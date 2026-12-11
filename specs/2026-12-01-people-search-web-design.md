# People search in the web app: one request per pause, and a rename that never drops the name

Fixes #1366 and the client half of #1234. The server half (name-first search) is
`specs/2026-12-01-people-name-search-performance-design.md`.

## Problem

`PeopleSearch.svelte` (`web/src/lib/components/faces-page/`) backs the People page search, the person picker list and
the rename field on the person page.

1. **A request per keystroke.** Every input event sent `GET /search/person` at once. With shared spaces each request
   cost seconds on a large library, so typing a name queued several of them on the server.
2. **A stale `finally`.** All calls shared one `abortController` and one spinner `timeout`. When an aborted earlier call
   settled, its `finally` cleared the newer call's controller and timeout and hid its spinner, and ran the local
   narrowing on whatever had arrived.
3. **A wrong completeness rule.** A response was treated as the complete match set when it had fewer than 100 rows
   (`maximumLengthSearchPeople`). The shared-space search returns at most 50
   (`SearchService.searchPerson`, `limit: 50`), so a full page of 50 counted as complete, and typing further narrowed
   that page locally instead of asking the server: people past the first 50 matches were never found.
   `owned-picker-people.ts` already judges `isComplete` on the server limit.
4. **A rename could be lost.** `handleNameChange` on the person page closed the field, then looked up people with the
   same name to offer a merge, then saved. When the lookup failed or timed out, the error escaped and the name was never
   saved, with no message.

## Design

The logic lives in the fork module `web/src/lib/gallery/people/people-search-request.ts`; the upstream files call into
it.

- `searchPersonAfterPause(dto, { signal, immediate })` waits `peopleSearchDebounceMs` (250 ms) unless the call is
  immediate (Enter in the search bar), then sends `searchPerson`. Once its signal aborts, the returned promise never
  settles, so a call that a newer keystroke replaced writes no stale result and runs none of the caller's `catch` or
  `finally`, which by then belong to the newer call. That keeps the upstream structure of `PeopleSearch` (one shared
  controller and spinner timeout, aborted by `cancelPreviousRequest` when the next call starts) correct as it is.
- `isPeopleSearchComplete(rows, withSharedSpaces)` compares with the server page: 50 with shared spaces, 100 for the
  owner-only search (`PersonRepository.getByName`).
- `PeopleSearch.svelte` calls `searchPersonAfterPause` instead of `searchPerson` and `isPeopleSearchComplete` instead of
  the 100-row rule. `cancelPreviousRequest` also hides the spinner, because an aborted call no longer reaches its
  `finally` (needed when the field is cleared while a search runs). `onDestroy(cancelPreviousRequest)` cancels a waiting
  or running search when the field closes, so no request goes out after the field is gone.
- `findPeopleNamed(name)` is the rename lookup. A failure is logged with `console.error` and returns no candidates, so
  the rename continues without a merge offer.
- The person page keeps the name field open while the lookup runs: `isRenaming` shows the Done button as loading and
  disabled (`EditNameInput` gets an optional `isBusy`), a second submit is ignored, and Escape during the lookup cancels
  the rename. When the lookup returns, or fails, the merge offer and the save run as before.

## Compatibility

Web only. No API change; the requests are the same, fewer of them. Older and newer servers behave the same: the
completeness rule uses the limit both server versions apply.

## Upstream impact

Measured with `git diff --shortstat refs/upstream/v3.4.2`:

| File | Before | After |
| --- | --- | --- |
| `web/src/lib/components/faces-page/PeopleSearch.svelte` | +6/-1 | +10/-3 |
| `web/src/routes/(user)/people/[personId]/[[photos=photos]]/[[assetId=id]]/+page.svelte` | +238/-193 | +252/-194 |
| `web/src/routes/(user)/people/[personId]/[[photos=photos]]/[[assetId=id]]/EditNameInput.svelte` | +1/-0 | +4/-1 |

`PeopleSearch` keeps its upstream request handling; the three changed lines call into the fork module (the request,
the completeness rule) and hide the spinner on cancel.

## Testing

- `web/src/lib/gallery/people/people-search-request.spec.ts`: the pause, an immediate call (without
  `withSharedSpaces` when it is off), a call aborted during the pause is never sent and never settles, a late response
  and an abort error of a replaced call never settle, the error of the latest call reaches the caller, the completeness
  rule for both limits, and the rename lookup with its failure fallback.
- `web/src/lib/components/faces-page/PeopleSearch.gallery.spec.ts`: one request for a quickly typed name, a new request
  after a full page of 50, local narrowing after 49.
- `web/src/routes/(user)/people/[personId]/[[photos=photos]]/[[assetId=id]]/person-detail-page.spec.ts`: the Done
  button stays disabled until the lookup returns, then the name is saved; a failed lookup still saves the name.

## Later users of the helper

Not migrated here, to keep this change small. Each still sends its own `searchPerson` and can move to
`searchPersonAfterPause` and `isPeopleSearchComplete` later:

- `web/src/lib/components/faces-page/AssignFaceSidePanel.svelte` (`runSearch`, through `owned-picker-people.ts`),
- `web/src/lib/gallery/people/MergeFaceSelector.svelte` and `space-person-name-merge.ts`,
- `web/src/lib/gallery/people/PeoplePage.svelte` and `web/src/lib/gallery/search/search-page.ts`,
- `web/src/lib/managers/global-search-manager.svelte.ts`,
- the typed search (`web/src/lib/utils/typed-search/`), which also resolves `person:` tokens without shared spaces
  (`typed-search-resolver.ts`, line 152) while it suggests with them (`typed-search-live-suggestions.ts`, line 195),
- the space person page (`web/src/routes/(user)/spaces/[spaceId]/people/[personId]/.../+page.svelte`).

# Resolving duplicates again after a lost answer

## Problem

`POST /duplicates/resolve` resolves up to 50 groups one after the other. On a slow server that takes longer than a client
waits: we measured about 0.4 s per group, and the Android app's HTTP client has OkHttp's default read timeout of 10 s.
The app sees a failure and keeps the groups, while the server finishes them.

On the next Apply the app sends the same groups again. A resolved group no longer has assets with its duplicate id, so the
access check for the whole request fails with `400 Not found or no duplicate.delete access`. Nothing in the request is
resolved, also not the new groups. This repeats until the app loads its list again, which it does when the Duplicates page
is closed and opened.

## Change

`resolve` checks the access per group. A group that is already resolved, or that the user does not own, gets
`{ success: false, error: 'not_found' }` in the answer, and the other groups are resolved. This is the answer the endpoint
already gives for a group that disappears between the access check and its turn.

- **Access:** unchanged. A group outside `checkOwnerAccess` is never read or written. Its answer does not tell whether it
  exists, as the 400 did not.
- **Only refused groups in a request:** 200 with one `not_found` per group; it was a 400.
- `DELETE /duplicates` and `DELETE /duplicates/{id}` keep their check.

## Which client sees what

| Client                                       | Before                                           | After                                                                                                  |
| -------------------------------------------- | ------------------------------------------------ | ------------------------------------------------------------------------------------------------------ |
| Released apps, fewer than 50 finished groups | every Apply fails until the page is opened again | the new groups in the same request are resolved; the old ones still show until the list loads again    |
| Released apps, 50 or more finished groups    | the same                                         | not changed: the apps stop at the first request with a finished group, so they never get to the others |
| Any client, all groups valid                 | 200                                              | the same                                                                                               |
| New client, older server                     | 400 for the whole request                        | not changed                                                                                            |

## Not in this change

The native apps still have to drop finished groups from their list and wait longer for the answer. That is a separate
change to both apps: `specs/2026-12-29-large-duplicate-cleanups-design.md` (#1712).

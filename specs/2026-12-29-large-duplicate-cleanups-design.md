# Cleaning up many duplicates at once in the apps

**Date:** 2026-12-29
**Status:** built in both apps
**Branch:** `fix/large-duplicate-cleanups`

## Why

Applying a large number of duplicates in the Android app ended with an error, and every further attempt failed at once
until the Duplicates page was left and opened again.

- The apps send up to 50 groups in one `POST /duplicates/resolve`. The server resolves them one after the other and
  answers at the end. On a busy server a group took about 0.4 seconds, so a full request takes about 20.
- Android gave up after 10 seconds without a word from the server, which is OkHttp's default. The server went on and
  finished the groups. iOS waits 60 seconds.
- The app did not know that, kept the finished groups in its list and sent them again. Servers before #1710 refuse a
  whole request when one of its groups is gone, so nothing in it was resolved any more. With #1710 the server resolves the
  rest of such a request, but the apps still stop at the first request that has a finished group: with 50 or more of them,
  they never got to the others. Both apps had this problem.

## What it does

The same in both apps:

- **Ten groups a request** instead of 50. Each answer comes sooner, and the progress bar moves.
- **After a request that did not resolve everything**, the app reads the list of duplicates once. Groups that are no
  longer in it are done and leave the session. If the server had refused the request because of them, what is left is
  sent once more. Anything else is an error as before, and the marks of the remaining groups stay.
- **Undo covers only what the server said it trashed.** A group that is just gone may have been decided on another
  device. Its photos are in the trash like any others.

Android only: **JSON calls wait 60 seconds** for the server to say something, as in the iOS app (`Wire.swift`). This is
in `HttpTransport`, so it also helps other slow answers of a large library, such as the list of duplicates itself. The
limits for connecting (10 seconds), for signing in and for finding the server are unchanged, and so are pictures,
videos and uploads, which have their own.

## Approaches

1. **Only a longer wait.** Not enough: a proxy may cut the request at 60 seconds, and a lost connection leaves the app
   stuck in the same way.
2. **Read `not_found` from the answer (#1710).** Only newer servers send it. The list says the same on every server.
3. **Read the list after a failure (chosen).** One extra request, and only when something went wrong.

## Compatibility

| Pairing                                     | What the user sees                                                      |
| ------------------------------------------- | ----------------------------------------------------------------------- |
| New app, old Gallery server or stock Immich | A refused request is sorted out through the list and sent again.        |
| New app, server with #1710                  | The same. Groups answered with `not_found` are gone from the list, too. |
| Old app, any server                         | As before this change.                                                  |

No API change.

## Tests

- `SessionTest.kt` and `CleanupSessionTests.swift`: a lost answer after part of a request, groups resolved elsewhere, a
  list that cannot be read, batches of ten.
- `HttpTransportTest.kt`: 60 seconds, and a client that is set to wait longer still does.

# The Android viewer keeps its photo when the window is made again over a search

Issue #1474. In the native Android app, open a photo from a searched page (the Photos tab with a person, or the media type
set to videos), then rotate the phone. The viewer stops showing that photo and shows the newest photo of the whole library,
and swiping then goes through the whole library instead of the results. This change keeps the search through the window
being made again, and stops a restored viewer from ever opening on a photo other than the one that was open.

Android only. The iOS app needs no change (see "iOS and Flutter").

## Cause

1. `MainActivity` declares no `android:configChanges`, so a rotation (and a theme, language, split-screen or display-size
   change) destroys and recreates the Activity. The app is built for that: `MainViewModel` keeps the navigation, the
   viewer saves its open photo (`OpenPhoto`) through `rememberSaveable`, and `AppCore` keeps the Photos tab's model and
   `PageTimelines` while the process lives.
2. The page search is the exception. `rememberSearchSession` (`app/Search.kt`) builds the `SearchSession` inside the
   composition, on `rememberCoroutineScope()`, and ends it on dispose (`onDispose { search.follow(null) }`).
   `SearchSession.end()` takes its answer off the page in `PageTimelines`.
3. The viewer opens the page's own scope (`TimelineScope.Main` for the Photos tab) through `PageTimelines.viewing()`, which
   only gives it the search's answer while one is shown on that page (`shownFor`).
4. In the new composition the viewer is restored at once. The new `SearchSession` sees the navigation's search as a new
   one and asks the server again, so nothing is shown on the page yet, and the viewer opens the page's own photos.
5. A search row is keyed by the photo's server id, which no database row has (`ResultsIndex`: a non-zero high half). The
   page's own list has neither that row nor a successor, so `follow(snapshot, row, 0)` (feature/viewer `Rules.kt`) finds
   nothing, and the pager, whose `rememberPagerState` restores its saved page, stays at the photo's position in the results.
   The viewer therefore shows the photo at that position among all the page's photos: for the first result, the newest
   photo of the library. (Seen on an emulator: the second of two results reopened on the library's second photo.)
6. The viewer picks its list once, so it stays on the page's own photos after the search's answer comes back.

## Behaviour

- **Given** a page with a search that asks something (Photos, an album, a space, a person) and one of its results open in
  the viewer, **when** the window is made again (rotation, theme, language, split screen, display size), **then** the same
  photo is open, swiping goes through the same results, and the server is not asked again.
- **Given** a search is open, **when** the user closes it, leaves its page, turns on read-only mode, signs out or switches
  account, **then** it ends as today: the page's own photos come back where they stood, and a selection made among the
  results is cleared.
- **Given** the viewer is restored (the window made again, or the process restarted after Android ended it) on a photo that
  its list does not hold, and that has no successor in it, **then** the viewer closes and the page beneath shows. It never
  opens on another photo.
- **Given** the viewer was opened by a tap, or its photo leaves the list while it is shown, **then** it behaves as today: it
  follows the photo or its successor, takes the neighbour when neither is there, and closes when the list is empty.

## Approaches

- **A. The search belongs to the signed-in session (chosen).** `AppCore` holds one `SearchSession` per session, as it
  already holds `PhotosModel` ("a window that turns finds them as they were") and the session's `searchWarmUp()`. The
  composition only connects to it. A recreated window passes the same `SearchAt` to `follow()`, which already treats that as
  no change, so the answer stays on the page and the viewer finds its photo. This covers every configuration change, keeps
  the app's save-and-restore design, and is the shape iOS already has (`SearchSessionModel` lives in `Features`, not in a
  view). It does not cover process death, which the safeguard below handles.
- **B. A restored viewer waits for the re-run search and finds its photo in it.** It covers process death too, but a browse
  answer reads its months only where the grid asks, and a paged one reads pages ahead of the grid, so the viewer would have
  to keep reading until the photo turns up. Every rotation would also cost a server round trip. Too much for a bug fix.
- **C. `android:configChanges` on `MainActivity`.** One manifest line, and what the Flutter app does. But it changes the
  whole app's behaviour on every configuration change, bypasses the restoration the app and its tests are built around, and
  covers neither process death nor a change the app itself recreates the Activity for (the app language).

## Design

### The search belongs to the signed-in session

- A small holder, `SearchSessions` in feature/search, made once by `AppCore` (`AppCore.searches`), gives out the session's
  `SearchSession`: the same instance for the same `Session`, built on a child scope of `AppCore`'s scope (with a
  `SupervisorJob`), on the main thread as the composition's scope was. That scope also carries what
  `rememberSearchSession` builds on the composition's scope today: the `online` flow, the `LiveSearchServer`, and the
  `TypingModel`.
- When the signed-in session ends or changes, the holder ends that search (`follow(null)`) and cancels its scope, so no
  search outlives its account.
- What only the window has reaches the search through hooks that the composition sets while it is drawn and clears on
  dispose, as `MainViewModel.follows` already works: saving what is asked into the navigation (`MainViewModel.navigate`).
  `SearchMoving`, `WireSearchActions` and typing's hooks stay in the composition and are wired again by each new one, as they
  are now. What a window lends the session's search it takes back on dispose (`SearchMoving.unwire`), so the search the
  session keeps holds nothing of a window that is gone: its moves lead to the window's `MainViewModel`, which holds the
  Activity.
- The composition no longer ends the search on dispose. Ending stays where it is decided today: the
  `LaunchedEffect` that passes `navigation.search` (or null in read-only mode) to `follow()`. A window started afresh while
  the process lives has no search in its navigation, so it ends one left by an earlier window.

### A restored viewer opens only on its own photo

- `ViewerStage` marks an opening made by `restore()`. The mark is not saved: it belongs to that one opening.
- Where the viewer places its first photo (`follow(snapshot, opened.row, 0)` in feature/viewer `Viewer.kt`), a restored
  opening whose result is not the same photo (`isSame == false`) closes the viewer, as an empty list does, instead of
  opening at whatever position its pager restored. The wait for a first list that is still being read stays as it is.
- The viewer's pager is not saved with the window. A restored opening starts where its photo is in the list now, found
  from the row the stage saved. A saved pager page would show the photo now at that position when photos came before
  its own meanwhile (a sync or a backup while the process was gone).
- A viewer that starts on another row than it was asked for (the neighbour of a row its list lacks, or a device file's
  server row) saves the row it shows, so a window made again finds that photo and does not close.
- Openings by a tap, by a link and by a widget, and the viewer following a list that changes under it, are unchanged.
- After process death on a searched page the search is asked again, so the restored viewer finds the page's own photos and
  closes: the user is on the page, which then shows the results again. With A in place, a recreated window finds its
  photo, and this rule only acts where it could not.

## Version pairings

Client-only. No server call, request field or response field changes, and the saved `OpenPhoto` keeps its shape. An older
or newer Gallery server and a stock Immich server see the same requests as before, and one search fewer after a rotation.

## iOS and Flutter

- **iOS:** no change. Rotation does not rebuild the views, the search session already lives in `Features`, and the saved
  scene state (`MainModel.Saved`) does not include the open viewer.
- **Flutter:** `mobile/` sets `configChanges`, so rotation never recreates its Activity, and it does not restore the viewer
  after process death. Android now does neither of the wrong things the Flutter app avoids: no deviation to record. No
  Flutter test stands for these, so the parity ledger gains no rows.

## Tests

Each is watched failing on the current code, for the reason above, before the change.

- **JVM (Robolectric), feature/search:** a search on a page survives the composition being disposed and made again: the same model is
  open, the server was asked once, the page still shows the answer, and the viewer's port opens the answer for the page's
  scope. Closing the search still ends it; a session that ends or changes ends it. A window gone takes its moves back
  from the session's typing, and leaves those of a window drawn since.
- **JVM, core/api:** a searched page is found by its scope while its own timeline is closed and opened again, also when
  the search was shown before the page opened its photos; not after the search ended.
- **JVM (Robolectric), viewer:** a restored opening on a row its list lacks closes; one on a row its list has opens on it;
  an opening by a tap on a row its list lacks keeps today's behaviour. Through a real save and restore of the window
  (`StateRestorationTester`): a viewer made again over a list with photos added before its own opens on its own; one
  opened by a tap on a row its list lacks stays on the neighbour it showed.
- **Device (`app/src/androidTest`), against `tools/testserver.sh`:** a new account with photos on three days; the Photos
  tab searched for one day, which leaves out the newest photo; an older result opened; the Activity recreated, as
  `SlideshowOnDeviceTest` does; the new window's viewer is open on the same photo past the wait for a first list, that
  photo is drawn, and its list is the search's answer. The same on an album page. A window finished leaves none of its
  moves on the typing the session keeps. The result is opened through the viewer's stage with the result's row, as the
  Photos tab and a person page open a tapped result. A date search needs no machine learning, which the test server
  lacks, and takes the same path as a person or media type search.
- The gate in `gallery-android/AGENTS.md`. No benchmark scenes: nothing in drawing, images, the database, motion or
  background work changes. No strings change.

Not tested end to end: process death. The viewer's JVM test covers the rule it relies on.

## Found while testing, not changed here

On a searched album or space page, a tap on a result opens the first result, not the tapped one; seen on the emulator.
The album and space pages open a photo through `Route.Asset`, and `AssetDestination` opens the viewer with the photo's
database row, which the search's answer (keyed by server ids) does not hold. This happens without any rotation and
before this change, so it is left to its own fix (#1479). Once the tapped result opens, this change keeps it open over a
rotation as on the other pages.

On a phone, a video playing in the viewer starts again from the beginning when the phone turns. The video layer opens its
player in the composition and releases it when the window goes, so the new window opens a new one at 0:00. This happens
without a search too, so it is left to its own fix (#1480). This change keeps the viewer on the same video.

## Left to the implementation

- The holder's name and where `AppCore` creates it.
- On an album, space or person page, the page's own timeline closes and opens again with the window, and the restored
  viewer comes before the next one opens: the device test on an album page showed it closing. So `PageTimelines` keeps
  the scope of a page that shows a search, from when the search is shown or the page first opens its photos, until the
  search ends, and `shownFor` finds the search by it.
- A browse answer turns months back into stand-ins only above 60,000 photos read (`ResultsIndex.HELD`), so a restored
  viewer finds its photo in practice; where it does not, the rule above closes the viewer.

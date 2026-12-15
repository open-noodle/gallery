# Native widgets: home screen, lock screen and system widgets for the iOS and Android apps

Status: design, approved direction (owner, 2026-12-15). On the same day it was revised three times: once after a review against the code, then again after a review per platform backed by prototypes (see "Validated by prototypes"). Built in batches; iOS leads each batch.

**Visual reference: [`specs/mockups/2026-12-15-native-widgets-ideas.html`](mockups/2026-12-15-native-widgets-ideas.html).** The widgets are built to look like that page: the same layout per size, the same hierarchy of text (the large number, the caption, the muted line), the same quiet states, the same placement of buttons and badges. Each widget below names its card in the mockup (`#w-frame`, …). Open the page, switch iOS/Android and light/dark/tinted at the top, and compare a screenshot of the built widget with it before calling a widget done. Where the mockup approximates a platform (fonts, corner radii, the system's container background, Glance's components, iOS's accented rendering), the platform wins: the mockup fixes what is shown and where, not pixel values. Its photos, names and counts are placeholders. Where this document and the mockup differ, this document wins; the known differences are listed under "Differences from the mockup".

## Why

The apps already have two widgets, carried over from Flutter: a random photo (all, favorites or one album) and today's memories. The owner wants a wide set that reaches what Gallery is about: albums, Spaces, people, birthdays, backup, and later the notifications feed from `feat/notifications`. Widgets are the way Gallery is on a home screen when the app is closed: they bring people back (something new in a Space, a birthday, a memory) and make the phone feel like the place the photos live.

## Goals

- Eleven widget ideas (below), shipped in batches, on iOS and Android, drawn like the mockup.
- One model behind all of them: a widget is a **source** (what it is about) and a **view** (how it shows it). Adding a source, a view, a feed item kind or a whole new widget is an addition to registries, not a change to storage, configuration, privacy rules or tests (see "Adding a widget later").
- Lock screen, Control Center and StandBy on iOS; a Quick Settings tile on Android; app shortcuts on both.
- Every placed widget keeps working through an app update: today's Random and Memories widgets keep their kinds and settings.
- The two apps show the same thing for the same account, source, size and time, pinned by shared fixtures.

## Non-goals

- Server changes. Everything the widgets show comes from data the apps already have or from server endpoints the apps already call. If a batch needs a server change after all, it comes back through a design change.
- The Flutter app (`mobile/`). It keeps its two widgets.
- Places beyond a sketch (Batch 4).
- Live Activities and the Dynamic Island.
- Android lock screen widgets: Glance widgets stay `widgetCategory="home_screen"`.
- Writing to the server from a widget (marking notifications read, accepting an invite).

## Anti-goals (a failure even if it works)

- **A widget shows something the person would not show to whoever picks up their phone:** a locked or hidden photo, a trashed one, a photo of a Space they have left, a hidden person. A home screen is public; the rules in "What may be shown" are the line.
- **The widget extension (iOS) holds a token or calls the server.** The current widgets hold none on purpose: the extension reads only what the app wrote.
- **A placed widget breaks on update or downgrade**: goes blank, loses its album, or falls back to "all photos" because its settings no longer decode.
- **The two apps disagree** about what a widget shows for the same account and day.
- **Widgets drain the battery or the reload budget.** Widget code makes no server calls apart from Android's existing per-photo check. Server work rides on runs the app already makes, and reloads are targeted and rare.

## Approaches considered

1. **The app writes, the widget draws; each platform keeps its container (chosen, owner 2026-12-15).** The app computes everything a widget may show and writes it where the widget can read it: on iOS the shelf in the app group, on Android a store of the same content in the app's own process and files. The widget code draws from that. Everything that must agree between the apps is pinned by shared fixtures both replay, as they already do for sync and search. No server work; the notification feed is one more thing the app writes.
2. **Widgets ask the server themselves.** Fresher, but the iOS extension would need a copy of the token, widgets stop working offline, and every home-screen refresh is a server call. Rejected.
3. **A widget endpoint on the server** that computes pulse counts, birthdays and the feed in one call. New fork API surface that must stay compatible across versions (rule 6), for data the apps can already get. Rejected.

## How it works today

**iOS** (deployment target 26.5; the `BackgroundUpload` extension targets 27.0).

- **The extension.** `Extensions/Widgets/Widgets.swift` has `RandomWidget` (kind `random`) and `MemoriesWidget` (kind `memories`), with `AppIntentConfiguration`, all four system families, `containerBackground` and `contentMarginsDisabled`. `placeholder` is empty. `snapshot` draws the first timeline entry from the shelf, so a signed-out gallery shows "Log in to see your photos".
- **Configuration.**
  - `RandomIntent` has parameters `album` (entity `WidgetAlbum`, resolved through `WidgetAlbumQuery.entities(for:)`), `showAlbumName` and `fullColor`. `MemoriesIntent` has `fullColor`.
  - The system records these by type name and parameter name in the extension's App Intents metadata (`Metadata.appintents`), including the module-mangled entity name, so the types must stay in the `Widgets` target under their names.
  - `WidgetAlbum.choice` maps any id that is not a `RemoteId` to `.all` (`Widgets.swift:81`).
- **The shared code** in `Sources/HomeWidgets`:
  - `Shelf`: format 1, with sets keyed `all` / `favorites` / `memories` / `album:<id>`, 12 each (`ShelfBounds.perSet`), plus the albums a widget may be set to (`ShelfBounds.listed` = 500).
  - `ShelfFolder`: `shelf()` returns nil for any format other than the current one, which the planner draws as "signed out" (`ShelfFolder.swift:29`). The shelf file is capped at 4 MB (`largestFile`). `prune` deletes files the shelf does not name; `clear` deletes everything except the language. Wishes (albums a widget wants prepared, written by the extension, `Widgets.swift:45`) are keyed by album `RemoteId`.
  - `ShelfKeeper` is the app's writer, `ShelfRules` decides what may be shown, and `WidgetPlanner` makes the timeline: a photo every 20 minutes, 12 at most, shuffled with a seed taken from the clock (`Shelves.seed()`), plus messages for signed out, no photos, album empty, missing, waiting and unreachable.
- **The app.** `App/HomeScreenWidgets.swift` writes the shelf after sync bursts, on memory-lane changes, on language changes, on return to the foreground, after sign-in and in the background refresh. That refresh is the single `background.alsoRun` slot (`CoreBackup/BackgroundBackup.swift:163`). There, the memory lane is read as it is (`memories.lane.value`) and not fetched again. A sweep, driven by database query observation (`CoreDB/WidgetQueries.swift:47-60`), removes a photo from the shelf as soon as any photo or album change makes it ineligible. Each write calls `WidgetCenter.reloadAllTimelines()`.
- **Pictures.** They are decoded at the widget's display size × 3, within the extension's roughly 30 MB.
- **Links.**
  - `follow()` (`App/GalleryApp.swift:229`) opens a route as a page only where `Registry.hasPage` allows it.
  - Backup and Cleanup are sheets (`showBackup()`, `showCleanup()`). Search is a tab, not a route.
  - `.asset(id, album:)` opens the album's page and then the photo. `openPhoto` opens only a photo the main timeline grid holds (`App/Features.swift:765`), so a linked photo from a Space, an archived album or a partner opens nothing today. Today's album widget already has this bug.
- **Backup state.** `BackupStatus` has `totals`, `sentence`, `reason` and `running`. It has no "last success" time; `checkedAt` is the end of the last complete sync.
- **Uploads.** The `BackgroundUpload` extension uploads photos the app has never seen and links only CoreModel, CoreHTTP and ShareHandOver.
- **App Intents and scenes.** The app target has none today, and its only scene configuration is the external display (`project.yml`).

**Android** (minSdk 30, targetSdk 36, Glance 1.2).

- **The widgets.** `feature/widget` has `RandomWidget` and `MemoriesWidget` (`PhotoWidget.kt`), with `SizeMode.Single` and a `WidgetBox` sized to cover both orientations, so one decoded bitmap serves every size. The Memories receiver has no configure activity. `previewLayout` and `previewImage` exist for both widgets.
- **The store.** `WidgetStore` is per widget: a JSON document of `StoredWidget` entries holding the settings (`WidgetSettings(choice: PhotoChoice, showName)`, keyed by account), the **one** photo shown, and a `NoPhoto` reason (`Loading`, `Unreachable`, `Empty`, `Problem`). There are no sets. Signed out is drawn as `WidgetView.SignIn`. A decode error in `read()` returns an empty map, and the next write saves it, losing every widget's settings (`WidgetStore.kt:163`). A prototype confirmed this: a newer build's choice wiped an older build's album widget.
- **The worker.** `WidgetWork` schedules a periodic 20-minute worker per widget (`WidgetWork.kt:26`). `WidgetRefresher` picks one photo per run from the database. It calls the server for today's memories (`server.memories`), and checks each photo with `GET /assets/{id}` (`server.mayShow`) before showing it, so a photo trashed or locked on another device does not show from a stale database.
- **Process model.** Widgets run in the app's process; there is no separate extension. `Widgets.start()` collects sync completion in every process, job runs included (`Widgets.kt:112`).
- **Background runs.** The background equivalent of iOS's refresh is the `RunKind.Periodic` JobScheduler job: every 6 hours, battery not low, persisted, planned even with backup off (`Schedule.kt:113`). Alongside it come `RunKind.Charging` (hourly) and the new-photos content trigger when backup is on. `BackgroundBackup.work` syncs when the last sync is more than 15 minutes old.
- **Glance redraws.** In Glance 1.2, `update()`/`updateAll()` run through a one-time WorkManager request, so each redraw is a deferrable job.
- **Links.** `Route.Asset(id, album, space)` already has a `space` field. `Route.Person(id, space)` covers Space people. `Route.Search(scope, state)` exists (`searchRoute(SearchScope.Photos())`). `Route.Backup` and `Route.Cleanup` exist. Spaces is a `Tab`, not a route, and the `DeepLink` result has no "select tab" outcome.
- **Time changes.** `BackupReceiver` already listens for `TIME_SET`, `TIMEZONE_CHANGED`, boot and app update.

**Differences between the apps today**, which Batch 0 removes:

- Android falls back to all photos when a chosen album yields nothing (`WidgetRefresher.chosen()`); iOS shows "album empty", "missing" or "waiting".
- Android has no "missing" or "waiting" state.
- Android shuffles today's memories; iOS keeps their order.
- iOS makes no server check before showing a photo; Android checks each one.

**Deep link hosts** in both parsers today: `asset`, `album`, `space`, `people`, `memory`, `activity`.

## The model: source × view

**Sources.** Each has a logical identity, a string used in fixtures, the shelf/store and the iOS entity ids. Stored settings encode it per platform (see Compatibility).

| Source | Identity | What it holds | Batch |
|---|---|---|---|
| All photos | `all` | the viewer's own timeline photos | today |
| Favorites | `favorites` | the viewer's own favorites | today |
| Memories | `memories` | today's memories, in order | today |
| Album | `album:<id>` | an album the viewer can open | today |
| Space | `space:<id>` | a Space the viewer is a member of | 1 |
| All Spaces | `spaces` | every Space the viewer is in | 1 |
| Person | `person:<id>` | a person of the viewer's | 1 |
| Space person | `space-person:<spaceId>:<id>` | a Space person the viewer can see | 1 |
| Birthdays | `birthdays`, `birthdays:favorites`, `birthdays:space:<id>` | birthdays the viewer can see | 2 |
| This phone | `backup` | backup state of this device | 1 |
| Cleanup | `cleanup` | the Cleanup overview's counts | 2 |
| Feed | `feed` | unread notifications plus phone items | 3 |
| Place | `place:<name>` | reserved | 4 |

**Views**: Frame (one photo), Mosaic (a grid), Pulse (what is new: a count, who, the newest), List (rows: Spaces, birthdays, feed items), Status (a ring or a number with an action). A widget kind is one view with the sources the mockup's matrix (`#model`) allows. An identity with a prefix the code does not know is "not found", never another source.

## What the app writes

The content is the same on both platforms, so the fixtures describe it once.

- **iOS:** the shelf in the app group, written by the app.
- **Android:** `WidgetShelf`, an in-process store in the widget module that the writer updates and the widgets read, saved to a file so a cold process start can draw at once. Android has no cross-process folder, so it does not copy iOS's pruning or wishes machinery. Next to it, `WidgetStore` keeps only each widget's settings and state.

**Shelf format 2.** Format 2 is the last breaking change.

- After it, only optional fields and new set keys are added, and enums decode unknown cases to "unknown" (the widget skips them).
- The reader decodes `format` on its own first, then the shelf as format 1 or 2. A format above 2 reads as "waiting", never as "signed out".

Contents:

- **`sets`:** photos per photo source (`all`, `favorites`, `memories`, `album:`, `space:`, `person:`, `space-person:`), 12 per set as today, each with a link and an optional caption. New optional fields per photo:
  - `takenAt` (local date);
  - `place` (city, or city and country);
  - `ownerName` (when not the viewer's);
  - `memory` (`{ id, title, yearsAgo, count }`).
- **`facts`** per collection source (album, Space, person):
  - every collection: `name`, `color` (Space colour), `count`, `cover`;
  - Spaces, from the Spaces list response:
    - `newCount` (`newAssetCount`);
    - `lastContributor` (`{ id, name }`, plus the member's avatar colour from the member list; both parsers change to keep the id, which the server already sends);
    - `lastActivityAt`;
    - `recent`: the photos named by `recentAssetIds`, up to four, the newest by date taken. iOS starts parsing this field.
    - `neverOpened`: true when the viewer has never opened the Space. The server then returns `newAssetCount` = `assetCount` and no `lastContributor` (`shared-space.service.ts:308-316`).
  - people: `birthDate`, and `addedThisWeek` (photos of them uploaded in the last 7 days).
  - The server's `lastContributor` is "since last viewed", so it is null once the viewer has looked, and views fall back to `lastActivityAt`.
  - No app stores who added a photo to a collection or when, so every "who" and "when" is one of these fields or a photo's owner and upload time.
- **`collections`:** what a widget may be set to (albums, Spaces, people), each `{ identity, name, family: album | space | person, section }`. `ShelfBounds.listed` covers the three families together; the 4 MB shelf cap stays.
- **`birthdays`:** the next 30 days, each `{ identity, name, date (month, day), yearTurning?, face, spaceName?, isPet }`.
  - The source is the list the People page shows: `GET /people?withSharedSpaces=true&withHidden=false`, server-deduplicated across own and Space people, from Spaces with timeline on. The list is paged.
  - Pets are included, as on the People page.
  - Against a server without Space people, the list holds the viewer's own people.
- **`backup`:**
  - The app writes `{ total, done, waiting, state: running | idle | paused(reason) | failed(reason) | off, lastUploadAt }`.
  - `lastUploadAt` is the newest `accepted_at` in the upload journal (`CoreBackup/Journal.swift`, a new query; Android's equivalent from its upload record).
  - The iOS `BackgroundUpload` extension writes its own small file (`{ accepted, lastAcceptedAt }`), never the shelf: both write whole files, so they would overwrite each other. `prune`/`clear` keep that file, and the Backup view combines the two.
- **`cleanup`** (Batch 2): `{ bytes, queues: [{ id, name, count, picture }], fetchedAt }`, as the Cleanup overview computes them.
- **`feed`** (Batch 3): a list of `{ v: 1, kind, id, title, subtitle, picture?, link, at }`, already in the viewer's language.
  - The widget draws any item with these fields without knowing its kind; the kind is kept for icons and filtering.
  - A new notification kind is a writer change only.
- **Header:** `format: 2`, `writtenAt` and `account` (the signed-in account's key), so a widget configured under another account shows "not found" rather than another account's photos.

**Widget state.** This is not part of the shelf: on iOS it is a file in the group folder, on Android it lives in `WidgetStore`.

- Each photo frame's `{ seed, start, offset }` is keyed by `kind|identity|family` on both apps, so two widgets with the same source and size share it on both. `start` is the timeline's start time, so "next" knows which entry is showing.
- iOS `prune`/`clear` keep a declared list of such files.
- iOS wishes are re-keyed by identity (`space:` and `person:` included). They tell the app which sources placed widgets use.

**Who writes, and when.** On iOS this is `HomeScreenWidgets` at today's moments. On Android it is the writer in the app process, at sync completion (`Widgets.start()`), in `BackgroundBackup.work`, on backup state changes and at sign-in. Each background run also does, only for what placed widgets need:

- fetch the Spaces list (iOS: `SyncedSpaces.refresh(nil)`), when a Space-sourced widget is placed;
- fetch the People list, when a Birthdays or Person widget is placed;
- fetch the photo list of each placed Space-person source, and of a Space source where the local Space data is incomplete. Bounded by `ShelfBounds.albums` sources.
- fetch the Cleanup overview's counts, when a Cleanup widget is placed (owner, 2026-12-15);
- fetch the memory lane again at the first run after local midnight;
- check the shelf's photos with the server in one batch (iOS; see "What may be shown") and sweep those no longer showable.

On iOS, which sources are placed comes from wishes. Whether a kind is placed comes from `WidgetCenter.getCurrentConfigurations().map(\.kind)`, which avoids compiling the widget intents into the app.

**Reloads are rare and targeted.**

- **iOS:**
  - `reloadTimelines(ofKind:)` for the kinds whose content changed, never `reloadAllTimelines` from a backup tick.
  - Backup reloads only on a state change (started, finished, paused, failed). The widget's "4 min ago" is drawn as relative date text, so progress needs no reload. A widget gets roughly 40 to 70 background-requested reloads a day.
- **Android:**
  - The shelf is written on every change.
  - Glance redraws happen only while a backup run, service or user-initiated job holds the process, plus once at the end of the run, never per tick with the screen off. Each redraw is a WorkManager job.

**Pictures.**

- They are written only for sets a placed widget uses (today's rule, `ShelfBounds.albums` most recently chosen, extended to Spaces and people), at the frame size as today.
- Mosaic, list and face views decode each picture at the size of its cell. On iOS that keeps a 3×3 mosaic inside WidgetKit's limit on total image area; a prototype measured about 9 MB at peak against about 19 MB for full decodes. On Android it keeps the bytes in one RemoteViews low.
- Android reuses one `Bitmap` instance for a photo across every size and layout. RemoteViews deduplicates instances, so a prototype measured 4.7 MB with a shared bitmap against 9.3 MB when each size decoded its own.

## What may be shown

`ShelfRules` (iOS) and its Android twin extend to the new sources. Both apps run one matrix fixture.

- Every source: still images only, never trashed, never `locked` or `hidden`.
- All, Favorites, Memories: the viewer's own photos in their timeline (unchanged).
- Album: what is in it, timeline or archive, whoever added it (unchanged).
- Space: photos in that Space as the Space page shows them, timeline or archive, whether or not the viewer shows that Space in their timeline. Choosing it for a widget is the choice, as with an album.
- Leaving a Space, or being removed from it: its sets, facts and people are swept at once. iOS adds the Space and Space-person statements to `WidgetQueries.changes()`; Android adds the same to its writer's inputs. The widget then says the Space is not found.
- Person: the photos the People page shows for that person. A Space person only while the viewer is in that Space.
- Hidden people never appear.
- **A photo locked, hidden or trashed on another device** (owner, 2026-12-15: check before showing):
  - **Android** keeps today's server check (`server.mayShow`) on the one photo about to be shown, at each photo change, so such a photo leaves within about 20 minutes.
  - **The iOS** extension cannot call the server. Instead, the app checks every photo on the shelf with the server, in one batch, on every run (foreground, background refresh, backup runs, sync), and sweeps those that fail. The bound is the app's next run, which iOS schedules. That is sooner than today, but there is no fixed 20-minute bound; one would need a server push.
- **Locked phone:**
  - The lock screen families never show a photo or a face.
  - Names and counts there, and photos, names and counts on home screen widgets, are marked privacy-sensitive (`.privacySensitive()`). iOS redacts them while the phone is locked when the person's settings say so.
  - In StandBy, which offers every `systemSmall` widget, a photo frame therefore goes blank while the phone is locked under those settings. That is intended.
  - Gallery adds no setting (owner, 2026-12-15).
- **Android generated previews** (`setWidgetPreviews`, API 35+) are stored by the system, so they use bundled sample content, never the shelf's photos.

## The widgets

Each entry: mockup card, kind, sizes, what each size shows, states, settings, tap, interaction. Sizes are iOS families; Android targets 2×2 / 4×2 / 4×4.

- **Android photo widgets** keep `SizeMode.Single` or `Exact` with one decoded bitmap per photo shared by every size.
- **Android text widgets** use `SizeMode.Responsive` with the three layouts.
- Mosaic and list layouts stay within Glance's maximum tree depth.
- iPad's extra-large family is supported where a layout is given (Batch 4 reviews them all).

**Common states** (iOS `WidgetMessage`; Android's `WidgetView`/`NoPhoto` brought to the same set in Batch 0): signed out, no photos, collection empty, collection not found, waiting for its photos, unreachable, and the new "not on this server" (a Space source on a stock Immich server, or the feed without `galleryNotifications`).

**Previews, accessibility and layout.**

- **Previews:** every widget has a real widget-gallery preview. iOS `placeholder` draws bundled sample content; `snapshot` draws from the shelf when signed in, otherwise the sample. Android: `previewLayout` per widget, generated previews with sample content on API 35+, and a description string.
- **Accessibility:** rings, counts and lists have labels that read as a sentence ("96 percent backed up, 12 waiting").
- **Text size and direction:** layouts are checked at the largest Dynamic Type / font scale and in right-to-left.

### 1. Photo frame (`#w-frame`), Batch 1, extends Random

- **Kinds:** stays `random` (iOS) and `RandomWidget` (Android). Display name "Photo frame".
- **Sources:** All, Favorites, an album, a Space, a person, a Space person.
- **Small:** the photo, with a caption bottom-left (place, then month and year).
- **Medium:** the same, plus a source badge top-left for a collection (a Space with its colour dot). A Space photo that is not the viewer's adds "from <ownerName>".
- **Large:** the same, plus previous / shuffle / next bottom-right.
  - **iOS:** each is a `Button(intent:)` whose intent carries the state key. `perform()` runs in the widget extension, writes the new offset or seed to the state file in the app group, and the system reloads the timeline (proven by prototype).
  - **Android:** `actionRunCallback` updates the same state in `WidgetStore`. Each tap may start the app process; the builder measures the cost.
- **iOS configuration:**
  - The `album` parameter stays of type `WidgetAlbum`, with the new sources as prefixed ids. Suggestions are sectioned (All and Favorites, Albums, Spaces, People), and search goes through an `EntityStringQuery`; `entities(matching:)` returns an `IntentItemCollection` like the suggestions.
  - A new `caption` parameter (off / place and date / collection name) defaults from `showAlbumName`; `fullColor` is kept.
  - `RandomIntent`, `WidgetAlbum`, `WidgetAlbumQuery` and the parameter names keep their names and stay in the `Widgets` target.
- **Android configuration:** the same choices in `ConfigureScreen`.
- **Tap:** the photo within its source (`asset?id=&in=<identity>`). This needs a new viewer entry on iOS that opens a photo within a collection's timeline; today a photo outside the main timeline opens nothing. Android extends `Route.Asset`'s `space`/`album` handling.
- **Cadence:** unchanged, a photo every 20 minutes, 12 per timeline.

### 2. On this day (`#w-memories`), Batch 1, redraws Memories

- **Kind:** stays `memories`. No new settings, so Android needs no configure activity for it.
- **Small:** the first memory's photo, "3 years ago" large, then the title and date.
- **Medium:** the photo left with an "On this day" badge; today's memories right (thumbnail, title, year, count), up to three.
- **Large:** a hero photo with the years-ago line and title, and a strip of up to four years below.
- **Order:** memories in the server's order on both apps (Android's shuffle goes).
- **Fallback:** without memories today, random photos of all, without the years line.
- **Midnight:** the lane is fetched again at the first background run after local midnight (iOS today only reads the cached lane).
- **Tap:** the memory (`memory?id=`); in medium and large, each row opens its own memory (`Link`).
- **Relevance:** raised on days with memories (`TimelineEntryRelevance`).

### 3. Space pulse (`#w-pulse`), Batch 1, new

- **Source:** one Space or All Spaces, at every size. With one Space, the large size shows that Space's recent photos in a grid under the counts. With All Spaces, small and medium show the Space with the most new photos.
- **The count** is `newAssetCount` as the Spaces page shows it, the viewer's own additions included, so opening the Space clears it here and there alike. The notification (Batch 3) counts only other people's additions, so the two numbers can differ.
- **A Space never opened** (`neverOpened`) shows "New to you · 612 photos", not "612 new".
- **Small:** Space name with its colour dot, the new count large, "new photos", the last contributor's avatar when known.
- **Medium:** the same, with "new from Ana" (or only "Last added 2 h ago"), and the Space's recent photos (`recent`, up to four, "+N" on the last cell when the count is larger).
- **Large, All Spaces:** "Spaces", how many have new photos, then up to five rows (cover, name, "23 new · Ana · 2 h ago" or "Up to date", a count badge in the Space's colour), new first, then by last activity.
- **No new photos:** "Up to date" and the cover.
- **Tap:** the Space (`space?id=`); each row opens its Space (`Link`).
- **Older Gallery server without `newAssetCount`:** cover and name, no count. **Stock Immich:** Space sources are not offered.

### 4. Backup (`#w-backup`), Batch 1, new

- **Source:** this phone. `disfavoredLocations([.iPhoneWidgetsOnMac])` keeps it off a Mac.
- **Small:** a ring with the percentage, "12 waiting", "Backed up 4 min ago" (`lastUploadAt`, as relative text). Paused or failed: the ring in red with the reason ("Waiting for Wi-Fi", "Paused", "Server unreachable").
- **Medium:** a bigger ring, "12 photos waiting", "2,341 of 2,353 backed up · 4 min ago", and a "Back up now" button.
- **Backup off:** "Backup is off" and "Turn on".
- **Tap:** the backup sheet (`backup`, through `follow()` to `showBackup()` on iOS; `Route.Backup` on Android).
- **"Back up now"** opens the app on backup and starts a run (v1). iOS uses an `OpenIntent` whose `target` is an app enum value (`backup`); Android uses an activity action. Starting without opening the app is later work.
- **Also:** the lock screen circular and inline families, a Control Center control and the Android Quick Settings tile.

### 5. Album or Space mosaic (`#w-mosaic`), Batch 2

- **Source:** an album or a Space.
- **Small:** a 2×2 grid, with name and count bottom-left.
- **Medium:** one large photo left and a 2×2 grid right, with a name-and-count badge.
- **Large:** a header (colour dot or album icon, name, "612 photos", and for a Space "· Ana, Sunday" or "· Sunday"), then a 3×3 grid.
- **Order:** for a Space, `recent` (newest taken) first, then by upload time; for an album, by upload time.
- **Tap:** the collection. Grid cells open their photo (iOS `Link` in medium and large; Android per-cell `actionStartActivity`, proven by prototype).

### 6. Person (`#w-person`), Batch 2

- **Source:** a person or a Space person.
- **Small:** the face on a blurred photo of them, the name, the photo count. Within 7 days of a birthday, the birthday variant instead: gift icon, face, "Mia turns 4", "on Saturday".
- **Medium:** face, name, "Turns 4 on Saturday" when close, "12 new this week" (`addedThisWeek`, hidden when 0), two recent photos.
- **Data:** a Space person's photos come from the background run's photo-list fetch. On Android they are always a server list; on iOS the local `shared_space_person` cache is used where it is complete.
- **Tap:** the person (`people?id=`, or `people?id=&space=` for a Space person, mapping to iOS `Route.spacePerson` and Android `Route.Person(id, space)`).

### 7. Birthdays (`#w-birthdays`), Batch 2, owner's addition

- **Source:** `birthdays`, `birthdays:favorites` or `birthdays:space:<id>`. Pets included.
- **Small:** with a birthday today, "Today", the face, "Mia turns 4", and "and Tom tomorrow" when there is one. With only tomorrow's, the same headed "Tomorrow". Quiet day: muted "Birthdays", "None today or tomorrow", "Next: Ana, 22 Dec", or "No birthdays in the next 30 days".
- **Medium:** the date top-right; today's and tomorrow's as rows (face, "Mia turns 4", the Space name if any, a "Today"/"Tomorrow" badge). Quiet day: as small, with the next two.
- **Large:** "Next 30 days", up to six rows.
- **Wording:** without a birth year, "Mia's birthday". A 29 February birthday falls on 28 February in other years.
- **Midnight:**
  - **iOS:** timeline entries at each local midnight.
  - **Android:** an inexact, non-wakeup alarm (`AlarmManager.set(RTC, nextLocalMidnight)`, the pattern `AndroidJobs.alarm` uses) to a manifest receiver. It is set again on `TIME_SET`, `TIMEZONE_CHANGED`, `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED` and app start. It is delivered when the phone next wakes, which is when a widget can be seen; no exact-alarm permission is needed. Not `ACTION_DATE_CHANGED`, which a manifest receiver does not get at targetSdk 36, and not WorkManager, whose delays under Doze have no bound.
- **Relevance:** raised on a day with a birthday today.
- **Tap:** the person (`Link` per row); the background opens People.

### 8. Quick actions (`#w-quick`), Batch 2

- **Small:** four tiles: Search, Spaces, Back up, Memories.
- **Medium:** a search field ("Search your photos", opening search with the keyboard up) above four tiles.
- **Links:**
  - `search`: on iOS, `follow()` selects the search tab and focuses the field; on Android, `Route.Search`.
  - `spaces`: selects the Spaces tab on both (Android's `DeepLink` gains a tab outcome).
  - `backup`, and `memory` without an id.

### 9. Cleanup (`#w-cleanup`), Batch 2

- **Small:** the bytes that could be freed, "you could free", a "Review" button.
- **Medium:** the total, and up to three queues, each with a thumbnail, name and count.
- **Data:** the queues and counts are the Cleanup overview's (`FeatureCleanup/OverviewModel.swift` on iOS, `Hub.kt` on Android). They are fetched in the background run when a Cleanup widget is placed (owner, 2026-12-15), using the calls the overview makes. Numbers older than a day show their age ("as of Sunday").
- **Tap:** Cleanup (`cleanup`, via `showCleanup()` on iOS and `Route.Cleanup` on Android), on the tapped queue where the screen supports it.

### 10. Inbox (`#w-inbox`), Batch 3, after `feat/notifications` merges

- **Source:** the feed.
- **Small:** bell, "Gallery", the unread count, the newest item.
- **Medium:** the three newest. **Large:** six.
- **Each item:** a picture (a face or a Space cover) or an icon, a title, a secondary line and its age.
- **Data:** the app writes feed items from the notification delivery run (`GET /notifications?unread=true&type=Custom`). Their text uses the notifications' strings. Phone-only items (backup paused or failed) come from `backup`. An item missing a required field is skipped.
- **Without `galleryNotifications`:** phone items only, or with none, "Notifications aren't available on this server".
- **Read state:** an item read on any device disappears at the next write. The widget marks nothing read.

### 11. Places (`#w-places`), Batch 4, later

A map with this year's places or the last trip. Not designed here: drawing a map offline from what the app has is the open part. The `place:` identity is reserved, and the mockup's "place" photo-frame source is deferred with it.

## System surfaces

**iOS lock screen.** These are the accessory families of the same kinds, so the source is configured once. They are monochrome, show no photos, and their names and counts are privacy-sensitive.

| Widget | Circular | Rectangular | Inline |
|---|---|---|---|
| Backup | ring + % | (none) | "12 waiting to back up" / "All backed up" |
| Space pulse | count + Space name | "Family · 23 new · 2 h ago" | "23 new in Family" |
| On this day | (none) | "On this day · Snow day, 2023 · and 2 more" | (none) |
| Birthdays | (none) | "Mia turns 4 today · Tom tomorrow" | "Mia turns 4 today" |
| Inbox (Batch 3) | unread count | the newest item | "4 new in Gallery" |

**iOS Control Center controls:**

- **Back up now** (Batch 1): a `StaticControlConfiguration`.
- **Open a Space** (Batch 2): an `AppIntentControlConfiguration` with a Space entity.
- **Search photos** and **On this day** (Batch 2).
- Each runs an `OpenIntent` with a `target` (an app enum or entity).
- The control intents are compiled into both the app target, which gains App Intents, and the extension.
- The system lets the same controls sit on the lock screen and the Action button.

**iOS app shortcuts** (Batch 2, matching Android's):

- **Home-screen quick actions:** dynamic `UIApplicationShortcutItem`s for Search, the Space with the most new photos, Back up now and On this day. They need a scene delegate for the main window (`windowScene(_:performActionFor:)`, and `connectionOptions.shortcutItem` on a cold launch), added beside the external-display scene configuration.
- **Spotlight and Siri:** the same four as an `AppShortcutsProvider` in the app target (at most 10 shortcuts; each phrase includes the app name).

**iOS StandBy:** every `systemSmall` widget is offered there. Photo frame and Backup are meant for it. Widgets that make no sense on a nightstand (Quick actions, Cleanup) use `disfavoredLocations([.standBy])`. Night mode tints widgets red.

**Android Quick Settings tile** (`TileService`, Batch 1):

- "Back up", with the waiting count as subtitle, active while running.
- A click opens the app through `startActivityAndCollapse(PendingIntent)` (targetSdk 34+).
- Backup state changes call `TileService.requestListeningState`, since a tile only refreshes while it is listening.
- Starting a backup from the tile without opening the app is later work.

**Android app shortcuts** (`ShortcutManager`, dynamic, Batch 2): the same four as iOS.

**Android colour:** widgets use the dynamic Material 3 scheme (`GlanceTheme`, with today's `widgetColors` fallback below Android 12). Space colours appear only as dots and badges.

## Deep links

Batch 0 adds to both apps:

- **iOS, parser and `follow()`:** `backup` calls `showBackup()` and `cleanup` calls `showCleanup()` (they are sheets, not pages); `search` selects the search tab with the field focused; `spaces` selects the Spaces tab.
- **iOS, viewer:** `asset?id=&in=<identity>` opens the photo within that collection's timeline, through a new viewer entry. This also fixes today's album widget, whose links open nothing for photos outside the main timeline. The existing `album:` field of `Route.asset` keeps its meaning (the album's page under the photo).
- **Android:** `backup` maps to `Route.Backup`, `cleanup` to `Route.Cleanup`, `search` to `Route.Search`, and `spaces` to a new tab outcome of `DeepLink`. `asset?in=space:<id>` fills `Route.Asset.space`; other `in=` values get the same treatment.
- **Both:** `people?id=&space=` maps to the Space-person route.

Links that are not signed in go through sign-in first, as today. The Flutter parser returns nothing for hosts it does not know, so sharing the scheme is safe.

## Adding a widget later

What Batch 0 must make true. Batch 1 checks it by adding its widgets without changing Batch 0's code paths.

- **New source:** one identity prefix, one writer function filling its set and facts (and, if it needs the server, one fetch in the background run guarded by "a widget uses it"), one rule-matrix row, and one `collections` family if it can be chosen. Readers treat unknown prefixes as "not found".
- **New view or kind:** a widget kind registered in the extension bundle (iOS) or a receiver (Android) that reads existing shelf sections. No format bump.
- **New feed kind:** a writer change only; the widget draws generic items.
- **New shelf section:** an optional field, ignored by older readers. The format stays 2.
- **Configuration on iOS:** a new kind's intent uses its own entity types (`SpaceEntity` with the All Spaces value, `PersonEntity`, `BirthdaySourceEntity`), each with an `EntityStringQuery` and sectioned suggestions, and later kinds reuse them. Today's `RandomIntent` keeps `WidgetAlbum` (prefixed ids), because a parameter has exactly one entity type and its stored values resolve through that type's query.
- **Tests:** a new widget adds fixture cases; the runner does not change.

## Versions and compatibility (rule 6)

- **New app, older Gallery server:** a field the server lacks (`newAssetCount`, `recentAssetIds`, Space people, `galleryNotifications`) reads as absent, and the widget shows less, never an error.
- **New app, stock Immich server:** Space sources are not offered; Birthdays and Person use the viewer's own people; the Inbox shows phone items only.
- **Placed widgets after an update on iOS:**
  - `RandomIntent`, `MemoriesIntent`, `WidgetAlbum` and their parameter names stay as they are, in the `Widgets` target.
  - Moving them to another module would change the mangled names the system recorded; that is untested, so it is not done.
  - An unknown `WidgetAlbum` id shows "not found" (today it falls back to all photos; Batch 0 fixes this).
- **Placed widgets after an update or downgrade on Android:**
  - `WidgetStore` decodes each widget's entry on its own, with a custom serializer over `JsonElement` and an `Unknown(raw)` choice. A prototype showed this round-trips an unknown choice exactly, and fails a corrupt entry alone.
  - Because `ignoreUnknownKeys` drops sibling fields an older build does not know, the store keeps each widget's raw entry and writes it back unchanged unless that widget was edited.
  - It never writes an empty map after a decode error.
- **Release order:** the tolerant reader protects only downgrades to builds that have it. Batch 0 ships in a release before any build writes a new choice (Batch 1's sources).
- **Account switch:** the shelf carries `account`. A widget configured under another account shows "not found" until reconfigured; Android settings are already keyed by account.
- **Older app, newer data:** not reachable, because the extension ships inside the app that writes its shelf.
- **Server rules:** no server change, so rules 1 to 3 and 7 are untouched.

## Strings

All new strings go in `i18n/gallery/en.json` and the nine maintained locales, in the same commit, per CLAUDE.md.

- Both apps use the same key for the same text.
- iOS-only copy (widget gallery descriptions, Control Center labels, shortcut phrases) takes the `_ios` suffix, as today's keys do.
- Plurals and ages use each locale's plural forms.
- Today's `widget_*` keys are reused where the meaning is unchanged.

## Tests

- **Shared fixtures** in `gallery-android/fixtures/widgets/`, hand-written like the `search_*` fixtures and replayed by both apps. Each takes an input (database rows, the Spaces, People and Cleanup responses, server checks, visibility, now) and checks two outputs: the shelf content, and the plan per kind and size (photos, captions, counts, rows, message, link, next change). At least:
  - the privacy matrix: every source × visibility × own / other / left Space / hidden person / failed server check;
  - birthdays: today, tomorrow, quiet, no year, 29 February, a person both personal and in a Space, a pet;
  - pulse ordering, a null `lastContributor` and a never-opened Space;
  - memories order and fallback;
  - empty, missing and waiting collections, so neither app falls back to all photos;
  - format 1 → 2, and a format above 2;
  - an unknown identity prefix;
  - Android per-widget decode with a corrupt entry, an unknown choice and an unknown sibling field.

  iOS lists any fixture it does not run yet in `FixtureCoverageTests.swift`.
- **Pictures:** Android picture tests per widget, size and state, beside `WidgetPicturesTest`, in light, dark, RTL and font 200%. iOS: each widget at each size, in light, dark, accented, RTL and the largest Dynamic Type, screenshotted on the simulator or the owner's phone (`tools/drive.sh`) and compared with the mockup.
- **Interaction:** previous/next/shuffle survive a reload. "Back up now" opens backup and starts a run. A control works from Control Center and the lock screen. The Quick Settings tile updates while backup runs.
- **Upgrade and downgrade:** on a phone with today's Random (set to an album) and Memories widgets placed, install the new build; both still show their content. On Android, also install Batch 1 over Batch 0 and back: settings survive.
- **Budget:**
  - iOS: a background backup of a few hundred photos reloads the Backup kind only at its state changes (count reloads in a debug log).
  - Android: no Glance redraw is scheduled per tick with the screen off.
- **Locked:** check on a real phone how `privacySensitive` redacts on the lock screen and in StandBy.
- **Parity ledgers:** the new widgets have no Flutter counterpart; today's entries stay valid.

## Batches

Each batch is one PR carrying both apps, per CLAUDE.md. Within a batch, iOS is built first and tried on the owner's phone; Android is written once the iOS result is liked, and joins the PR before it merges.

0. **Foundation.** No new widget; today's two keep working and look as before. Batch 0 ships in a release before Batch 1, so the tolerant Android reader is in place first. It contains:
   - the source identities;
   - shelf format 2 with a format-first reader, on iOS and as Android's `WidgetShelf`;
   - widget state, with pruning and wishes re-keyed on iOS;
   - Android's per-widget tolerant decoding;
   - Android's worker reading the shelf, keeping its one-photo server check;
   - iOS's batch server check of shelf photos;
   - the extended privacy rules and the sweep on leaving a Space;
   - the deep-link additions, including the iOS viewer entry for photos within a collection;
   - the iOS entity types (without the new families in the pickers yet);
   - the fixture runner on both apps, with today's widgets' cases.

   It also removes the four differences listed earlier.
1. **Photo frame** (Space and person sources in the picker, captions, large controls), **On this day** redrawn with the midnight lane fetch, **Space pulse** with its lock screen families and the Spaces fetch, and **Backup** with:
   - the lock screen families;
   - a Control Center control (plus App Intents in the app target);
   - StandBy;
   - the `BackgroundUpload` file;
   - the Android Quick Settings tile.
2. **Mosaic**, **Person** (with the Space-person photo fetch), **Birthdays** with the lock screen and the People fetch, **Quick actions** with the remaining controls and app shortcuts on both apps (including the iOS scene delegate), and **Cleanup** with its background fetch.
3. **Inbox**, after `feat/notifications` is on main.
4. **Places**, if still wanted; iPad extra-large layouts reviewed for every widget.

## Validated by prototypes (2026-12-15)

Throwaway prototypes, not committed, were built to check the riskiest mechanisms.

- **iOS:** the built extension was installed on a simulator and the widget placed on the home screen.
  - **Proven:** a `Button(intent:)` runs `perform()` in the widget extension's process, writes state to the app group, and the timeline reloads after each tap. The log showed the `perform` and `timeline` calls in the extension's process, and the state file held `{"pulse|none|systemLarge":2}`.
  - **Compiled for iOS 26.5:** a second entity with `EntityStringQuery` and sectioned suggestions; system and accessory families with `privacySensitive`, `disfavoredLocations` and `TimelineEntryRelevance`; and `StaticControlConfiguration` and `AppIntentControlConfiguration` controls with `OpenIntent`. The `BackgroundUpload` extension (iOS 27) links WidgetKit and writes to the app group.
  - **Memory:** decoding nine cell-sized cells peaked at about 9 MB.
- **Android:** Robolectric unit tests (`./gradlew :feature:widget:testDebugUnitTest`).
  - Today's store loses every setting on one undecodable choice. A `JsonElement`-based serializer with `Unknown(raw)` round-trips unknown choices exactly and isolates a corrupt entry, but drops unknown sibling fields unless the raw entry is kept.
  - RemoteViews bitmap bytes: 4.7 MB with one shared 1080² bitmap across sizes, against 9.3 MB when each size decoded its own; a 3×3 mosaic of 300² cells took 3.2 MB.
  - Per-cell click actions in a 3×3 Glance grid gave nine clickable views.
- **Not yet verified:**
  - redaction on a real locked phone and in StandBy;
  - controls run from Control Center, the lock screen and the Action button;
  - `getCurrentConfigurations` in a background task;
  - whether the upload extension may call `WidgetCenter` at runtime;
  - accented rendering on a real tinted home screen;
  - `actionRunCallback` across a cold process start;
  - `TileService` behaviour;
  - delivery of the Android midnight alarm.

  Each of these is a test in its batch.

## Differences from the mockup

- Space pulse and Mosaic show one contributor ("new from Ana"), or none, where the mockup shows three avatars or "Ana and Tom": the apps have only `lastContributor`.
- A Space never opened shows "New to you · 612 photos".
- The mockup's photo frame lists a place source; it is deferred to Batch 4 with Places.
- Space pulse at small and medium can be set to All Spaces, and its large size to one Space; the mockup shows only one Space small and medium, and all of them large.
- Cleanup's queue names come from the app's Cleanup overview, and stale numbers show their age.
- Android has no lock screen counterpart of the mockup's iOS lock screen.

## Left to the builder

- The exact field names and file layout within "What the app writes".
- Pixel values, fonts and radii (platform defaults; the mockup is for layout and hierarchy).
- Which Space sources are "incomplete locally" on iOS, so need the photo-list fetch.
- The cost of starting the Android process on a photo-frame tap, and whether it needs a cheaper path.
- Relevance scores.
- Bundled sample content for previews.

## Decisions and their reasons

**The owner's (2026-12-15):**

- **Approach 1, the app writes, the widget draws:** keeps the token out of the extension, works offline, no new server surface.
- **Birthdays as a widget of its own**, today and tomorrow, with a quiet state naming the next.
- **iOS leads each batch, Android follows in the same PR:** the owner wants to judge the approach on iOS first, and CLAUDE.md wants both apps in one PR. The order is the owner's; the PR rule is the project's.
- **Locked-phone privacy is left to iOS:** photos, names and counts are marked privacy-sensitive, with no Gallery setting.
- **Cleanup counts are fetched in the background run** when a Cleanup widget is placed.
- **A photo is checked before it is shown.** Android keeps its per-photo server check. iOS, whose extension cannot call the server, has the app check all shelf photos on every run, so its bound is the app's next run rather than 20 minutes.

**The builder's:**

- **Android gets a shared `WidgetShelf`, and its worker reads it instead of picking from the database.** Without sets, Android cannot step through photos, keep memories in order or run the same fixtures. Made after the first review.
- **Format 2 is the last breaking format, read format-first.** Everything after is optional fields and tolerant enums.
- **Today's widget kinds, intents and `WidgetAlbum` are kept and extended in place,** not replaced or moved. Replacing them empties placed widgets, and moving them changes the names the system recorded.
- **Photo-frame state is keyed by kind, source and size on both apps:** WidgetKit gives intents no instance id, and keeping Android the same keeps the apps alike.
- **Space pulse uses `newAssetCount` as the Spaces page does,** own additions included; a never-opened Space is labelled as such.
- **Widgets show only the "who and when" the apps already have.**
- **The background run fetches only what placed widgets need** (Spaces, People, Space-person photos, Cleanup, the midnight lane): one call each per system-granted run, no extra wake-ups.
- **Birthdays come from the People page's server list,** pets included.
- **A Space chosen for a widget shows even if hidden from the timeline;** leaving it sweeps at once.
- **"New this week" for a person counts uploads in the last 7 days.**
- **"Back up now" and the tile open the app in v1.**
- **Reloads only on state changes (iOS) and redraws only while the process is held (Android):** the reload budget and WorkManager quotas.
- **Android's midnight redraw uses an inexact RTC alarm,** not `DATE_CHANGED` or WorkManager.
- **Android photo widgets keep `Single`/`Exact` with shared bitmaps; text widgets use `Responsive`.**
- **The `BackgroundUpload` extension writes its own file, never the shelf.**

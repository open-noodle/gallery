# Native widgets: home screen, lock screen and system widgets for the iOS and Android apps

Status: design, approved direction (owner, 2026-12-15); revised after a review against the code the same day. Built in batches; iOS leads each batch.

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

- Server changes. Everything the widgets show is already in the apps' databases or already fetched by them. If a batch needs a server change after all, it comes back through a design change.
- The Flutter app (`mobile/`). It keeps its two widgets.
- Places beyond a sketch (Batch 4).
- Live Activities and the Dynamic Island (backup progress there is a separate idea).
- Writing to the server from a widget (marking notifications read, accepting an invite).

## Anti-goals (a failure even if it works)

- **A widget shows something the person would not show to whoever picks up their phone:** a locked or hidden photo, a trashed one, a photo of a Space they have left, a hidden person. A home screen is public; the rules in "What may be shown" are the line.
- **The widget extension (iOS) holds a token or calls the server.** The current widgets hold none on purpose: the extension reads only what the app wrote.
- **A placed widget breaks on update**: goes blank, loses its album, or falls back to "all photos" because its settings no longer decode.
- **The two apps disagree** about what a widget shows for the same account and day.
- **Widgets drain the battery or the reload budget.** Widget code does not call the server; the app writes on runs it already makes; reloads are targeted (one kind, not all) and throttled.

## Approaches considered

1. **The app writes, the widget draws; each platform keeps its container (chosen, owner 2026-12-15).** The app computes everything a widget may show and writes it where the widget can read it: on iOS the shelf in the app group, on Android a store of the same content in the app's files. The widget code draws from that and never asks the server. Everything that must agree between the two apps is pinned by shared fixtures both replay, as they already do for sync and search. No server work; the notification feed is one more thing the app writes.
2. **Widgets ask the server themselves.** Fresher and less for the app to write, but the iOS extension would need a copy of the token, widgets stop working offline, and every home-screen refresh is a server call. Rejected.
3. **A widget endpoint on the server** that computes pulse counts, birthdays and the feed in one call. New fork API surface that must stay compatible across versions (rule 6), for data the apps already hold. Rejected.

## How it works today

**iOS** (deployment target 26.5, so interactive widgets, Control Center controls, accented rendering and the accessory families are all available):

- `Extensions/Widgets/Widgets.swift`: `RandomWidget` (kind `random`) and `MemoriesWidget` (kind `memories`), `AppIntentConfiguration`, all four system families, `containerBackground`, `contentMarginsDisabled`. `placeholder` and `snapshot` draw an empty message, so the widget gallery shows no photo.
- Configuration: `RandomIntent` with one `WidgetAlbum` entity (`defaultQuery` = suggested `all`, `favorites` and the shelf's albums). Its `choice` maps any id that is not a `RemoteId` to `.all` (`Widgets.swift:81`). `MemoriesIntent` has only `fullColor`.
- `Sources/HomeWidgets`:
  - `Shelf`: format 1, with sets of photos keyed `all` / `favorites` / `memories` / `album:<id>`, 12 per set (`ShelfBounds.perSet`), plus the albums a widget may be set to.
  - `ShelfFolder`: the app group folder. `shelf()` returns nil for any format other than the current one, which the planner draws as "signed out" (`ShelfFolder.swift:29`). `prune`/`clear` delete every file that is not the shelf, the wishes, the language or a picture the shelf names. Wishes (albums a widget wants prepared) are keyed by album `RemoteId`.
  - `ShelfKeeper`: the app's writer, an actor.
  - `ShelfRules`: what may be shown.
  - `WidgetPlanner`: a photo every 20 minutes, 12 at most, a shuffle seeded from the current time (`Shelves.seed()`), and messages for signed out, no photos, album empty, missing, waiting and unreachable.
- `App/HomeScreenWidgets.swift` writes the shelf in the foreground after sync bursts, in the background refresh and after sign-in. It sweeps the shelf when a photo's visibility changes and calls `WidgetCenter.reloadAllTimelines()`.
- Pictures are decoded at the widget's display size × 3; a widget extension has about 30 MB.
- Uploads can also run in the `BackgroundUpload` extension (iOS 27 target), which does not write the shelf.

**Android** (minSdk 30, Glance):

- `feature/widget`: `RandomWidget` and `MemoriesWidget` (`PhotoWidget.kt`), `SizeMode.Single`.
- `WidgetStore` is per widget: a JSON document of `StoredWidget` entries (settings `WidgetSettings(choice: PhotoChoice, showName)`, keyed by account, the **one** photo shown, and `NoPhoto` reasons `Loading`, `Unreachable`, `Empty`, `Problem`). There are no sets. A decode error in `read()` returns an empty map, and the next write saves it, losing every widget's settings (`WidgetStore.kt:163`).
- `WidgetWork` schedules a **periodic 20-minute worker per widget** (`WidgetWork.kt:26`). `WidgetRefresher` picks one photo per run from the database, calls the server for today's memories (`server.memories`) and checks each photo with the server (`server.mayShow`) before showing it.
- `WidgetConfigureActivity` / `ConfigureScreen`; picture tests (`WidgetPicturesTest`, PNGs under `src/test/pictures/`).

**Differences between the apps today**, which Batch 0 removes:

- Android falls back to all photos when a chosen album yields nothing (`WidgetRefresher.chosen()`); iOS shows "album empty", "missing" or "waiting".
- Android has no signed-out, missing or waiting state.
- Android shuffles today's memories; iOS keeps their order.

**Deep links.** `noodle-gallery://<host>?id=` is parsed by `CoreModel/DeepLink.swift` and its Android counterpart, with hosts `asset`, `album`, `space`, `people`, `memory` and `activity`. The app's `Route` already has `backup`, `cleanup`, `spaces`, `spacePerson(id, space:)`, `people(space:)` and `asset(id, album:)`, where `album:` means the asset's likes and comments; there is no search route. Only the parser lacks the hosts.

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
| Cleanup | `cleanup` | what the Cleanup overview counts | 2 |
| Feed | `feed` | unread notifications plus phone items | 3 |
| Place | `place:<name>` | reserved | 4 |

**Views**: Frame (one photo), Mosaic (a grid), Pulse (what is new: a count, who, the newest), List (rows: Spaces, birthdays, feed items), Status (a ring or a number with an action). A widget kind is one view with the sources the mockup's matrix (`#model`) allows. An identity with a prefix the code does not know is "not found", never another source.

## What the app writes

On iOS this is the shelf in the app group. On Android it is a new shared file in the widget module's folder (`WidgetShelf`, the same content and the same Kotlin/Swift field names), next to the per-widget `WidgetStore`, which keeps only each widget's settings and its own state. The content is the same on both, so the fixtures can describe it once.

**Shelf format 2.** Format 2 is the last breaking change. After it, only optional fields and new set keys are added, every enum decodes unknown cases to "unknown" (skipped by the widget), and the reader accepts formats 1 and 2 explicitly. A format above 2 reads as "waiting", not "signed out".

- `sets`: photos per photo source (`all`, `favorites`, `memories`, `album:`, `space:`, `person:`, `space-person:`), 12 per set as today, each with a link and an optional caption. New optional fields per photo: `takenAt` (local date), `place` (city, or city and country), `ownerName` (when not the viewer's), `memory` (`{ id, title, yearsAgo, count }` for memory photos), and `grid` (a second, cell-sized picture file for mosaic and list views).
- `facts` per collection source (album, Space, person):
  - every collection: `name`, `color` (Space colour), `count`, `cover`;
  - Spaces, only what the Spaces list response carries: `newCount` (`newAssetCount`), `lastContributor` (`{ id, name }`, with the member's avatar colour from the member list), `lastActivityAt`, `recent` (the photos named by `recentAssetIds`, up to four);
  - people: `birthDate` and `addedThisWeek` (photos of them uploaded in the last 7 days).
  - `lastContributor` is "since last viewed" on the server, so it is null once the viewer has looked; views fall back to `lastActivityAt` alone. No app stores who added a photo to a collection or when (`shared_space_asset` and `remote_album_asset` hold neither), so every "who" and "when" is one of these fields or a photo's owner and upload time.
- `collections`: what a widget may be set to (today's `albums` list extended with Spaces and people), each `{ identity, name, family: album | space | person, section }`, bounded as today (`ShelfBounds.listed`).
- `birthdays`: the next 30 days, each `{ identity, name, date (month, day), yearTurning?, face, spaceName? }`. Source: the same list the People page shows (`GET /people?withSharedSpaces=true&withHidden=false`, server-deduplicated across own and Space people, Spaces with timeline on), fetched in the app's background run when a birthdays or person widget is placed. Against a server without Space people, it is the viewer's own people.
- `backup`: `{ total, done, waiting, state: running | idle | paused(reason) | failed(reason) | off, lastSuccessAt }`.
- `cleanup`: Batch 2, `{ bytes, queues: [{ id, name, count, picture }] }` as the Cleanup overview has them.
- `feed`: Batch 3, a list of `{ v: 1, kind, id, title, subtitle, picture?, link, at }`, already in the viewer's language. The widget draws any item with these fields and needs no knowledge of the kind; the kind is kept for icons and filtering. A new notification kind is a writer change only.
- `format: 2`, `writtenAt`, `account` (the signed-in account's key, so a widget configured under another account shows "not found" rather than another account's photos).

**Widget state** (iOS: a file in the group folder; Android: in `WidgetStore`), not part of the shelf: the seed and offset of each photo frame, keyed by `kind + identity + family`. `ShelfFolder.prune`/`clear` keep a declared list of such files, and wishes are re-keyed by identity (`space:`, `person:` included), not by album id.

**Who writes, and when.**

- **iOS:** `HomeScreenWidgets` as today (sync bursts, background refresh, sign-in, visibility sweep), plus:
  - when the Spaces list arrives; the background refresh fetches it once per run when a Space-sourced widget is placed (`WidgetCenter.getCurrentConfigurations`);
  - when the People list arrives (birthdays);
  - on backup state changes, from both the app and the `BackgroundUpload` extension (it has the app group; it writes only `backup`);
  - at the first run after local midnight.
- **Android:** the app process, on the same events: the sync stream's completion, the app's background job run (`AndroidJobs`), backup state changes and sign-in. Today's per-widget periodic worker stays only to advance photo frames through their set every 20 minutes, reading the shelf; it no longer calls the server (`server.memories` moves to the writer; `server.mayShow` is replaced by the writer's rules and the sweep, after the builder confirms what it guards).
- **Reloads are targeted:** iOS `reloadTimelines(ofKind:)` for the kinds whose content changed, never `reloadAllTimelines` on a backup tick; Android `updateAll` on the affected widget classes. Backup writes happen on every state change; progress at most every 5 minutes while the app is in the background and every 30 seconds in the foreground.
- Pictures are written only for sets a placed widget uses (today's rule, `ShelfBounds.albums` most recently chosen, extended to Spaces and people), at two sizes: the frame size (as today) and a cell size (`grid`, shorter side 300 px) for mosaic, list and face views. Mosaic and list views decode only cell pictures, which keeps a 3×3 mosaic inside the extension's memory.

## What may be shown

`ShelfRules` (iOS) and its Android twin extend to the new sources. Both apps run one matrix fixture.

- Every source: still images only, never trashed, never `locked` or `hidden`.
- All, Favorites, Memories: the viewer's own photos in their timeline (unchanged).
- Album: what is in it, timeline or archive, whoever added it (unchanged).
- Space: photos in that Space as the Space page shows them, timeline or archive, whether or not the viewer shows that Space in their timeline. Choosing it for a widget is the choice, as with an album.
- Leaving a Space, or being removed from it: its sets, its facts and its people are swept at once, as a visibility change is today (the sweep hooks the sync handlers for Space member removal), and the widget says the Space is not found.
- A photo locked or hidden on the server leaves the widget when that change syncs.
- Person: the photos the People page shows for that person. A Space person only while the viewer is in that Space.
- Hidden people never appear.
- Locked phone:
  - the accessory families (lock screen) never show a photo or a face;
  - names and counts in the accessory families, and photos, names and counts in StandBy, are marked privacy-sensitive (`.privacySensitive()`), so iOS redacts them when the person's settings say so;
  - Gallery adds no setting (owner, 2026-12-15).

## The widgets

Each entry: mockup card, kind, sizes, what each size shows, states, settings, tap, interaction. Sizes are iOS families. Android targets 2×2 / 4×2 / 4×4: photo widgets use `SizeMode.Exact`, which draws one layout at the real size and keeps one set of bitmaps within the RemoteViews limit; text widgets use `SizeMode.Responsive` with the three layouts. Every widget supports iPad's extra-large family where a layout is given (Batch 4 reviews them all).

Common states (iOS `WidgetMessage`, and Android's `NoPhoto` brought to the same set in Batch 0): signed out, no photos, collection empty, collection not found, waiting for its photos, unreachable, and the new "not on this server" (a Space source on a stock Immich server, the feed without `galleryNotifications`).

Every widget has a real widget-gallery preview: iOS `placeholder`/`snapshot` draw the widget from the shelf when there is one, otherwise from bundled sample content; Android gets `previewLayout` (and generated previews where available) plus a description string per widget. Rings, counts and lists have accessibility labels that read as a sentence ("96 percent backed up, 12 waiting"). Layouts are checked at the largest Dynamic Type / font scale and in right-to-left.

### 1. Photo frame (`#w-frame`), Batch 1, extends Random

- Kind stays `random` (iOS) and `RandomWidget` (Android) so placed widgets survive. Display name "Photo frame".
- Sources: All, Favorites, an album, a Space, a person, a Space person.
- Small: the photo, with a caption bottom-left (place, then month and year). Medium: the same, plus a source badge top-left for a collection (a Space with its colour dot); a Space photo that is not the viewer's adds "from <ownerName>".
- Large: the same, plus previous / shuffle / next bottom-right. Each is a `Button(intent:)` whose intent carries the widget's state key (`kind + identity + family`). The intent runs in the extension, writes the offset or a new seed into widget state, and the system reloads the timeline after `perform()`. Two placed widgets with the same source and size share their state; the offset and seed survive reloads because they no longer come from the clock. Android: `actionRunCallback` updating the widget's own state.
- Settings: source (sectioned: All and Favorites, Albums, Spaces, People; searchable), caption (off / place and date / collection name; today's `showAlbumName` maps to "collection name"), full colour (`fullColor`).
- Tap: the photo within its source (`asset?id=&in=<identity>`).
- Cadence unchanged: a photo every 20 minutes, 12 per timeline.

### 2. On this day (`#w-memories`), Batch 1, redraws Memories

- Kind stays `memories`.
- Small: the first memory's photo, "3 years ago" large, then the title and date. Medium: the photo left with an "On this day" badge; today's memories right (thumbnail, title, year, count), up to three. Large: a hero photo with the years-ago line and title, and a strip of up to four years below.
- Memories in the server's order on both apps (the Android shuffle goes).
- Without memories today: random photos of all, without the years line.
- Tap: the memory (`memory?id=`); in medium and large each row opens its memory (`Link`).
- Relevance: raised on days with memories (`TimelineEntryRelevance`).

### 3. Space pulse (`#w-pulse`), Batch 1, new

- Source: one Space or All Spaces, at every size. With one Space the large size shows that Space's recent photos in a grid under the counts. With All Spaces the small and medium sizes show the Space with the most new photos.
- The count is `newAssetCount` as the Spaces page shows it, including the viewer's own additions, so opening the Space clears it here and there alike. The notification (Batch 3) counts only other people's additions; the two numbers can differ, and the feed item says what the notification says.
- Small: Space name with its colour dot, the new count large, "new photos", the last contributor's avatar when known. Medium: the same with "new from Ana" (or only "Last added 2 h ago") and the Space's recent photos (`recent`, up to four, "+N" on the last cell when the count is larger). Large, All Spaces: "Spaces", how many have new photos, then up to five rows (cover, name, "23 new · Ana · 2 h ago" or "Up to date", a count badge in the Space's colour), new first, then by last activity.
- With no new photos: "Up to date" and the cover.
- Tap: the Space (`space?id=`); rows open their Space (`Link`).
- Older Gallery server without `newAssetCount`: cover and name, no count. Stock Immich: Space sources are not offered.

### 4. Backup (`#w-backup`), Batch 1, new

- Source: this phone. `disfavoredLocations` keeps it out of the Mac's widget gallery.
- Small: a ring with the percentage, "12 waiting", "Backed up 4 min ago". Paused or failed: the ring in red with the reason ("Waiting for Wi-Fi", "Paused", "Server unreachable"). Medium: a bigger ring, "12 photos waiting", "2,341 of 2,353 backed up · 4 min ago", and a "Back up now" button. Backup off: "Backup is off" and "Turn on".
- Tap: the backup screen (`backup`).
- "Back up now": in v1 an `OpenIntent`-style App Intent that opens the app on the backup screen and starts a run (Android: an activity action). Starting without opening the app comes later and needs checking against iOS's background upload rules.
- Also: lock screen circular and inline, a Control Center control and the Android Quick Settings tile (see System surfaces).

### 5. Album or Space mosaic (`#w-mosaic`), Batch 2

- Source: an album or a Space.
- Small: a 2×2 grid, with name and count bottom-left. Medium: one large photo left and a 2×2 grid right, with a name-and-count badge. Large: a header (colour dot or album icon, name, "612 photos", for a Space "· Ana, Sunday" or "· Sunday"), then a 3×3 grid.
- Order: a Space's `recent` first, then by upload time; an album by upload time.
- Tap: the collection; grid cells open their photo (iOS `Link` in medium and large, Android per-cell actions).

### 6. Person (`#w-person`), Batch 2

- Source: a person or a Space person.
- Small: the face on a blurred photo of them, the name, the photo count. Within 7 days of a birthday, the small size shows the birthday variant instead: gift icon, face, "Mia turns 4", "on Saturday". Medium: face, name, "Turns 4 on Saturday" when close, "12 new this week" (`addedThisWeek`, hidden when 0), two recent photos.
- Tap: the person (`people?id=`, or `people?id=&space=` for a Space person, which the parser maps to `Route.spacePerson`).

### 7. Birthdays (`#w-birthdays`), Batch 2, owner's addition

- Source: `birthdays`, `birthdays:favorites` or `birthdays:space:<id>`.
- Small: with a birthday today, "Today", the face, "Mia turns 4", and "and Tom tomorrow" when there is one; with only tomorrow's, the same headed "Tomorrow". Quiet day: muted "Birthdays", "None today or tomorrow", "Next: Ana, 22 Dec", or "No birthdays in the next 30 days".
- Medium: the date top-right; today's and tomorrow's as rows (face, "Mia turns 4", the Space name if any, a "Today"/"Tomorrow" badge). Quiet day: as small, with the next two.
- Large: "Next 30 days", up to six rows.
- Without a birth year: "Mia's birthday". A 29 February birthday falls on 28 February in other years.
- Midnight: iOS timeline entries at each local midnight. On Android, the next-midnight work plus a redraw on `ACTION_DATE_CHANGED`, `ACTION_TIME_CHANGED`, `ACTION_TIMEZONE_CHANGED` and app start; a few minutes late under Doze is accepted.
- Relevance: raised on a day with a birthday today. Lock screen: see System surfaces.
- Tap: the person (`Link` per row); the background opens People.

### 8. Quick actions (`#w-quick`), Batch 2

- Small: four tiles (Search, Spaces, Back up, Memories). Medium: a search field ("Search your photos", which opens search with the keyboard up) above four tiles.
- Links: `search` (new route: the search tab with the field focused), `spaces`, `backup`, `memory` without an id.

### 9. Cleanup (`#w-cleanup`), Batch 2

- Small: the bytes that could be freed, "you could free", a "Review" button. Medium: the total, and up to three queues, each with a thumbnail, name and count.
- The queues are the Cleanup overview's (`FeatureCleanup` `OverviewModel` on iOS, its Android counterpart), not the mockup's placeholder names. A number that needs a server call the app does not already make in the background is left out rather than adding a call; the builder records which.
- Tap: Cleanup (`cleanup`), on the tapped queue where the screen supports it.

### 10. Inbox (`#w-inbox`), Batch 3, after `feat/notifications` merges

- Source: the feed.
- Small: bell, "Gallery", the unread count, the newest item. Medium: the three newest. Large: six.
- Each item has a picture (a face or a Space cover) or an icon, a title, a secondary line and its age.
- The app writes `feed` items from the notification delivery run (`GET /notifications?unread=true&type=Custom`). The text uses the notifications' strings, so a widget item reads like its notification. Phone-only items (backup paused or failed) come from `backup`.
- An item missing a required field is skipped.
- Without `galleryNotifications`: phone items only, or with none, "Notifications aren't available on this server".
- An item read on any device disappears at the next write; the widget marks nothing read.
- Lock screen: see System surfaces.

### 11. Places (`#w-places`), Batch 4, later

A map with this year's places or the last trip. Not designed here: drawing a map offline from what the app has is the open part. The `place:` identity is reserved; the mockup's "place" photo-frame source is deferred with it.

## System surfaces

**iOS lock screen** (accessory families of the same kinds, so the source is configured once; monochrome, no photos, names and counts privacy-sensitive):

| Widget | Circular | Rectangular | Inline |
|---|---|---|---|
| Backup | ring + % | (none) | "12 waiting to back up" / "All backed up" |
| Space pulse | count + Space name | "Family · 23 new · 2 h ago" | "23 new in Family" |
| On this day | (none) | "On this day · Snow day, 2023 · and 2 more" | (none) |
| Birthdays | (none) | "Mia turns 4 today · Tom tomorrow" | "Mia turns 4 today" |
| Inbox (Batch 3) | unread count | the newest item | "4 new in Gallery" |

**iOS Control Center controls**:

- **Back up now** (Batch 1): `StaticControlConfiguration`.
- **Open a Space** (Batch 2): `AppIntentControlConfiguration` with a Space entity.
- **Search photos** and **On this day** (Batch 2).

The intents are compiled into both the app and the extension, and opening the app goes through an `OpenIntent`. The system lets the same controls sit on the lock screen and the Action button.

**iOS app shortcuts** (Batch 2, parity with Android's): dynamic home-screen quick actions (`UIApplicationShortcutItem`) for Search, the Space with the most new photos, Back up now and On this day; the same four as `AppShortcutsProvider` entries for Spotlight and Siri.

**iOS StandBy**: Photo frame and Backup in the small family; StandBy's night mode tints them red. Photos and names are privacy-sensitive.

**Android Quick Settings tile** (`TileService`, Batch 1): "Back up", with the waiting count as subtitle, active while running. **App shortcuts** (`ShortcutManager`, dynamic, Batch 2): the same four as iOS.

**Android colour**: widgets use the dynamic Material 3 scheme (`GlanceTheme`, today's `widgetColors` fallback below Android 12). Space colours appear only as dots and badges.

## Deep links

Parser additions in both apps (the routes exist except search):

- `backup`, `cleanup` and `spaces` map to their existing routes.
- `search` maps to a new search route.
- `people?id=&space=` maps to `spacePerson`.
- `asset?id=&in=<identity>` maps to a new field on `Route.asset`, kept apart from the existing `album:`, which opens likes and comments.

Links that are not signed in go through sign-in first, as today. The Flutter parser returns nothing for hosts it does not know, so sharing the scheme is safe.

## Adding a widget later

What Batch 0 must make true, checked by adding the Batch 1 widgets without touching Batch 0 code paths:

- **New source:** one identity prefix, one writer function filling its set and facts, one rule-matrix row, one `collections` family if it can be chosen. Readers treat unknown prefixes as "not found".
- **New view or kind:** a widget kind registered in the extension bundle (iOS) or a receiver (Android) that reads existing shelf sections. No format bump.
- **New feed kind:** writer only; the widget draws generic items.
- **New shelf section:** an optional field, ignored by older readers. Format stays 2.
- **Configuration:** one `AppEntity` per family (`PhotoSourceEntity` for photo sources, kept under today's `WidgetAlbum` type so stored configurations decode; `SpaceEntity` with the All Spaces value; `PersonEntity`; `BirthdaySourceEntity`), each with an `EntityStringQuery` and sectioned suggestions. A new kind reuses them.
- **Tests:** a new widget adds fixture cases; the runner does not change.

## Versions and compatibility (rule 6)

- **New app, older Gallery server:** a field the server lacks (`newAssetCount`, `recentAssetIds`, Space people, `galleryNotifications`) reads as absent, and the widget shows less, never an error.
- **New app, stock Immich server:** Space sources are not offered; Birthdays and Person use the viewer's own people; the Inbox shows phone items only.
- **Placed widgets after an update:**
  - kinds `random` and `memories` and their parameters keep their names;
  - iOS `WidgetAlbum` keeps its type name and ids (`all`, `favorites`, bare album ids); new sources use prefixed ids, and an unknown prefix shows "not found" (today it falls back to all photos, which Batch 0 fixes);
  - Android decodes each widget's entry on its own, keeps a choice it cannot read as raw JSON (shown as "not found", rewritten untouched), and never writes back an empty map after a decode error. That error loses every setting today, and a TestFlight or sideload downgrade would hit it.
- **Account switch:** the shelf carries `account`. A widget configured under another account shows "not found" until reconfigured; Android settings are already keyed by account.
- **Older app, newer data:** not reachable; the extension ships inside the app that writes its shelf.
- No server change, so rules 1 to 3 and 7 are untouched.

## Strings

All new strings go in `i18n/gallery/en.json` and the nine maintained locales, in the same commit, per CLAUDE.md. Both apps use the same key for the same text. iOS-only copy (widget gallery descriptions, Control Center labels) takes the `_ios` suffix, as today's do. Plurals and ages use each locale's plural forms. Today's `widget_*` keys are reused where the meaning is unchanged.

## Tests

- **Shared fixtures** in `gallery-android/fixtures/widgets/`, hand-written like the `search_*` fixtures, replayed by both apps. Each takes an input (database rows, Spaces and People responses, visibility, now) and checks two outputs: the shelf content, and the plan per kind and size (photos, captions, counts, rows, message, link, next change). At least:
  - the privacy matrix: every source × visibility × own / other / left Space / hidden person;
  - birthdays: today, tomorrow, quiet, no year, 29 February, a person both personal and in a Space;
  - pulse ordering and the null `lastContributor`;
  - memories order and fallback;
  - empty, missing and waiting collections, so neither app falls back to all photos;
  - format 1 → 2 and an unknown future format;
  - an unknown identity prefix;
  - Android per-widget decode with a corrupt entry.

  iOS lists any fixture it does not run yet in `FixtureCoverageTests.swift`.
- **Pictures:** Android picture tests per widget, size and state beside `WidgetPicturesTest`, in light, dark, RTL and font 200%. On iOS, each widget at each size, in light, dark, accented, RTL and the largest Dynamic Type, screenshotted on the simulator or the owner's phone (`tools/drive.sh`) and compared with the mockup.
- **Interaction:** previous/next/shuffle survive a reload; "Back up now" opens backup and starts a run; a Control Center control works from the lock screen.
- **Upgrade:** on a phone with today's Random (set to an album) and Memories widgets placed, install the new build; both still show their content.
- **Budget:** a backup of a few hundred photos in the background reloads the Backup kind only, at the throttle above (iOS: count reloads in a debug log).
- Parity ledgers: the new widgets have no Flutter counterpart; today's entries stay valid.

## Batches

Each batch is one PR carrying both apps, per CLAUDE.md. Within a batch, iOS is built first and tried on the owner's phone; Android is written once the iOS result is liked, and joins the PR before it merges.

0. **Foundation.** No new widget; today's two keep working and look as before. Batch 0 removes the three differences listed earlier. It contains:
   - source identities;
   - shelf format 2 with readers for formats 1 and 2, on iOS and as Android's `WidgetShelf`;
   - widget state and folder pruning;
   - Android's per-widget decode fix, and its periodic worker reading the shelf instead of the server;
   - the extended privacy rules and the sweep on leaving a Space;
   - the generic deep-link additions;
   - the entity types (without the new families in the pickers yet);
   - the fixture runner on both apps, with today's widgets' cases.
1. **Photo frame** (Space and person sources in the picker, captions, large controls), **On this day** redrawn, **Space pulse** with its lock screen families, **Backup** with lock screen, Control Center control, StandBy, the `BackgroundUpload` writer and the Android Quick Settings tile.
2. **Mosaic**, **Person**, **Birthdays** with lock screen, **Quick actions** with the remaining controls and app shortcuts on both apps, **Cleanup**.
3. **Inbox**, after `feat/notifications` is on main.
4. **Places**, if still wanted; iPad extra-large layouts reviewed for every widget.

## Differences from the mockup

- Space pulse and Mosaic show one contributor ("new from Ana"), or none, where the mockup shows three avatars or "Ana and Tom": the apps have only `lastContributor`.
- The mockup's photo frame lists a place source; it is deferred to Batch 4 with Places.
- Space pulse at small and medium can be set to All Spaces, and its large size to one Space; the mockup shows only one Space small and medium, and all of them large.
- Cleanup's queue names come from the app's Cleanup overview.

## Left to the builder

- The exact field names and file layout within "What the app writes".
- Pixel values, fonts and radii (platform defaults; the mockup is for layout and hierarchy).
- The throttle numbers, if 5 minutes or 30 seconds prove wrong.
- What `server.mayShow` guards on Android, and whether anything of it must move to the writer.
- Relevance scores.
- Bundled sample content for previews.

## Decisions and their reasons

- **Approach 1, the app writes, the widget draws:** keeps the token out of the extension, works offline, no server surface. (Owner, 2026-12-15.)
- **Birthdays as a widget of its own**, today and tomorrow, with a quiet state naming the next. (Owner, 2026-12-15.)
- **iOS leads each batch, Android follows in the same PR:** the owner wants to judge the approach on iOS first; CLAUDE.md wants both apps in one PR. (Owner's order; the PR rule is the project's.)
- **Locked-phone privacy is left to iOS:** privacy-sensitive marking, no Gallery setting. (Owner, 2026-12-15.)
- **Android gets a shared `WidgetShelf` like iOS's, and its widget worker stops calling the server.** Without sets, Android cannot step through photos, keep memories in order or run the same fixtures. A widget worker per widget calling the server every 20 minutes is the battery cost the anti-goals rule out. (Builder's call, after the code review.)
- **Format 2 is the last breaking format**; everything after is optional fields and tolerant enums, so future widgets need no migration. (Builder's call.)
- **Today's widget kinds and `WidgetAlbum` are kept and extended,** not replaced: replacing them would empty every placed widget. (Builder's call.)
- **Photo-frame state keyed by kind, source and size,** not per widget instance: WidgetKit gives intents no instance id. (Builder's call.)
- **Space pulse uses `newAssetCount` as the Spaces page does,** own additions included, so one visit clears both; the notification count may differ. (Builder's call.)
- **Widgets show only the "who and when" the apps already have:** anything more needs a server field. (Builder's call.)
- **The background run fetches the Spaces list (and the People list) only when a widget that needs it is placed.** One call per system-granted run, no extra wake-ups. (Builder's call.)
- **Birthdays come from the People page's server list,** so they match the People page and deduplicate across own and Space people. (Builder's call.)
- **A Space chosen for a widget shows even if hidden from the timeline;** leaving it sweeps at once. (Builder's call.)
- **"New this week" for a person counts uploads in the last 7 days.** (Builder's call.)
- **"Back up now" opens the app in v1.** (Builder's call.)
- **Photo widgets use `SizeMode.Exact` on Android, text widgets `Responsive`:** `Responsive` would build every layout's bitmaps into one RemoteViews. (Builder's call.)

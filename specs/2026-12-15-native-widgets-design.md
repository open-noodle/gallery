# Native widgets: home screen, lock screen and system widgets for the iOS and Android apps

Status: design, approved direction (owner, 2026-12-15). Built in batches; iOS leads each batch.

**Visual reference: [`specs/mockups/2026-12-15-native-widgets-ideas.html`](mockups/2026-12-15-native-widgets-ideas.html).** The widgets are built to look like that page: the same layout per size, the same hierarchy of text (the large number, the caption, the muted line), the same quiet states, the same placement of buttons and badges. Each widget below names its card in the mockup (`#w-frame`, …). Open the page, switch iOS/Android and light/dark/tinted at the top, and compare a screenshot of the built widget with it before calling a widget done. Where the mockup approximates a platform (fonts, corner radii, the system's container background, Glance's components, iOS's tinted rendering), the platform wins: the mockup fixes what is shown and where, not pixel values. Its photos, names and counts are placeholders.

## Why

The apps already have two widgets, carried over from Flutter: a random photo (all, favorites or one album) and today's memories. The owner wants a wide set that reaches what Gallery is about: albums, Spaces, people, birthdays, backup, and later the notifications feed from `feat/notifications`. Widgets are the way Gallery is on a home screen when the app is closed: they bring people back (something new in a Space, a birthday, a memory) and make the phone feel like the place the photos live.

## Goals

- Eleven widget ideas (below), shipped in batches, on iOS and Android, drawn like the mockup.
- One model behind all of them: a widget is a **source** (what it is about) and a **view** (how it shows it). A new source or a new view is an addition, not a new pipeline. The notification feed plugs in later as one more thing the app writes.
- Lock screen, Control Center and StandBy on iOS; a Quick Settings tile and app shortcuts on Android.
- Every placed widget keeps working through an app update: today's Random and Memories widgets keep their kinds and settings.

## Non-goals

- Server changes. Everything the widgets show is already in the apps' databases or already fetched by them (see Data). If a batch needs a server change after all, it comes back through a design change.
- The Flutter app (`mobile/`). It keeps its two widgets.
- Places beyond a sketch: the widget is listed as "later" (Batch 4).
- Live Activities and the Dynamic Island (backup progress there is a separate idea).
- Writing to the server from a widget (marking notifications read, accepting an invite).

## Anti-goals (a failure even if it works)

- **A widget shows something the person would not show to whoever picks up their phone:** a locked or hidden photo, a trashed one, a photo of a Space they have left, a hidden person. A home screen is public; the rules in "What may be shown" are the line.
- **The widget extension (iOS) holds a token or calls the server.** The current widgets hold none on purpose: the extension reads only what the app wrote.
- **A placed widget breaks on update**: goes blank, loses its album, or falls back to "all photos" because its settings no longer decode.
- **The two apps disagree** about what a widget shows for the same account and day (a different birthday list, a different "new" count).
- **Widgets wake the phone or drain the battery.** No polling: the app writes when it already runs; timelines and scheduled work cover the clock (midnight, the 20-minute photo change).

## Approaches considered

1. **Keep each platform's current storage and share the decisions (chosen, owner 2026-12-15).** iOS's shelf, which the app writes into the app group for the extension, grows to format 2. Android's `WidgetStore` and `WidgetWork`, which run in the app's own process and read its database, grow the same way. Everything that must agree between the two (which photos may show, what each widget shows per size and state, quiet days, where a tap goes) is pinned by shared fixtures both apps replay, as they already do for sync and search. No server work; the notification feed is one more thing the app writes. Cost: two storage layers, but both exist and the fixtures keep them aligned.
2. **Widgets ask the server themselves.** Fresher and less for the app to write, but the iOS extension would need a copy of the token, widgets stop working offline, and every home-screen refresh is a server call. Breaks the "extension holds no token" rule. Rejected.
3. **A widget endpoint on the server** that computes pulse counts, birthdays and the feed in one call. New fork API surface that must stay compatible across versions (rule 6), for data the apps already hold. Rejected.

## How it works today

- **iOS.** `Extensions/Widgets/Widgets.swift` (WidgetKit extension, `RandomWidget` kind `random` and `MemoriesWidget` kind `memories`, all four system families) draws from `Sources/HomeWidgets`: `Shelf` (format 1: sets of photos keyed `all` / `favorites` / `memories` / `album:<id>`, plus the albums a widget may be set to), `ShelfKeeper` (the app's writer, an actor), `ShelfRules` (what may be shown), `WidgetPlanner` (timeline: a photo every 20 minutes, 12 at most, seeded shuffle; messages for signed out, empty, missing album, waiting album, unreachable). `App/HomeScreenWidgets.swift` writes the shelf in the foreground after sync bursts and in the background refresh, sweeps it when a photo changes visibility, and calls `WidgetCenter.reloadAllTimelines()`. Configuration is an App Intent (`RandomIntent` with a `WidgetAlbum` entity whose ids are `all`, `favorites` or an album's `RemoteId`). Deployment target iOS 26.5, so interactive widgets, Control Center controls, accented rendering and accessory families are all available.
- **Android.** `feature/widget`: Glance widgets `RandomWidget` and `MemoriesWidget` (`PhotoWidget.kt`), a per-widget `WidgetStore` (settings `WidgetSettings(choice: PhotoChoice, showName)`, the photo shown and why there is none), `WidgetWork` (the work that picks and decodes the next photo; no `updatePeriodMillis`), `WidgetConfigureActivity` / `ConfigureScreen`, picture tests (`WidgetPicturesTest`, PNGs under `src/test/pictures/`). minSdk 30.
- **Shared.** Strings `widget_*` in `i18n/gallery/`. Deep links (`noodle-gallery://<host>?id=`) parsed by `CoreModel/DeepLink.swift` and its Android counterpart: `asset`, `album`, `space`, `people`, `memory`, `activity`.

## The model: source × view

**Sources**

| Source | Identity | What it holds |
|---|---|---|
| All photos | `all` | the viewer's own timeline photos |
| Favorites | `favorites` | the viewer's own favorites |
| Memories | `memories` | today's memories, in order, with titles and years |
| Album | `album:<id>` | an album the viewer can open |
| Space | `space:<id>` | a Space the viewer is a member of |
| Person | `person:<id>` or `space-person:<spaceId>:<id>` | a person of the viewer's, or a Space person the viewer can see |
| Birthdays | `birthdays` (+ optional filter) | everyone with a birthday the viewer can see |
| This phone | `backup` | backup state of this device |
| Cleanup | `cleanup` | what the app's Cleanup screen counts |
| Feed | `feed` | unread notifications (Batch 3) |
| Place | `place:<name>` | Batch 4, not designed here |

**Views**: Frame (one photo), Mosaic (a grid of the newest), Pulse (what is new: a count, who, the newest), List (rows: Spaces, birthdays, feed items), Status (a ring or a number with an action). The mockup's matrix (`#model`) lists which pairs are offered; a widget kind is a fixed view with a choosable source where the matrix allows more than one.

The source identities above are the strings stored in widget settings on both platforms and used in fixtures. Existing values (`all`, `favorites`, an album's bare id on iOS, `PhotoChoice.Album` on Android) keep decoding as they do now.

## What the app writes

The app computes; the widget draws. On iOS this is the shelf in the app group; on Android it is `WidgetStore` (or a sibling store in the same folder), written by the same code paths that write today. The content is the same on both; only the container differs.

**Shelf format 2 (iOS), and its Android equivalent:**

- `sets`: photos per source, as today (12 per set, already scaled, each with a caption and a link). New keys: `space:<id>`, `person:…`. Each photo gains optional `takenAt` (local date) and `place` (city, or city and country), for the Frame's caption.
- `facts` per collection source (album, Space, person): `name`, `color` (Space colour), `count`, `cover` (a picture file). Spaces also get what the Spaces list response carries and nothing more: `newCount` (`newAssetCount`), `lastContributor` (one name, with that member's avatar colour from the member list), `lastActivityAt`, and `recent` (the photos named by `recentAssetIds`, up to four). People also get `birthDate` and `addedThisWeek` (photos of them whose upload time is within the last 7 days).

No app stores who added a photo to a collection or when (`shared_space_asset` and `remote_album_asset` hold neither), and this design adds no server field. So every "who" and "when" in the widgets is one of: the Space's `lastContributor` and `lastActivityAt`, or a photo's owner and upload time. Where the mockup shows more (three avatars, "Ana and Tom"), the built widget shows the one contributor.
- `collections`: what a widget may be set to (today's `albums` list, extended with Spaces and people), each with its source id and display name. Bounded as today (`ShelfBounds.listed`).
- `birthdays`: the next 30 days of birthdays, each `{ person source id, name, date, age turning, faceFile, space name? }`, deduplicated as the People page deduplicates (one row per person the viewer sees, even if they are both a person of theirs and a Space person). Hidden people never appear.
- `backup`: `{ total, done, waiting, state: running | idle | paused(reason) | failed(reason) | off, lastSuccessAt }`. Written on backup progress, throttled (at most once a minute while running, at once on a state change).
- `cleanup`: what the Cleanup overview shows, total bytes and the count per queue, written when the app has computed it (Batch 2).
- `feed`: Batch 3, below.
- `format: 2`, `writtenAt`. The extension reads format 1 as today until the app has written format 2 once (the app writes at first launch after the update); a format it does not know reads as "waiting", never as an error.

**When it is written**: where `HomeScreenWidgets` writes today (after sync bursts, in the background refresh, after a sign-in, on a visibility change sweep), plus: after the Spaces list is fetched (new counts; the background refresh fetches the Spaces list once per run when a Space pulse or Space-sourced widget is placed, so counts stay fresh without opening the app), on backup state changes, at the first run after local midnight (birthdays, memories). Pictures are written only for sets a placed widget uses (today's rule: `ShelfBounds.albums` most recently chosen; this extends to Spaces and people).

## What may be shown

`ShelfRules` (iOS) and its Android equivalent extend to the new sources, with one matrix both apps run as a fixture:

- Every source: still images only (video poster frames are a later choice), never trashed, never `locked` or `hidden` visibility.
- All, Favorites, Memories: the viewer's own photos in their timeline (unchanged).
- Album: what is in it, timeline or archive, whoever added it (unchanged).
- Space: photos in that Space, as the Space page shows them to the viewer, timeline or archive, whether or not the viewer shows that Space in their timeline (choosing it for a widget is the choice, as with an album). Leaving a Space, or being removed, sweeps its sets and its people at once, as a visibility change does today (the sweep hooks the sync handlers for Space member removal), and the widget says the Space is not found. A photo locked or hidden on the server leaves the widget when that change syncs, as for the viewer's own photos today.
- Person: the photos the People page shows for that person. A Space person's photos come only from Spaces the viewer is still in.
- Birthdays and people: hidden people never; a Space person only while the viewer is a member.
- Lock screen (accessory families) never shows a photo or a face: they are monochrome and visible while locked. Home screen widgets in StandBy are visible while locked: names, counts and photos are marked privacy-sensitive (`.privacySensitive()`), so iOS redacts them when the person's settings say so. Gallery adds no setting of its own (owner, 2026-12-15).

## The widgets

Each entry: mockup card, kind, sizes, what each size shows, states, settings, tap, interaction. Sizes are iOS families; Android uses the cell targets 2×2 / 4×2 / 4×4 with `SizeMode.Responsive` picking the nearest of the same three layouts when resized (mockup `#system`, Android, "Resizable").

Common states for photo widgets (today's `WidgetMessage`, kept): signed out, no photos, collection empty, collection not found, waiting for its photos, unreachable. New: "not on this server" for a source the server does not offer (a Space on a stock Immich server; the feed without `galleryNotifications`).

### 1. Photo frame (`#w-frame`) — Batch 1, extends Random

- Kind stays `random` (iOS) and `RandomWidget` (Android) so placed widgets survive. The display name can change to "Photo frame".
- Sources: All, Favorites, an album, a Space, a person.
- Small: the photo, caption bottom-left (place, then month and year on a second line). Medium: the same, plus a source badge top-left when the source is a collection (Space with its colour dot; for a Space photo the caption's second line adds "from <owner's name>" when it is not the viewer's). Large: the same, plus previous / shuffle / next buttons bottom-right.
- Settings: source, caption (off / place and date / collection name; today's `showAlbumName` maps to "collection name"), full colour (today's `fullColor`, iOS).
- Tap: the photo, opened within its source (deep link `asset?id=` plus the source, so swiping stays in the album or Space; the builder adds the source parameter to the parser).
- Interaction (Large): previous / next step through the current timeline's 12 photos; shuffle reseeds. iOS: App Intents performed in the extension that write the widget's offset or seed to the app group and reload that widget's timeline. Android: Glance `actionRunCallback` updating the widget's entry in the store.
- Cadence unchanged: a photo every 20 minutes, 12 per timeline.

### 2. On this day (`#w-memories`) — Batch 1, redraws Memories

- Kind stays `memories`.
- Small: the first memory's photo, "3 years ago" large, title and date below. Medium: photo left with an "On this day" badge, a list of today's memories right (thumbnail, title, year and count), up to three. Large: hero photo top 60% with the years-ago line and title, a strip of up to four years below with their thumbnails.
- Without memories today: as today, random photos of all, without the years line.
- Tap: the memory (`memory?id=`); in the medium and large lists, each row opens its own memory.
- Relevance (iOS Smart Stack): raised on days with memories.

### 3. Space pulse (`#w-pulse`) — Batch 1, new

- Source: one Space (small, medium) or all Spaces (large).
- The count is the Space's `newAssetCount` as the Spaces page shows it (`SpaceServer.swift`, Android `Rows.kt`), so opening the Space clears it there and here alike.
- Small: Space name with its colour dot, the new count large in the accent colour, "new photos", the last contributor's avatar. Medium: the same on the left with "new from Ana" and "Last added 2 h ago" (`lastContributor`, `lastActivityAt`), the Space's recent photos right (`recentAssetIds`, up to four), the last cell "+N" when the new count exceeds the cells. Large: "Spaces" and how many have new photos; up to five rows (cover, name, "23 new · Ana · 2 h ago" or "Up to date", a count badge in the Space's colour), Spaces with new photos first, then by last activity.
- With no new photos: small and medium show "Up to date" and the Space's cover; the large view keeps its list.
- Tap: the Space (`space?id=`); large rows each open their Space.
- New app on an older Gallery server without `newAssetCount`: the count is absent, the widget shows the Space's cover and name with no count (fails closed). Stock Immich: no Spaces, the source is not offered.

### 4. Backup (`#w-backup`) — Batch 1, new

- Source: this phone.
- Small: a progress ring with the percentage, "12 waiting", "Backed up 4 min ago"; paused or failed draws the ring in red with the reason ("Waiting for Wi-Fi", "Paused", "Server unreachable"). Medium: a bigger ring, "12 photos waiting", "2,341 of 2,353 backed up · 4 min ago", a "Back up now" button. Backup off: "Backup is off" and a button "Turn on" that opens the backup screen.
- Tap: the backup screen (new deep link `backup`).
- "Back up now": v1 opens the app on the backup screen and starts a backup run (iOS: an App Intent with `openAppWhenRun`, Android: an activity action). Starting without opening the app is a later improvement and needs checking against iOS's background upload rules.
- Also: lock screen circular (ring, percentage) and inline ("12 waiting to back up"), Control Center "Back up now" control, Android Quick Settings tile (Batch 1, see System surfaces).

### 5. Album or Space mosaic (`#w-mosaic`) — Batch 2

- Source: an album or a Space.
- Small: a 2×2 grid of the newest photos, name and count bottom-left. Medium: one large photo left, a 2×2 grid right, a badge with name and count. Large: a header row (Space colour dot or album icon, name, "612 photos" and for a Space "· Ana, Sunday" from `lastContributor` / `lastActivityAt`), a 3×3 grid below.
- Tap: the collection; on Android the grid cells open their photo, on iOS medium and large cells are links (`Link`) to the photo.
- Newest: for a Space, its `recentAssetIds` first, then by upload time; for an album, by upload time (no app knows when a photo was added to an album).

### 6. Person (`#w-person`) — Batch 2

- Source: a person.
- Small: the person's face large on a blurred photo of them, name, photo count. Small, birthday variant (shown automatically within 7 days of a birthday): gift icon, "Birthday", face, "Mia turns 4", "on Saturday". Medium: face, name, "Turns 4 on Saturday" when close, "12 new this week" in the accent colour (`addedThisWeek`; hidden when 0), two recent photos.
- Tap: the person (`people?id=`; a Space person routes as the People page does).

### 7. Birthdays (`#w-birthdays`) — Batch 2, owner's addition

- Source: everyone with a birthday the viewer can see; setting to narrow to favorites or to one Space's people.
- Small: when someone has a birthday today, "Today", their face, "Mia turns 4", and "and Tom tomorrow" when there is one; with only tomorrow's, the same with "Tomorrow". Quiet day (none today or tomorrow): muted "Birthdays", "None today or tomorrow", "Next: Ana, 22 Dec" (or nothing within 30 days: "No birthdays in the next 30 days").
- Medium: date top-right, today's and tomorrow's as rows (face, "Mia turns 4", the Space name or nothing, a "Today" / "Tomorrow" badge). Quiet day: as small, with the next two.
- Large: "Next 30 days", up to six rows, today's and tomorrow's with badges.
- Without a known birth year, the row says "Mia's birthday" instead of an age.
- Changes at local midnight: iOS timeline entries at each midnight within the timeline; Android `WidgetWork` scheduled for the next midnight.
- Relevance (iOS): raised on a day with a birthday today.
- Lock screen rectangular: "Mia turns 4 today", "Tom tomorrow".
- Tap: the person; the widget background opens the People page.

### 8. Quick actions (`#w-quick`) — Batch 2

- Small: four tiles: Search, Spaces, Back up, Memories. Medium: a search field ("Search your photos", opening search with the keyboard up) above four tiles.
- New deep links: `search`, `spaces`, `backup`; Memories uses `memory` without an id (today's lane, already parsed).

### 9. Cleanup (`#w-cleanup`) — Batch 2

- Small: icon, the bytes that could be freed, "you could free", a "Review" button. Medium: the total top-right and up to three queues with a thumbnail, a name and a count.
- The queues and their names are the ones the app's Cleanup overview shows (`FeatureCleanup` `OverviewModel` on iOS, its Android counterpart), not the mockup's placeholder names. The builder confirms which overview numbers are available without opening Cleanup; if a number needs a server call the app does not already make in the background, that queue is left out of the widget rather than adding a call.
- Tap: Cleanup (new deep link `cleanup`), on the tapped queue where the screen supports it.

### 10. Inbox (`#w-inbox`) — Batch 3, after `feat/notifications` merges

- Source: the feed.
- Small: bell, "Gallery", the unread count, the newest item's text. Medium: three newest items. Large: six. Each item: a picture (a person's face, a Space cover) or an icon, a title, a secondary line, its age.
- Rows come from the notification delivery run (`GET /notifications?unread=true&type=Custom`, the kinds in the notifications design's API contract), which writes `feed` to the shelf/store as `{ v: 1, kind, id, title, subtitle, picture?, link, at }`. Text is rendered in the app with the same strings the notifications use, so the widget and the notification say the same thing. Item kinds the widget does not know are skipped; an item whose kind it knows but whose fields are missing is skipped. Phone-only items (backup paused or failed) are added by the app from `backup`.
- Without `galleryNotifications` on the server: the widget shows the phone-only items, and with none, "Notifications aren't available on this server".
- Read state follows the server: an item read on any device disappears at the next write. The widget marks nothing read.
- Lock screen rectangular: the newest item. Inline: "4 new in Gallery".

### 11. Places (`#w-places`) — Batch 4, later

A map with this year's places or the last trip. Not designed here: drawing a map offline, from data the app has, is the open part. Listed so the source model leaves room for `place:`.

## System surfaces

**iOS lock screen (accessory families)**, monochrome, no photos (mockup `#system`, iOS):

| Widget | Circular | Rectangular | Inline |
|---|---|---|---|
| Backup | ring + % | — | "12 waiting to back up" / "All backed up" |
| Space pulse | count + Space name | "Family · Ana added 23 photos · 2 h ago" | "23 new in Family" |
| On this day | — | "On this day · Snow day, 2023 · and 2 more" | — |
| Birthdays | — | "Mia turns 4 today · Tom tomorrow" | "Mia turns 4 today" |
| Inbox (Batch 3) | unread count | the newest item | "4 new in Gallery" |

Each is a family of the same widget kind, not a separate kind, so the user configures the source once.

**iOS Control Center controls** (`ControlWidget`): Back up now (Batch 1), Search photos, Open a Space (configurable), On this day (Batch 2). The same controls can be placed on the lock screen or the Action button by the system.

**iOS StandBy**: Photo frame and Backup support the small family as today; StandBy's night mode tints them red (system). Photos and names are privacy-sensitive (see What may be shown).

**Android Quick Settings tile** (`TileService`): "Back up" with the waiting count as subtitle, active while running (Batch 1). **App shortcuts** (`ShortcutManager`, dynamic): Search, the Space with the most new photos ("Family · 23 new"), Back up now, On this day (Batch 2).

## Deep links

New hosts in both parsers (`CoreModel/DeepLink.swift` and Android's): `backup`, `cleanup`, `search`, `spaces`. `asset` gains an optional source parameter (`&in=space:<id>` etc.) so a photo opens within its collection. The Flutter app's parser returns nothing for hosts it does not know, so a shared scheme is safe. Unsigned links go through sign-in first, as today (`needsSession`).

## Versions and compatibility (rule 6)

- **New app, older Gallery server:** a field the server lacks (`newAssetCount`, a person's `birthDate`, `galleryNotifications`) reads as absent; the widget shows less (no count, no birthday row, the Inbox's "not available" message), never an error.
- **New app, stock Immich server:** Spaces and Space people are not offered as sources; Birthdays uses the viewer's own people; the Inbox shows only phone items.
- **App update with widgets placed:** kinds `random` and `memories` and their parameters keep their names and meanings; the iOS `WidgetAlbum` entity keeps its ids (`all`, `favorites`, bare album ids) and new sources use prefixed ids (`space:`, `person:`, `space-person:`); Android's stored `WidgetSettings` keep decoding, new `PhotoChoice` cases added beside the old. A fixture per platform loads a format-1 shelf / old store and checks the placed widget still shows its album.
- **Older app, newer data:** not reachable: the extension ships inside the app that writes its shelf.
- No server change, so no revert-script, migration or authorization-matrix work (rules 1–3, 7 untouched).

## Strings

All new strings go in `i18n/gallery/en.json` and the nine maintained locales, in the same commit, per CLAUDE.md. Both apps use the same key for the same text; where iOS needs different copy (widget gallery descriptions, which iOS shows in its own place), the iOS key has the `_ios` suffix as today's do. Plurals and ages ("turns 4", "23 new photos", "3 years ago") use the existing plural forms of each locale file. Reuse today's `widget_*` keys where the meaning is unchanged.

## Tests

- **Shared fixtures** in `gallery-android/fixtures/widgets/`, replayed by both apps: input (the source's data, the visibility of each photo, the date and time) → expected output (entries per size: which photos, captions, counts, rows, the message, the link, the next reload). At least: the privacy matrix (every source × visibility × own / other / left Space / hidden person), the birthday rules (today, tomorrow, quiet, no year, Feb 29 in a non-leap year, a person both personal and in a Space), the pulse ordering, the memories fallback, format-1 upgrade. iOS lists any fixture it does not run yet in `FixtureCoverageTests.swift`.
- **Pictures**: Android adds picture tests per widget, size and state beside today's (`WidgetPicturesTest`), in light, dark, RTL and font 200%. iOS: each widget at each size screenshotted on the simulator or the phone (`tools/drive.sh`), compared by eye with the mockup.
- **Interaction**: previous/next/shuffle change the shown photo and survive a reload; "Back up now" opens the backup screen and starts a run.
- **Upgrade**: on a phone with the current Random (album) and Memories widgets placed, install the new build: both still show their content.
- Parity ledgers: the new widgets have no Flutter counterpart; today's ledger entries for the two widgets stay valid.

## Batches

Each batch is one PR carrying both apps, per CLAUDE.md. Within a batch, iOS is built first and tried on the owner's phone; Android is written once the iOS result is liked, and joins the PR before it merges.

0. **Foundation.** Source identities; shelf format 2 and the Android store extension, with the format-1 upgrade; `collections` (albums, Spaces, people) in the configuration pickers on both apps; the extended privacy rules; the fixture runner for `fixtures/widgets/`; new deep-link hosts. No visible new widget; today's two keep working.
1. **Photo frame** (Space and person sources, captions, large controls), **On this day** redrawn, **Space pulse** with its lock screen families, **Backup** with lock screen, Control Center control, StandBy and the Android Quick Settings tile.
2. **Mosaic**, **Person**, **Birthdays** with lock screen, **Quick actions** with the remaining controls and Android shortcuts, **Cleanup**.
3. **Inbox**, after `feat/notifications` is on main.
4. **Places**, if still wanted; iPad extra-large layouts reviewed for every widget.

## Left to the builder

- The exact shelf/store field names and file layout, within the content listed under "What the app writes".
- How the Android store holds shared (not per-widget) data such as birthdays and backup.
- Pixel values, fonts and radii (platform defaults; the mockup is for layout and hierarchy).
- Throttling numbers for backup writes, if a minute proves wrong.
- How the extra Spaces-list fetch in the background refresh is skipped when no Space widget is placed (iOS: `WidgetCenter.getCurrentConfigurations`; Android: the store's placed widgets).
- Whether the Mosaic's grid cells are individual links on iOS medium (Large: yes).
- Relevance scores for the Smart Stack.

## Decisions and their reasons

- **Approach 1, the app writes, the widget draws:** keeps the token out of the extension, works offline, no server surface. (Owner, 2026-12-15.)
- **Birthdays as a widget of its own**, today and tomorrow, with a quiet state naming the next. (Owner, 2026-12-15.)
- **iOS leads each batch, Android follows in the same PR:** the owner wants to judge the approach on iOS first; CLAUDE.md wants both apps in one PR. (Owner's order; the PR rule is the project's.)
- **Today's widget kinds are kept and extended,** not replaced: replacing them would empty every placed widget on update. (Builder's call, from the anti-goals.)
- **Lock screen families carry counts, never photos:** they are visible while locked and are monochrome. (Builder's call.)
- **"Back up now" opens the app in v1:** starting a background upload from a widget without opening the app needs verifying first. (Builder's call.)
- **Space pulse uses the Spaces page's own `newAssetCount`:** one number in both places, cleared by the same visit. (Builder's call.)
- **Widgets show only the "who and when" the apps already have** (one last contributor per Space, a photo's owner and upload time), not the mockup's several contributors: anything more needs a server field, which this design rules out. (Builder's call, after the builder check.)
- **The background refresh fetches the Spaces list when a Space widget is placed:** one call per system-granted run, no extra wake-ups, so the pulse count is fresh without opening the app. (Builder's call.)
- **A Space chosen for a widget shows even if hidden from the viewer's timeline,** like an album; leaving it sweeps at once. (Builder's call.)
- **"New this week" for a person counts uploads in the last 7 days,** a value both apps have. (Builder's call.)
- **Locked-phone privacy is left to iOS:** photos and names are marked privacy-sensitive and iOS redacts them per the person's settings; no Gallery setting. (Owner, 2026-12-15.)

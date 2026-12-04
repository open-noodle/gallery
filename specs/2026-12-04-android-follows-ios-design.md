# Native Android app: following the iOS app's December changes

The owner reworked the native iOS app (`feat/native-ios`, up to `1749c967646`) on 2026-12-03 and 12-04: names, the top bar,
the timeline, the navigation bar and several pages. On 2026-12-04 the owner asked for the Android app to follow those changes
in behaviour and layout, keeping Android's own components and Material icons (no SF Symbols, no copied iOS components), and to
fix the timeline scrubber. This doc says what Android takes over and how. The iOS code is the reference for exact values: each
item names the iOS file to read. `specs/2026-12-03-android-design-language-design.md` still holds; where this doc changes it,
the change is noted here and in that doc.

## Decisions

Owner, 2026-12-04: take over the items below. Calls made for the owner and open to change:

- **Inner pages keep covering the dock.** On Android an open space or album covers the bottom bar, so a tab cannot be left
  with a page open and iOS's "leaving a tab closes its page" cannot arise. No per-tab stacks.
- **Date chips follow the theme** (the design language's rule), not iOS's fixed white.
- **The profile picture shows on Library and Collections only**, as on iOS. Other tabs keep their own action icons there.
- **"Colourful" is unchanged** (not part of this work).

## 1. Names

The Photos tab is **Library** (upstream key `library`); the old Library is **Collections** (new overlay key `collections`, all
nine locales as on the iOS branch: de Sammlungen, fr Collections, it Raccolte, nl Collecties, pl Kolekcje, es Colecciones,
ru Коллекции, zh_Hans 精选集, zh_Hant 精選集). Internal ids (`Tab.Photos`, `Tab.Library`) stay. Every
visible place follows: dock, rail, page titles, account sheet, settings, pin sheet group, TalkBack labels.
Icons: Material `PhotoLibrary` (Library) and `CollectionsBookmark` (Collections), outlined when not selected.

## 2. Top bar: logo, tab name, nothing moves

- Every tab's first page shows, at the start of the one shared `Header`: the Gallery mark (32 dp, in a 48 dp touch target,
  4 dp inset) and beside it the tab's name in `titleLarge` bold, one line, shrinking to 0.7 before ellipsis. Deeper pages keep
  `LargePage`'s title and back button. Tapping the mark goes to Library; on Library it does Library's re-tap (close what is
  open, else switch to All, then scroll to the top).
- The row has a fixed height, so the mark, the name's baseline, the action icons and the profile picture sit on the same pixels
  on every tab. A test measures this across tabs.
- The profile picture shows on Library and Collections only. Spaces, Albums and the rest show their own actions there
  (`IconButton`s: sort/size, add).
- Reference: `Sources/FeatureShell/ShellView.swift` (`HeaderRow`), `Sources/UIDesign/GalleryLogo.swift`,
  `Sources/UIDesign/GalleryMark.swift`.

## 3. The timeline's top

- **At the very top of All** (scroll ≤ 0): the mark and "Library" stand in the title; no date. Scrolling away, the mark swirls
  into its centre and the dates come in as its last petals go; back at the top it plays in reverse. One value drives both
  (1 = mark, 0 = dates), animated over 1100 ms ease-in-out; a reversal mid-way continues from where it is; the first frame is
  placed without playing. Mark over 1→0.4, dates over 0.66→0 (eased out, alpha, scale 0.94→1 from the start edge, blur 4→0
  where the API allows), name fades over mark progress 0.3→1. Per petal: lag i·0.08 then smoothstep, scale 0.05+0.95e,
  rotation (1−e)(140+25i)°, alpha min(1, 2.2e); the whole mark turns (1−p)·120°. Reduced motion: a 160 ms fade only.
  Reference: `Sources/UITimeline/Chrome.swift:153-289`, `GalleryMark.swift:103-134`. Android reuses `Logo.petals`.
- **No date at the far levels.** From the third level out where photos carry month or year chips (`settled ≥ PAGED`), the
  title shows no date (empty, cross-faded). Nearer levels keep today's date rules; with day headings on, the title is the top
  photo's month over its year.
- **See-through top.** While the grid is scrolled (> 1 px), the band under the title shows the photos, blurred and darkened,
  and the title, icons, sync line and status-bar icons turn white. Height `safeTop + 62dp`, full strength to `safeTop + 22dp`,
  then an eased fade to nothing (no line). Black tint 0.36 at the top to 0.22 at the full-strength edge. Blur on API 31+ from
  the grid's own drawing (RenderNode + RenderEffect), tint only on API 30. Same in light and dark. Cross-fade 240 ms. Only on
  the Library tab's timeline; other tabs keep the surface band. Reference: `Sources/UIDesign/Shell.swift:252-290`,
  `PhotosTab.swift:128-140`.
- **Sync line** moves to where the photos begin (header bottom − 3 dp) on the Library tab. As built: 3 dp above the page's
  room top (header plus the 24 dp gap), which is where the Library's photos begin on Android.
- **As built, the header's side:** pages tell the shared `Header` through `TabHost.markStands` (the mark stands for the
  title) and `TabHost.overPhotos` (white, no band of its own, light status-bar icons); the Library tab reads them from
  `TimelineState.isAtTop`, `photosUnderTitle` and `datesOnPhotos` (feature/photos `GridTop.kt`). The mark's button reads
  "Library" to TalkBack. The rest of the Library tab's re-tap is iOS's: on Years or Months it goes to All, on All to the top.

## 4. Timeline grid

- **A seventh level**, tiles half the furthest one: cell widths 190, 132, 100, 60, 36, 22, 11. Periods Day×3, Month×2,
  Year×2. Without day headings every level is one flow (month chips at 3–4, year chips at 5–6); with them, year blocks with a
  gap move to level 6 and level 5 flows with year chips. Saved densities stay valid. Reference: `GridLayout.swift:138-159`.
- **Sticky chips.** A chip is held 8 dp below where the photos begin while its year or month scrolls by, the next chip pushes
  it up when they meet (6 dp apart), and it fades as it is pushed out. Scrolling back reverses it. Long-press hit tests follow
  the drawn position. Reference: `LevelLayer.swift:222-249`.
- **Show memories** switch (`timeline_show_memories`, existing string) in the timeline's display options and in grid settings;
  per device, default on.
- **Zoom haptics** already tick on each level with the app-wide Haptic feedback switch, as on iOS; unchanged.

## 5. Scrubber

Fixes, from a code reading on 2026-12-04 (the owner's Samsung A52: gesture navigation, font 1.1):

- The track runs from below the header to above the dock, from the room the page passes in (`head`, `foot`), not fixed 96/104
  dp; the bubble stays inside that band. Today the dock (about 146 dp) hides the oldest end and its handle.
- Neutral colours that hold on any photo and any palette: the bubble on `surfaceContainerHigh` blended with the ribbon colour
  at the handle, `onSurface` text, month bold and year at 65 %; the idle handle gets a thin `surface`/`onSurface` ring; unknown
  bars `onSurfaceVariant` at low alpha; the wash behind the ribbon narrower and lighter. No `primary`.
- The bubble's corners are half its height at any font scale; colour bands are sampled over the same scroll range as the
  years.
- Picture tests at phone size with the dock and insets 0/48 dp, light and dark, dynamic colour, font 1.0/1.3; a unit test that
  the track stays inside the room.

## 6. Arrangeable navigation bar

Settings › Preferences › Navigation › Navigation bar replaces "Show Spaces". Library first and Search last are fixed; at most
five including Search (phone and wide windows separately); the others to choose from are Albums, Spaces, Collections, People,
Places, Map, Memories, Favorites, Folders, Cleanup, Archive, Trash, Shared links, Partners. A place the server lacks is hidden
but kept. Never arranged means today's bar (with `spacesInDock`). When Collections is not in the bar, the account sheet has a
Collections row, and Collections hides rows for places already in the bar. The page: a live preview of the bar, then rows with
drag handles (reorder), add/remove buttons, locked fixed rows and a "full" footer; TalkBack actions move earlier/later/remove.
Stored as `bar` / `barWide` lists of names in `AppSettings`, unknown names dropped. Reference: `ShellModel.swift:67-178`,
`BarArrangement.swift`, `BarScreen.swift`.
As built: the places are `Tab` entries (People to Partners after the first four), each with its route; the rules are
`core/model` `Bar` and `BarArrangement`. The stored lists hold the places between the Library and Search, by `Tab` name; Search
is not stored. Each such place is a tab whose first page is its route's page drawn as the stack draws it, inside
`LocalTabRoot`: `LargePage` then leaves its bar to the shell's `Header` (mark, the place's name, the page's actions) and takes
the tab's room, a selection bar hides the dock, a second tap starts the page anew. Without Collections in the bar, the account
sheet's row opens Collections as a page of the stack (`Route.Collections`), as iOS pushes it. Collections hides the quiet rows
of places in the bar (and, as before, the Albums or Spaces shelf). The settings page adds and removes with buttons and
reorders the bar's rows by their drag handles; it does not take drags from the list into the preview as iOS's does. The
"full" footer turns red and is announced (an error, polite live region) when an add is refused. The footer under the bar's rows
says Library and Search stay and Collections opens from the account picture (iOS's wording names Photos and Library).

## 7. Account picture and backup

The picture's badge and the account sheet follow iOS: badge states off, waiting, working, attention/failing, done (a check),
read-only (eye, picture greyed). While it shows attention or failing, the account sheet opens with a `Notice` saying what is
wrong and a `MainButton` that fixes it (same causes and remedies as iOS's `ShellMark`). Photos in the server's trash raise
nothing. Reference: `Sources/UIDesign/Shell.swift:125-163`, `Sources/FeatureShell/AccountSheet.swift:69-75`,
`Sources/FeatureBackup/ShellMark.swift`. As built, the button leads to the backup page, as iOS's does, and is labelled with
the remedy. Still different from iOS: an empty backup (nothing chosen has photos) keeps its check on Android, where iOS
shows nothing. The backup card's speed gets its own line with tabular digits, so the card no
longer changes height.

## 8. Pages

- **Space and album pages open on their cover**: edge-to-edge photo, 320 dp, slight parallax, shaded towards the bottom in the
  cover's own colour, white title, count line and member faces over it; the top bar stays empty until the cover has scrolled
  by, then shows title and dates. Without a cover, the space colour's gradient. Reference: `Sources/UITimeline/Cards.swift:106-141`,
  `FeatureSpaces/SpacePage.swift:142-207`, `FeatureAlbums/AlbumPage.swift:75-160`.
  As built: the cover shows once the page has photos (as on iOS); while they load or there are none the page keeps its text
  header. The dates are the grid's time on screen. In Years and Months the cover stays at the top and the grouping row sits
  under it; in All the row scrolls away with it.
- **Covers can be changed** for spaces as for albums: from the page's menu and from the viewer.
  As built: "Change cover" in the space's and the album's menu opens the page's photos, and a tap chooses; owners and editors of
  a space (`SpaceOperation.SetCover`, in the role matrix), owners of an album. The space's cover goes through the space's edit
  (`thumbnailAssetId`, which every server with spaces takes). In the viewer, "Set as space cover" and "Set as album cover" show
  only where the photo was opened from that space or album and the viewer may change its cover. For that a photo of a space's
  page now opens among the space's photos (`Route.Asset.space`) instead of alone, and the viewer's album cover, which Android
  listed but did not handle, now works too.
- **Card sizes by pinch** on Spaces, Albums and People: large, medium, small; one step per pinch (below 0.8× smaller, above
  1.25× larger) with a tick; cards follow the fingers while pinching and the one under them keeps its place; taps blocked
  350 ms after; the same choice in each page's menu; saved per page (Spaces large, Albums and People medium by default).
  Reference: `Sources/UIDesign/CardDensity.swift`, `SpacesScreen.swift:90-99`, `AlbumsScreen.swift:88-96`,
  `PeopleViews.swift:56-58`.
- **Collections' quick tiles** (Favorites, Videos, Recently added): 104 dp tall, with their count, shaded in the cover's colour.
- **The pin sheet** searches by name and groups by kind, with a cover per row.
- **The viewer's menu** gives icons to its rows and Delete in the error colour after a divider, as the design language
  requires. As built: Delete is the bar's button on Android (appendix B), so what comes last in red after the line is what the
  menu removes with: Remove from album and Remove from this device (and Delete, should it ever be listed there).

## What each pairing sees

No server change. Space covers use the server's existing space update; a server without it hides the action (fail closed).
Every server version sees the same app otherwise.

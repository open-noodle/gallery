# Recaps: every year, and all time

A recap is a full-screen, page-by-page summary of one year of a library, or of all of it: how many photos, which days,
where, with whom, and a poster to save at the end. They are on the Memories page of the web app and of both native
apps, one for every past year at once.

## Decisions

### Counted on request, nothing stored

A recap is a handful of `GROUP BY` queries over the caller's assets, run when it is opened. There is no table, no job
and no setting.

- Every past year is there the moment the server is updated. A stored recap would need a job to build the years a
  library already has, and to rebuild them after each import, date fix, merge of people or deletion.
- The revert to stock Immich has nothing to remove.
- The price is the time to open one. `GET /recaps/{year}` reads the whole library's days and places once, because "new",
  "the year before" and "since your first photo" need the other years; the rest is limited to the year. If this turns
  out slow on a very large library, a cache in front of the service is the next step, not a table.

This is why a recap is not a memory rule. A rule makes a card on one day from at most a few photos and stores it; a card
that _points at_ the finished year in December can be added later as a rule.

### Only the caller's own timeline

Every query starts from `RecapRepository.counted`: assets the caller owns, on the timeline, not in the trash. Nothing
archived, locked, hidden, shared by a partner or added by others to a Space is counted, so a recap never says more than
the caller's own Photos page. People are the caller's own, named and not hidden. The endpoints take no user or Space id;
there is no authorization decision beyond the `memory.read` permission.

The caller's own photos in a Space, album or library they keep off their timeline are left out as well, by the same
`hiddenFromOwnTimeline` the timeline and the memories use. They count for nothing: not the totals, places, people,
cameras or milestones. A photo that is also in a Space on their timeline stays, as it does there.

A photo with a person the caller has hidden still counts, but is never shown as a picture, as in the memories.

### The server decides the pages

`pages` in the response lists the page names in order, chosen by `recapPages` (`server/src/gallery/utils/recap.ts`). A
page is listed only when it has something to say: no locations, no map. Fewer than 150 photos gives a short recap, and a
year with fewer than 10 is not on the shelf. The clients draw the names they know and skip the rest, so the three show
the same recap and a later page can be added on the server first.

### What the numbers mean

- **Days and hours** are the photo's own local time (`localDateTime` read as UTC), as on the timeline. A photo at 23:30
  in Tokyo belongs to that day in Tokyo.
- **Wrong clocks:** 1 January 1904 and 1970, and dates later than tomorrow, are left out. Real photos from before 1970
  count.
- **Home** is the city photographed on the most days _of that year_, or none on a tie. One home for the whole library
  would turn the years before a move into one long trip.
- **Distance** is straight lines between the cities in the order they were photographed, ignoring steps under 50 km. It
  is a lower bound, which the user docs say.
- **A trip** is a run of photographed days at least 50 km from that year's home. A day without a location does not end
  it.
- **New people and places** are those whose first photo ever is in that year. A library's first year has none: everyone
  would be new.
- **The busiest day** counts only photos with a camera or coordinates. Files without either often got the time they were
  imported, and 140 of those would beat every real day. Without any such photo there is no busiest day.
- **Photos on the pages** are ranked: favourites, the owner's stars, not a screenshot, one a camera took, stills, somebody
  the owner named, anybody at all, then sharpness. Screenshots and sharpness are known only where Library Cleanup has
  looked. The hash of the id settles what is left, so a recap shows the same photos each time it is opened. `PhotoPicker`
  then passes over a photo that is already shown, a duplicate of one, or taken within a minute of one, as long as one of
  the best twelve is different.
- **Names on the map**: a place among the first five is named on the other side of its dot, or not at all, where its name
  would cover another name, another of the five or home. The three clients run the same cases.

### The map is drawn, not loaded

The trip map is a small outline of the land (`land.json`, Natural Earth, public domain) drawn by each client. It asks no
tile server, so opening a recap tells nobody where the photos were taken, and it works with the map turned off.

### The poster stays on the device

"Save picture" draws the picture in the browser or app. Nothing is uploaded and no share link is made.

## Where the code is

| Part    | Files                                                                                                                |
| ------- | -------------------------------------------------------------------------------------------------------------------- |
| Server  | `server/src/gallery/{controllers,services,repositories,dtos}/recap.*`, `server/src/gallery/utils/recap.ts`             |
| Web     | `web/src/lib/gallery/recap/`, route `/recaps/[recap]`; one line in the Memories page and an entry in `route.ts`        |
| iPhone  | `CoreAPI/Recaps.swift`, `CoreREST/Memories/RecapCalls.swift`, `FeatureMemories/Recap*.swift`                         |
| Android | `core/api/Recaps.kt`, `core/rest/memories/LiveRecaps.kt`, `feature/memories/Recap*.kt`                                 |

No upstream table or server file changes.

## Which versions see what

| Client                    | Server                | Result                                                                    |
| ------------------------- | --------------------- | ------------------------------------------------------------------------- |
| New web or native app     | New                   | The recaps shelf and player                                               |
| New native app            | Older Gallery         | `GET /recaps` is a 404: no shelf, everything else as before                 |
| Older Gallery app         | New                   | Never asks; nothing changes                                               |
| Stock Immich app          | New                   | Never asks; no sync type, memory type or existing field changed           |
| App that lacks a new page | Newer server          | Skips that page                                                           |
| Stock Immich server       | On a Gallery database | Nothing stored, so nothing to read or remove                               |

The Flutter app does not get recaps; the native apps replace it.

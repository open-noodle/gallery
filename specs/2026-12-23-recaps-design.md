# Year recaps

A year recap is a full-screen, page-by-page summary of last year: how many photos, which days, where, with whom, and a
poster to save at the end. It opens from a card among the memories, on the web and in both native apps.

## Decisions

### The card is a memory, the numbers are not stored

`year_recap` is a rule memory. It has the switches, the retention, the saving and the sync the other rules have, and an
app that does not know it plays its photos (up to 24, from every month in turn). Its `context` holds the year and the count.

What the pages say is counted by `GET /recaps/{year}` when the card is opened: a handful of `GROUP BY` queries over the
caller's assets. There is no table. The numbers follow each import, date fix, merge of people or deletion.

The first version had a row of recaps above the memories, one for every year and one for all time. Review of the pull
request replaced it with the card. Only the latest finished year gets one; an older recap is reached by having saved it.

### One card a year, made once

`RuleMemoryService.createYearRecaps` runs once in each nightly job, after the days. `MemoriesState.yearRecaps` records
the last year each user got a card for.

- The record is what keeps a card that was deleted, or cleaned up after `retentionDays`, from coming back.
- It is kept for each user, not for the server: a user with fewer than 10 photos of the year is asked again each night,
  so a library that is imported in March still gets its card, and so does one whose owner turns the type on later.

### Exempt from the rules about other memories

A photo is in one memory a day, and a user has at most 6 rule cards. The recap is about the whole year, so neither holds for it
(`mayOverlap` in the type's metadata): it takes no photo and no place from another memory, and none is refused because of it.

### New first

A new recap comes before every other memory until it is opened, for up to 7 days from its `showAt`; then it is sorted like
the rest. It stays in the lane for 14 days. The server orders what it sends (`newYearRecapFirst`), and each client has the
same rule for what it orders itself, with the same cases in its tests. Opening it sets the memory's `seenAt`, Immich's own
field, which nothing else writes.

### Its owner's alone

Partners and members of a Space are never sent somebody else's recap card, whatever they may see of the photos. The pages
are always counted for the caller, so the card would open their own numbers under somebody else's cover.

### The viewer passes over it

Whoever plays the memories one after another does not meet the recap: it has a player of its own, and opens from its card
or a link to it. The heart in that player saves it.

### Only the caller's own timeline

Every query starts from `RecapRepository.counted`: assets the caller owns, on the timeline, not in the trash. Nothing
archived, locked, hidden, shared by a partner or added by others to a Space is counted, so a recap never says more than
the caller's own Photos page. People are the caller's own, named and not hidden. The endpoint takes no user or Space id;
there is no authorization decision beyond the `memory.read` permission.

The caller's own photos in a Space, album or library they keep off their timeline are left out as well, by the same
`hiddenFromOwnTimeline` the timeline and the memories use. They count for nothing: not the totals, places, people,
cameras or milestones. A photo that is also in a Space on their timeline stays, as it does there.

A photo with a person the caller has hidden still counts, but is never shown as a picture, as in the memories.

### The server decides the pages

`pages` in the response lists the page names in order, chosen by `recapPages` (`server/src/gallery/utils/recap.ts`). A
page is listed only when it has something to say: no locations, no map. Fewer than 150 photos gives a short recap, and a
year with fewer than 10 gets no card. The clients draw the names they know and skip the rest, so the three show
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
| Server  | `server/src/gallery/{controllers,services,repositories,dtos}/recap.*`, `utils/recap.ts`, `services/memory-rules/year-recap.rule.ts`, `rule-memory.service.ts` |
| Web     | `web/src/lib/gallery/recap/`, route `/recaps/[id]`, by the memory's id; hooks where memories are listed or opened |
| iPhone  | `CoreAPI/Recaps.swift`, `CoreREST/Memories/RecapCalls.swift`, `FeatureMemories/Recap*.swift`                         |
| Android | `core/api/Recaps.kt`, `core/rest/memories/LiveRecaps.kt`, `feature/memories/Recap*.kt`                                 |

No upstream table changes.

## Which versions see what

| Client                    | Server                | Result                                                                                |
| ------------------------- | --------------------- | ------------------------------------------------------------------------------------- |
| New web or native app     | New                   | The card and its pages                                                                |
| New native app            | Older Gallery         | No such card is made; everything else as before                                       |
| Older Gallery app         | New                   | An ordinary memory: the title "Memory" and its photos                                 |
| Stock Immich app          | New                   | Is never sent rule memories by the sync                                               |
| App that lacks a new page | Newer server          | Skips that page                                                                       |
| Stock Immich server       | On a Gallery database | `revert-to-immich.sql` deletes rule memories, this one with them |

The Flutter app does not get the pages; the native apps replace it.

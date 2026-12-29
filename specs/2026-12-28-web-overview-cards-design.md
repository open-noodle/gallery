# Years and Months cards on web, after the native apps

**Date:** 2026-12-28
**Status:** approved on a prototype by the owner
**Branch:** `feat/web-overview-cards`, after #1628 (filter panel)

## Why

The native apps redid Years and Months in v6 (`gallery-ios/Sources/UITimeline/Overview.swift`,
`gallery-android/ui/timeline/.../overview/`). Web still showed one fixed 296 px card per period with a single photo.
This brings the apps' behaviour to web and uses the wider screen for more of each month.

## What it does

**Years.** Up to three cards across. Cover, year, count, the two most common places, and a bar for each month: its
height follows the square root of the count, its colour the month's photo. A click on the card opens Months at that
year. A click on a bar opens Months at that month and rings it for a moment.

**Months.** One month per row by default, under a year heading that stays pinned.

- Every photo edge of every month sits on one grid of columns, so rows line up whatever they hold.
- Photos are picked evenly over the days that have any, the most colourful of each share, skipping near-black and
  near-white ones and exact look-alikes.
- A card reads like a calendar: first of the month on the left, last on the right. Months themselves keep the
  timeline's order.
- A small day number on each photo; the weekday shows on hover. A click on a photo opens All at that photo and rings it.
- A month too short for the row ends in its last photo melting into a blurred copy of itself ("Glow").
- With two or more in a row, and on narrow screens, the apps' compact card (1 to 4 photos) is used. The year is on the
  card only at one month per row; elsewhere the heading above already says it.

**Size.** How many cards share a row, from one to as many as fit at 172 px. Kept per browser, separately for Years and
Months. Set by the control in the toolbar, by pinch, or by Ctrl + wheel (Safari on a Mac has its own events for a trackpad pinch). The card at the top keeps its place.

**Moving between views.** One camera zooms between Years, Months and All, after the apps' `Sink`: the card or photo that
was clicked grows into the next view, and going back the view shrinks into its card
(`web/src/lib/gallery/timeline/overview/TimelineZoom.svelte`). Reduced motion only fades.

- A still copy of the old view stays up until the new one is laid out. It takes the clicks meanwhile, because what is
  under it is not what the user sees.
- The zoom does not wait for photos. Waiting made a click feel slow with photos on S3; they come in over their colours
  instead. Cards whose photos are slow to be named open without them after 0.6 seconds.
- Opening All needs the list of days and the photos of the opened month. The view before already knows its months, so
  both are asked for at once (`early-months.ts`).
- It zooms over the page but under what floats on it: the date rail, the phone's bottom bar and the bar at the top stay
  in sight.
- The scrolling element zooms, not the page inside it: months above that finish loading change how far that page is
  scrolled.
- The memories stay still where both views show them.
- Closing a photo leaves the timeline at the height it was opened at.

**Photo size in All.** Five row heights, 100 to 420 px (56 to 220 px on phones); the middle one is Immich's and the
default. Same control, pinch and Ctrl + wheel, kept per browser (`photo-size.svelte.ts`).

- The photo under the pointer, or the one nearest the middle, keeps its height on screen. The new row height and the new
  scroll position are set in one step: applied one after the other, the list of photos to draw was made for the old
  position and the grid could stay blank.
- Thumbnails are 250 px high, so photos shown larger than that load the preview over the thumbnail (`SharpPhoto.svelte`),
  once they have been on screen for a moment.
- With filters on, the control shows where the toolbar has room.

## Approaches

1. **Load whole months and pick in the browser.** No server change, but opening Months on a large library would
   download every photo's row. Rejected.
2. **Add fields to `bucket-covers`.** Smaller API, but makes a cheap `DISTINCT ON` read pay for window functions for
   every client that only wants a cover. Rejected.
3. **A new read beside it (chosen).** `GET /timeline/bucket-highlights` returns, for the periods in view, a bounded and
   evenly spread set of photos and the top places. The browser picks from it, so a resize needs no new request.

## Server

`GET /timeline/bucket-highlights` takes the same query as `bucket-covers`, plus `limit` (1 to 100): how many photos a
period needs. It answers `{ timeBucket, places, assets: [{ id, date, ratio, thumbhash, isVideo }] }`, oldest first. It
may return up to about twice `limit`.

It adds no authorization of its own: `TimelineService` runs the same `timeBucketChecks` and `buildTimeBucketOptions` as
the other timeline reads, and the query goes through `withTimeBucketAssetFilters`, so every filter and scope applies.
`places` is empty for a shared link that hides metadata, as `city` is in `getTimeBucket`.

| Pairing                               | What it sees                                                             |
| ------------------------------------- | ------------------------------------------------------------------------ |
| New web, new server                   | The new cards                                                            |
| Web tab from before the upgrade       | The old cards; `bucket-covers` stays                                     |
| Highlights request fails              | Cards with title, count and navigation, and no photos; asked again later |
| Native, Flutter and stock Immich apps | Nothing changes                                                          |

No schema change.

**Cost.** A year can hold tens of thousands of photos, and the Years view asks for all years at once. So the query
chooses the days first and sorts only the photos of those days, and it names the places from about 3,000 photos of each
bucket (all of them when there are fewer). `withPlaces=false` skips the places; the bars ask that way. For one person
with 500,000 photos over 20 years, on Postgres 14 and 19: all years 0.4 s (1.3 s before these three), 60 months of bars
0.09 s (0.47 s), against 0.3 s for `bucket-covers` of all years.

The photos of the chosen days are looked up in a hash of those days, not joined to them. Before Postgres has counted a
new import, or with filters it misjudges, it expects a handful of photos and compares each one with every day: 9.7 s for
40,000 photos over 20 years, against 0.1 s with the lookup. A medium test forces that kind of plan and counts the rows.

## Web

New code is in `web/src/lib/gallery/timeline/overview/`:

- `overview-layout.ts`: positions of cards, headings and the photos in a row. Pure.
- `overview-picks.ts`: colours and the choice of photos. Pure.
- `overview-size.svelte.ts`: how many cards share a row.
- `TimelineOverview.svelte`, `YearCard.svelte`, `MonthCard.svelte`, `OverviewPhotoTile.svelte`: what is drawn.
- `OverviewSizeControl.svelte`, `OverviewRail.svelte`, `TimelineZoom.svelte`, `ring.ts`.
- `surroundings.ts`: the page's own background and scroller, which the pinned year has to match.

Years are summed from month buckets, so the heights of the bars need no request of their own; their colours do. `GalleryViewer` (search, folders,
memories, shared links) already holds its photos and builds the same periods from them. Search results can come by relevance;
their months are put in date order first, because a year has one heading.

Only the cards near the screen are drawn. The timeline says which part is on screen; elsewhere the overview follows the
scrolling itself, and keeps an empty place for every other card, because the page scrolls to a card by looking for it.

**The toolbar.** The size control sits at the right end of `FilterToolbar`, after the chips, so nothing else moves when
it appears. It adapts to the toolbar's own width, not the window's, because the filter panel can take a third of it:
two buttons in a narrow bar, a slider between them in a wide one, and a wider threshold while chips share the row. It
is not shown in All or while selecting. On phones the two buttons sit beside the floating Years / Months / All pill.

While filters are on, the control is hidden, on phones too: their chips need the room. The chosen size stays, and pinch
and Ctrl + wheel still work.

**With #1628.** Its `TimelineHold` keeps the old grid up on filter changes and does not watch the grouping;
`TimelineZoom` watches only the grouping. They share `holdView`.

## Not included

- Tablet layouts of the apps, and the near-black covers the apps can pick: separate changes.

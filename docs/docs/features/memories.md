# Memories

Gallery builds memory cards that bring old groups of photos back to the surface, on the web and in the mobile apps. The nightly **Generate memories** task creates them, and they show up in the memory lane on the day they are due.

## Memory types

There are three memory families:

| Type            | What it shows                                               | Title source                       |
| --------------- | ----------------------------------------------------------- | ---------------------------------- |
| **On this day** | Photos taken around the same calendar day in previous years | App-generated "N years ago" title  |
| **Birthday**    | Photos of a person taken on their past birthdays            | App-generated "Happy birthday"     |
| **Rule memory** | Server-curated sets such as recent trips and month recaps   | Server-provided title and subtitle |

On this day and each rule memory type can be enabled or disabled both globally by an admin and per user. Birthday memories have no switch. See [Generated memory controls](#generated-memory-controls) below for the full list of type keys.

Saved memories stay available after their normal display window. Hidden or deleted assets are excluded from generated memories.

## Playing a memory

On the web and in the native iOS and Android apps, a memory plays as a living collage:

- It opens with the photo from its card. After that, up to three photos share a page and arrive one after another.
- Photos taken within 20 seconds of each other, such as a burst, land in a pile of up to four.
- Videos, panoramas and photos of unknown size have a page to themselves.

The brightest photo is the current one. The caption, the heart, sharing and **View in timeline** always mean that one. With
reduced motion turned on for your device, photos fade in and piles lie straight.

To see photos one at a time instead, turn off **Living collage**. On the web it is in `Account Settings > App Settings`, in
the iOS app under `Settings > Photo Viewer`, in the Android app under `Settings > Asset Viewer`. Each device has its own switch.

### Music

Each memory starts with a loop picked to suit it from what kind of memory it is, when the photos were taken and how bright
and colorful they are. A birthday gets something festive, for example, and photos from many years ago something slower.
This happens on your device.

Some loops belong to a day or a season. They play by themselves on memories whose photos are all from that day (Christmas,
New Year, Halloween and Valentine's Day), and on season recaps, beach memories and snow memories. The one for the Fourth of
July plays only if your device is set to the United States and the photos were taken in a time zone used there.

The note button changes it: keep **Picked for each memory**, choose one loop for all memories, use a song of your own, or
choose **No music**. More loops are under **Holidays** and **Seasons**. The choice is remembered on that device, separately from the one for [recaps](#recaps). In the iOS and
Android apps, memories stay silent if another app is already playing, unless you have chosen their music before.

## Birthday memories

Birthday memories use the upstream memory type, so stock upstream apps show them too. They are generated for every named, visible person or pet in your own people with a birthday set, from the year after they were born.

- The card appears 3 days before the birthday and stays until the end of the day.
- It holds photos of that person taken on their past birthdays: up to 5 per year and 25 in total. With more than 25 birthdays on record, it takes one photo from each of 25 random ones.
- A 29 February birthday is celebrated on 28 February in other years.
- A birthday with no photos taken on it gets no card.

Birthday memories cannot be turned off by type. The birthday cards earlier Gallery versions made (on the day only, photos from any date) stay until retention removes them.

## Recent trip memories

Recent trip memories look for a place that stands out from your recent baseline.

The rule compares the last 30 days of location clusters with the preceding 90 days:

- Gallery first infers a likely home location from the baseline period.
- A trip candidate needs at least 7 photos across at least 2 days.
- The place must be outside the likely home country, or in a different city within the home country.
- If the home location is ambiguous, Gallery skips the rule instead of guessing.
- The same place has a 30-day cooldown so a long trip does not create repeated cards every night.

Trip memories are titled **Recent trip to City, Country** or **Recent trip to Country**. The subtitle shows the number of photos and days in the trip window.

Because a trip surfaces at most once per place every 30 days, the card stays in the memory lane for several days rather than the single day it was generated on: 3 days for a short trip, up to 7 for a longer one.

### Trip photo curation

Trip memories show a few representative photos instead of every near-duplicate burst:

- Photos taken within 2 minutes of the previous selected photo are collapsed.
- Small trips keep up to 6 representative photos.
- Medium trips use 7 or 8 photos depending on day and photo count.
- Long trips use up to 10 photos and preserve coverage across the trip window.

## Recaps

A recap plays the story of a year, page by page: how many photos you took, your busiest day and longest streak, where you
went, who you were with, the cameras you used and more, with a poster to save at the end. **All time** does the same for
your whole library.

Find them at the top of the **Memories** page, on the web and in the native apps. Every year with at least 10 photos has one,
including all past years, and there is nothing to generate first: a recap is counted when you open it, so it is always
up to date.

- Recaps count your own photos and videos on the timeline. Archived, locked and trashed items are left out, and so is
  everything partners and Shared Spaces share with you.
- Your own photos in a Space or album that you hide from your timeline are left out too. Photos of a person you have
  hidden are counted but never shown.
- A page appears only when there is something to show. The map needs photos with locations, and the pages about people
  need [named people](/features/facial-recognition). A year with fewer than 150 photos gets a shorter recap.
- **Home** is the city you photographed on the most days that year. Distances are straight lines between the places in
  your photos, so the real ones are longer.
- Photos dated 1 January 1970 or 1904, or in the future, are left out, because that is what a camera with a wrong clock
  writes.
- The poster is drawn on your device. Nothing is uploaded or shared until you do it.

Tap the right side for the next page and the left side to go back; press and hold to pause.

A recap starts with music, and the pages turn on the beat. The note button at the top changes it: there are 16 loops, all
made for Gallery and some of them folded away under **Holidays** and **Seasons**, or choose **No music**. Your choice is remembered on that device. In the iOS and Android apps, a recap
stays silent if another app is already playing, unless you have chosen its music before.

You can also use a song of your own: choose **Your own song** and pick a music file from the device. It stays on that
device and is not uploaded. With **No music**, whatever another app is playing, such as Spotify or Apple Music, keeps
playing under the recap. Gallery cannot play songs from streaming services itself.

## Nightly generation

The **Generate memories** nightly task creates both classic **On this day** memories and rule memories.

Rule memories run only through the current day and are capped at 6 rule-generated cards visible per user per day. If one rule fails for a user, Gallery logs the failure and continues evaluating the remaining users and rules where possible.

You can enable, disable, or reschedule this task from **Administration → Settings → Nightly Tasks**. The same setting is exposed as `nightlyTasks.generateMemories` in the [config file](/install/config-file).

Suggested collages and other [creations](/features/create#creations) are made at the end of the same task.

## Generated memory controls

You can browse retained memories from **Memories** in the Library section of the web sidebar. The page shows all retained generated memories, grouped by the date they were shown. It has local search and an **All/Saved** filter. Opening a card uses the same full-screen memory viewer as the daily memory lane.

### Memory types you can turn on or off

Every memory type is controlled at two independent layers:

- **Admin availability** is a global per-type switch, set by the admin. A type that is disabled here is never generated for anyone and disappears from every user's settings.
- The **per-user toggle** lets each user decide whether they personally receive any type the admin leaves available.

A user receives a memory type only when it is **both** globally available **and** enabled in that user's own settings.

The built-in types each have a stable key used in configuration:

| Type key              | Setting label           | Controls                                                                      |
| --------------------- | ----------------------- | ----------------------------------------------------------------------------- |
| `on_this_day`         | On this day             | "N years ago" photo memories                                                  |
| `recent_trip`         | Recent trips            | Recent trip rule memories                                                     |
| `month_recap`         | This month              | A past year's photos from this calendar month, shown early in the month       |
| `favorites_throwback` | Favorite moments        | Your favorite photos from this calendar month in a past year                  |
| `on_this_day_place`   | On this day, in a place | This date across two or more past years, when those days cluster in one place |
| `season_recap`        | Season recap            | A past meteorological season, shown when the new season begins                |
| `people_together`     | People together         | Two people or pets often photographed together in a past year                 |
| `video_moments`       | Video moments           | Videos you filmed in this month of a past year                                |
| `trip_anniversary`    | Trip anniversaries      | A past trip resurfaced on the anniversary of the day it began                 |
| `themed`              | Themes                  | Photo themes like sunsets, food, and beach days, found automatically          |
| `person_throwback`    | Times with someone      | A warm chapter with someone who has not appeared in your photos for a while   |

All default to **on**.

`themed` (Themes) also needs [Smart Search](/features/searching) enabled: it matches photos to a rotating monthly theme (sunsets, food, beach days, etc.) via CLIP embeddings. If smart search is off or the machine learning service is unavailable, Gallery skips the rule for that night. It does not raise an error.

Two of these types are tunable in **Administration → Settings → Memories**, or via the [config file](/install/config-file):

- **Theme match threshold** (`memories.themeMaxDistance`, default `0.75`): how close a photo must be to the month's theme. This is a text-to-image CLIP distance, so it is much larger than a face-matching threshold; values under `0.5` usually yield no themed memories at all.
- **Person throwback dormancy** (`memories.personThrowbackDormancyMonths`, default `6`): how long someone must be absent from your photos before `person_throwback` can resurface them.

### When each type appears

Most generated types are anchored to a day of the month, and a type only generates on its own day, so a new server does not produce all of them right away. Dates are evaluated in UTC.

Once created, a memory stays in the memory lane on the home page for its visibility window. After the window closes the memory is kept and stays browsable under **Memories** in the Library sidebar; it just stops appearing on the home page.

| Type key              | Generated on                                       | Stays in the memory lane for |
| --------------------- | -------------------------------------------------- | ---------------------------- |
| `on_this_day`         | every day                                          | 1 day                        |
| `recent_trip`         | every day                                          | 3–7 days, matching the trip  |
| `on_this_day_place`   | every day                                          | 1 day                        |
| `trip_anniversary`    | every day (the anniversary of a past trip's start) | 3–7 days, matching the trip  |
| `month_recap`         | the 1st                                            | 7 days                       |
| `video_moments`       | the 8th                                            | 5 days                       |
| `person_throwback`    | the 13th                                           | 7 days                       |
| `favorites_throwback` | the 15th                                           | 7 days                       |
| `people_together`     | the 20th                                           | 7 days                       |
| `themed`              | the 22nd                                           | 5 days                       |
| `season_recap`        | the 1st of March, June, September, and December    | 10 days                      |

A type generates a memory only when your library has enough matching photos for it, so a qualifying day does not guarantee a card. The cap of 6 rule memories per day also applies, and it counts memories still inside their window from earlier days: when more qualify than there is room for, the highest-scoring cards win and the rest are skipped. **On this day** memories are not part of that cap.

`on_this_day_place` is deliberately narrow, because it sits on top of what `on_this_day` already shows. A year counts towards it only if that year has at least 4 photos on this date and at least 60% of that year's geotagged photos for the day are in one place, and the memory is only created when **two or more** years qualify for the same place. One year in one city is what the plain **On this day** card already shows, so naming the city would add nothing. Two years in one place is something no other memory type tells you. The result is a single card covering all the qualifying years ("11 photos from 2021 and 2023"), with its photos drawn evenly from each year rather than from whichever year you shot most.

Because it then describes the same days as the plain **On this day** cards, it replaces them: for each year it covers at least 75% of that year's photos for the day, that year's plain card is removed instead of sitting next to it holding the same photos. Below 75% that year's plain card is kept, because the place card only holds photos from the one dominant city and dropping it would hide the rest of that day. This is decided per year, so one card can replace one of its years and leave another. A **saved** memory is never replaced, and only newly generated memories are affected. Any duplicate pair already in your library stays until it ages out under `memories.retentionDays`.

### Per-user toggles

Each user manages their own memory types from **Account Settings → Features → Memories**. Below the master memory switch, a toggle appears for every memory type the admin has made available. Turning one off:

- stops new memories of that type from being generated for that user, and
- immediately hides that user's existing **unsaved** memories of that type from the memory lane and the Memories page.

Saved memories are always kept and shown, even after their type is later disabled.

### Admin settings

You configure global memory availability and retention from **Administration → Settings → Memories**. If you run Gallery with a [config file](/install/config-file), the settings page is read-only and these values must be changed in the config file instead. Per-user toggles are stored per user and stay user-controlled even when a config file is in use: the config file only sets which types are globally available.

| Setting                  | Default | Behavior                                                                                                               |
| ------------------------ | ------- | ---------------------------------------------------------------------------------------------------------------------- |
| `memories.retentionDays` | `365`   | Number of days to keep unsaved generated memory records. Set to `0` to keep memory records forever.                    |
| `memories.types`         | `{}`    | Per-type global availability map (`{ "<type key>": true \| false }`). Omitted keys default to on (see the keys above). |

Disabling a type globally (for example `"recent_trip": false`) stops generation for everyone, removes the type from every user's settings, and immediately hides existing **unsaved** memories of that type. Saved memories are exempt.

Memory retention only removes unsaved memory records. Saved memories are kept regardless of age. Cleanup uses the memory display date (`showAt`) when available, otherwise it uses the memory creation date. Cleanup still removes links to hidden, archived, or deleted assets even when `memories.retentionDays` is `0`.

The per-type switches only control which memory types are generated and shown. The global `nightlyTasks.generateMemories` setting controls whether the nightly task runs at all. Turn it off and no generated memory type is produced, whatever the per-type and per-user settings say.

#### Legacy `birthday` / `recentTrips` fields

Earlier versions exposed two booleans, `memories.birthday` and `memories.recentTrips`. `memories.recentTrips` is **deprecated but still honored** for back-compat as an alias of `memories.types["recent_trip"]`. `memories.birthday` is still accepted but ignored, because birthday memories no longer have a switch.

Resolution precedence per type is: an explicit `types[key]` wins, otherwise the legacy boolean is used, otherwise the type defaults to on. Prefer the `types` map for new configuration, since it also covers `on_this_day`, which the legacy fields could not control.

Example config-file override that keeps trips, turns off **On this day**, and keeps memory records forever:

```json
{
  "memories": {
    "retentionDays": 0,
    "types": {
      "on_this_day": false,
      "recent_trip": true
    }
  }
}
```

## API behavior

The memory API exposes rule memories with:

- `type: "rule"`
- a flexible `data` object containing the rule id, dedupe key, title, optional subtitle, score, and rule context
- top-level `title` and `subtitle` fields for clients that render server-defined memory labels

Classic **On this day** memories still require `data.year`. Existing clients keep working, and new server-curated memory types can carry their own display metadata.

# Memories over the years, and at random

Five memory rules that look at the whole library. Before them every rule but `recent_trip`, `person_throwback` and
`trip_anniversary` showed one past year of the current date, month or season, so a library met the same few shapes again
and again, and most of it was never shown.

## The rules

| Key                 | Runs on  | Stays  | Shows                                                                 | Needs                                                    |
| ------------------- | -------- | ------ | --------------------------------------------------------------------- | -------------------------------------------------------- |
| `person_over_years` | the 4th  | 4 days | one person or pet, 16 to 30 photos spread over every year they are in | 12 photos in 3 years, a name, not hidden                 |
| `place_over_years`  | the 10th | 3 days | one city, 16 to 30 photos spread over the years it was visited        | 3 years with 4 photos each, not home, not everyday       |
| `back_in_the_day`   | the 27th | 5 days | the fullest 7 days of one month at least 5 years ago                  | 10 photos in that week                                   |
| `random_day`        | Tuesday  | 2 days | one day more than a year ago                                          | 8 photos, more than 7 days from today's date             |
| `random_place`      | Friday   | 3 days | one city, the year with the most photos there                         | 8 photos, no visit for 12 months, not home, not everyday |

They are ordinary rules in `server/src/gallery/services/memory-rules/`: on by default like the others, with an admin
switch and a user switch, and nothing new is stored.

## Decisions

**Random means a seeded shuffle.** `shuffleBySeed` orders the candidates by a hash of the user, the date and the
candidate. The nightly job may evaluate a day twice; it then picks the same thing, and a rule can be tested. Users do not
share an order.

**Months have the same chance in `back_in_the_day`, not photos.** Weighting by photos would show the last phone's
years and never the first camera's.

**A person and a place come back once a year; the others not while their memory exists.** The dedupe key of the first
two ends in the target year, because the set grows. A day, a week or a random place that has been shown is not new the
second time. The memory row is the only record of what was shown, so any of the five can return once its row is deleted,
by the user or by `memories.retentionDays`. Remembering longer would need new storage.

**Every year has a photo, and next year's card has other photos.** A card "over the years" has 16 photos and grows to one
a year when there are more years, up to 30, as `season_recap` has. Beyond 30 years the years are spread evenly and the
first and the last always stay. Past years do not change, so a fixed choice would bring the same photos back every year:
within a year the photos are picked by `shuffleBySeed` with the user, the person or place and the target year.

**The most photographed person first, not a random one.** The rule runs twelve times a year. Starting from the top, the
people who matter are shown before the year is over.

**Pets count as people.** They are named the same way. This is also idea 10 of the roadmap.

**Home and everyday places are left out** with the trip rules' `inferHome`. "Everyday" is more than 20 days a year with
photos: the town of work is not a place to remember. When home is unclear the place rules are silent, as `recent_trip` is.

**`random_day` keeps 7 days away from today's date**, in any year, because `on_this_day` shows those.

**The daily cap goes from 6 to 8.** It counts the cards visible on a day, so a card that stays holds a slot. In the worst
case three calendar windows overlap (`season_recap`, `month_recap`, `person_over_years`), one weekly card is up, and
`recent_trip` and `trip_anniversary` can start on any day: six cards that stay. Two slots remain for the one-day rules.

## What each pairing sees

The server sends the rule's key and its facts (name, city, years, count), and each client writes the words.

| Client            | Server | Result                                                                    |
| ----------------- | ------ | ------------------------------------------------------------------------- |
| new               | new    | the new titles                                                            |
| older Gallery app | new    | the card, with the generic title that app has for a rule it does not know |
| new               | older  | nothing new: that server has no such memories                             |
| stock Immich      | new    | no rule memories, as before (`syncedMemoryTypes`)                         |

An admin's config file that names one of the new keys is read by an older server as before: keys it does not know are
ignored.

## What comes next

- **Recaps**: every past year and all time, with statistics. Counted when opened, so the years before Gallery was
  installed are there from the first day and nothing has to be backfilled. It needs an endpoint and a page, so it is a
  change of its own.
- **Living collage**: the memory player.

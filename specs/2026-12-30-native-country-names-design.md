# Country names in the app's language (iOS and Android)

**Status:** approved · **Scope:** both native apps · **Issue:** #825 (web: #1331)

## Problem

The apps show countries in English in every language: "Germany" in a Hungarian app. The server stores the English name of a photo's country
(`asset_exif.country`) and never its code, so no translation key can fix it. The web app shows them in the reader's language since #1331; its known
limits name the apps as the follow-up.

## Change

As on the web: only what is shown changes. The apps look the stored name up in a table of 252 names, get the country's code, and ask the system
(`Locale`) for its name in the app's language.

- **Shown:** the Places tile and its list, the filter in the search field, what typing suggests, recent searches, the country under a city in Places, a
  photo's place in its details, the title of a trip's memory, and on iOS the map's list, its VoiceOver labels and Library Cleanup's details.
- **Found by both names:** "Németország" and "Germany" find the same country, in the search, in Places and on the map.
- **Sorted** by the name shown, where the list is sorted by name.
- **Unchanged:** filters, saved searches and everything sent to the server keep the stored name. In English the stored name is shown, as now. A name the
  table does not have is shown as it is. Cities and states stay in their stored language.

## How

- `CountryNames` in the core model of each app (`:core:model`, `CoreModel`) holds the table and two pure functions of a text and a locale: a country's
  name as shown, and the server's "Kyoto, Japan" in a memory's title with its country as shown. The names of a language are looked up once and kept.
- Search's model has no strings. An option or a token that is a country says so with a new kind of `WidgetText`, `country`, and the screen puts it in words.
  Where the model matches or sorts, the screen hands it the function.

## Why not the country's code from the server

#1331 weighed it: a side table, a migration with a backfill, and new fields in several answers, and for countries it gives nothing that the name does not.
The stored names are a fixed list (GeoNames' `countryInfo.txt`), so the lookup is exact.

## Risks

- A geodata update could rename a country. It then shows in English until the three tables (web, iOS, Android) have the new name; never a wrong country.
- Two entries are states that no longer exist (Netherlands Antilles, Serbia and Montenegro). Systems word them differently. They hardly occur, and nothing
  depends on the wording.

## Tests

`gallery-android/fixtures/country_names/country_names.json` has the table, taken from the web's, and the cases, and both apps run it: every name has a
translation, unknown and English names stay, labels of trips. Tests of search, Places and the details cover showing, finding by both names, sorting, and
that the filter keeps the stored name.

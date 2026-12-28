# Loops for holidays and seasons

Eleven more loops for recaps and memories, next to the five of `2026-12-23-recap-music-design.md`. They are folded away in
the list, and some of them play by themselves on memories they belong to.

## Decisions

### Folded away

A list of sixteen hides the five that always fit. The new ones are under **Holidays** and **Seasons**, closed at first. A
closed group that holds the chosen loop names it and is open the next time the list is. The groups come from `set` in
`tracks.json`, so the three apps cannot disagree.

### When one plays by itself

Only on memories, never on a recap: a recap begins with "Big Finish" as before. These are more points in the same rules
(`memory-music.ts`, `MemoryTrack.swift`, `MemoryTrack.kt`), and the shared cases cover each of them.

| Loop           | Points                                                          |
| -------------- | --------------------------------------------------------------- |
| Sleigh Bells   | 9: every photo is from 24, 25 or 26 December                    |
| Midnight       | 9: every photo is from 31 December or 1 January                 |
| Full Moon      | 9: every photo is from 31 October                               |
| Love Letter    | 9: every photo is from 14 February                              |
| Main Street    | 9: every photo is from 4 July, and the United States (below)    |
| First Bloom    | 5: a season recap of spring                                     |
| Long Days      | 5: a season recap of summer, or the beach theme                 |
| Falling Leaves | 5: a season recap of autumn                                     |
| First Frost    | 5: a season recap of winter, or the snow theme                  |
| Candlelight    | never: Silent Night is a hymn, so somebody has to choose it     |
| Amber Waves    | never: the same, for a song about a country                     |

- **Every photo, not most.** A trip over Christmas is a trip. The day is the wall clock where the photo was taken.
- **A birthday goes first**, so it has 10 points: a birthday on Christmas Day is a birthday.
- **Nothing for "December".** Not everyone keeps these days, and a month of bells is a lot even for those who do.

### The Fourth of July

It is a holiday in one country. A memory does not say where it was taken: the server sends no place with it, and asking for
one would need a new field that older servers lack. Two things each app knows stand in for it: the device is set to the
region US, and each photo's wall clock is four to ten hours behind UTC, as it is from Puerto Rico to Hawaii. A photo that
does not know its time zone counts as not American. Somebody from the United States who spends the day in Canada or Peru
still hears it; the other way round, nobody else does.

### Seasons follow the server's words

The server names a season recap by the northern half of the world, and the loop follows the title it gave. There is no
theme for blossom or coloured leaves, so First Bloom and Falling Leaves play on season recaps only.

### Pages turn on the beat of a waltz too

`tracks.json` also has `beats`, after how many a page may turn: two, or three in a waltz. Before, it was a sixteenth of the
loop, which is right only for eight bars of four.

### Where the tunes are from

`web/src/lib/gallery/recap/MUSIC.md` lists them. Six are old enough to be in the public domain, played in arrangements of
our own; the rest were written for Gallery. `tools/recap-music/` renders all of them.

## Size

The new files are 2.8 MB. The apps carry all of them; the web loads one when it is chosen.

## Which versions see what

Nothing reaches the server and no response changes. An app from before keeps its five loops. A choice is kept by its id on
one device, so an id an older app does not know can only be met after going back to it, and is then "No music".

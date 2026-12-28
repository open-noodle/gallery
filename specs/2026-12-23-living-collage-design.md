# Living collage: how a memory plays

A memory used to show its photos one after another, each alone. Now photos share pages, photos of one moment lie in a
pile, and music that suits the memory plays under it. It is the default in the web, iPhone and Android players. It builds
on `2026-12-23-recap-music-design.md` for the loops.

## Decisions

### One current photo, as before

The player still has one current photo. A page is only how the photos around it are drawn: the places of a page fill one
after another, and the last one to arrive is the current one. So the progress bars, the counter, the caption, links to a
photo, the heart, share, "view in timeline" and "remove photo from memory" keep working and it is always clear which
photo they mean. A collage as a unit of its own would have needed a way to pick a photo out of it for each of these.

The places of photos that have not arrived show their blurred thumbhash. Photos that have arrived are a little darker
than the current one. A step back takes the last photo away again.

A photo that is about to be joined by another on its page takes half the usual time.

### Which photos share a page

Pure rules over size, time and whether it is a video (`collage.ts`, `MemoryCollage.swift`, `MemoryCollage.kt`):

- The first photo is alone. It is the picture of the card, and the player grows out of the card.
- Videos, very wide or tall photos (over 2.4 to 1) and photos of unknown size are alone.
- Photos of the same orientation taken at most 20 seconds after each other are one moment: a pile of up to four.
- The rest go three, two, one to a page, over and over.

Time decides what is "similar", not the search embeddings. Those stay on the server, need machine learning to be on, and
would need a new response field that older servers lack. Time works offline, with every server, and finds bursts, which
is most of what looks alike. Comparing embeddings on the server can be added later without changing the players' pages.

### Where they go

For two or three photos there are a few fixed layouts. The page takes the one that cuts the least off the photo it cuts
the most, so an upright phone and a wide screen show the same page differently. Photos are cut around their middle.

### The music is picked by plain rules

Points for each loop from what every client already has: the kind of memory, its rule and theme, the hours and years the
photos were taken, the number of videos, and how light and colourful the photos are (the first bytes of the thumbhash).
Holidays and seasons are in `2026-12-24-holiday-loops-design.md`.
Most points win and a fixed order decides a draw. No model, no request, and the same answer in every app.

| Loop         | Gets points for                                                                  |
| ------------ | -------------------------------------------------------------------------------- |
| Daylight     | trips and places, mountains, photos by day, light photos                         |
| Slow Sunday  | eight years ago or more, sunsets and food, soft colours                          |
| Paper Stars  | one person over time                                                             |
| Neon         | city at night, photos by night, dark photos                                      |
| Big Finish   | birthdays, people together, videos                                               |

The music button offers the same choices as a recap plus "Picked for each memory", which is the default and names the
loop it picked. The choice is kept per device and apart from the recaps': somebody may want music in one of them
only. As in a recap, music nobody chose does not start while another app plays, and the iPhone's silent switch counts.
A video of a memory plays without sound unless it is unmuted; then the music pauses for it.

### It can be turned off

**Living collage** is a switch of each device, on by default: in the App settings on the web, in the photo viewer's
settings in the apps. Off, every photo is a page of its own, so the player is the one from before with the same music.
It is not kept with the account: it is about a screen and a taste, like the other settings of the viewer, and needs
nothing from the server, so it works with every version of it. The apps read it when a memory is opened.

### Less motion

With reduced motion the photos of a page do not slide or turn: they fade in at their places, and a pile lies straight.
VoiceOver and TalkBack read the current photo, as before.

### One set of cases

`gallery-android/fixtures/memory_collage/memory_collage.json` holds cases for the pages, the places and the music. The web
app, the iPhone app and the Android app run them all.

## Which versions see what

Nothing reaches the server and no response changes. An older app shows the photos one after another, with the same
memories. A new app shows collages with every server, stock Immich included; a rule or theme it does not know adds no
points. The Flutter app is unchanged.

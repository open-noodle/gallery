# Flipbooks: a burst that moves

A flipbook is one more kind of [creation](2026-12-24-creations-design.md): the photos of a burst, shown one after another
and saved as an animated GIF. There is a ready-made rule for it, and people can use it in their own.

## Decisions

### Only for bursts

Photos taken within seconds of each other show the same thing moving. Those of a trip or a person do not, and flicker. So
`flipbook` goes with `burst` only, on the server (`recipeProblem`) and in the forms (`makesFor`). It takes 5 to 10 photos,
spread over the burst.

A burst is what one camera took within 15 seconds, with no more than 3 seconds between two photos (`findBurst`). Both limits came
from a real library: files that were imported together have times as close as a burst, and became a flipbook of unrelated
photos. They name no camera, and go on for longer. What the photos show is not compared.

Each photo stands for 0.4 seconds, on the card and in the file. At 0.14 seconds, as it was first, it looked frantic.

It plays forwards and then backwards. Where a loop starts over, the picture would otherwise jump.

### A GIF

It loops by itself, everywhere it is sent to, and the server has made thumbnails of GIFs and played them since long before.
A video would be smaller but opens with a player and a sound button. Animated WebP and AVIF cannot be written by an iPhone
or by an Android app without a library.

The cost is 256 colors and a large file. The longer side is 800 pixels, which gives 2 to 5 MB for ten photos. All photos
share one palette, and the pattern that hides the missing colors stays in place. A palette for every photo would flicker.

### One writer in three languages

Browsers and Android have no GIF encoder. The one we wrote is about 200 lines (`gif.ts`): count the colors, split them into
256 groups, look up every pixel, compress. It uses whole numbers only, so the web and both apps write the same bytes, and
`fixtures/creations` checks that. iOS could write GIFs itself, but would choose other colors for the same flipbook.

The web test reads the file back with the browser's own decoder, so a misunderstanding of the format cannot pass.

### Who wants less motion

With reduced motion turned on, a flipbook stands still on its card and page. What is saved moves all the same.

### The Android app did not play GIFs

Its viewer showed the first picture of any animated file. A saved flipbook would have looked broken, so the viewer plays them
now, as the web and the iPhone app do.

## Which versions see what

`flipbook` is a new value of `CreationMake`. An app that does not know it leaves the suggestion and the rule out. A saved
flipbook is an ordinary GIF for every client.

A server that goes back to a version without flipbooks may find some in its tables. Kinds it does not know are now left
out of the list, the rules and the nightly job, so this holds for every later kind too.

## Upstream files

None on the server and the web.

## Later

- Moving the photos of a handheld burst on top of each other, so only what really moved does.

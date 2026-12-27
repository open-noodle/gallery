# Collages in memories

Date: 2026-12-26. Replaces the "living collage" of 2026-12-23 (piles, photos that arrive one by one, music), which was turned down in
review: it was busy, it cropped too much, and nobody could tell which photo a button was about.

## What it does

A memory shows one photo after another. Now and then two or three share a slide, all at once and at full brightness. A slide is one
step: one tap, one mark in the progress bar, and as long as one photo.

## Which photos share a slide

Web, iOS and Android have the same rules and run the same cases (`gallery-android/fixtures/memory_collage`).

- At least three singles come before each collage. The first photo of the memory, the one on its card, is one of them, so a card
  always opens into its own photo.
- Then the next three photos are tried, then the next two. The order never changes.
- None may be a video, of unknown size, or beyond 2.4:1.
- Neighbours must be more than 20 seconds apart. Photos of one moment look alike.
- The layout has to keep at least 80 % of every photo. If none does, the next photo is a single.

A layout is a tree of rows and columns, sized by the photos' own ratios. Such a layout has one shape in which nothing is cropped.
Stretched to the screen it crops the same share off every photo, so one number decides, and no photo pays for another.

In the apps the photos share the screen without its foot, the strip with the buttons and the writing (80 points on iOS, 92 dp above the
bar on Android). The buttons lay on the lower photos before. Layouts are measured against the shape above
the strip. On a phone held sideways that shape is flatter, so three upright photos no longer fit there.
The web has its buttons on each photo and uses the whole slide.

The slides depend on the screen's shape. They are worked out again when a window is resized or a phone is turned, and the photo that
was seen stays on screen. Slides that do not depend on it would either crop more or leave bars.

## Buttons

There is no current photo on a collage.

- Web: a photo that is pointed at or focused has its own heart, menu and timeline link. Where nothing can hover they are always there.
  The memory's own heart and menu are not on a collage: they lay on one of the photos and looked like that photo's. The single photos
  around it have them.
- Apps: the heart, share and timeline buttons first show thumbnails of the photos on the slide. The memory waits. A tap beside the
  thumbnails only closes them. After a heart they stay, to show it and for the next one.
- The thumbnails grow out of the button that was pressed, with a spring, and go back into it. Nothing appears at once. With reduced
  motion they only fade.
- The caption has the day, or from which day to which, and no city.

## Setting

"Collages in memories", per device, on by default. It is about looks, not about who can see or do something. Off, every photo has a
slide of its own, as before.

## Nothing on the server

No table, no endpoint, no new field. The year recap has pages of its own and is not affected.

## Left out

- Music: a pull request of its own, off by default, once there are better loops.
- Choosing by faces, so that none is cropped. A collage may still cut up to a fifth off a photo's edges.

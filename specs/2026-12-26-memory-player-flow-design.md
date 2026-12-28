# How the memory player moves

Date: 2026-12-26. For the iOS and Android apps. The reviewer asked for a player that flows like the ones people know, so it was
compared with Photos on iOS 27.3 (in the simulator, playing a day as a film) and with Google Photos (a recording from an iPhone).

## What the two do, and what we do

| | Photos, iOS 27.3 | Google Photos | Here |
| --- | --- | --- | --- |
| The next photo by itself | a cut or a fade | a cut | a fade |
| A swipe to the next photo | slides, with a gap | slides, with a gap | iOS the same; on Android a swipe changes the memory |
| Around a photo | its colors | a blurred copy of it | a blurred copy of it, a little darker |
| Marks and close button | hidden until a tap | gone after two seconds, back on a touch | as Google Photos |
| Buttons below | hidden until a tap | always there | always there |
| A tap | shows the controls | next or previous photo | next or previous photo |

Where the two differ we follow Google Photos: a tap was already a step here, and the buttons below are the only sign of what can be done.

## Around a photo

The thumbhash, stretched to the screen, at 75 % over the photo's own color. It is on the device before the photo and is
already a blur. At more than 75 % a white title on a white photo falls below a contrast of 3 to 1. A photo without a
thumbhash has its color alone, as before. A collage has the first photo's below it.

## Marks and buttons above

- They go after two seconds in which it played and nothing was touched, and come back at once with any touch or key.
- They stay while it is paused, held or covered, while the choices of a collage are open, and while VoiceOver, Switch Control or TalkBack
  is on. On Android the system may also ask for longer.
- The next photo does not bring them back. Another memory does.
- A tap where they were, while they are gone, only brings them back. Somebody who wants to close would otherwise go back a photo.
  Everywhere else a tap is a step, as always.

## Left out

- The web. Its player is a page with a bar of its own, not a full screen.
- The closing collage and the cut-out shapes of Google Photos.

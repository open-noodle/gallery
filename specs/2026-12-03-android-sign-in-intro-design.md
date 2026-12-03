# Native Android app: the sign-in intro ("Bloom")

The first thing anyone sees of Noodle Gallery is the sign-in page. The owner wants it to feel alive, fancy, artistic and
luxurious, with the logo animating into the page. Approved on 2026-12-03 from a web prototype (kept in the session scratchpad,
not in the repo), after two rounds: Bloom chosen over a tilted photo wall and an ivory "unfurl"; the app's own font, not a serif;
no tagline.

## What it looks like

- Always dark, whatever the theme: a deep near-black with a faint violet lift towards the top (`#17131D` at 50%/30% fading to
  `#0B0A0D` and `#060508` at the edges), a fine moving film grain over everything (about 7% opacity, stepping 6 times a second).
- The logo's five petals, in the logo's own colours. Their light stays behind as five large soft discs of those colours, very
  low opacity (about 28%, blended additively), drifting slowly around the logo for as long as the page is open.
- Under the logo, "Noodle Gallery" in the app's title style (Roboto bold, tight tracking, about 40 sp), ivory `#F6F1E7`.
- At the bottom: the server field (translucent white 5% fill, 1 dp hairline at 12%, 18 dp corners, label above the value),
  Continue (full width, 56 dp pill, ivory gradient `#F6F1E7` to `#E4DCCB` with near-black text, a light sheen sweeping across
  every 5 s), then "More options" and "Try the demo", and the version, faint, at the very bottom.
- The other steps (password, OAuth, change password) keep the same backdrop, the logo small at the top, and their own content.

## How it moves (times from the page appearing)

| From | Lasting | What |
| --- | --- | --- |
| 150 ms + 90 ms per petal | 1500 ms | each petal flies in from its own side (bottom, left, top, upper right, right), spinning a little under a turn each way and growing from 40%, then locks into place |
| 150 ms | 2100 ms | the whole logo turns from -200° to rest |
| 1400 ms | 1600 ms | a soft ring in the five colours flares out from the logo and fades |
| 1500 ms + 80 ms each | 2600 ms | the five colour discs grow out of the logo and settle around it, then drift for ever (14 to 21 s each way) |
| 2300 ms | 1200 ms | the logo rises to its place above the name, at 62% of its size |
| 2900 ms + 55 ms per letter | 1000 ms | the name's letters rise a little, sharpen out of a blur and fade in |
| 3300 ms + 110 ms each | 900 ms | the field, Continue and the links rise 22 dp and fade in |
| 3600 ms | for ever | the logo turns once a minute |

Easing: an expo-out (`cubic-bezier(.16,1,.3,1)`) for arrivals, ease-in-out (`.65,0,.35,1`) for the rise.

- The full intro plays once per launch of the sign-in page. Coming back to the address step from the password step does not
  replay it, and a signed-out session ("sign in again") plays only the last part (the name and form) with the logo already
  in place.
- Reduced motion: everything in its final place at once, no drift, no turning, no sheen; the grain is still.
- Typing: the logo and name move up and shrink so the field and Continue stay above the keyboard; the drift keeps going.
- Wide windows (tablets, phone landscape): the logo, light and name fill the start pane; the form sits in the end pane.
- Taps during the intro go through: the form can be used as soon as it is on screen, and touching the screen before then
  finishes the intro at once.

## Exceptions to the design language

This page is the brand's, not a page of the app, so it is dark in every theme and its main button is ivory rather than the
theme's primary. Its colours live in `ui/design` (a `Brand` palette beside `OnPhoto`), so screens still hold no colour
literals. Everything else follows the design language: `MainButton` (with the brand colours), `QuietButton`, `Problem`,
`Confirm`, `RoundButton`.

## Cost

It runs only while signed out. The light is drawn as radial gradients, not blurs, and the grain is one small tiled texture,
so it stays cheap on the oldest supported phones; the page is held to the transition budget (no frame over 33 ms in the
intro).

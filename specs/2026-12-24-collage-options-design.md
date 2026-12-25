# More ways to change a collage

**Date:** 2026-12-24. Extends `2026-12-23-create-design.md`.

People who tried the collage maker asked for control over the title (where, how large) and for less ordinary layouts.

## What was added

- **Title:** below, above, or anywhere on the page; size, four fonts, any color.
- **Layouts:** slanted, centerpiece, steps, big and strip, bubbles, after the six there were.
- **Lines of a grid** can be pulled to change the size of the photos beside them.
- **Any background color.**

## Decisions

- **Everything new in the design is optional.** `CollageDesign` without the new fields draws exactly what it drew before,
  so creations and the phone apps' shared cases keep their result.
- **A title above or below has a band of its own; a free one has none.** The band grows with the letters, up to 22% of
  the page, and the letters shrink to fit it. A title on the photos leaves them the whole page. Dragging the title makes
  it free, so there is nothing to choose first.
- **Automatic color** is black or white by the background in a band, and white with a soft shadow on photos.
- **A line is known by where it was made** (`x50`, `y33`), so the grids stay one table of parts and moved lines are a
  small map beside it. A line moves every edge that is on it. A photo keeps at least 15% of the page each way. Moved
  lines are forgotten with another layout or number of photos, because they are other lines.
- **Lines hide while a photo is selected**, so dragging a photo never catches one.
- **A slanted photo is an `outline` of four corners.** Its box is what the photo is cropped to and dragged in.
- **Layouts are never suggested** beyond the three grids: they are a taste, not a better fit.
- **Fonts:** the app's two bundled ones, and a serif and a handwriting from the device. Bundling more would add to every
  page load for a font few choose, and what is saved is a picture.

## In the iPhone and Android apps

Both apps have the same options. Their geometry replays the web's cases (`gallery-android/fixtures/collage/collage.json`),
which now also cover the lines, the title's place and the five layouts. Decisions:

- **The collage stays in view above its controls**, and beside them on a tablet or a phone that lies. Before, it scrolled
  away, so a change of its colors or title could not be seen.
- **Dragging the title or a line works like on the web.** With VoiceOver and TalkBack a line is adjusted like a slider,
  and the title is moved by scrolling it.
- **Fonts are the device's**, so letters differ a little between iPhone, Android and web. The saved picture is one file.
- **Any color:** iPhone uses the system's color picker. Android has none, so the app has three sliders for hue,
  saturation and brightness.
- **On Android an open collage is saved with the page's state.** The new fields have defaults that draw what was drawn
  before, so one that an earlier version saved can still be read.

## Not in this change

Looks, stickers and drawing on a collage. They share their code with the photo editor and come with it.

Looks, stickers and drawing on a collage: see `2026-12-24-collage-looks-markup-design.md`.

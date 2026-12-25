# Looks, drawing and stickers on a collage

**Date:** 2026-12-24. Extends `2026-12-24-collage-options-design.md` and `2026-12-24-markup-design.md`.

People who tried the collage maker asked for the editor's colors, stickers and drawing there too.

## One set of tools, two things to draw on

`MarkupTools` draws on a `MarkupTarget`, which owns the marks, their history, the view and the part of it that can be
seen. The editor's target is the photo (`editor-markup.svelte.ts`), a collage's is its page (`CollageMarkup`). The
layer, the panel and the signature take the tools as a property. So a new tool is in both places at once.

- **A page is a photo that is not turned, mirrored or straightened.** Marks are parts of the page and thicknesses are
  thousandths of its long edge, so what is drawn on screen lands in the same place in the saved picture.
- **No magnifier on a collage.** It shows the pixels of one photo; a page has several, and paper.
- **Drawing has its own undo.** The rest of a collage has none, and mixing them would take back a layout with a line.
- **Marks belong to the page, not to a photo.** They stay where they are when photos or the layout change, as something
  stuck on paper would.

## Looks

- A look is for every photo, or for the selected one. A photo's own look wins, also "Original", so one photo in color
  among black and white ones takes two taps. Choosing a look for all of them drops the ones of single photos. A photo
  that is added later gets the shared look.
- The look is worked out on the part of the photo its frame shows, at the size it is drawn in. So a vignette follows the
  frame, and nothing larger than the page is ever calculated. The last result of each photo is kept, because the page is
  drawn again for every small move of one of them.
- The arithmetic is `adjustPixels`, which the server's renderer matches, so a look is the same here and in the editor.

## Stickers

- **A sticker is a text mark of one emoji** (`isSticker`). The server, the stored marks and older editors need nothing
  new: an editor that does not know stickers shows it as text.
- **It is saved as a picture**, like all ink, so everyone sees the emoji of the device that placed it.
- **The list is Unicode's** (`emoji.ts`, 43 KB, loaded when the stickers are opened). Emoji the device cannot draw are
  left out. Names are English only: Unicode's translations are far larger than the rest of the editor.
- An emoji sits high on its line, so its box and its place are worked out from what is really drawn.
- Texts and stickers have a corner to pull, since size is what people change about them most.

## In the iPhone and Android apps

The apps do the same, with one shared module each: `UIEditing` on iPhone and `ui:editing` on Android. It holds the drawing
tools, the sticker sheet and the row of looks, and both the photo editor and the collage maker are made of them. The page or
the photo is a `MarkupPage` on Android; on iPhone the tools are told where they draw.

- **One list of emoji for all three.** The apps' lists are generated from the web's, with the same names, groups and skin tones.
  `gallery-android/fixtures/stickers/stickers.json` holds the web, iPhone and Android to the same answers.
- **Android colors the whole photo once** and lays the vignette over the frame while drawing, on screen and in the saved
  picture alike. So moving a photo in its frame works nothing out again. A test compares it with `AdjustPixels`.
- **A large emoji is a picture on Android**, since its text drawing gives up on letters beyond a certain size.
- The stickers used last and the skin tone stay on the device, beside the signature.
- After Android ended the app in the background, the looks and the drawing are still there, the way back through undo is not.
  Of a very large drawing only the marks drawn first are kept, since Android ends an app that keeps too much.
  What a version without looks kept can still be read.

## Not in this change

Uploaded stickers, drawn stickers and lenses.

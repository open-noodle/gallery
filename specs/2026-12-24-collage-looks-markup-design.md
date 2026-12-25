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

## Not in this change

Uploaded stickers, drawn stickers and lenses. The iPhone and Android apps.

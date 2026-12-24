# Portuguese for the navigation and the library menu

**Status:** implemented · **Scope:** strings (`i18n/gallery/`) · **Issue:** part of #1457

## Problem

With the app in Portuguese, Immich's own text is translated and Gallery's is English. Both meet in the places used most: the
bottom navigation reads "Biblioteca", "Pesquisar", "Albums", "Spaces", "Collections".

## Why

Gallery maintains its own text in nine languages, and Portuguese is not one of them. What is missing falls back to English.

## Change

The bottom navigation, the menu of the library, the tabs of the timeline and the count of photos on its cards are translated for
`pt` and `pt_BR`: 20 strings each.
Words Immich already has are taken from its files ("Álbuns", "Biblioteca", "Memórias", "linha do tempo").

Portuguese does not become a tenth maintained language, and the rest of Gallery's text stays English. Maintaining it means about
2,500 strings now and every new one after, which is the maintainer's decision; the issue stays open for it. A string changed
later in English has to be changed here too, as with the four Portuguese strings that were there before.

## Tests

`node i18n/gallery/merge.mjs --check` and `i18n/gallery/merge.test.mjs`. The translations have not been read by a native speaker.

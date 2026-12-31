# Hungarian grammar around the Gallery name

**Status:** implemented · **Scope:** branding (`branding/scripts/apply-branding.sh`), Hungarian only

## Problem

`patch_i18n` puts "Noodle Gallery" in the place of "Immich" in every translation. The words around the name stay, and in Hungarian some
of them depend on how it sounds:

- **The article:** "az" before a vowel, "a" before a consonant. "az Immich" became "az Noodle Gallery".
- **Endings:** "Immich-et" became "Noodle Gallery-et" instead of "Noodle Galleryt". "Immich" also takes its endings with a hyphen, "Gallery"
  without one.

46 texts were affected, among them the title of the about page ("Az Noodle Gallery-ről").

## Change

After the name is swapped, `fix_hungarian_grammar` runs on `hu.json`:

| Before | After |
| --- | --- |
| az / Az Noodle Gallery | a / A Noodle Gallery |
| Noodle Gallery-et, -en, -csel | Noodle Galleryt, Galleryn, Galleryvel |
| Noodle Gallery-ben, -ről, -nek, … | Noodle Galleryben, Galleryről, Gallerynek, … |
| Noodle Gallery-szerver | unchanged, a compound |

A rule rather than corrected texts in `overrides-hu.json`: an override hides later improvements of Immich's translation, and a new text would have
the same mistake again.

The rules are about this name, which starts with a consonant and ends in a vowel. Another name needs its own.

## Tests

`branding/scripts/test-i18n-branding.sh` checks the rules on single sentences, among them an "az" that belongs to another word ("az új Noodle
Gallery"), and that no Hungarian text of the real bundle has the old article or ending.

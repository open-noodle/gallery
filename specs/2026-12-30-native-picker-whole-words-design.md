# Whole words in the search's lists (iOS and Android)

**Status:** approved · **Scope:** both native apps

## Problem

In the lists of the search (places, years, tags, cameras) a row holds a name, its count and, for a country or a year, "Cities ▾" or "Months ▾". The count and
the button take the width they need and the name gets the rest. With large text the rest is narrower than a word, and the name breaks inside it: at 200 % on a
360 dp phone "Germany" is drawn as "Germ / any", and in Hungarian, where "Cities" is a longer word, as "Ge / rm / an / y". A long word such as
"Bosznia-Hercegovina" would break at the normal size too.

## Change

Where the longest word of a name does not fit beside the count and the button, these go under the name, at the row's end. The name then has the whole width.

- It is decided for each row, from the text itself, not from a text size. Every row whose words fit looks as before, also one whose name takes two lines.
- The count, the button and ✓ stay in their columns, so the rows still line up.
- Nothing else changes: the same parts, the same order for TalkBack and VoiceOver, the same taps.

## How

**Android:** the rows are `ActionRow`s. It gets `keepsWords`, off by default, and only the lists of the search set it. A small layout measures the longest word
and then places the end beside or under the name. A word is what stands between spaces: Android does not break a line after a hyphen here, although the text's
own smallest width says that it does.

**iOS:** the rows broke in the same way, and at the largest sizes the counts broke too ("1,7 / 55"). `WordsLine` draws a name with its count, and `BesideOrUnder`, a
SwiftUI `Layout`, places the two. The words are measured as hidden texts in the name's own font; the system says where a line may break, so a hyphen and Chinese
characters are places to break. The name with its count is a button and "Cities" another, so they are placed one after the other: first "Cities" goes under the
row, and only where the name does not fit beside its count either, the count goes under the name.

## Why not something else

- **"…" at the end of the name:** at large text "Ger…" says less than a broken word.
- **Hide the word "Cities" and keep the arrow:** it gives room for a few letters, not for a long name, and says less.
- **Always put the count under the name at large text:** short names have room beside it, and the list would get longer for nothing.

## Known limit

A word wider than the whole row still breaks: "Bosznia-Hercegovina", Hungarian for Bosnia and Herzegovina, at 200 % on a 360 dp phone.

## Tests

Android: tests of the row (beside while the words fit, under where one would break, a word with a hyphen) and one that opens the places at 200 % and reads the
lines the names are drawn in. The pictures of the lists did not change.

iOS: tests of the words, and of the row's height at the widths where its parts just fit and just do not. The lists were looked at in the simulator in English and
Hungarian, at the normal size and three accessibility sizes.

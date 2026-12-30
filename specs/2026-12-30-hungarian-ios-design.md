# Hungarian for the iOS app

**Status:** implemented · **Scope:** strings (`i18n/gallery/hu.json`) · **Discussion:** #1705

## Problem

The iOS app shares most of its texts with the Android app, and #1733 translates those. The ones only iOS has would stay English: backup with iCloud, access to
the photos, the picture cache, the permission questions and the widgets.

## Change

The 231 texts of the overlay that only the iOS app reads are in Hungarian.

- The words are those of #1733.
- What belongs to the iPhone has Apple's Hungarian name: "Nemrég törölt" (Recently Deleted), "Alacsony fogyasztású mód" (Low Power Mode), "Alacsony adatforgalmú
  mód" (Low Data Mode), "Appfrissítés a háttérben" (Background App Refresh), "Élő szöveg" (Live Text).
- Texts about deleting and about permissions say exactly what the English says.

## Tests

`StringsTests` renders a Hungarian text of the overlay. It also parses every text of every language.

# iOS: Done ends the description

**Status:** implemented · **Scope:** iOS (`gallery-ios/`) · **Issue:** #1471

## Problem

In a photo's details, the keyboard for the description shows a Done key. It adds a new line instead of ending the edit, and
nothing else closes the keyboard.

## Why

The description is a `TextField` that grows downwards (`axis: .vertical`). SwiftUI labels its Return key as asked, but such a
field takes Return for a new line and never submits.

## Change

- **Done ends the edit** (`DescriptionPart`). The field knows the key by the one line it adds, takes that line out again and gives
  up the focus, which saves, as leaving the field always has. The rule is a function of its own (`endedByReturn`).
- **Pulling the details down** puts the keyboard away, which saves too.

A new line can no longer be typed on iOS. The Android app and the key's own label already say so. Lines that are there, or are
pasted among other text, stay.

A Done button above the keyboard, with Return left for new lines, was the other way. It would have made iOS differ from Android
and kept a Return key for a text that is mostly one line.

## Only iOS

Android's field ends the edit with its Done key. No server call, string or stored value changes, so every pairing of app and
server versions behaves as before.

## Tests

- `PhotoEditsTests`: what counts as Done and what does not, such as pasted lines, a line taken out, or a word the keyboard
  corrects with the same key.
- `DetailsPartsTests` (simulator): Return in the field ends the edit, saves once and adds no line.

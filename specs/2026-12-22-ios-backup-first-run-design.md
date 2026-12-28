# One clear step on the iOS app's first backup page

**Status:** implemented · **Scope:** `gallery-ios/` only

## Problem

Before backup is set up, the page ends in two controls, and neither looks like the thing to do:

- "What to back up", the only one that works, is a plain grey row without even a chevron.
- "Turn on backup" is a large button, but disabled.

## Why

"Turn on backup" could never be pressed there. `say` answers `.notSetUp`, which shows this page, only while no album is chosen,
and the button was disabled for as long as no album was chosen. With one chosen `say` answers `.off`, and `StatusView` takes
over with a "Turn on backup" of its own.

## Change

- `FirstRunView` ends in one main button, "Choose what to back up" (`backup_choose`), in place of the row, its footer and the
  disabled button. It opens the same page of albums.
- Where the app may not read any photos it is left out: there are no albums to choose from, and allowing access is the step to
  take. With access to some photos it is shown.
- Turning backup on is unchanged, on the page that follows.

No new strings.

## Android

No change. Its page for the same case (`Case.NotSetUp` in `StatusScreen.kt`) already ends in this one button, with the same
words, and "Not now" under it. iOS has the ✕ of the sheet for that.

## Tests

`SayTests` now holds the order: no album chosen gives `.notSetUp` and the choice of albums; one chosen gives `.off` and turning
backup on. The page itself was looked at in the simulator over stand-in data: without access, with no album and with one.

# Readable words on the iOS app's main buttons

**Status:** implemented · **Scope:** `gallery-ios/`; in `gallery-android/` a test only · **Issue:** #1482

## Problem

In the dark theme the main buttons have white words on a light fill. With the standard accent (indigo, `#ACCBFA`) that is
about 1.6 : 1, where WCAG AA asks for 4.5 : 1. All ten accents are light in the dark theme, so all ten have it.

## Why

`button(.main)` in `UIDesign/Style.swift` is `.glassProminent` with the accent as its tint and names no colour for the words.
The system then draws them white, whatever the tint.

## Change

- `button(.main)` gives its words `Color.on(rgb:)` of the accent: black or white, whichever can be read on it. The app already
  uses it for chips and badges on the accent.
- It sets the accent as its own tint too, so that the fill and the words cannot come from two different colours.
- A disabled button keeps the grey it had.
- `button(.main, tint:)` is for a main button with a colour of its own. Cleanup's Keep, Favorite and Trash use it and look as
  before.
- The sign-in pages set dark words on their ivory buttons by hand, in four places. The button now does it, so those are gone.
  The words there go from `#0B0A0D` to black.

The light theme looks as before: its accents are dark and the words stay white.

## Android

The app has no such fault and is not changed. Its buttons take their words from Material's `onPrimary`, which belongs to the
fill. Measured in pictures of the real `MainButton` (Robolectric), all ten presets: 7.7 : 1 or more in dark, 6.4 : 1 or more in
light. `ThemeTest` held other pairs of the scheme to 4.5 : 1, but not this one; now it does.

## Tests

`UIDesignTests/ContrastTests` holds `Color.on(rgb:)` to 4.5 : 1 on all ten accents, in light and in dark. It tests the choice of
colour, not the drawn button: that was compared in screenshots, before and after, in both themes, enabled and disabled.

## Not included

White on Cleanup's green Keep button is below 4.5 : 1 as well. It is the system's green and was so before.

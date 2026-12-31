# Two texts of the iOS app that say something false

**Status:** implemented · **Scope:** iOS app, strings

## Problem

- **Settings → Preferences → Navigation bar:** the help under the pages says that Photos and Search always stay, and that Library opens from the account picture
  when it is not in the bar. The tabs have been called Library and Collections since, so the text names one tab that does not exist and says the opposite about the
  other.
- **A photo's details:** a photo that is only on the phone reads "Not backed up yet / Also on this device". There is no other place it could also be in.

Both are so in every language.

## Change

- The help names Library and Collections. The first two sentences are those of the Android app's text (`setting_nav_bar_fixed`), which was already right; the rest, on
  how to drag a page, stays.
- The details say "Only on this device" for a photo the server does not have. "Also on this device" stays for one it has. A photo that is in iCloud still says so.

The Android app has neither problem: its text is right, and its details do not say where else a photo is.

## Tests

`theNavigationBarsHelpNamesTheTabsAsTheyAre` (every maintained language) and `whereAPhotoIs`, both seen failing first.

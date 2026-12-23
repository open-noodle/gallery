# The date in the viewer opens the details

Discussion #1426, part 2. In both native apps the date and time over a photo (with the place on iOS) open the photo's details
when tapped, as in most photo apps. The Details button, the menu entry and the pull upwards stay as they are.

## Before

- **iOS:** the glass pill was left out of the bars' hit testing, so a tap on it fell through to the photo: the bars went away,
  or, with "tap to navigate", the page turned.
- **Android:** two lines of text in the top bar that nothing listened to.

## Behaviour

- Given the bars are shown, when the date is tapped, then the details open exactly as from the Details button. The bars do not
  toggle and the page does not turn, also with "tap to navigate".
- It works wherever the date shows: the timeline, an album, the trash, the locked folder, read-only mode, offline. The details
  can be pulled up in all of these already, and what may be edited in them keeps its own rules.
- It looks as before.
- VoiceOver and TalkBack still read it as a heading with the date, the time and the place. It is now also a button, whose
  action is called "Details" (`details`, an existing string).
- The target is at least 46 pt high on iOS and 48 dp on Android.

## How

- **iOS** (`FeatureViewer/Chrome.swift`): a clear `UIButton` fills the glass. It has to be a control, since the viewer's own tap,
  double tap and pull leave a touch alone only over a `UIControl` (`ViewerController.gestureRecognizer(_:shouldReceive:)`). A pull
  that begins on the pill therefore no longer moves the photo, as with the buttons beside it.
- **Android** (`feature/viewer/ViewerChrome.kt`): the column is clickable and calls the `onDetails` the menu's entry calls.

No server call, setting or string is added. The Flutter app is not changed.

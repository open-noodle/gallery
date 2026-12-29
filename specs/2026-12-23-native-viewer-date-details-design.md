# The date in the iOS viewer opens the details

Discussion #1426, part 2. On iPhone and iPad the date, the time and the place over a photo open the photo's details when tapped.
The Details button, the menu entry and the pull upwards stay as they are.

**iOS only, on purpose.** Android is left as it is: we found nothing that shows that the photo apps people know there, Google Photos
or Samsung Gallery, open the details from the date. There the date is plain text and a tap on it does nothing. The Details entry
and the pull upwards open the details, as before.

## Before

The glass pill was left out of the bars' hit testing, so a tap on it fell through to the photo: the bars went away, or, with "tap
to navigate", the page turned.

## Behaviour

- Given the bars are shown, when the date is tapped, then the details open exactly as from the Details button. The bars do not
  toggle and the page does not turn, also with "tap to navigate".
- It works wherever the date shows: the timeline, an album, the trash, the locked folder, read-only mode, offline. The details
  can be pulled up in all of these already, and what may be edited in them keeps its own rules.
- It looks as before.
- VoiceOver still reads it as a heading with the date, the time and the place. It is now also a button, whose
  hint is "Details" (`details`, an existing string).
- The target is at least 46 pt high.

## How

In `FeatureViewer/Chrome.swift`, a clear `UIButton` fills the glass. It has to be a control, since the viewer's own tap, double tap
and pull leave a touch alone only over a `UIControl` (`ViewerController.gestureRecognizer(_:shouldReceive:)`). A pull that begins on
the pill therefore no longer moves the photo, as with the buttons beside it.

No server call, setting or string is added. The Flutter app is not changed.

# People on a space's bar

Discussion #1425, part 1. On the native apps, a space's people open from a button on the bar of the space's page, beside Add
photos. Where that button has no room, further down in the space, the "..." menu has them.

## Before

People was an entry of the "..." menu only. The iOS page said that adding photos is the one action on the bar and that everything
else is in the menu, after the Flutter app's `space_detail_kebab.widget.dart`. This departs from that on purpose: looking for
somebody is a common reason to open a space, also for a viewer, who has no Add photos button and so had nothing on the bar for it.
The Flutter app and the web are not changed.

## Rule

- The People button stands first on the bar. It opens the space's people, as the menu entry did.
- It has the menu entry's gate. Every member has it, viewers too, with the server or without. It is hidden where face recognition is
  off for the space, in read-only mode, while the viewer's role is not known, and where the app has no such page.
- It is there while the space's cover is. Once the cover has scrolled by, the bar says the name, and the button leaves its room to
  it. It goes exactly when the name comes, in Years and Months too, and is back at the top. A space without photos has no cover to
  scroll: the button stays.
- While the space is searched it is not on the bar either, which has the search's count.
- Whenever the button is not there, People is an entry of the "..." menu, and only then: always one way in, never two. One value
  decides both (`peopleOnBar` on iOS, `headerShown` on Android), so they cannot disagree.
- While photos are selected the bar is the selection's, as before.

| | bar, left to right |
| --- | --- |
| iOS, on the cover | People, Add photos, "..." |
| iOS, past the cover or searching | Add photos, "..." with People |
| Android, on the cover | People, Search, Add photos, "..." |
| Android, past the cover or searching | Search, Add photos, "..." with People |

The icons are the ones the menu had, and the label is `people`. No string, setting or endpoint is added, so nothing changes with an
older server or app.

## Room

On an iPhone SE a long name was cut after a few letters beside the three buttons. As the button is there only while the bar has no
name to say, the name has the room it had before. The button is the first one, so the others do not move when it goes.

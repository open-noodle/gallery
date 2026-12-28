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
  it. It goes when the name comes, in Years and Months too, and is back at the top. A space without photos has no cover to
  scroll: the button stays.
- It comes and goes while the name takes or gives back its room, and the other buttons end where they stand without it. How
  the change looks, with and without reduced motion, is each system's (see Motion). It goes where the name comes, but comes back
  only once the cover is 24 points (dp) further back in view, so that a finger resting at the edge does not make it blink. In
  between the menu has the people.
- While the space is searched it is not on the bar either, which has the search's count. On iOS it leaves as Search is tapped, and
  the back button stays where it is (see Search opens).
- Whenever the button is not there, People is an entry of the "..." menu, and only then: always one way in, never two. One value
  decides both (`showsPeopleOnBar` on iOS, `headerShown` on Android), so they cannot disagree.
- While photos are selected the bar is the selection's, as before.

|                                      | bar, left to right                    |
| ------------------------------------ | ------------------------------------- |
| iOS, on the cover                    | People, Add photos, "..."             |
| iOS, past the cover or searching     | Add photos, "..." with People         |
| Android, on the cover                | People, Search, Add photos, "..."     |
| Android, past the cover or searching | Search, Add photos, "..." with People |

The icons are the ones the menu had, and the label is `people`. No string, setting or endpoint is added, so nothing changes with an
older server or app.

## Room

On an iPhone SE a long name was cut after a few letters beside the three buttons. As the button is there only while the bar has no
name to say, the name has the room it had before. The button is the first one, so the
others stand in the same places with and without it.

## Motion

|                | iOS                                                                                                                                                                                                                              | Android                                                                                                                                                                                    |
| -------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Change         | `withAnimation` on `peopleOnBar`: the system's bar fades the button and resizes its glass with it. On the way the glass swells and the other two buttons shift by a few points, then settle. This is the system's own transition | `AnimatedVisibility` with `MotionPolicy.fade` and `movement` of `Duration.Base`, as long as the cover's own fade: the button fades where it stands and the other buttons keep their places |
| Reduced motion | no animation is asked for: the button and the glass change at once, without a fade. An animated change, however short, makes the system's bar slide the button and resize the glass                                              | the room is given back or taken at once (`movement` snaps), with a short fade                                                                                                              |
| No blink       | `CoverEdge.isPast(_:was:)`                                                                                                                                                                                                       | `BACK` in `PhotosPage`                                                                                                                                                                     |

## Search opens (iOS)

The keyboard is made in the moment search opens and holds up what the app draws, the bar's own change too, which came late and all
at once. So `BarButtonExit` moves the button and the glass it shares on Core Animation, over the bar's own layers, until the bar has
caught up. The other buttons stand still. With reduced motion the button goes at once. What it does not find in the bar is left to the
system's own change, as before.

The page's back button ends the search first, as before. It used to give its place to one of the app's own, which was drawn anew as
search opened and showed. Now it stays, and `SearchBack` only gives it another action. The stack's swipes back are off meanwhile; a page opened with the zoom keeps its own edge swipe, as before.

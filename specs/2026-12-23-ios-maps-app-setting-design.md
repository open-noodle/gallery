# The maps app a photo's place opens in, on iOS

Discussion #1426, part 1. On iPhone and iPad the button under a photo's place always led to Apple Maps. A setting now chooses
between Apple Maps and Google Maps.

## Rule

- There is one button, in a photo's details and in the location editor. It opens the chosen app and names it: "Open in Apple Maps"
  or "Open in Google Maps".
- The choice is in Settings, Photo Viewer, under Location. It is kept per device, as the other settings of the viewer are.
- Apple Maps is the default, so nothing changes for who does not choose. A value this version does not know reads as Apple Maps.
- Nothing is sent before a tap.

One button and a setting, rather than a button for each app: whoever uses one maps app uses it every time.

## Google Maps

The address is `https://www.google.com/maps/search/?api=1&query=<latitude>%2C<longitude>`, from Google's Maps URLs. It needs no
key. It is a universal link: iOS opens it in the Google Maps app where that is installed, and in the browser otherwise. So the app
does not ask whether Google Maps is there, which would need `LSApplicationQueriesSchemes` and `canOpenURL`, and the setting offers
both apps always. The decimals are written as for Apple Maps, never as `1e-05`.

## iOS only

Android gives the place to the system as a `geo:` address. The user's default maps app opens, or the system asks which, so the
choice is there already. iOS has no such address. The web and the Flutter app are not changed.

No string or endpoint is added: both labels are in the overlay in its ten languages, and an older server makes no difference.

## Not verified by a test

The unit tests check the addresses and the setting. That the universal link opens the app has to be seen on an iPhone with Google
Maps, and the browser on one without.

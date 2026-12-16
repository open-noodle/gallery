# Play Store Location Disclosure Design

## Context

Google Play rejected the Android app for an inadequate prominent disclosure under the User Data policy. The rejection says the in-app disclosure does not disclose the usage of accessed or collected location data.

The mobile app currently requests Android location permissions in two visible flows:

- Map/current-location features call `MapUtils.checkPermAndGetLocation()` before reading the device's current location.
- Automatic endpoint switching asks for foreground and background location permission so Android allows the app to read the current Wi-Fi network name.

Both flows already show an in-app dialog before requesting permission, but the wording is not explicit enough for Play review. The map copy says location permission is needed, but does not clearly disclose precise current location access or how it is used. The networking dialogs explain Wi-Fi-name access, but the consent UI only offers a grant action and no clear decline action.

## Goal

Make Android location disclosures clear, prominent, and immediately actionable before each runtime permission request.

The disclosure should tell users:

- The app accesses device location data.
- Whether the use is current/precise location or background location.
- Why the data is used in the feature.
- That the request happens only after an affirmative user action.

## Design

Keep the existing location-dependent features and update their permission flows.

For map/current-location requests:

- Update the map permission disclosure text to explicitly say Noodle Gallery accesses the device's precise current location.
- State that the location is used to center the map and show assets from the current area.
- Keep the existing cancel and allow actions. The app should only call `Geolocator.requestPermission()` if the user taps the allow action.

For automatic endpoint switching:

- Add a cancel/decline action to the foreground and background location disclosure dialogs.
- Update foreground disclosure copy to say precise location permission is used to read the current Wi-Fi network name for automatic server switching.
- Update background disclosure copy to say background location permission lets the app continue reading the Wi-Fi network name while automatic server switching runs in the background.
- Keep the existing behavior of opening app settings if background permission is denied after an explicit request.

## Scope

In scope:

- `i18n/en.json`
- Generated mobile localization files
- `mobile/lib/presentation/widgets/map/map_utils.dart`
- `mobile/lib/utils/map_utils.dart`
- `mobile/lib/widgets/settings/networking_settings/networking_settings.dart`
- Focused mobile tests for disclosure copy and consent behavior where practical

Out of scope:

- Removing any Android location permission from the manifest
- Reworking automatic endpoint switching
- Changing server, web, or iOS behavior
- Rewriting the privacy policy or Play Console data safety form

## Testing

Use focused Flutter tests first:

- Verify the map disclosure contains explicit location-data usage wording.
- Verify the networking disclosure dialog has both decline and grant actions.
- Verify declining the networking disclosure does not request permission.

Then run targeted mobile tests and Dart analysis if feasible in the worktree.

## Risks

Google Play policy review is ultimately manual and may flag other screens or Play Console metadata. This change addresses the in-app prominent disclosure issue identified in the rejection, but the Play Console Data safety form and privacy policy should still match the app's actual location access.

## Revision 2026-12-16: second rejection, native Android app

Google Play rejected the native Android app (`gallery-android`, released 2026-12-14 under the same package id `de.opennoodle.gallery`) with the same finding: "The in-app Prominent Disclosure does not disclose the usage of accessed or collected Location data." The reviewer's screenshot shows Settings → Networking → automatic URL switching: the "Location permission" dialog, Android's permission prompt, then the "Background location permission" dialog. The map and backup-intro disclosures were not flagged.

The copy above was still built around the permission ("Android requires precise location permission so …", "uses background location permission so …"). It never said that the app collects location data, and the background dialog did not say that the access continues when the app is closed. Google's guidance for a prominent disclosure, and its template for background location, ask for exactly that: "[app] collects location data to enable [feature] even when the app is closed or not in use."

Both dialogs now open with that sentence:

- **Foreground** (`location_permission_content`): collects location data to enable automatic server switching; Android only gives an app the Wi-Fi network name when it has location access; the name selects the server's local address; if background location is also allowed this continues even when the app is closed or not in use. It names the background use before the first runtime request, so the reviewer sees it before Android's own prompt.
- **Background** (`background_location_permission_content`): collects location data to enable automatic server switching even when the app is closed or not in use, for example during background backup; reads only the Wi-Fi network name.
- Both end with what happens to the data: the Wi-Fi network name is saved only on this device; the location is not stored, sent to the server or shared.

The keys are shared, so the Flutter app gets the same text. English ships from `branding/i18n/overrides-en.json` (it overrides `en.json` at build time), so that file changes with the overlay. `location_permission_content_ios` (the iOS app) is unchanged: App Store review has no equivalent requirement, and iOS asks for the location only while the app is in use.

The copy is pinned by `mobile/test/policy/location_disclosure_copy_test.dart` and `gallery-android/ui/design/src/test/kotlin/de/opennoodle/gallery/ui/design/strings/DisclosureCopyTest.kt`, which now also require the two Chinese locales.

## Revision 2026-12-16 (later): every permission request

Play rejected the native Android app again after #1445 ("accesses the BACKGROUND_LOCATION permission without a prominent disclosure", "check all areas of your app"). The networking dialogs were already fixed; the remaining requests either had copy that did not follow the template or asked Android with no disclosure at all. Because the app declares `ACCESS_BACKGROUND_LOCATION`, a reviewer treats any location prompt as part of that finding.

- **Map, "locate me"** (`map_no_location_permission_content`, `map_location_service_disabled_content`): now "Noodle Gallery collects location data to center the map and show photos and videos from your current area, only while you use the map and never in the background", and ends with the same handling sentence as the networking dialogs. It asks for the foreground only, and says so.
- **Backup, place in photos** (`ACCESS_MEDIA_LOCATION`, `backup_intro_location_text`): says Gallery collects the location saved in photos and videos, for a complete backup, also while backup runs in the background, and that it goes only to the user's server.
- **Backup, photos** (`backup_intro_photos_text`): says what is read, for the timeline and for backup, also in the background.
- **No request without a disclosure.** The backup introduction's pages were the disclosure, but the same requests were also made straight from the backup status page (the problem cards' fix buttons), backup options (notifications) and Settings → On this device ("Grant permission"). `rememberPermissions` now shows a dialog with the introduction's title and text first, and asks Android only on its affirmative button; closing or cancelling asks nothing. The introduction passes `disclosed = true`. On this device shows the photos disclosure before its request.

Pinned by `DisclosureCopyTest.kt` (map words, and the two backup texts in the nine kept locales) and `location_disclosure_copy_test.dart`. The keys are shared, so the Flutter and iOS apps show the new copy; iOS has no equivalent review rule and is otherwise unchanged.

## Revision 2026-12-16 (third): the map dialog

Play rejected build 29956925 ("does not disclose the usage of accessed or collected Location data"), found from a photo's details → map → my location. The dialog was titled "Location Permission denied" (upstream's title, shown before anything was asked), its button said "Yes", and it said the map never uses the location in the background while the app declares `ACCESS_BACKGROUND_LOCATION` without naming that use.

Both native apps now use their own keys: `map_location_disclosure_title` ("Location data for the map"), `map_location_disclosure_content` (collects location data to enable "my location" on the map; only on this device, only while open, never in the background; not stored, sent or shared), and on Android `map_location_disclosure_background`, the app's one background use (automatic server switching, only if turned on, even when the app is closed or not in use). The buttons say "Allow location" or "Open settings"; location services off adds `map_location_disclosure_services_off`. iOS shows the same title, text and button without the background paragraph. The Flutter app keeps the upstream keys.

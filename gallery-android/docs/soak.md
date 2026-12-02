# The soak

Slice 11 ends with two weeks on the owner's phone. Until it has passed, no release deletes a file of a device (spec 10). It is not
run by anybody but the owner.

## Pinned build

One build, made from one commit, for the whole two weeks: `GALLERY_ANDROID_VERSION_NAME=0.9.0-$(git rev-parse --short=11 HEAD)
./gradlew :app:assembleRelease -Pgallery.control`. It is the release as it ships, plus a receiver that only adb can talk to
(`ControlReceiver`), for `tools/soak-report`. Note the commit here when it begins. Stage 2 goes on meanwhile on its own builds; the
phone keeps this one. **A change of behaviour in sync, device index or upload means another build, and the two weeks begin anew.**
`tools/soak-report` sees the version change and counts from there.

Commit: *(filled in when it begins)*

## Before

1. The nightly random runs of the week before are green (`-Pruns`, `gallery-android-nightly.yml`), and so is `tools/offline-day.py`.
2. A backup of the server exists. The soak only adds to the account; a backup is the way back if a claim here is wrong.
3. Install the pinned build, sign in with the real account, choose **the same albums as in the Flutter app**, grant photos,
   photo location and notifications. Do not turn backup on yet.
4. `tools/compare-flutter.sh export.sqlite`: checksums and choices equal the Flutter app's, or each difference is explained.
5. Turn the Flutter app's backup **off** and note the time. Turn this one's on. Leave battery settings as they are: exempting the app
   would test something nobody has.
6. Run Verify once from both apps' point of view: `tools/soak-report take`. Missing has to equal what waits.

## Two weeks

- Use the phone as always. Every day, with the phone connected and unlocked: `tools/soak-report take`. Not more than two days apart.
- Do these once each, and note when: a day offline (4.12); a trip to another time zone, or the clock's zone changed for a day; a
  reboot; force stop and two photos before opening it again; "Stop" in the Task Manager; the app not opened for three days; a video of
  over 1 GB; an edit of a photo that was backed up; a photo deleted on the phone; a photo deleted on the server; the server off for a
  night; mobile data only for a day.
- Nothing is repaired by hand. A photo that does not arrive is the result.

## Passed

`tools/soak-report show` says PASSED: fourteen days of one build, reports never more than two days apart, every Verify complete with
nothing missing that was not said to wait, nothing waiting at the end, no crash, no hang. And the owner's own look: the server's photo
count for the two weeks equals the phone's, and no photo is there twice.

If it says NOT PASSED: keep `build/soak/log.jsonl` and the app's log (Settings, Logs, Share), fix with a test that fails first, and begin anew.

## Afterwards

Turn the Flutter app's backup on again, or leave it: the checksum prevents duplicates either way. Uninstall nothing before the logs
are kept.

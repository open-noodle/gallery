# A night on battery

What no emulator shows: a real phone, unplugged, asleep. The pinned preview (`de.opennoodle.gallery.preview`, a release build as it
ships plus a receiver only the shell can talk to) backs up one folder of generated files to a throwaway server on the Mac. Nothing
else of the phone is read, changed or uploaded; no setting is touched.

## In the evening

1. Phone and Mac on the same Wi-Fi, the phone plugged into the Mac and unlocked.
2. `tools/overnight.sh prepare SERIAL` (a few minutes; or the serial in `GNA_PHONE`; `--hours 8`, `--photos 300`). It builds and
   installs the pinned app, grants photos, location-in-photos and notifications to it alone, starts the server on
   `http://<the Mac's address>:26911`, makes 100 files in `Pictures/GalleryNativeTest`, signs in, turns backup on for that album
   alone, leaves the app in the middle of the upload, and starts what makes the other 200 over the night.
3. When it says READY: unplug the phone and leave it.

The Mac has to stay awake: the script keeps it from sleeping while it is plugged in with the lid open. The server has random
passwords, and the accounts the test servers come with are locked. Signing in on this network is the confirmation the app would
otherwise ask for a plain http address on a private network; on another network it would not send anything there.

`prepare --network` has the server go away twice in the night (2 to 2.5 h and 4.5 to 5.5 h after the start): the phone's own Wi-Fi is
never switched. Photos taken with the camera are not uploaded: only the album is chosen.

## In the morning

`tools/overnight.sh status` at any time (the phone need not be connected), and with the phone plugged in and unlocked
`tools/overnight.sh collect`: every file made against the server by checksum, how long each took by standby bucket and doze, every
run and why it ended, battery used, crashes. The report and what it is made from are in `build/overnight/<date>/`.

`tools/overnight.sh clean` deletes the files of the test, the server, and the app on emulators and the phone `GNA_PHONE` names
(another device keeps it). Nothing is deleted
before that.

## What can spoil it

- adb ends what it started when the phone restarts: `status` says whether the maker runs. What was made until then still counts.
- A phone that leaves the network uploads when it is back; that is a result, not a failure.
- The night says nothing about a phone in daily use (buckets fall over days): that is the soak (`soak.md`).

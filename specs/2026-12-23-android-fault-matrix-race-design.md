# A race in the Android backup's fault matrix test

`FaultMatrixTest` (`gallery-android/core/backup`) fails now and then without a change to the backup:

```
another app uploads the same at Upload: card.jpg is not there once expected:<1> but was:<2>
```

This change takes the race out of the test. The app is not changed.

## Cause

The fault "another app uploads the same" looks for each photo of the phone on the test's server, and stores the ones that are missing. Each of the
two steps takes the server's lock, but nothing holds it between them. The app uploads up to three photos at a time, so an upload of its own can
be stored in between, and the photo is there twice. The check at the end then finds two.

The backup did nothing wrong: it asked, the photo was missing, and it sent it. A real server cannot get there, as it accepts the same bytes of
the same user only once.

## Change

The fault looks for a photo and stores it while it holds the server's lock, as the fault "restored from a backup" next to it already does and as `FaultTest` does
for its own version of this fault. The lock is taken for each photo, so that the app's uploads still come in between two photos.

## Tests

This fault alone at every moment (`-Pfault="another app uploads the same"`), 60 runs each:

|        | Failed |
| ------ | ------ |
| Before | 11     |
| After  | 0      |

With a pause of 150 ms between the two steps it failed at once, and passed with the same pause under the lock.

## Not changed here

Client-only, and only a test: nothing changes for the app, a server or iOS.

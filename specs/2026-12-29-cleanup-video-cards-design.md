# Playing videos on the cleanup cards

**Date:** 2026-12-29
**Status:** built in both apps
**Branch:** `feat/cleanup-video-cards`

## Why

Two copies of a video look the same as still pictures, so nobody can tell which one to keep. Neither app could play a
video on the Duplicates card, which Bursts shares. The Android app could not play one anywhere in Cleanup: its cards
showed a play sign that did nothing. The iOS app plays videos in the photo queues only. The server puts no videos into
bursts, so there the change is not seen.

## What it does

A video on a card has a play button in the middle. A tap plays the video there, with sound, and the same button pauses
it. It never changes what is marked: a tap beside the button still does what it did.

|         | Photo queues | Duplicates and bursts |
| ------- | ------------ | --------------------- |
| iOS     | as before    | new                   |
| Android | new          | new                   |

- Nothing is fetched before the tap.
- The video stops when its card goes, when another copy is shown, and when the details or the larger view open over it,
  and when the app is left.
- On Duplicates and Bursts all of the video is shown, as its picture is. In the photo queues it fills the card.
- A video that cannot be played shows a warning sign on the button, and a tap tries again.
- The card behind the one in hand only shows a play sign.
- Android: when another copy is shown, the card no longer keeps the picture of the one before until the new preview is there.
- VoiceOver sees a series card as one element, so "Play" is one of its actions.

## How

The apps play what the viewer would play, with the session's credentials (`SessionClips` on Android, `CleanupPorts.video`
on iOS). Cleanup photos may not have been synced, so the video is asked for by its id. A video in the locked folder is
not played, as its picture is not shown.

The Android player is a small one of the feature's own (`CardVideo.kt`), as Memories has: a feature does not see another.

## Compatibility

No API change. It uses the playback route that every supported server has.

## Tests

- `CleanupScreenTest.kt`: play, pause, another copy, nothing to play, a photo, the photo deck, and that marks stay. Also that another copy
  never shows the picture of the one before.
- `PicturesTest.kt`: the card of a duplicate video.
- `SeriesModelTests.swift`: which frames have a video to play.

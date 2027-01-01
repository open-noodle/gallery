# Real-app benchmark for the native apps

## Why

The bench apps (`gallery-android/bench/host`, `gallery-ios/Bench`) put the app's wiring together by hand over a made-up library.
That copy goes stale: at v6.1.0 no scene opened the details page rebuilt in #1567, and Android's bench details had no facts, people or
tags. Nothing in them measures the database, the sync, the network or a cold start. The numbers should be those a user gets, without a
copy of the app to keep up to date.

## Goals

- Measure the app as it ships, driven by real touches, against a real server with a large library.
- Compare any two builds with the same scripts, among them releases older than the scripts.
- Fail when a screen or a gesture is not where the script expects it, rather than measure something else.

Not in this step: CI, limits that pass or fail a build, smart search (it would time the machine learning), and removing the
bench apps, which stay for finding which drawing change made something slower.

## Approaches

1. **Keep the bench apps in step** with a scene for each new feature. Precise, but it is the upkeep this is meant to end, and it never
   covers sync, database or start.
2. **The real app on a real account.** Closest to a user, but the library changes between runs and private photos are on the screen.
3. **The real app on a throwaway server with a fixed library** (chosen). Real code everywhere and the same data in every run. More
   noise than 1, so the noise is measured before any limit is set.

## Design (Android)

- **App:** the `benchmarkRelease` build of `:app`: what ships, and profileable. Its id is `de.opennoodle.gallery.preview`, whose data a
  run clears. The store app, `de.opennoodle.gallery`, is never installed, started or cleared.
- **Driver:** Macrobenchmark and UiAutomator in `gallery-android/bench/src`. It is an APK of its own, so one driver measures every
  build. An older build comes from an export of its commit, all with the same version code so that they install over each other.
- **Server:** `tools/testserver.sh` with a set of its own and a pinned image, reached with `adb reverse` over USB.
- **Library:** 200,000 photos of one user, written to the database as rows that share a few hundred generated pictures, from a fixed
  seed: dates over 20 years, camera facts, places, people and tags.
  Half of the photos are from home and the rest from trips to 300 towns, each with a point of its own, so that the map has what a real
  one has to group. 300 people, 60 albums (one of 10,000), 10 spaces (one of 20,000), memories and 1,500 photos in the trash. A copy of
  the stopped server's volumes restores it for each session.
- **Journeys:**

  | Journey | Measured |
  | --- | --- |
  | Cold start | first frame; first photos on the screen |
  | Timeline: fling, scrub | late frames, longest gap, memory |
  | Photo: open, scroll its details, swipe on, close | late frames, longest gap |
  | Search: a filter, a file name | time to the results, late frames |
  | First sync | sign-in to the complete library; peak memory |
  | Map, a place, a person, an album, a space, a memory | time until it is there; late frames while it is moved |
  | Favorites, trash, folders | time until the photos are there; late frames |

  The apps have no page of tags. The editor, backup and cleanup change or upload photos and are left out.

- **Cold and warm:** the first pass after a sign-in has an empty picture cache; the passes after it are reported apart.
- **Results:** kept per build and device model, with the build's commit, the server image and the library's seed. No serial numbers,
  names or addresses.

## Design (iOS)

- **App:** the Release build of a commit as `de.opennoodle.gallery.preview`, signed for development. One from TestFlight cannot be driven.
- **Driver:** an XCUITest target of its own, `RealAppDrive`, that knows the app by its bundle id and by what is on the screen.
- **Server:** the same library. An iPhone or iPad reaches it over the local network, so for the run a port is open on the computer's
  Wi-Fi address, after every account has been given a random password.
- **Late frames:** Instruments' Hitches, recorded beside each journey. `XCTHitchMetric` was tried first and says 0 for the app of another
  target, also in passes where Instruments saw up to eight.
- **Compared with Android:** the library and the steps are the same, the clocks are not. XCTest takes a third of a second or so to
  make a touch and look at the screen, and iOS says how late frames were per second, Android which part of them was late.

## First use

v6.1.0, the build that went to the stores, once a device. Nothing to compare it with yet, and so no known noise: a comparison measures
one of its builds twice, before and after, and a difference has to exceed the one between those two.

# iOS: the album lists during the first read of the photo library

## Problem

`DeviceScanner.lookAtEverything` reads and stores every new photo, then reads each album's members and stores the albums.
Until then the album table is empty. On a fresh install with a large library, "Select albums" said "Albums on device (0),
No albums found" and "On this device" said "Nothing here yet" (about 50 seconds with 15,000 photos in a simulator).

## Decision

An empty album list says what the scan says (`IndexStatus.noAlbums`):

- the library was not yet read to its end in this process: "Looking at the photos on this device", with how many of how many
  once the scanner reports it;
- the scan failed: the library could not be read;
- it was read to its end, or may not be read at all: there are none, as before.

Albums that are stored always show, also while the library is read again. The Library's "On this device" row says no count
while it is not known. The scanner and the database are unchanged.

## Not done: storing the albums first

An album's members can only be stored once their photos are. Albums stored before the photos would be listed with no
members, and could be chosen. With Recents included and another album excluded, the backup would take that album's photos
until its members arrived, and upload what the user left out. Counts would be wrong meanwhile too. Doing this safely needs
the choice or the backup to wait for a completed read, stored across starts, which is a larger change to backup rules.

## Android

Its index derives albums from the stored photo rows, which are written page by page, so it has no equivalent long wait. It
is unchanged.

# One tile for a photo on the phone and in a space

**Status:** implemented · **Scope:** Android and iOS (`gallery-android/`, `gallery-ios/`) · **Issue:** part of #1455

## Problem

A photo is on the phone and in a shared space, uploaded there by another member. The Photos timeline shows it twice: once from
the space, once from the phone.

## Why

A photo on the phone is left out of the timeline when a server photo with the same checksum stands for it. The apps looked for
that server photo only among the viewer's own and those of partners shown on the timeline. Photos of other members, which reach
the timeline through a space, were not looked at.

## Change

The timeline's queries (`Timeline.kt`, `Timeline.swift`) also find the server photo of anyone else with the same checksum. It
stands for the photo on the phone only while it is itself on the timeline:

| The other member's photo | The timeline shows |
| --- | --- |
| In a space shown on the timeline | The space's photo, once |
| In a space hidden from the timeline, or an album hidden from it | The photo on the phone |
| Archived, trashed or locked | The photo on the phone |
| Under the cover of a stack | The cover, and the photo on the phone |
| The library view is "Personal" | The photo on the phone |

The rule for the viewer's own and partners' photos is unchanged: they stand for the photo on the phone whatever their
visibility, so that archiving a photo does not bring its copy on the phone back.

On Android a photo that leaves the timeline is taken out of the index in place. When it is another member's and stood for a
photo on the phone, that one has to come back, so the index is read again (`IndexQuery.uncovers`). iOS has no such shortcut.

## Deleting it

Only the space's photo is left to select, and Delete on it takes the copy off the phone. The server's photo is another member's, so
the question no longer says that it stays there: it says that it belongs to someone else, who can delete it. This holds for a
partner's photo too. In Android's viewer only the system asks.

## What stays

**Backup is unchanged.** A photo of another member is not a backup of the viewer's: they can delete it or leave the space, and
the viewer can lose access to it. The phone's copy is still uploaded. Once it is, the server holds two photos, one of each owner,
and both show, as on the web. Whether the viewer's own and a space's photo with the same bytes should show as one is a question
for all clients, and whether to skip the upload is one for the maintainer. The issue stays open for them.

The Flutter app is not changed; the native apps replace it.

## Version pairings

Everything needed is already synced and no server call changes. An old app shows both photos as before, with any server. Stock
Immich has no spaces, so nothing changes there.

## Tests

- `MainTimelineTest`, `MainTimelineTests`: every row of the table but the hidden album, and a space hidden afterwards.
- `OracleTest`, `OracleTests`: random worlds against the Flutter app's query, now with this one deliberate difference.
- `LeavingTest` (Android): what leaves in place gives the same index as reading it anew, and it is read anew only when a photo on
  the phone comes back.

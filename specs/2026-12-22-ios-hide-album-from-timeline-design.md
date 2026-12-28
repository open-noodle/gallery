# iOS: hide a space's album from my timeline

**Status:** implemented · **Scope:** iOS (`gallery-ios/`) · **Issue:** #1461

## Problem

A member of a space can take one of its albums off their own timeline on the web and in the Android app. The iOS app has no such
action. It already follows the choice when it was made elsewhere.

## Change

"Hide this album from my timeline" and "Show this album in my timeline" are in the menu of an album in the space's list of albums
and on the album's own page, with the words the other apps use. As on Android, it acts at once, where the web asks first. An
album hidden this way is dimmed in the list, as one hidden for everybody is.

- **Who:** every member, viewers too. The choice is theirs alone and changes nothing for others. It is separate from "Show in
  space timeline", which an owner or editor sets for all.
- **How:** `PATCH /shared-spaces/{id}/albums/{albumId}/me/timeline`. When the server has answered, the app writes its own copy
  of the choice (`shared_space_album_hidden`), so the timeline follows before the next sync.
- **When it is offered:** when the server says it syncs these choices, or is a Gallery of at least 5.6.0, which has the call.

Android and the web are not changed: both have the action.

## Version pairings

| Pairing | What the user sees |
| --- | --- |
| New app, server with the call | The action. |
| New app, older Gallery or stock Immich | No action, as before. |
| Old app, any server | No action, as before. |

## Tests

- `SpaceAlbumPolicyTests`, `ServerFactsTests`: who is offered the action, and by which servers.
- `CoreSyncTests/SpaceAlbumsTests`: every role against every change; hiding and showing writes the viewer's own choice, asks the
  server for it and leaves the space's own setting alone.
- `SpaceAlbumsModelTests`: the menu's two actions.

# Shared album editors on the web

An invited editor could rename a shared album but could not change its settings
or remove the owner's photo (#1118). The Options dialog reused the sharing
restriction for both settings. The photo menus checked who owned the album
or photo, so they also offered removal to a viewer who owned the photo.

## Album permissions

A Space grants editing rights only when it links this album and the current
user is an owner or editor of that same Space. A Space viewer, membership in
another Space and server admin status grant no additional rights.

| Album role | Edits a linked Space | Settings, name and cover | Add or remove own photo | Remove another member's regular photo | Remove a Space contribution | Delete album |
| --- | --- | --- | --- | --- | --- | --- |
| Owner | Either | Yes | Yes | Yes | Yes | Yes |
| Editor | Either | Yes | Yes | Yes | Yes | No |
| Viewer | Yes | No | Yes | Yes | Yes | No |
| Viewer | No | No | No | No | No | No |
| None | Yes | No | Yes | No | Yes | No |
| None | No | No | No | No | No | No |

This table describes the server for ordinary library photos without a
separate partner share. Settings include display order and comments and
likes. Album owners and editors can invite users, change roles and remove
users through the API. Shared links grant no editing rights. Uploading
through a link has its own setting. Removing an album entry or deleting
the album leaves every original in its owner's library.

## Web controls

On the regular album page both removal menus use the same rule for regular
photos. A selection must qualify in full. Without direct album membership
the page can identify the user's own photos, but cannot distinguish another
person's Space contribution from a regular photo. It leaves removal of those
contributions to the Space page. The Space page keeps its existing controls.

Only the album owner receives `sharedSpaceLinks`. When someone without an
album editing role selects photos or opens the viewer, the web client checks
their own Spaces and the linked albums of Spaces they can edit. It uses the
same queries as the sidebar. A missing role or unconfirmed link grants
nothing. The server still checks every removal.

Keep the web's owner-only sharing controls. A viewer sees the saved settings.
The switch uses the UI library's read-only state so an enabled setting keeps
its active color while the switch rejects input.

## Compatibility

The web client uses existing endpoints. Older clients keep their controls.
With an older server or stock Immich, missing Space data leaves the direct
album role in effect. There are no API or database changes.

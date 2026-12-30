# Shared album editors on the web

An invited editor could rename a shared album but could not change its settings
or remove the owner's photo (#1118). The Options dialog reused the sharing
restriction for both settings. The photo menus checked who owned the album
or photo, so they also offered removal to a viewer who owned the photo.

## Regular album controls

| Album role | Set display order or comments and likes | Add personal photos | Remove photos from the album | Manage users and links in Options |
| --- | --- | --- | --- | --- |
| Owner | Yes | Yes | Yes | Yes |
| Editor | Yes | Yes | Yes | No |
| Viewer | No | No | No | No |
| No album membership | No | No | No | No |

Use the existing album editor checks for settings and for removal in both
the selection menu and the photo viewer. The server already checks
`AlbumUpdate` and `AlbumAssetDelete` for these operations. Removing a photo
only changes album membership. It leaves the original in its owner's library.
Space controls continue to follow their separate permissions.

Keep the web's owner-only sharing controls. A viewer sees the saved settings.
The switch uses the UI library's read-only state so an enabled setting keeps
its active color while the switch rejects input.

## Compatibility

The web client uses the existing album roles and endpoints. Older apps keep
their current controls. Older Gallery and stock Immich servers keep enforcing
their own permissions. There are no API or database changes.

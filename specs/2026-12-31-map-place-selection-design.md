# Select photos on a map or a place page

A person looking at the photos of a trip should be able to share several
photos or add them to an album without opening each photo separately (#1726).

On Android and iPhone a tap opens a photo. Holding it starts selection and
subsequent taps change the selection. The Photos actions use the selected
rows and the existing permission checks. Read-only mode disables selection.

## When the selection belongs to the same list

| Change | Result |
| --- | --- |
| Expand the sheet | Keep the selection |
| Move the map to a different area or switch places | Start with no selection |
| Restore the screen after rotation | Keep selected photos still in the list |
| Change account, map filter or place search | Start with no selection |

The Android map restores its position and zoom. A landscape window shows
different geographic bounds at the same position. Only during state
restoration can the saved map selection use the new bounds. The selection
model checks the account and intersects saved rows with the new timeline.
An ordinary change of map source still starts a fresh selection.

The actions use existing client and server contracts. There are no new
server permissions, sync types or persistent settings.

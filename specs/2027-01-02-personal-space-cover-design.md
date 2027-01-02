# A Space cover on the personal People page

The [discussion of #918](https://github.com/open-noodle/gallery/issues/918) gives a personal hand pick precedence over
the Space's hand pick. Having photos of someone does not in itself mean the viewer chose a cover.

The People list keeps its personal profile, filters and edit target. On each request for its thumbnail, apply the
existing person and Locked Folder checks first. For the profile owner, use the first applicable row.

| Personal cover                                 | Space cover          | Result                                              |
| ---------------------------------------------- | -------------------- | --------------------------------------------------- |
| Current manual pick                            | Any                  | Keep the personal pick                              |
| Automatic, unknown, missing or superseded pick | Eligible manual pick | Show the most recently chosen eligible Space face   |
| Automatic, unknown, missing or superseded pick | None eligible        | Use the stored personal thumbnail, or 404 if absent |

A personal pick holds while its recorded face matches the current one. Older covers with unknown provenance stay
intact. A change to a Space cover, or a new automatic personal cover after an upload, never writes through to
another profile. Choosing automatically on the personal profile releases its manual preference.

## Which Space may supply a face

For each Space profile of the same identity, the read follows this table. The user is reading their own person.

| Viewer in that Space                 | Show in timeline | Space person        | Face and photo | May supply a cover |
| ------------------------------------ | ---------------- | ------------------- | -------------- | ------------------ |
| Owner, editor or viewer              | On               | Visible, manual     | Eligible       | Yes                |
| Owner, editor or viewer              | Off              | Any                 | Any            | No                 |
| Owner, editor or viewer              | On               | Hidden or automatic | Any            | No                 |
| Owner, editor or viewer              | On               | Visible, manual     | Ineligible     | No                 |
| Non-member, including a server admin | Either           | Any                 | Any            | No                 |

The face must still be visible, live and linked to this Space person. The photo must be live, online, in Timeline
or Archive, reachable through this very Space and readable by the viewer. A missing preview, thumbnail and video
frame leaves no crop to serve. Try the next candidate. Order by matching pick time, undated picks last, then Space
person ID for stability. The [timeline preference](2026-05-02-space-timeline-opt-in-identity-scope-design.md)
applies even when another route grants access to the photo.

## Compatibility

The response is still a private image at the same URL. Revalidate it on reuse because a Space pick or membership
can change independently of the personal profile. Existing Gallery and stock clients can read the image. An older
server keeps its previous selection. A Space-only profile still uses the Space endpoint. Reading another member's
person still follows the existing viewer rules. No permissions, persisted fields, sync events or migrations change.
Switching back to Immich shows the original personal thumbnail.

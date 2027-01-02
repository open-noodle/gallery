# Add a whole folder to an album or a space (web)

Discussion: #939. Related: #931 (nested folders inside spaces) does not change the Folders page.

## Problem

The web Folders page adds hand-selected photos to albums and spaces. A folder with nested subfolders has to be opened
level by level, and a folder whose photos belong to another member of a space cannot go anywhere until an album is
already linked to that space.

## Behaviour

- Each folder card has a "⋮" menu, and the open folder has a button at the end of the path bar. Both offer
  "Add folder and subfolders to album or space". Neither exists at the root of the tree, nor on the Tags page, which
  shares the components.
- The action covers the folder and every folder below it, on exact folder boundaries. It is a one-time copy.
- What the Folders page shows is what gets added: same scope at every depth.
- The existing picker opens in a mode that hides nothing: every album, every space the caller can write to, "New album",
  "New space", and under each space "New album “<folder>” in this space". Several destinations can be picked.
- When some photos belong to others, one line at the top says how many and where they can go. Rows show no counts.
- "New Album" and "New space" work as in the rest of the app.
- After the add, a toast reports a complete result. If anything was refused or failed, a dialog lists per destination what
  was added, already there, refused and failed, with the reason. Nothing is dropped silently.

## Which destination takes what

No permission changes. For the photos of a folder, seen by someone who is not a partner of the owner:

| Destination                                       | Own photos | Another member's photos, visible through space S |
| ------------------------------------------------- | ---------- | ------------------------------------------------ |
| Ordinary album, existing or new                   | yes        | no                                               |
| Album linked to S, caller is owner or editor of S | yes        | yes, except offline library files                |
| New album in S, caller is owner or editor of S    | yes        | yes, except offline library files                |
| Space S itself (already there) or another space   | yes        | no                                               |
| Anything in S, caller is a viewer of S            | no         | no                                               |

A partner's photos count as own photos here. The table is pinned by
`server/test/medium/specs/gallery/folder-add-destinations-matrix.medium.spec.ts`.

**Folders that mix several spaces.** An album linked to S1 takes only what S1 shows. "New album in this space" under S1
therefore accepts S1's part plus the caller's own photos. To place everything, the caller adds the
folder once per space. The app does not link one album to several spaces by itself: that would show the photos
of one space to the members of the other.

## Server

`GET /view/folder/asset-ids?path=…` returns `{ id, ownerId }[]`.

- `Permission.FolderRead`, viewer scope `folders`, and the predicates of `getAssetsByOriginalPath`. The query lives in
  `ViewRepository` so that it shares the scope predicate.
- `folderTreeMatch` uses the escaped prefixes of `folderPathMatch`, so `/a/b` never matches `/a/bc` and `_` and `%` are
  literal. `path` is required.
- `ownerId` lets the web leave out what a space would refuse: a space add rejects the whole request for one photo.

Existing calls do not fit. `GET /view/folder` returns one level with full payloads. Metadata search matches paths without
regard to case or accents, treats `_` and `%` as wildcards, includes timeline partners and ignores hidden spaces.

## Web

- `web/src/lib/gallery/folders/` holds the dialog, the action and the add service. Requests carry 10,000 ids each: a
  space add takes at most 50,000, a request body 10 MB and an insert 65,535 parameters.
- `CollectionPickerModal` gets an optional `everyDestination` prop. Without it nothing changes.
- "New album in this space" creates the album, links it, then adds. If the link fails the empty album is deleted again.
- `TreeItemThumbnails` and `TreeBreadcrumbs` (upstream) get an optional `action` snippet.

## Version pairings

The web ships with the server, so it always finds the endpoint. The change is additive: an older Gallery app or a
stock Immich app never calls the endpoint. The native
apps have no selection on their Folders pages; they are out of scope.

## Not included

Keeping an album in sync with a folder, removing a folder from an album, recreating the folder tree as space folders,
selecting several folders at once, mobile.

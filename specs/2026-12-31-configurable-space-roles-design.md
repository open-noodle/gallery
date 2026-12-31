# Configurable space roles

Status: proof of concept, 2026-12-31. Server only: no endpoints, no UI, not for merging as is.

## Goal

Space roles are fixed today (owner, editor, viewer). The aim is roles a space can define itself, and members who can
let others treat their photos as their own: edit, archive, trash.

## The main finding: a role is not enough, the photo's owner has to agree

A role is set by the space owner. The photos belong to the members. If a role alone allowed trashing, a space owner
could hand out the right to trash photos of people who never agreed, including photos shared before the role existed.

So acting on another member's photo needs two yeses **in the same space**:

1. the caller's role holds the right, and
2. the photo's owner has delegated that right in this space (`shared_space_member.delegates`, set only by that member).

Delegating everything is the "treat my photos as yours" case. `asset.edit` is delegated by default, because editors can
already edit members' photos. Archive and trash are not.

## Model

- A **capability** is one right: `asset.add`, `asset.remove`, `asset.edit`, `asset.archive`, `asset.trash`, `role.manage`.
- The built-in roles are presets in code. A custom role is a `shared_space_role` row with a name and capabilities.
- `shared_space_member.roleId` points to the custom role. `shared_space_member.role` stays, and holds the strongest
  built-in role the custom one fully covers (never owner). Existing apps and every check not converted yet read it, so
  they show or allow too little, never too much. Never send a new value in `role`: the native apps read an unknown
  role as no rights, and the Flutter client's enum does not know it.
- `role.manage` lets a non-owner manage roles. They can hand out only rights they hold and cannot change their own role.

## Rules per right

| Right           | Allows                                                                   | Stays with the photo's owner |
| --------------- | ------------------------------------------------------------------------ | ---------------------------- |
| `asset.archive` | timeline to archive and back                                             | Hidden, Locked               |
| `asset.trash`   | move to trash; restore what a member trashed, not what the owner trashed | deleting for good            |

- **Do not grant `Permission.AssetDelete`.** Other code asks it to mean "does the caller own this": visibility, stacks,
  duplicates, edit attribution. Granting it to editors also let them hide and lock members' photos. Trash and archive
  have their own gates in `access-grants.ts`.
- Restoring needs to know who trashed the photo, so `asset_delegated_trash` records it.

## Effects to be clear about in the UI

- Archive and trash act on the photo, not on the space. Archiving takes it out of its owner's own timeline, and the
  archived photo **stays visible in the space** (decided 2026-07-25). Trashing removes it everywhere, including the
  owner's albums and other spaces.
- Someone who only wants a photo gone from their own view needs a per-person hide, which is a different feature.

## What a real version still needs

1. Refuse delegated trash when the server's trash is off. The nightly job then treats trashed photos as expired.
2. Tell the owner. The websocket message goes only to the person who trashed the photo, and nothing is written to the
   space's activity. Otherwise the photo expires from a trash the owner never looked at.
3. Restore for photos that reach a space through an album or library. The proof of concept covers direct photos only.
4. Convert the remaining checks: 28 `requireRole` calls and 3 inline comparisons in `SharedSpaceService`, plus the SQL
   checks on editor and owner. Until then a custom role cannot grant people, album or rename rights.
5. Overrides of the built-in roles. Removing a right from "editor" is safe only after step 4, because an unconverted
   check would still allow it.
6. Clients: about 60 files in web, Flutter, iOS and Android decide from the role name. They need the caller's
   capabilities from the server, as `memberManagement` already does for two rights.
7. An admin switch that is off by default, endpoints, OpenAPI, query docs, translations, sync of capabilities.

## Recommendation

Build it in this order, each step useful alone:

1. Delegation plus archive and trash, on the built-in roles, with items 1 to 3 above.
2. Capabilities in every server check and in the clients, with no visible change.
3. Overrides of the built-in roles per space, then custom named roles.

Changing `asset.ownerId` is not part of this. It would move quota, files, faces and sync to another account.

## Evidence

- `server/test/medium/specs/gallery/space-roles-matrix.spec.ts`: 8 kinds of caller by 5 delegations, plus the boundary
  cases. Removing the delegation check, the role check, the restore rule or the role manager limit, or granting
  `AssetDelete`, each fails it.
- Cost of the edit check in a space with 100,000 directly added photos: about 30 ms for 1,000 photos and under 1 ms
  for one, the same as before within noise.

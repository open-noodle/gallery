# Face cleanup: resolve shared-space person names at read time

Status: implemented, 2026-12-21; narrowed to admin-visible spaces 2026-12-22; scan
reason/viewer consistency and picker query shape 2026-12-23.

## Problem

Administration → Face cleanup renders "Unnamed cluster" for a person that already has a name in
a shared space the admin can see, while the People page shows the name. Face cleanup reads only
the local `person.name`. A name set on a shared-space profile lives on `shared_space_person.name`
and is resolved at read time through the person's face identity (`person_identity.identityId`); it
is never written back to `person.name`.

The resolver must respect only what the signed-in admin can see. A name from a foreign space, a
space hidden from the admin's timeline, or an invisible profile must never leak into Face cleanup
names, classification, or deletion decisions.

## Change

A single SQL expression, `personDisplayName(alias, viewerId)` in
`server/src/gallery/utils/person-display-name.ts`, resolves a person's display name at read time:

1. A non-empty trimmed local `person.name` wins. The trim set is the same ASCII whitespace set in
   SQL (`BTRIM(..., E' \t\n\r\f\v')`) and JS (`trimPersonDisplayName`), so emptiness agrees across
   the scan, metadata, picker, declines and verdict reads.
2. Otherwise the best named shared-space profile on the same identity that `viewerId` can see:
   - `viewerId` is a member of the profile's space with
     `shared_space_member.showInTimeline = true` (the global People-page timeline scope);
   - the profile is not hidden (`shared_space_person.isHidden = false`);
   - its type matches the person's type (`person` vs `pet`, from the `person_pet` sidecar);
   - its trimmed name is non-empty;
   - the profile has a non-deleted, visible `asset_face` row through
     `shared_space_person_face` on an accessible Timeline asset for `viewerId` under
     `accessibleTimelineAssetPredicate` (the viewer's own asset, or a Timeline asset reached
     through a timeline-enabled shared space's direct, linked-library or linked-album path);
     trashed and offline assets are excluded;
   - viewer aliases (`shared_space_person_alias`) are not used;
   - ordered deterministically by `lower(BTRIM(name))`, `updatedAt` DESC, `id`;
     `nameSource` (manual vs inherited/auto) is not prioritized.
3. Otherwise NULL; each caller keeps its existing unnamed fallback (`null` in scan/decline rows,
   `''` in manual-review metadata, the picker, and resolutions).

The expression is applied in every Face cleanup admin read that returns a person or destination
name:

- `FaceRepairScanRepository.withCurrentNames` and `enrichReportPersons` (`personName` and
  `suspectedOwners[].ownerName`), so the scan dashboard, scan-time `named` classification, and
  review-first promotion all see the viewer-resolved name. The persisted `named` reason reflects
  the scan requester's visibility, so `withCurrentNames` recomputes that reason and the lane
  recommendation for the viewing admin: an admin outside the naming space does not see an unnamed
  cluster marked `named` or held in review-first only because of a name they cannot see;
- `FaceRepairRepository.getPersonMetadata` (manual review header);
- `FaceRepairRepository.searchOwnerPeople` (Move to person picker: returned names, ordering, and
  the name filter, so searching for the visible shared-space name finds the person);
- `FaceRepairDeclineRepository.listDeclines` (`personName`, `suspectedOwnerName`);
- `FacePersonVerdictRepository.listNegativeVerdicts` (`personName` on the resolutions page).

The viewer is the authenticated admin from the controller. A background scan uses the scan's
`requestedBy` user; an older scan with no requester uses the nil UUID (matching no membership) and
resolves local names only.

The same resolved name gates the emptied-cluster cleanup in `FaceRepairService.resolveFaces`:
when every eligible face has moved away, the source person is deleted only when its resolved
name for the resolving admin is empty. A cluster named through a profile the admin can see is
kept; a name from an invisible or foreign space does not block deletion.

### Picker query shape

`FaceRepairRepository.searchOwnerPeople` first builds `named_shared_people` from the admin's
visible, timeline-enabled shared-space profiles for the owner's people, joining to the owner's
person rows once instead of evaluating a correlated `personDisplayName` subquery per person. The
`resolved_people` CTE then gives local names priority and falls back to that join's shared name.
The query filters and orders those rows and returns the page together with `count(*) over ()` as
the total, so the picker does not run a second count query per request (only an empty page past
the end falls back to a count so `total` stays exact). The sparse named-profile start avoids the
duplicated correlated work that made a 20k-unnamed-cluster picker take seconds.

The resolved-name filter still scans the owner's person rows and cannot use
`idx_person_name_trigram` on `person.name`. That is an accepted tradeoff for this admin-scale
picker (not a hot path); the local-name index path is not preserved for resolved-name search.

## Why read time, not a write

Copying the shared name into `person.name` would duplicate data, make renames and removals stale,
and change the owner's private person row from an admin screen. The expression reads the existing
identity link and shared-space rows, so a later rename in the shared space is reflected immediately
and no data or recognition behavior changes.

## Decisions

- **Local name priority.** A non-empty trimmed local `person.name` always wins over a shared-space
  name. A whitespace-only local name is treated as empty and falls through to a visible shared-space
  profile, or to the caller's empty fallback when none exists.
- **Admin-visible scope, not an identity-wide bypass.** A shared-space name resolves only when the
  signed-in admin can see that profile under the People-page timeline scope: membership with
  `showInTimeline = true`, a visible profile, matching type, and a visible Timeline asset the admin
  can reach. A server admin who is not a member of the space, a member who disabled the space's
  timeline contribution, a hidden profile, and a trashed/offline face asset do not contribute a
  name. This is deliberately narrower than the earlier identity-wide resolver and is not a claim
  of exact Global People parity: viewer aliases are not used and the space profile's own name is
  resolved with deterministic ordering.
- **Deterministic ordering.** Multiple visible named shared-space profiles are ordered by
  `lower(BTRIM(name))`, `updatedAt` DESC, `id`; `nameSource` does not override that order.
- **No API shape change.** The affected fields already exist and keep their types. An older app
  against a new server simply receives a name where it used to receive an empty value; a new app
  against an older server still gets the old empty value and shows its existing unnamed fallback.
- **Stock Immich and data.** No tables, columns, migrations, triggers or writes change. Stock
  clients do not call the admin face-repair endpoints.

## Tests

Medium tests against a real database cover the reported shape (`person.name = ''`, a named
shared-space profile on the same identity visible to the admin with a visible face), local-name
priority, the whitespace-only local fallback, and the unnamed fallback across:

- scan `withCurrentNames` / `enrichReportPersons` and the service's `getLatestScanStatus`;
- manual-review metadata (`getPersonMetadata`);
- Move to person picker (`searchOwnerPeople`, including searching by the shared-space name and
  ordering/pagination with mixed local, shared and unnamed names);
- declines list (`listDeclines`);
- resolutions list (`listNegativeVerdicts`).

Visibility and exclusion guards are pinned directly:

- multiple named shared-space profiles (deterministic ordering, including `updatedAt` tie-break);
- hidden profile, pet/person type mismatch, deleted face, invisible face, and whitespace-only
  local/shared names using the same ASCII whitespace set;
- invisible space (`showInTimeline = false`) and foreign space (no membership) do not resolve on
  picker, metadata, scan, declines, verdicts, or the emptied-cluster cleanup decision;
- viewer aliases ignored;
- trashed and offline backing assets excluded;
- merged identity (shared profile follows the surviving identity) and deleted shared-space
  profile (no stale name);
- missing-person fallback: a verdict whose person row is missing keeps `personName` NULL;
- a table-driven visibility matrix over membership x timeline switch x hidden x type x asset
  state, asserting the picker and manual-review metadata agree with the truth table;
- scan reason visibility: a scan requested by a member of the naming space is marked `named` for
  that requester, while another admin outside the space sees an unnamed cluster with no `named`
  reason and the confident lane;
- exclusion guards on the scan, picker/metadata, decline and verdict reads;
- emptied-cluster cleanup keeps a source named through a shared-space profile the admin can see,
  and deletes one whose only shared name comes from a foreign space.

`server/test/gallery/person-name-fixture.ts` seeds the admin-visible resolver shape, including the
space creator as an owner member so the viewer-membership guard is exercised against a space that
has a member other than the viewer, and is not a People-page oracle: it seeds membership and the
profile asset in the space, not `face_identity_face` or viewer aliases, and the tests do not claim
to exercise `FaceIdentityRepository.queryAccessiblePeoplePage`.

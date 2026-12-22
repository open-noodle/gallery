# Face cleanup: resolve shared-space person names at read time

Status: implemented, 2026-12-21.

## Problem

Administration → Face cleanup renders "Unnamed cluster" for a person that already has a name in
Global People / a shared space, while the People page shows the name. Face cleanup reads only the
local `person.name`. A name set on a shared-space profile lives on `shared_space_person.name` and
is resolved at read time through the person's face identity (`person_identity.identityId`); it is
never written back to `person.name`.

## Change

A single SQL expression, `personDisplayName(alias)` in
`server/src/gallery/utils/person-display-name.ts`, resolves a person's display name at read time:

1. A non-empty trimmed local `person.name` wins.
2. Otherwise the best named shared-space profile on the same identity, under the **admin
   identity-wide** rule:
   - `shared_space_person.identityId` matches `person_identity.identityId` for the person;
   - the profile is not hidden (`shared_space_person.isHidden = false`);
   - its type matches the person's type (`person` vs `pet`, from the `person_pet` sidecar);
   - its trimmed name is non-empty;
   - it has at least one non-deleted, visible `asset_face` row through
     `shared_space_person_face`. The backing asset's deleted, offline and timeline-visibility
     state is not consulted;
   - viewer aliases (`shared_space_person_alias`) are ignored;
   - space membership and `shared_space_member.showInTimeline` are ignored;
   - ordered deterministically by `lower(BTRIM(name))`, `updatedAt` DESC, `id`;
     `nameSource` (manual vs inherited/auto) is not prioritized.
3. Otherwise NULL; each caller keeps its existing unnamed fallback (`null` in scan/decline rows,
   `''` in manual-review metadata, the picker, and resolutions).

The expression is applied in every Face cleanup admin read that returns a person or destination
name:

- `FaceRepairScanRepository.withCurrentNames` and `enrichReportPersons` (`personName` and
  `suspectedOwners[].ownerName`), so the scan dashboard, scan-time `named` classification, and
  review-first promotion all see the resolved name;
- `FaceRepairRepository.getPersonMetadata` (manual review header);
- `FaceRepairRepository.searchOwnerPeople` (Move to person picker: returned names, ordering, and
  the name filter, so searching for the shared-space name finds the person);
- `FaceRepairDeclineRepository.listDeclines` (`personName`, `suspectedOwnerName`);
- `FacePersonVerdictRepository.listNegativeVerdicts` (`personName` on the resolutions page).

The same resolved name gates the emptied-cluster cleanup in `FaceRepairService.resolveFaces`:
when every eligible face has moved away, the source person is deleted only when its resolved
name is empty. A cluster named only through a shared-space profile is kept.

### Picker query shape

`FaceRepairRepository.searchOwnerPeople` resolves names in a `resolved_people` CTE, once per
person, before filtering, ordering and pagination. The previous shape evaluated
`personDisplayName` four times per row (filter, select, and both `ORDER BY` keys).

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
  name. A whitespace-only local name is treated as empty and falls through to the shared-space
  profile, or to the caller's empty fallback when none exists.
- **Admin identity-wide, not viewer People-page parity.** Face cleanup is an admin surface that
  reviews clusters across owners and also runs during a background scan with no viewer. The
  resolver therefore uses every shared-space profile on the identity, even when the owner is not a
  member of that space or has `showInTimeline` disabled, and it ignores viewer aliases. Unlike the
  People page, it does not require a live/timeline asset behind the profile face; it only requires
  a non-deleted, visible `asset_face` row. Hidden profiles and profiles with no such face are
  excluded.
- **Deterministic ordering.** Multiple named shared-space profiles are ordered by
  `lower(BTRIM(name))`, `updatedAt` DESC, `id`; `nameSource` does not override that order.
- **No API shape change.** The affected fields already exist and keep their types. An older app
  against a new server simply receives a name where it used to receive an empty value; a new app
  against an older server still gets the old empty value and shows its existing unnamed fallback.
- **Stock Immich and data.** No tables, columns, migrations, triggers or writes change. Stock
  clients do not call the admin face-repair endpoints.

## Tests

Medium tests against a real database cover the reported shape (`person.name = ''`, a named
shared-space profile on the same identity with a visible face), local-name priority, the
whitespace-only local fallback, and the unnamed fallback across:

- scan `withCurrentNames` / `enrichReportPersons` and the service's `getLatestScanStatus`;
- manual-review metadata (`getPersonMetadata`);
- Move to person picker (`searchOwnerPeople`, including searching by the shared-space name and
  ordering/pagination with mixed local, shared and unnamed names);
- declines list (`listDeclines`);
- resolutions list (`listNegativeVerdicts`).

The admin resolver's scope and exclusion guards are pinned directly:

- multiple named shared-space profiles (deterministic ordering, including `updatedAt` tie-break);
- hidden profile, pet/person type mismatch, deleted face, invisible face, and whitespace-only
  local name;
- viewer alias ignored and owner-not-member / `showInTimeline = false` still resolving (the
  admin identity-wide consequence, not People-page parity);
- trashed and offline backing assets still resolving; invisible/deleted faces excluded;
- merged identity (shared profile follows the surviving identity) and deleted shared-space
  profile (no stale name);
- exclusion guards on the scan, picker/metadata, decline and verdict reads;
- emptied-cluster cleanup keeps a source named only through a shared-space profile.

`server/test/gallery/person-name-fixture.ts` seeds the admin resolver's shape and is not a
People-page oracle: it does not create `face_identity_face` or viewer membership by default, and
the tests do not claim to exercise `FaceIdentityRepository.queryAccessiblePeoplePage`.

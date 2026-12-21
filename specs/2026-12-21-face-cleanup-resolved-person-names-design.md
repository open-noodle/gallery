# Face cleanup: resolve shared-space person names at read time

Status: implemented, 2026-12-21.

## Problem

Administration → Face cleanup renders "Unnamed cluster" for a person that already has a name in
Global People / a shared space, while the People page shows the name. Face cleanup reads only the
local `person.name`. A name set on a shared-space profile
lives on `shared_space_person.name` and is resolved at read time through the person's face identity
(`person_identity.identityId`); it is never written back to `person.name`.

## Change

A single SQL expression, `personDisplayName(alias)` in
`server/src/gallery/utils/person-display-name.ts`, resolves a person's display name at read time:

1. A non-empty local `person.name` (trimmed) wins.
2. Otherwise the best named shared-space profile on the same identity:
   - `shared_space_person.identityId` matches `person_identity.identityId` for the person;
   - the profile is not hidden;
   - its type matches the person's type (person vs pet);
   - it has at least one visible, non-deleted face (`shared_space_person_face` → `asset_face`),
     matching the profiles Global People lists;
   - ordered like People's display-profile choice: lower(name), `updatedAt` DESC, id.
3. Otherwise NULL; each caller keeps its existing unnamed fallback (`null` in scan/decline rows,
   `''` in manual-review metadata where the DTO documents the raw empty string).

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

## Why read time, not a write

Copying the shared name into `person.name` would duplicate data, make renames and removals stale,
and change the owner's private person row from an admin screen. The expression reads the existing
identity link and shared-space rows, so a later rename in the shared space is reflected immediately
and no data or recognition behavior changes.

## Decisions

- **Local name priority.** A non-empty local `person.name` always wins over a shared-space name,
  matching People's profile ranking (personal profile before shared-space profile).
- **Identity-wide, not viewer-scoped.** Face cleanup is an admin surface that reviews clusters
  across owners and also runs during a background scan with no viewer. The resolver therefore uses
  the identity's shared-space profiles directly instead of a viewer's timeline spaces or personal
  alias. Hidden and faceless space profiles are still excluded.
- **No API shape change.** The affected fields already exist and keep their types. An older app
  against a new server simply receives a name where it used to receive an empty value; a new app
  against an older server still gets the old empty value and shows its existing unnamed fallback.
- **Stock Immich and data.** No tables, columns, migrations, triggers or writes change. Stock
  clients do not call the admin face-repair endpoints.

## Tests

Medium tests against a real database cover the reported shape (`person.name = ''`, a named
shared-space profile on the same identity with a visible face), local-name priority, and the
unnamed fallback across:

- scan `withCurrentNames` / `enrichReportPersons` and the service's `getLatestScanStatus`;
- manual-review metadata (`getPersonMetadata`);
- Move to person picker (`searchOwnerPeople`, including searching by the shared-space name);
- declines list (`listDeclines`);
- resolutions list (`listNegativeVerdicts`).

The exclusion guards are adversarially tested where the resolved name changes behavior — the
scan repository and the picker: a hidden profile, a profile whose only face is deleted or
invisible, and a pet-typed profile never name a person cluster, never flip the scan's `named`
promotion, and never enter the picker's name filter.

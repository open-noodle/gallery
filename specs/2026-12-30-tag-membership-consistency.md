# Native tag membership consistency

## Problem

Tag-only classifier assignments and removals can change an asset's tag set without advancing the asset's existing update cursor. Clients polling for changed assets can therefore miss new or removed tags. Metadata extraction can also replace the owner's tag links and remove classifier-generated assignments even when the input metadata has no classification information.

## Intended behavior

- A real tag membership change makes the affected asset discoverable through the existing update cursor. An idempotent assignment or removal leaves the cursor alone.
- Metadata extraction reconciles file-owned tags, preserving existing classifier assignments under the reserved Auto/ namespace and other users' tags.
- Explicit tag removal, category removal, and duplicate resolution retain their own semantics. Tag path changes and deletion of descendants also notify incremental readers.
- Unrelated assets are not touched. There are no new endpoints, permissions, tables or migrations.

## Design

Use a Gallery helper for transactional membership updates. Reuse the asset's existing timestamp/update-ID trigger rather than introducing a separate synchronization protocol. Reconcile metadata tags using set differences; preserve Auto/ only at the metadata extraction call site. Existing explicit replacement callers can still remove these tags.

Treat Auto/ as the classifier namespace, consistent with existing classifier removal behavior. This is a namespace-based policy, not per-assignment provenance; maintainer review is requested on that assumption. Concurrent writes and large-library performance require further validation.

## Compatibility

Existing clients receive the same response shapes and can observe changes via existing cursors. New clients need no new API. A stock Immich server can still use the database; no fork schema objects are added, and reverting the code needs no database rollback. No authorization decision is changed.

## Verification

The candidate implementation was tested against v6.0.1 using actual native modules and an isolated database initialized from its schema, with synthetic rows only. Targeted checks covered new/removed tags, cursor visibility, no-op assignments, metadata replacement, preserved classifier/shared tags, category removal, and explicit tag mutations. This draft ports the relevant changes to current main and includes medium regression tests. Full upstream compilation, medium suite, concurrency and large-library testing have not been run against this revision.

# Upstream resource updates in Gallery

Status: approved 2026-11-30 (option A0).

## Intent

Immich 33460 sends a `ResourceEventV1` websocket event with the API paths a write changed or deleted. Immich 33438 keys
every web query by its API path, and 33440 makes the web refetch or drop cached queries on those paths. Gallery takes all
three with as few lines in upstream files as possible, so later batches conflict as little as possible.

## Goals

- Upstream's `send` calls, query keys and resource manager, as upstream has them.
- Gallery's query keys start with a path whose changes they should follow, pinned by `query-keys.gallery.spec.ts`: their own
  endpoint, or the upstream resource they are part of (a Space's map under `/map/markers`, so upstream's cancellation covers
  it; the album stack strip under its `/stacks/{id}`, so a stack change refetches it).
- Where Gallery's person service differs from upstream's, events go only to an audience that is clear from the code: the
  acting user, who owns every record that service writes. A merge that reaches other owners' people tells the acting user
  only. `PUT /assets/favorites` tells the caller. An event carries ids, so it never goes to someone who cannot see the item.

## Non-goals

- Events for Space members. Space data other people change stays as fresh as before: on navigation or reload.
- Space pages that update live (a later improvement; needs their `load` functions moved to queries).
- Cluster groups, which Gallery does not have.

## Constraints

- New socket event, additive: a client without a handler ignores it. Checked for older Gallery and stock Immich clients.
- No new fork lines in upstream files beyond the existing kept divergences (the person files).

## Approaches

| Approach | Trade-off | Verdict |
| --- | --- | --- |
| A0: take the commits, rename Gallery's query keys | no Space events | chosen: least conflict with upstream |
| A1: A0 plus events to Space members | if wanted later: sends in `shared-space.service.ts` and listeners on upstream's `AlbumUpdate` / `AlbumDelete`, not hooks in the album service | not now |
| A2: work out the audience in `ResourceRepository` | a hook in an upstream file, and bulk asset events carry no id | rejected |

immich-33493, which follows soon after, drops `staleTime: 0` only for shared links, partners, API keys, sessions,
passkeys, workflows, libraries, admin users and cluster groups. Nothing Space pages read depends on it.

## Left to the builder

The key test's shape, and the person-service send sites (each listed in the sync report).

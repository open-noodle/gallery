# A face must fit the whole person, not just one of their faces

**Date:** 2026-12-22
**Status:** Implemented with this doc, measured with full recognition runs on one library.
**Issue:** #1228, prevention only. Cleaning up people that already exist is #1080
(`specs/2026-09-06-dissolve-person-design.md`).

## Problem

`PersonService.handleRecognizeFaces` gives a face the person of its nearest match within `maxDistance`. One close member
is enough. If B is close to A and C is close to B, all three become one person even when A and C are strangers. Once a few
strangers are in, each of them pulls in more.

## Measured on one library

A copy of a personal library: 40,000 face embeddings, 322 named people, `maxDistance` 0.45, read with read-only queries.
Faces imported from photo metadata served as the reference, because recognition did not assign them. 13 people have at
least 10 such faces with an embedding.

Distance to the average of the person's imported faces:

| Faces of those 13 people | Faces | Average | Over 0.9 (strangers) |
| --- | --- | --- | --- |
| Imported | 842 | 0.31 | 0.7% |
| Assigned by recognition, photos | 1,780 | 0.66 | 21.5% |
| Assigned by recognition, videos | 1,982 | 0.75 | 42.2% |

**It is chaining.** 88% of the strangers have a member of the same person within 0.45, and for 95% of those the nearest
one is a stranger too.

**What a limit on the distance to the whole person would have done.** The average here is over all faces the person has
now, strangers included, as it would be in use:

| Limit | Imported faces kept | Strangers kept |
| --- | --- | --- |
| 0.5 | 67% | 0.3% |
| **0.6** | **89%** | **13%** |
| 0.7 | 97% | 47% |
| 0.8 | 99% | 82% |

Limits of this evidence: one library and 13 people; "stranger" is a distance, not a checked name; and it judges the
people as they were, which earlier versions and settings also shaped. The runs below answer that last point.

## Before and after

Two full recognition resets of that library on v6.0.0-rc.1 with this change, about 38,900 faces each, both with
`maxDistance` 0.45 and `minFaces` 3: one with the setting off, one at 0.6.

| | Off | 0.6 |
| --- | --- | --- |
| Faces recognition gave the 13 reference people | 2,627 | 942 |
| ... of those, over 0.9 from the person (strangers) | 1,440 | 0 |
| Faces within 0.5 of a reference person, given to that person | 801 | 803 |
| ... given to someone else | 175 | 173 |
| ... unassigned | 48 | 48 |
| Largest person | 1,265 | 830 |
| People of 30+ faces whose faces average over 0.5 from their own average | 1 | 0 |
| Pairs of faces in one photo given to the same person | 88 | 82 |
| People | 2,730 | 2,745 |
| Faces assigned | 19,036 | 18,947 |

- **The strangers are gone from the reference people, also in a fresh run.** They were not left over from old versions:
  with the setting off, recognition put them there again.
- **No extra splitting in this run.** About as many faces close to a reference person ended up with someone else as with
  the setting off. Most of the 173 (115) are in 19 people whose average is within 0.4 of the right one, so probably the
  same person twice, which the owner merges; with the setting off it is 117 of 175, in 20 people.
- **Which faces are averaged probably matters.** One run of an earlier version of the check, whose sample of 200 could
  include faces without an embedding, also gave 0 strangers but 696 and 280 in the two rows for close faces: more
  splitting. The run with the setting off is from that version too, which does the same when off.
- **Hardly anything is left unassigned.** Turned-down faces joined or started other people; 89 fewer faces have one.

The first two rows are partly circular, because the check limits the kind of distance they measure. The pairs in one
photo do not depend on distance, and there the gain is small. Each setting was run once, so differences of a few faces
mean nothing.

## What changes

New setting **Maximum distance from the whole person** (`machineLearning.facialRecognition.maxPersonDistance`, 0 to 2,
default `0` = off).

After recognition has picked a person, `findFittingPerson` (`src/gallery/utils/person-fit.ts`) compares the face with the
average of the person's faces:

1. Within the limit: assigned as before.
2. Too far: the 100 nearest faces within `maxDistance` are searched, and the other people among them are tried, nearest
   first. The wider search is needed because recognition looks at only the `minFaces` nearest faces, the face itself
   included, so the person that turned it down is usually the only one it saw.
3. None fits: the face may start a new person, under recognition's usual conditions, but only if `minFaces` of those
   nearest faces (itself included) have no person. Otherwise it stays unassigned. Counting the faces of the person that just turned it down would give every such face its own person.

It applies to photo and video faces. Faces that already have a person are never touched.

The comparison works like the one in the identity repair (`filterFacesResemblingPerson`): the average of up to 200 of the
person's faces that have an embedding, and a pass when there is nothing to compare. It runs only for a face that found a
person, the wider search only for a face that was turned down, and neither when off.

**Cost.** Recognition handles one face at a time, so each check adds to the length of a full run. The average is Postgres's
own `avg()`, and `getPersonsNearFace` checks all the other people in one query. On 512-dimension test embeddings with 200
sampled faces per person, one check takes about 1 ms and 99 people together about 95 ms. Averaging each dimension by hand,
as the repair did while pgvecto.rs was supported, took 15 ms and 1.6 s.

**pgvector.** An HNSW index scan returns at most `hnsw.ef_search` rows, 40 by default, so the wider search raises it for its
transaction (`src/gallery/utils/hnsw-search.ts`). VectorChord has no such limit.

**Suggestions.** The suggestion scan and lists skip faces within `maxDistance`, because those are assumed to be assigned
already. With the setting on, a close face may have been turned down, so `suggestionMinDistance` drops that lower bound.
Turning the setting off hides those rows again, and recognition takes the faces over.

## Decisions

- **Off by default.** At 0.6 it keeps about one right face in ten from its person, so an admin opts in, and a fresh install groups
  faces as Immich does.
- **0.6 is what the docs suggest, as a starting point.** 0.5, the limit for automatic identity merges, turns away a third
  of the right faces. The reporter of #1228 found that 0.6 changes little for one of their mixed-up people, because 90% of
  its faces are within 0.56 of its centre, so the docs say when to go lower.
- **The average, not a vote among the nearest faces.** In a chain the nearest faces are strangers too, so they agree with
  each other.

## Considered: a minimum face size

The issue suggests it, and small faces are over-represented in the reporter's junk people. On the library above it would
not help: faces under 60 px are 21% strangers and faces over 120 px are 24%, and any cutoff removes the same share from
incoherent people as from the rest. For libraries like the reporter's it is a separate setting, off by default:
`specs/2026-12-22-min-face-size-recognition-design.md`.

## What it does not do

- It does not clean up existing people. That takes #1080, the Face Cleanup console or a full recognition reset.
- A person whose average is already mostly strangers keeps attracting strangers.
- A person that fits is missed if the 100 nearest faces all belong to people that do not.
- Someone photographed from childhood to old age may be split into two people, which the owner merges.

## Versions

- **Old web or app, new server:** the setting is not shown; the server applies what the admin saved.
- **New web, old server:** the field is hidden.
- **Stock Immich apps:** no change. **Stock Immich server on this database:** ignores the setting;
  `scripts/revert-to-immich.sql` removes it.

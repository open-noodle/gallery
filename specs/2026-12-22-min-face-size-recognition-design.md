# Leave very small faces out of recognition

**Date:** 2026-12-22
**Status:** Implemented with this doc. Replayed on one real library and one made-up one; no full recognition run yet.
**Issue:** #1228. Builds on `specs/2026-12-22-person-fit-recognition-design.md`.

## Problem

In the library of issue 1228, the "junk persons" are made of tiny faces: 55% of the largest one's faces are narrower than
60 px, against 22% for everyone else. Such faces carry little identity, so their embeddings end up close together
whoever they belong to.

`maxPersonDistance` stops them from chaining into one large person, but a face it turns down may join or start another
person. In a diffuse region full of faces, that makes several smaller junk people instead of one. What the issue asks for
is that these faces stay unassigned.

## What changes

New setting **Minimum face size** (`machineLearning.facialRecognition.minFaceSize`, whole pixels, 0 to 1000, default
`0` = off). A detected face narrower than this:

1. is skipped by `PersonService.handleRecognizeFaces`, so it stays unassigned;
2. is left out of the neighbours recognition searches, so it can neither link two larger faces nor help one start a
   person. A small face that was given its person by hand still counts: the docs tell people to place a few by hand so
   recognition learns from them.

Both use one rule, `tooSmallToRecognize` (`src/gallery/utils/face-size.ts`).

**The width is measured on the preview.** Faces are detected on the preview, but the box of an edited photo is stored in
the original's pixels. The rule scales the width by `image.preview.size` over the image's short side, and never scales
up. Without that, one and the same face would pass once its photo had been cropped.

**Only detected faces.** Faces imported from metadata or drawn by hand were placed by somebody. Video faces count as
detected faces and keep their own score rule as well.

**pgvector.** An HNSW index scan looks at `hnsw.ef_search` rows, 40 by default, and the size condition only applies to
those. Among many small faces a normal one would find too few neighbours and stay unassigned, so the search looks at 400
while this setting is on (`src/gallery/utils/hnsw-search.ts`). On 40,000 test embeddings where 97% of the faces near the
searched one were small, a search for three faces came back short 86% of the time with 40 and never with 400, and took
about 3 ms instead of 0.4. An even denser crowd can still hide a neighbour. VectorChord has no such limit.

**Suggestions.** They skip faces close enough to have been assigned already. A small face can be close and unassigned, so
that lower bound is dropped while this setting is on, as it is for `maxPersonDistance`.

Nothing needs a migration or a new detection run: the box is already stored.

## Evidence

**On a real library**, size does not tell strangers from others (21% strangers under 60 px, 24% over 120 px; see the
person-fit design), so this setting is not a replacement for `maxPersonDistance`.

**A made-up library shaped like the issue's**: 1,500 faces in a diffuse region, average distance to their centre 0.60,
median width 57 px, all in one person today, next to 8 real people of 120 faces with a median of 116 px. Recognition was replayed on it
(`maxDistance` 0.5, `minFaces` 3):

| Minimum size | Person distance | New junk people of 50+ faces | Largest | Junk faces left unassigned | Real faces left unassigned |
| ------------ | --------------- | ---------------------------- | ------- | -------------------------- | -------------------------- |
| off          | off             | 7                            | 489     | 0                          | 0%                         |
| off          | 0.6             | 11                           | 278     | 0                          | 0%                         |
| 60 px        | off             | 4                            | 314     | 846                        | 11%                        |
| 60 px        | 0.6             | 8                            | 108     | 846                        | 11%                        |

The made-up faces are an assumption about what such a region looks like, not a measurement. What it does show is the
mechanism: the person limit splits the junk into smaller people, and only the size limit leaves junk faces unassigned. Neither
removes it completely: with both on, eight junk people of up to 108 faces still form from the faces above the cutoff.

## Decisions

- **Off by default.** Every cutoff also leaves real faces out: in the replay of the real library, 60 px raised the share
  of unassigned faces of well grouped people from 18% to 23%, and 80 px to 37%.
- **60 is what the docs suggest**, the width the issue measured. It is a starting point, not a recommendation for every
  library.
- **Size, not detection score.** The score of a photo face is not stored, so a score limit would need a migration and a
  new detection run.

## What it does not do

- It does not touch faces that already have a person.
- Junk faces above the cutoff still go through recognition as before.
- Raising `image.preview.size` changes what a pixel means for faces detected from then on.

## Versions

- **Old web or app, new server:** the setting is not shown; the server applies what the admin saved.
- **New web, old server:** the field is hidden.
- **Stock Immich apps:** no change. **Stock Immich server on this database:** ignores the setting;
  `scripts/revert-to-immich.sql` removes it.

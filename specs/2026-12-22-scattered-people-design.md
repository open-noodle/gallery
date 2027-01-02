# List people who are probably a mix of faces

**Date:** 2026-12-22
**Status:** Implemented with this doc.
**Issue:** #1228

## Problem

Issue 1228 describes "junk persons": people made of hundreds of small, blurry or non-face detections that recognition
linked one after another. The issue asks for a way to find them. Today an admin has to notice them on the People page of
each user. The guided cleanup scan does not help: it asks which other person a face belongs to, and most of these faces
belong to nobody.

## This revisits an earlier decision

The dissolve design (#1080) decided against flagging these people in the Health tab, for two reasons:

- **face size alone is noisy**: small faces are common in real people too;
- **the spread around the centre is expensive** for a library of 35,000 people.

This doc keeps the first conclusion and offers a measurement against the second. The spread decides who is listed; face
size is only shown next to it. And it costs less than expected, because two limits apply before any embedding is read:
only people with 50 or more detected faces are measured, and at most 200 faces of each.

On a made-up database of 598,000 faces and 3,000 people, all with 50 or more faces, the query took 2.0 to 2.5 seconds on
a small virtual machine (4 cores, 6 GB of memory) with the data already in memory, without temporary files. It found all
150 people that were built to be scattered and nobody else. A cold cache on slow disks will take longer.

It is also not part of the Health tab, which refreshes by itself. The query runs only when an admin opens the page.

## What it does

`GET /admin/scattered-people`, admin only, returns the people of all users whose faces are on average more than **0.5**
(cosine distance) from the average of their faces, most scattered first, at most 100. For each: name, owner, face to
show, number of detected faces, average distance, and median face width in preview pixels.

- **Detected faces only.** Faces drawn by hand or imported from metadata were placed by somebody.
- **Removed and hidden faces are left out**, so a person that was cleaned up leaves the list.
- **Pets are left out.** Their faces are not compared this way.
- **The sample follows the face id**, which is random: not biased by date, and the same on every call. Faces without an
  embedding are skipped before the sample is taken, so they cannot use it up.

**0.5** is also where automatic identity repair stops trusting that a face belongs to a person
(`REPAIR_FACE_MAX_PERSON_DISTANCE`). The issue measured 0.60 for its largest junk person. On another library the largest
named people were at 0.26 to 0.46.

The page is **Administration → Face cleanup → Scattered people**. A row opens the existing manual review of that person;
nothing on the page changes data. With #1080 that review page also offers to dissolve the person, but this change does
not depend on it.

## What it does not do

- **It cannot tell junk from a hard case.** Someone photographed from childhood on, or two people merged into one, can
  be on the list. That is why it only lists, and why the page says so.
- **It misses mixed-up people below 0.5.** The reporter of #1228 has a large one at 0.41. The limit stays, because real
  people reach 0.46 (above).
- It does not list people with fewer than 50 detected faces.
- The limits are not settings. They can become ones if a library shows it needs that.

## Versions

- **Old web, new server:** nothing changes. **New web, old server:** the page shows its load error; the rest of Face
  cleanup is unaffected.
- **Mobile and stock Immich clients:** no change; the console is web only.
- **Database:** nothing is stored, so there is no migration and nothing to revert.

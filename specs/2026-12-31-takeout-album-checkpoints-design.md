# Google Photos import: fill albums before the end

Status: draft for discussion. Changes one decision of `2026-12-22-google-photos-import-redesign-design.md`.

## Problem

Albums are filled after the last photo. An import that is stopped, or whose tab is closed on the second day, has
uploaded thousands of photos and filled no album. The user has to add the same files again and wait for every photo to
be checked just to get the albums.

The redesign gave two reasons for this: filling per photo would multiply the requests, and it would leave half-filled
albums behind failures. Both are right about filling **per photo**. This proposes a few checkpoints instead.

## Design

Albums are filled:

1. after every 500 photos,
2. when the user presses **Stop**,
3. at the end, as now.

A checkpoint sends each album only the photos added since the last one, in one request per album. With 10,000 photos
that is 20 checkpoints. Albums without new photos cost nothing.

The manager keeps the asset ids each album was already given, and the id of that album. If the album of that name is
another one by then, or there is none, it gets all photos: the one filled before was replaced, renamed or deleted. A
photo that the user took out of an album meanwhile is not put back. It is safe to repeat: photos already in an album
stay as they are.

**Logging out or starting over.** A request that is answered afterwards changes nothing of the next import.

**Half-filled albums.** After a stop, an album holds the photos imported so far, and the page says so: "What was
imported so far is in your library and in the albums." If the albums could not be filled then, the page keeps the text
it had. An album half filled is easier to complete than one that does not exist.

**Failures.** A checkpoint that fails is not shown. Its photos are sent again at the next one. Only the final pass
reports albums that could not be filled, so the user sees each problem once.

**The list of existing albums** is loaded again at each checkpoint. If it cannot be loaded, the
checkpoint is skipped, because creating albums blind could duplicate them. This is the rule the final pass has now.

## What stays the same

- Only selected albums are filled, and only after the user has seen which ones are shared.
- An existing album of the same name is added to. Of several, the oldest is used.
- Closing the tab loses at most the last 500 photos' albums.

## Tests

- 1,200 photos: checkpoints at 500 and 1,000 and a final pass, each sending only new photos.
- Stop at 700 fills albums with 700 photos. Continue fills the rest without sending the first 700 again.
- A failed checkpoint is made good by the next, and shows no failure.
- An album created at the first checkpoint is added to at the second, not created twice.
- The album list failing to load skips the checkpoint and creates nothing.
- Logging out during a checkpoint stops it, and its late answer does not count in the next import.
- An album that is replaced or deleted during the import has all its photos in the end.

## Compatibility

Web only. It uses the endpoints the final pass already uses, so older servers work.

## Open questions

- People with whom an existing album is shared may get more than one "photos added" notification. Is there a delay on
  the server that joins them? If not, shared albums could wait for the final pass.
- Is 500 right?
- Two tabs that import at the same moment can each create an album of the same name. That is so without this change too,
  and would need the server to prevent it.

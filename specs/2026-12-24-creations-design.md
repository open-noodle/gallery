# Creations: something made of new photos, by rules

At night the server looks for something worth making of a person's new photos: a collage of a trip, a sunset in warmer
colors. The web app shows it next to the memories, and it becomes a photo only when it is saved. What is made follows
rules: six that everybody has, and those people write themselves.

## Decisions

### A rule is one sentence

"When there is _this_, make _that_, with _this look_, at most _this often_." The parts are fixed lists, plus a person or
some words where they are needed, so a rule can always be shown, translated and carried out. `utils/creations.ts` has the
lists and the ready-made rules.

The ready-made rules are read from the code; the database keeps only their switch. A better default therefore reaches
everybody. Their keys are stored and must not be renamed. Rules people write are stored whole and go first, because they
said what they want.

"Then and now" starts out off: two photos of one spot are often two photos of nothing in particular.

### The server stores a recipe, the client draws

A creation is a row: which rule, what to make, the look, and the photos in order. No file is made until somebody taps
Save, so what is ignored costs nothing. The client draws with the code of the collage maker
([Create](2026-12-23-create-design.md)), and saving draws the same thing again in 3200 pixels. What is saved cannot look
different from what was seen, and the server needs no renderer.

The looks are arithmetic on the pixels (`looks.ts`), because Safari has no filters for a canvas.

Saving uploads an ordinary photo dated now and tells the server its id, so a creation is never made of a creation.

One photo with a look is stacked with its original. The original stays on top: its place in the timeline does not
change, and the copy is one tap away. If it is in a stack already, the copy joins that stack. A collage has no single
original and stands by itself, on the day it was saved.

### A treat, not a feed

At most one new suggestion a day, three waiting at a time, and two weeks until one goes away. Each rule has its own limit on
top. A rule does not use a photo twice, also not one that was turned down.

They stand in the memories row, after the memories of the day. A page of their own alone would not be found, and in front
of the memories they would be in the way for two weeks. "Not for me" offers to turn off the rule, which is how most
people will meet the rules at all.

The job is queued at the end of the nightly memories and follows each person's switch for memories. It adds no setting of
its own.

### Whose photos

Only one's own, never those of a shared space: a saved creation is a new photo in one's own library. One query in
`creation.repository.ts` finds every photo of every rule. It leaves out the archive, the locked folder, the trash, what
is kept off the timeline, and photos with a hidden person. The photos are checked again whenever a creation is read,
because something can be hidden, locked or deleted after the night it was made. A creation left with too few photos is
not shown.

Every endpoint works on the caller's rows only. There is no access to somebody else's, not for an admin either.
`creation-owner-matrix.medium.spec.ts` has the truth table and checks the database after each refused request. The
permissions are those of memories.

### Words

A rule that waits for "flowers in a garden" uses the smart search of the themed memories, with its limit for what counts
as a match. Without machine learning such a rule finds nothing.

## Tables

`creation_rule`, `creation` and `creation_asset`, all fork tables with keys onto `user`, `person` and `asset`. The
migration's `down()` drops them: a creation that was saved is a photo and stays one, and there is no older place for the
rules. `scripts/revert-to-immich.sql` drops them too.

## Upstream files

Two hooks: the job name in `server/src/enum.ts`, and `MemoryRow` in place of `ImageCarousel` on the Photos page, with the
same properties.

## Which versions see what

All endpoints are new and no response changes. Older apps, stock Immich apps and the Flutter app do not ask for creations
and see a saved one as the photo it is. The native apps get them with Create.

## The native apps

Both apps draw a creation themselves from the same recipe as the web and replay `fixtures/creations`, so a card looks the same
everywhere. What differs from the web:

- **Row**: `MemoryExtra` is a card after the memories that is no memory. The app hands it to the memories feature, which knows
  nothing of creations. Only what is drawn already is shown, so no card is empty. Nothing is shown in read-only mode or with
  memories turned off.
- **Saving offline**: the photo is uploaded like a collage, so it may go up hours later, when the page is long gone. The server
  is told only then. Until it is, the app remembers the creation with the SHA-1 of its file (`SavedCreations`) and hides the
  suggestion. At the next load it asks the server for a photo with that checksum, whoever uploaded it, reports the creation as
  saved and stacks the photo with its original. An entry older than 30 days is dropped, and the suggestion may come again.
- **Stacking**: the stack the original is in already is kept whole, with its top photo first.
- **Server without creations**: the list answers 404, and the apps show neither the row's cards nor the section under Create.
- **What an app does not know**: a creation or rule with a kind, look or layout of a later server is left out, not shown as
  something else.

## Later

- Flipbooks, films with music and comic prints, once Create can make them.

# Names given in a space, on the viewer's own photos

**Status:** implemented · **Scope:** Android and iOS (`gallery-android/`, `gallery-ios/`) · **Issue:** #1444

## Problem

Somebody names a face in a shared space. In the native apps, another member finds the person under that name in the People list,
but the details of their own photo say "Add a name".

## Why

A name given in a space is kept with the space (`shared_space_person`), never written to the other members' own `person` rows.
The server resolves it when it answers, by the identity both rows belong to. The apps ask the server about photos of others, but
read the people on the viewer's own photos from the database on the phone, and only from `person`. Its name is empty there.

Everything needed is already synced: `person_identity`, `shared_space_person`, `shared_space_person_alias`,
`shared_space_person_face` and `shared_space_member`.

## Change

The query for the people on a photo (`PEOPLE_ON` in `DatabaseCollections.kt`, `peopleOnAsset` in `PeopleQueries.swift`) follows
the server's rule (`hydrateAccessiblePeople` in `face-identity.repository.ts`):

- **Name:** the viewer's own, else the viewer's alias for the person in a space, else the space's name. Of several, the first by
  name, then the latest changed.
- **Birthday:** resolved for itself: the viewer's own, else a space's.
- **Which spaces:** those the viewer is a member of and shows on the timeline. The person must not be hidden there and must have a
  face that is shown.

The people are ordered by the name they show. The person stays the viewer's own: a tap opens their page, and an edit writes the
viewer's own name, which then comes first.

One difference is left: the server prefers a birthday typed by hand to one a space inherited, and the apps are not told which is
which. They take the latest changed.

## Not part of this

- The title of the page of the viewer's own person still reads `person` alone.
- The Flutter app reads the same way and is not changed; the native apps replace it.

## Version pairings

| Pairing | What the user sees |
| --- | --- |
| New app, Gallery server that syncs the people of spaces | The names of spaces on the viewer's own photos. |
| New app, older Gallery server or stock Immich | As before: those tables stay empty, so only the viewer's own names. |
| Old app, any server | As before. |

## Tests

`DatabaseSpacePeopleTest` and `SpacePeopleQueriesTests`, case for case: the name and birthday of a space, the order in which they
are taken, who is not used (a space off the timeline, one the viewer is not in, a hidden person, one without a face, no identity),
and the order of the list.

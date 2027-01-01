# Unidentified people filter

Status: built, 2026-12-26. Written against `main` at `4f571ac220c` (Immich base 4.0.1).

## Problem

Naming people starts on the People page, one person at a time. Nothing answers the other question: which photos still
have somebody on them I have not named? A face that recognition grouped with nobody is on no person's page at all, so
the only way to meet it is to open its photo by chance.

"Unidentified people" is a choice in the People section of the web filter panel, and a card on the Filters page of the
iPhone and Android apps. It narrows the current view to the
photos and videos with at least one unidentified face.

## Definition

A photo or video is listed for a viewer when it has at least one visible, not deleted face of one of these kinds:

1. On the viewer's own photo, a face of no person.
2. A face of one of the viewer's own people without a name.
3. On another member's photo, a face of a space person without a name, in a space the viewer is a member of.

| Case                                        | Decision                                                                                                                                           |
| ------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------- |
| A photo that also shows named people        | Listed while one face is unidentified.                                                                                                             |
| People the viewer hid                       | Not counted: hiding is how you say you do not care who this is. The photo is listed if another face on it is unidentified.                         |
| People hidden in the space, or by the owner | Not counted on another member's photo. On their own photo the viewer's own person decides.                                                         |
| Pets                                        | Not counted, neither a person marked as a pet nor a pet's face that was not grouped.                                                               |
| Videos                                      | The same as photos. Faces on videos are grouped less often, so more of them are of no person; they can be named by hand or deleted like any other. |
| A name of only spaces                       | No name.                                                                                                                                           |
| Faces the owner deleted, or invisible ones  | Not counted.                                                                                                                                       |
| `hasUnidentifiedPeople=false`               | No filter. "Everybody on it is named" is a different question, and photos without faces would have to be decided first.                            |

### Whose names count

A name belongs to an owner, so the same person can be named for one user and not for another. The filter follows what
the viewer is shown elsewhere. A person has a name as soon as the viewer can see one: their own person's name, their
nickname for a space person, or the name a space gives the same identity. Those spaces are the ones on the viewer's
timeline, as on the People page, plus the space being browsed, or every
space of theirs that the album being browsed is linked to.

On another member's photo the filter reads the space's people, never the owner's. When the owner named somebody and the
space has no name for them, the photo is listed for the other members: to them that person is unidentified, and the
answer does not tell them that the owner knows better.

Two kinds of face on somebody else's photo never count, because the viewer can do nothing about them:

- A face of no person. Only the owner is shown those (#437).
- Any face on a photo that reaches the viewer only through a partner or a shared album. Only its owner can name it.

A shared link's session carries the link owner's id, so the filter would tell a visitor whom the owner has not named.
It is refused with a 400, as other viewer-specific filters are.

## Where it works

`hasUnidentifiedPeople` is an optional boolean on the timeline buckets and bucket, metadata search, smart search and its
facets, filter suggestions, and the filtered map. The web panel sends it on Photos, albums, spaces, the map, Recently
added and search. It combines with every other filter by AND, and lives in the address as `unidentified=true`, so it
survives a reload and a shared address. The People page links to `/photos?unidentified=true`.

The phone apps ask `POST /search/options` for their filter lists and the timeline buckets, metadata search or smart
search for the photos. All four take the field, so the apps decide nothing on the device, and hidden people, removed
faces and names of other members follow the definition above. The card is on every page that has the Filters page: the
Library, albums, spaces and their albums, a person, a place, Favorites, the Archive, Videos, Recently added and Recently
taken. It is a card of its own, not a row in the People sheet: a card can be a quick filter, be moved or be hidden, and
the sheet's rows are people with a count. The People pages of the apps have no menu of actions, so they do not link to it.

It is not on the statistics, random and large-assets searches. Upstream's structured `filter` (V3) has no such field, so both together are refused rather than answered too widely.

The responses that describe the panel (filter suggestions, smart search facets, search options availability) gain an optional `hasUnidentifiedPeople`: whether the set the other filters
leave has such a photo. The choice is hidden when it is false, and stays while it is selected so it can be cleared.

## Query

`server/src/gallery/utils/unidentified-people.ts` is the one definition; `withAssetFilter` adds it, so every surface has
the same answer. It collects the ids from the few unnamed people through the existing face indexes, and probes them per
photo. It only narrows what the surface already allows and grants nothing.

An album's spaces are looked up inside that definition, from the album the request names. They were once resolved by each
caller, and the map and the searches did not, so the album's grid listed photos its search missed.

### Query cost

Measured on PostgreSQL 19 on 60,000 generated photos: 52,000 of the viewer's own, 36,000 of them with faces, 72,000
faces, 1,750 unnamed people and 2,973 faces of no person, all of it also in a space. Median of 7 requests over HTTP:

| Request                        | Owner, off | Owner, on | Member, off | Member, on |
| ------------------------------ | ---------- | --------- | ----------- | ---------- |
| Timeline buckets               | 33 ms      | 34 ms     | 44 ms       | 55 ms      |
| Largest month                  | 15 ms      | 27 ms     | 13 ms       | 31 ms      |
| Filter panel lists             | 82 ms      | 114 ms    | 89 ms       | 153 ms     |
| Timeline buckets, in the space |            | 44 ms     |             | 44 ms      |

No migration: `asset_face_personGroupId_assetId_idx` and its partial sibling already find both the faces of a person and
the faces of none.

The form of the check matters. As a plain `IN (subquery)`, and also as `IN (SELECT unnest(ARRAY(…)))`, one of the filter
panel lists took over a minute: the planner turned it into a join that read every collected id again for each photo. It
happens when the plan is cached and the library has a single camera make, because the planner then expects one photo.
`IS TRUE` around the check keeps it a hash that is built once. `unidentified-people-query-cost.medium.spec.ts` guards it.

## Versions

| Pairing                               | Result                                                                                                    |
| ------------------------------------- | --------------------------------------------------------------------------------------------------------- |
| Older Gallery app, newer server       | Nothing changes: it does not send the field and ignores the new response field.                           |
| Newer web app, older server           | The response field is absent, so the choice is hidden.                                                    |
| Newer phone app, older server         | `unidentifiedPeople` is not in `GET /server/features`, so the card is hidden and the field is never sent. |
| Stock Immich app, Gallery server      | Nothing changes.                                                                                          |
| Stock Immich server, Gallery database | Nothing changes: no schema.                                                                               |

The phone apps need the feature flag because an older server ignores a query parameter it does not know and would answer
with every photo, and because a filter can be restored before the availability answer is there.

## Not done

- What an album search covers without the filter. A photo that a member contributed to the album through a space off the
  viewer's timeline, or that is also in such a space directly, is in the album's grid but not in its search
  (`albumConfinedToViewer`, on purpose) nor, when contributed, on its map. The filter narrows those sets as they are.
- A photo that is both in a space and shared by its owner as a partner or in an album still counts when only the owner
  has named the person, even though the partner view shows that name.

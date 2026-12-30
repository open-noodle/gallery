# A Tags page in the phone apps

**Date:** 2026-12-30
**Status:** proposed, built in both apps with one small server call
**Branch:** `mb-dev/phone-tags-page`

## Why

The web has a page for tags. The apps show a photo's tags and can search by them, but nobody can look through the tags they have.

## What it does

- **Collections** has a shelf "Tags" after Places: up to twelve tags of the first level, those with the most photos first. It is not
  there while the person has tags turned off, has none, or the phone never read them.
- **The Tags page** lists one level by name, each tag with a cover and a count. A tag with others inside it opens that level, whose
  first row is "All photos". Any other tag opens its photos. The search finds tags at every level below the page, by the whole path.
- **A tag's photos** are a normal list: viewer, selection, sharing, search and filters. They are what the web's page shows: the tag and
  those below it, the viewer's own archived photos too, and the photos of the Spaces on their timeline.
- **A tag in a photo's details** opens that list. It used to search the Library for the tag; the list has the same search on it.

## Two people, one path

A Space's photos bring their owners' tags. Two people may both have `Trips/Ski`, as two rows with two ids. The page shows the path once,
with both ids, the viewer's own first, and asks for photos with any of them. Smart search wants every tag it is given on one photo, so a
text search on the page takes the viewer's own id only.

## Selecting on iPhone

Lists like Favorites and Places select photos on iPhone only while searching. A tag's list has its own selection bar, because sharing
the photos of a tag is a main reason to open it. An archived photo stays in the list, so Archive does not take it away there.

## The server call

`GET /tags/overview` answers `[{ value, tagIds, assetCount, coverAssetId? }]`: the tags of `GET /tags`, grouped by path, with the count
and the newest photo of the tag and those below it, over the same photos as the list above. Without it an app would ask once per tag.

It lives in `server/src/gallery/`. It costs one grouped query over `tag_closure` and `tag_asset`. On a made-up database with 200,000
photos, 400,000 tag links and 700 tags it took about 1.5 seconds. The apps show the last answer first, so nobody waits for it twice.

## The apps read, they do not sync

Photo tags are not synced to the phones. The last answers (the list, and the ids of each tag's photos) are kept in the account's server
cache, so the page works offline as it was last seen, and neither app's database changes. The photos themselves are the synced ones: a
photo the server names and the phone does not have is left out.

## Which versions meet

| App               | Server                | What is seen                                                                                                                                                                                                                              |
| ----------------- | --------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| older Gallery app | with `/tags/overview` | as before; it never asks for it                                                                                                                                                                                                           |
| this app          | Gallery without it    | the tags by name from `GET /tags`, without counts and covers                                                                                                                                                                              |
| this app          | Gallery up to 6.0.0   | the same, and a tag's photos without the viewer's archived ones: that server refuses the wider question. A parent tag that only somebody else in a Space has is not in its `GET /tags`, so "All photos" of that level misses those photos |
| this app          | Immich                | the tags by name; photos are asked for one tag at a time (`tagId`), since Immich ignores `tagIds`                                                                                                                                         |
| Immich's app      | with `/tags/overview` | as before                                                                                                                                                                                                                                 |

## Left out

- **Creating, renaming, deleting tags.** The web does that.
- **Albums with the tag** come with the tags for albums (`mb-dev/album-tags`), above the photos as on the web.

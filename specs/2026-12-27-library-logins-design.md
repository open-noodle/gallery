# One library, several logins

**Date:** 2026-12-27
**Discussion:** [open-noodle/gallery#1613](https://github.com/open-noodle/gallery/discussions/1613)
**Scope:** server (sign-in, uploads, sync, sockets, the asset filters) and web. No phone app changes: the installed iPhone and Android apps work as they are.

## Problem

Two people who keep one family library have two accounts, so they have two libraries. Partner sharing and Spaces show one account's photos to the other, but people, faces, albums, favourites, trash and duplicates stay separate: the same child is named twice, the same photo is kept twice, and neither account can tidy up the other's photos. What they want is one library that both use, each with their own sign-in, and a record of who added what.

## Decision

An account can **work in the library of another account**. It signs in with its own email and password, and from then on every library request acts as the owner of that library. Everything else (its password, sessions, API keys, PIN, notifications, preferences and administrator rights) stays its own. Each upload records who added it.

It is off until an administrator sets it up for an account (user details → Library). There is no invitation: on a self-hosted server the administrator already creates the accounts, and an invitation would need a second screen and a pending state for the same result.

### Alternatives

- **Widen every access check.** Let `checkAccess`, and each query that filters by `ownerId`, accept a set of owners. That is upwards of a hundred upstream queries and predicates, each a place where a forgotten one leaks or hides something, and all of them conflict on a rebase. The phone apps would still see a photo with someone else's `ownerId` as not their own: no trash, no free-up-space, no backup match.
- **Share the credentials.** Works today, and gives both people the administrator rights, password and PIN, with no record of who added what.
- **Act as the owner at sign-in** (chosen). One place decides, `AuthService.authenticate`, and every service below it runs unchanged.

## How it works

`library_login` holds one row per login: `userId` → `ownerId`. `enterLibrary` (`server/src/gallery/utils/library-login.ts`) runs at the end of `authenticate` and looks up `LOGIN_SCOPES`, an exhaustive `Record<Permission, …>`, by the permission the route declares:

| Scope     | The request acts as                                             | Routes                                                                                                            |
| --------- | --------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| `library` | the owner's id and quota, the login's own name, email and rights | assets, albums, people, faces, tags, memories, stacks, shared links, Spaces, search, timeline, map, sync, uploads |
| `login`   | itself                                                          | account, password, PIN, sessions, API keys, passkeys, notifications, preferences, **every administrator route, and every route without a permission** |
| `owner`   | nobody: 403                                                     | changing partners, cluster groups and workflows                                                                   |

A new upstream permission does not compile until it is classified, and `library-login.spec.ts` snapshots the scope of every route. `isAdmin` is never taken from the owner. A login that is an administrator itself keeps those rights, as itself.

`GET /users/me`, the login response and the sync stream report the **owner's id** with the login's own name and email. The apps compare that id with `asset.ownerId` to decide what is theirs (backup matching, trash, free up space), so they work in the library without an update. The profile picture is not reported, because the app would ask for the owner's. The web shows a login its own picture, which it takes from `GET /library-people`.

### Shared, and personal

| Shared by everyone in the library                                                    | Personal                                                              |
| ------------------------------------------------------------------------------------ | --------------------------------------------------------------------- |
| photos, albums, people, faces, tags, stacks, memories, shared links                  | email, password, PIN, passkeys, OAuth link                            |
| favourites, hidden people, archive, trash: one deletes, it is deleted for all        | sessions and API keys                                                 |
| Spaces the owner is in, partner photos the owner receives, storage quota             | administrator rights, language, theme, preferences, notifications     |

The **locked folder is the owner's alone**. A login's session is never elevated for the library, it cannot lock a photo (it could not get it back), and its phone receives a locked photo as a blank row: id, checksum and visibility only, so its backup does not upload it again.

A comment a login writes is the owner's.

### Who added it

`asset_added_by` holds `assetId` → `userId`, written on every upload by a signed-in account of a shared library. API keys and the CLI record the account the key belongs to. An upload may name another account of the same library with `addedById`, which the Google Photos importer offers. When a library gets its first login, everything its owner already has is recorded as added by the owner; files from external libraries and shared-link visitors have no record.

`GET /assets/{id}` returns `addedBy`, and the timeline, search, suggestions and map take `addedById`, only for people of that library. In anyone else's hands the filter matches nothing, so it does not disclose who uploads.

### Sharing with a login

An album, Space or partnership shared with the login's own account would never be seen, because the login reads the owner's. So nobody can share with a login: `refuseSharingWithLogins` runs where a person is added (a new album, an existing album, a Space, a partner), and `GET /users` and the members of user groups leave logins out, which empties them from the pickers of every client, older ones included. Sharing with the owner reaches everyone in the library. Redirecting the share to the owner was the alternative; it would show the sender a name they did not choose.

What was shared with the account before it became a login stays, out of reach, and is there again when it returns to its own library. The confirmation says so.

### Setting up and ending

Adding a login is refused when the account has any photos, including in the trash (they would become unreachable; the card says so instead of offering a library), when it is already in a library, when others work in its library, and when the owner itself works elsewhere. Adding or removing signs the account out everywhere, so a phone never mixes two libraries in one database.

Deleting the owner's account, also when it can still be restored, does the same for each of its logins: the link is cleared and every session is signed out (`LibraryLoginService.onUserTrash`), and the next sign-in opens the login's own library. Restoring the owner connects nobody again; an administrator adds the login again, by the same rules, so one that has uploaded to its own library meanwhile is refused. What a login added before stays with the owner and keeps "Added by".

### The way out

Removing the login returns the account to its own, empty library; what it added stays. The photos it added can be moved to it by `asset_added_by`, by changing `ownerId`. That move is not built. It cannot restore what one library merged: a file both people uploaded exists once, and names, favourites, albums and hiding belong to the library rather than to a person.

## Versions

| Pairing                              | What it sees                                                                                                 |
| ------------------------------------ | ------------------------------------------------------------------------------------------------------------ |
| installed Gallery apps, this server  | the library, as its owner would, with the login's own name; no "Added by"                                    |
| new web, older server                | nothing of this: `GET /library-people` fails and the filter, the row and the import choice stay hidden        |
| stock Immich apps, this server       | the same as the installed Gallery apps                                                                       |
| stock Immich server on this database | the login is an ordinary account with an empty library; the two tables are ignored, or dropped by the revert |

## Known limits

- After the owner unlocks a photo, a login's phone gets the photo but not its details (date, place) until the app syncs from scratch.
- Deleting the login's account deletes its rows in `asset_added_by`. The photos stay.
- Spaces and partner photos other people share with the owner become visible to the login.

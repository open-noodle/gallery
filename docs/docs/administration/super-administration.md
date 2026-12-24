# Super-administration

Super-administration is a separate role for selected administrators. A super-administrator can open, edit, adjust, archive and trash any user's photos, organize their albums and manage any Space, from the normal interface. Photos keep their owner, and nobody joins an album or Space to do this. Being an administrator does not grant it: the server operator grants it to specific administrators.

What a super-administrator can do with another user's photos and albums:

- Browse a user's timeline from **Administration → Super-administration**, and open any of their photos, albums or Spaces.
- Change a photo's date, description, location and rating, rotate or crop it, and run its jobs.
- Archive, hide or unarchive photos, move them to trash and restore them.
- Add photos to an album or to a Space, and manage other users' albums and who they are shared with.
- Manage any Space as its owner: change its settings, add and remove members and change their roles, add and remove photos, link albums, libraries and folders, name, merge and hide its people and fix their faces, or delete it.
- Grant the role to other administrators, and revoke the roles they granted.

A super-administrator can never see or change photos in someone's locked folder, move a photo into the locked folder, or permanently delete another user's photo. The role also does not create public share links to other users' photos or albums: a super-administrator can only make the links they could make without it. Trashed photos go to their owner's trash, where the owner can restore them until the trash is emptied. Photos of deleted or deactivated accounts are not reachable.

## Granting the first role

Grant the role to the first administrator from the [server CLI](./server-commands.md):

```bash
docker exec -it immich_server immich-admin grant-super-admin
```

The role is active as soon as it is granted: there is no separate switch or key. The administrator sees **Super-administration** under **Administration**.

Until someone holds the role, every administrator sees **Super-administration** under **Administration** with these instructions, and the first administrator's onboarding has an optional step that explains it. Skipping it changes nothing.

## Browsing a user's library

**Administration → Super-administration** lists the other active users. Choosing one opens their timeline, with a banner naming the owner. Select photos to add them to an album or Space, move them to trash, download them, or use the menu to rotate, change the date, description or location, or archive them. In the photo viewer, the usual edit, archive and trash controls appear for photos a super-administrator may change.

## Managing Spaces

**Administration → Super-administration** lists every Space on the server. Opening one shows the usual Space pages with a banner and the owner's controls on the Photos, Albums, People and Members tabs and in the Space menu, whether or not the super-administrator is a member. The super-administrator is not added as a member. Their own Space settings, such as hiding a Space from their timeline or leaving it, still follow their real membership.

In the mobile app, a super-administrator gets an **All Spaces** button on the Spaces tab. Opening a Space from it shows the same banner and owner controls. A Space the super-administrator is not a member of is not synced to the phone, so its photos and albums load from the server each time, and need a connection.

## Activity log

The **Recent activity** section of **Administration → Super-administration** lists, newest first, every change a super-administrator made to another user's photos, albums or Spaces, and every grant and revocation. Each entry names who made the change, what they changed and whose it was, and shows each changed value before and after: for example a date from 1 Jan 1970 to 14 Jun 1998, or a member's role from Viewer to Editor. Only super-administrators can see the whole log.

## What owners see

Every user can see the changes super-administrators made to their own photos, albums and Spaces under **Account Settings → Changes by super-administrators**, with the same before and after values. Each change also sends the owner one notification: editing 50 of someone's photos at once is one notification, not 50. Selecting it opens that settings section.

## Granting and revoking

The **Super-administrators** panel lists the accounts that hold the role and lets a super-administrator grant it to another administrator. Each super-administrator can revoke only the roles they granted. A role the server operator granted with the CLI can only be revoked with the CLI:

```bash
docker exec -it immich_server immich-admin revoke-super-admin
```

The CLI is also the way back in if every holder is locked out. A revocation takes effect on the revoked account's next request. Nobody can revoke their own role from the web app.

Only active administrators can hold the role. If a holder is demoted or their account is deactivated, the role stops working until they are an active administrator again.

## Protected accounts

While an account holds the role, no other administrator can reset its password or PIN code, change its email, remove its admin status or delete it from **Administration → Users**. This includes other super-administrators. Revoke the role first, then make the change. Name, quota, storage label and "require password change" can still be edited.

This protection has limits, so grant administrator access accordingly:

- Anyone who can change the server's OAuth settings could still sign in as a super-administrator through an identity provider they control.
- Any administrator can upload and restore a database backup. A backup they have edited can give their own account the role, and restoring one replaces the activity log.
- Anyone with access to the server itself or its database is outside this protection.

## Audit

Every grant and revocation, and every change a super-administrator makes to another user's content, is recorded in the `super_administrator_activity` table with the acting account, the content owner, the photo, album or Space, the operation, what changed and the time. The [activity log](#activity-log) shows the same entries. Gallery refuses to roll back to an earlier release, or to run the [switch-back guide](/guides/switch-back-to-immich), while that table has rows. [Save a copy and empty it](/guides/switch-back-to-immich#save-the-super-administration-log) first.

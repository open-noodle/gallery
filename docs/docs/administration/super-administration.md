# Super-administration

Super-administration is a separate role for selected administrators. It lets them browse photos across every account and correct a photo's date, without becoming the owner and without joining any album or Space. Being an administrator does not grant it: the server operator turns it on and grants it to specific administrators.

What a super-administrator can do today:

- Browse Timeline, Archive and Hidden photos of every active account, search by file name, owner or photo ID, and view thumbnails.
- Correct a photo's date and time. The owner keeps the photo, and Gallery records the change under the super-administrator's account.
- Grant the role to other administrators and revoke it from them.

Locked folder content, videos, trashed photos and photos of deleted accounts are never shown. Super-administration cannot download originals, share, delete or change other metadata.

## Turning it on

1. Generate an access key:

   ```bash
   node -p "require('node:crypto').randomBytes(32).toString('base64url')"
   ```

   Any 43-character unpadded base64url string from a secure random source works.

2. Add it to your `.env` file as `GALLERY_SUPER_ADMIN_KEY=<key>` and restart the stack.

3. Grant the role to the first administrator from the [server CLI](./server-commands.md):

   ```bash
   docker exec -it immich_server immich-admin grant-super-admin
   ```

4. Give the key to that administrator through a separate channel. It is not their password.

The administrator then opens **Administration → Super-administration**, enters the key and works in a 15-minute session. The banner at the top shows that the session is active. **Exit super-administration** ends it immediately, and leaving the page ends it too.

To turn super-administration off everywhere, remove `GALLERY_SUPER_ADMIN_KEY` and restart. Changing the key ends every open session.

## Granting and revoking

Inside an active session, the **Super-administrators** panel lists the accounts that hold the role and lets a super-administrator grant it to another administrator or revoke it. A revocation takes effect on the revoked account's next request. Nobody can revoke their own role from the web app; ask another super-administrator, or use `immich-admin revoke-super-admin`, which is also the way back in if every holder is locked out.

Only active administrators can hold the role. If a holder is demoted or their account is deleted, the role stops working until they are an active administrator again.

## Protected accounts

While an account holds the role, no other administrator can reset its password or PIN code, change its email, remove its admin status or delete it from **Administration → Users**. This includes other super-administrators. Revoke the role first, then make the change. Name, quota, storage label and "require password change" can still be edited.

The access key protects against the remaining ways someone could sign in as a super-administrator, for example by changing the OAuth configuration: without the key they still cannot open a session. Anyone with access to the server itself or its database is outside this protection.

## Audit

Every session start and end, date change, grant and revocation is recorded in the `super_administrator_audit` table with the acting account, the affected account or photo owner, and the time. Gallery refuses to roll back to an earlier release, or to [switch back to Immich](/guides/switch-back-to-immich), while that table has rows. Export it from PostgreSQL first, then clear it.

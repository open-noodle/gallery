# Selected-account super-administration

Proposal for [issue 916](https://github.com/open-noodle/gallery/issues/916). The reported inability to correct another user's uploaded photo is the starting example; the requested feature is now broader than metadata editing.

Status: the role, its account protection, cross-user management of unlocked photos and albums through the ordinary interface, Space management without membership (settings, members, photos, albums, folders, libraries and the people and face tools) on web and mobile, an activity log with before and after values, and owners' own view of changes with a notification per action, and the first-administrator setup notice are implemented. Transferring a photo to another owner is not yet built.

## Implemented

### Owner decisions (2026-12-12)

After testing a first version that needed an operator access key and a 15-minute context, and offered only a date-correction page, the owner chose:

- **Always on.** The role alone grants the authority, in every view of the normal interface. There is no access key, context, token or mode switch. The role is still opt-in: nobody holds it until the operator grants it from the CLI.
- **Revocation by the grantor.** A super-administrator revokes only the roles they granted themselves. A role the operator granted from the CLI is revoked only from the CLI. This stops a newly granted holder from removing the person who granted them.
- **One library at a time.** A super-administrator browses one user's timeline the way Immich shows a partner's, and any album, Space or photo they open by id works.
- **Owners are kept.** Edits never change the owner. Transferring ownership is wanted too, as a separate change.

After testing that version the owner also chose (same day):

- **A readable activity log.** The audit was written but never shown. Super-administrators now read it on the super-administration page, with names and what changed, rather than the copy only promising that changes are "recorded".
- **Mention it at setup.** The first administrator's onboarding gets an optional step, and every administrator sees the setup instructions on the super-administration page while nobody holds the role.
- **Manage Spaces.** A super-administrator manages any Space as its owner without joining it.

After testing Space management the owner chose (same day):

- **Before and after.** An entry shows what changed from what (a member's role from Viewer to Editor, a date from 1970 to 1998), in the log and in the Space's own feed.
- **Fully featured Spaces before the PR**, on web and on mobile: the people and face tools and linked libraries too.
- **Owners see changes to their own items** on a page in their account settings, and get one notification per action (a bulk edit of 50 photos is one notification).
- **People-list entries name the list.** Changes on a Space's People tab read "added a person to a Space's People list" with "On the People list: Gardener", so they are not mistaken for a member being added.
- **Onboarding back button left as Immich has it.** On the last onboarding step (Mobile app) the back button names the step before it, which is now the super-administration step. Pressing Done marks the server onboarded first, which drops the server steps, so for a moment before the page changes the button names the previous user step instead. Stock Immich does the same with its Backup step. Fixing it would add logic to upstream's onboarding page, so it stays.

### Enabling it

The operator grants the first role from the server's admin CLI: `immich-admin grant-super-admin`, which asks for the administrator's email. `revoke-super-admin` removes it. No environment setting is involved; removing every role turns the feature off.

### Who holds the authority

`isSuperAdministrator` (`src/gallery/utils/super-administrator-access.ts`) is true only for a request authenticated with a session (no API key, no shared link) by an administrator whose account is active and not deleted and who has a row in `super_administrator`. It is rechecked on every request, so a revocation, demotion or deactivation applies to the next request. Stock Immich clients signed in as a holder get the same authority on the ids they ask for; nothing they decode changes.

### What it grants

Every grant runs after upstream's and the fork's own grants, over the ids they refused, so owners, partners and Space members keep their usual paths and write no audit row. Every grant excludes Locked assets and content whose owner is deleted or deactivated. The motion video of a live photo stays Hidden when its photo is locked, so `checkAssets` also refuses an asset that is the motion video of a Locked photo.

`peekAssetEditAccess` answers which assets the caller may edit without recording anything; only reads use it (the asset response's `canEdit`, the editable subset of a selection). A write uses one of the two functions in the table.

| Operation on another user's content | Where it is decided |
| --- | --- |
| View, thumbnail, download, read edits; read albums, Spaces, stacks; browse a user's timeline | `checkAccess` (`withSuperAdministratorGrant` after `galleryAccessGrants`) for `AssetRead`, `AssetView`, `AssetDownload`, `AssetEditGet`, `AlbumRead`, `AlbumDownload`, `SharedSpaceRead`, `StackRead`, `TimelineRead` |
| Image edits (crop, rotate, mirror) | `checkAccess` for `AssetEditCreate`, `AssetEditDelete` |
| Add to an album; manage an album, its sharing and its photos | `checkAccess` for `AssetShare`, `AlbumUpdate`, `AlbumDelete`, `AlbumShare`, `AlbumAssetCreate`, `AlbumAssetDelete`, `AlbumUser*` |
| Description, date, location, rating, metadata, jobs, faces | `requireAssetEditAccess`, which records the change |
| Tags | `resolveAssetEditAccess` in `TagService.bulkTagAssets`, then `auditSuperAdministratorTags` for the links it added |
| Archive, unarchive, hide | `checkAssetManageAccess` at the owner gate of `AssetService.update` / `updateAll` |
| Move to trash, restore from trash | `requireAssetTrashAccess` in `AssetService.deleteAll` and `TrashService.restoreAssets` |
| Add to a Space the caller can edit | `requireSpaceShareAccess` |
| Read and manage any Space as its owner | `requireSpaceReader` / `requireSpaceManager` in `SharedSpaceService` (see Spaces) |

Refused to a super-administrator on another user's content: a share link to it (see Share links), anything on a Locked asset, moving an asset into Locked, permanent deletion (a request that mixes in another user's asset is refused before anything is written), re-linking a motion photo, duplicate grouping, stacking, memories, and a Space member's own settings. Upstream's `AssetUpdate`, `AssetDelete` and `AssetCopy` keep their owner-only meaning; the grants are added only at the call sites above.

#### Share links

The role never publishes a share link. `SharedLinkService.create` and `addAssets` check `AssetShare` and `AlbumShare` as `linkPublisher(auth)`, the caller without the super-administrator grant, so a holder links only what they could link without the role: their own photos, a partner's, or an album they own or edit. The first version allowed it, and review showed why it should not: an album link kept serving after the role was revoked and was missing from the owner's list of links, and a photo link was created but opened empty, since `sharedLinkAssetIsServable` serves only the creator's own or Space-tethered photos. Serving such links would need a live role check on every anonymous request and a place for owners to find and remove them. It would also make switching back harder: links live in Immich's own `shared_link` table, so one made through the role would remain after a switch, on a server with no role to check. A Space link needs a real Owner or Editor membership (`requireSpaceEditor`), so the Space pages hide the link button from a super-administrator without one (`canPublishLinks` on web, `spaceLinkPublisherProvider` on mobile). A holder can still add someone's photo to an album of their own, or add themselves to an album as an editor, and link that album; both are recorded and notify the owner.

The trashed photo sits in its owner's trash, so the owner's trash retention still applies and the owner can restore it.

`canManage`, an optional field on single-asset reads, tells the web viewer whether to show archive and trash for a photo the caller does not own. An older server omits it and the viewer shows those controls only to the owner, as before.

### Spaces

Where the caller's own membership does not allow a request, `SharedSpaceService` lets a super-administrator act with owner authority without inventing a membership row. Only the methods that call the two helpers take part, so each is a reviewed opt-in:

- `requireSpaceReader` (reads, nothing recorded): `get`, `getMembers`, `getLinkedAlbums`, `getAlbumFolders`, `getActivities`, `getAssetLinkedAlbums`, and the Space people reads (`getSpacePeople`, their statistics, faces, thumbnails and assets).
- `requireSpaceManager(minimumRole)` (writes): `update` (every setting, the owner-only ones included), `remove`, `addMember`, `updateMember`, `removeMember` of another member, `addAssets`, `removeAssets`, `linkAlbum`, `updateAlbumLink`, `setAlbumFolder`, `createAlbumFolder`, `updateAlbumFolder`, `deleteAlbumFolder`, `linkLibrary`, `unlinkLibrary`, and the people and face tools: `createSpacePerson`, `updateSpacePerson`, `deleteSpacePerson`, `mergeSpacePeople`, `deduplicateSpacePeople`, `updateSpacePersonRepresentativeFace`, `attachFaceToSpacePerson`, `detachFaceFromSpacePerson`, `createSpaceAssetFace`, `deleteSpaceAssetFace`, and confirming, rejecting or ignoring a face suggestion. `unlinkAlbum` checks the same authority before its album-owner arm, so the change is recorded as a Space change. Each public write is a thin wrapper: gate, the unchanged body (`…Unchecked`), then the record.

Both return the caller's membership when it suffices. Otherwise they return a stand-in with the owner role that carries the Space's creator, and each write records one audit entry against the Space and its creator once it has succeeded (`recordSuperAdministrator`), so a refused or failed write records nothing. A super-administrator who is also a member below owner gets the same authority, and `get` reports the owner's member-management controls to them. Left with members: the caller's own settings (hide from my timeline, share person metadata, per-album timeline hiding, the hide previews, leaving, viewed state), "add all my photos" and Space person aliases (both the caller's own).

A merge that collapses two of a Space's people is normally refused unless the actor can edit that Space as a member (the cross-owner merge policy). `mergeSpacePeople` passes `managedBySuperAdministrator` to `IdentityMergePropagationService`, which treats the managed Space as editable (`managedSpaceIds`); fan-out of the merge into other Spaces still needs a real role in each.

The Space's own activity feed records the super-administrator as the actor of member and album changes, the same as for an owner.

### Web

**Administration → Super-administration** lists the other active users, each linking to `/super-administration/{userId}`: that user's timeline with a banner naming the owner, and actions applied to the whole selection (add to album or Space, trash, download, rotate, date, description, location, archive). The personal views keep their owner-only filters. In the photo viewer, `canEdit` and `canManage` light up the usual edit, archive and trash controls. The navigation entry and the page appear when `GET /gallery/super-administration/status` says the caller holds the role (`available`). While it says nobody holds the role (`configured: false`), every administrator sees the entry and a page that explains the role and the CLI command; the same text is an optional step of the first administrator's onboarding (`galleryOnboardingSteps`, one spread into upstream's onboarding steps). An older server answers 404, or omits `configured`, and everything stays hidden.

The page also lists every Space (`GET /gallery/super-administration/spaces`), each opening the ordinary Space pages, and the activity log (see Audit). On a Space page, `spaceAuthority` (`web/src/lib/gallery/super-administration/space-authority.ts`) gives a super-administrator the owner's controls on the Photos, Albums and Members tabs and the Space menu, with a banner, while their own settings and Leave still follow their real membership. The People tab, the person page and the Space album page use the same authority.

### Mobile

The app asks `GET /gallery/super-administration/status` only for an administrator on a server that serves Spaces (`superAdministratorProvider`, `mobile/lib/gallery/super_administration/`). A 404 (older server), 403 or any failure reads as "no role", so older servers and stock Immich change nothing. A holder gets an **All Spaces** button on the Spaces tab (the same list as the web page) and, on a Space, the owner's controls with the web's banner (`spaceAuthority`, same table as web, unit-tested against it): the Space menu, members, settings, albums, folders, people. The phone syncs only Spaces its account is a member of, so for a Space the holder is not a member of (`spaceReadFromServerProvider`) the timeline, a linked album's photos and a Space person's photos come from `/timeline/buckets` and `/timeline/bucket` through search's browse mode (`serverTimelineService`), and the linked albums and folders from `GET /shared-spaces/{id}/albums` and `/album-folders`. Those are re-read after each change instead of waiting for a sync. The member's own "show in my timeline" toggle is hidden there, since there is no member row to hold it.

### Role assignment

`super_administrator` holds one row per assigned account, keyed to `user.id` (`ON DELETE CASCADE`, listed in `gallery-upstream-fks.json`), with the granting super-administrator (null for an operator grant) and the time. A demoted, disabled or deleted holder keeps the row and gets nothing from it.

| Path | Who | Notes |
| --- | --- | --- |
| `immich-admin grant-super-admin` / `revoke-super-admin` | Installation operator | Bootstrap and recovery. Grant requires an active administrator. Audited as `role.grant.operator` / `role.revoke.operator` with the subject as actor. |
| `PUT /gallery/super-administration/roles/{id}` | A super-administrator | Grant requires an active administrator. Audited as `role.grant`. |
| `DELETE /gallery/super-administration/roles/{id}` | The super-administrator who granted that role | Refused for an operator grant and for a role someone else granted; self-revocation is refused too, so the web can never remove the last holder. Audited as `role.revoke`. |
| `GET /gallery/super-administration/roles` | A super-administrator | Holders, with whether the role is effective, who granted it and whether the caller may revoke it, and the administrators who could receive it. |

### Account protection

While an account holds an assignment (effective or not), `UserAdminService.update` and `.delete` refuse, for any actor other than the account itself, a password reset, a PIN set or clear, an email change, an administrator-flag change, and deletion. Other super-administrators are included. Name, quota, storage label, avatar and "require password change" stay available. The admin edit form always resubmits email and the administrator flag, so only a changed value counts. The guard is one call per method into `src/gallery/utils/super-administrator-protection.ts`.

Open: without the access key, an ordinary administrator who changes the OAuth configuration to an identity provider they control could sign in as a holder. Closing it needs the caller on `SystemConfigService.updateAdminConfig`, an upstream signature, so it waits for a decision. An ordinary administrator can also upload and restore a database backup (`POST /admin/database-backups/upload`, then the `restore_database` maintenance action). An edited backup can carry a `super_administrator` row for their account, and a restore replaces the log. Closing that means restricting Immich's restore feature, so the user documentation states it instead. The host operator remains able to do anything; the role is not a confidentiality boundary against them.

### Audit

`super_administrator_activity` records role changes and every write that only the role allowed: the real actor, the content owner, the target, the operation and, where the operation alone does not say, `details` (jsonb): the fields an edit set with each one's value before and after (`changes`, read from the row before the write; a date is stored in the photo's own time zone), the member and their role before and after, the number of photos added or removed, the album, library or Space person concerned, or the name of a Space since deleted. Operations are the `Permission`, `asset.trash`, `asset.restore`, `sharedSpaceAsset.create`, the Space changes `sharedSpace.update`, `.delete`, `.member.add|update|remove`, `.asset.add|remove`, `.album.link|unlink|update`, `.folder.create|update|delete`, `.library.link|unlink`, `.person.create|update|delete|merge|deduplicate`, `.person.face.confirm|reject|ignore|assign|unassign`, `.face.create|delete`, and the role changes. One edit records one entry: archiving is an `asset.update` whose fields include `visibility`. Reads are not recorded. A request the checks refuse records nothing; a request that filters a selection (adding several photos to an album) records the photos it was allowed to add. Tagging is recorded right after the tags are linked, one `asset.update` for each photo that gained a tag, with the caller's own tags on it before and after; other people's tags on the photo are left out, since tags are private to their user. Removing one's own tag is the tag owner's right, not the role's, and is not recorded. A bulk change of any size is stored in one transaction, in batches under Postgres's 65,535-parameter limit, so its entries share one `createdAt` and are all stored or none. The table is not named `*_audit`: in Immich that suffix marks a sync audit table, which `SyncService.onAuditTableCleanup` empties after 31 days (upstream's `sync.service` medium spec checks every `*_audit` table is cleaned), and this log is kept until the operator clears it.

`GET /gallery/super-administration/activity` returns the newest entries first, readable by role holders only, with the actor, owner, member and linked-album names and the target's type and name looked up from whichever table holds its id (null once deleted). It pages by entry (`before` is an entry id, compared on `(createdAt, id)` read from that row), since entries of one bulk change share a timestamp.

Owners read the entries about their own content from `GET /gallery/super-administration/changes`, open to every signed-in account, in a **Changes by super-administrators** section of their account settings (`SuperAdministrationChangesSettings`, one line in upstream's `UserSettingsList.svelte`). Every audited action also adds one notification per affected owner (`notifyOwnersOfSuperAdministratorChange`, `NotificationType.Custom`), never to the actor, so a bulk edit is one notification; the web bell opens the settings section from it (one `Custom` case in upstream's `NotificationPanel.svelte`, through `galleryNotificationLink`). The Space feed's role change reads "changed Carol's role from Viewer to Editor" when the server sends the old role and name.

### Compatibility and rollback

The role, Space-list, activity and changes endpoints are internal to the Gallery apps and excluded from the generated clients (mobile calls them through `invokeAPI`); the `changes` and `previousRole` details and the feed's `targetName` / `oldRole` are added fields, and an older web app ignores them; `configured` is an added field on the status. `canManage` is an added optional field. A newer web app against an older server reads a missing `configured` as "unknown" and shows no setup text; on a Space page it shows a super-administrator owner controls only when the server says they hold the role, and an older server answers the Space requests with 403, which returns them to the Spaces list. Old Gallery apps and stock Immich clients keep their behaviour; the role only widens what the server allows. An older mobile app shows a super-administrator only what their membership allows; a newer one against an older server gets 404 from the status endpoint and does the same. Stock clients show the owner notifications as plain custom notifications. Downgrade or revert stops while `super_administrator_activity` holds rows, and a grant alone writes one: save it, clear it, then roll back (the commands are in the switch-back guide, "Save the super-administration log"). `revert-to-immich.sql` checks this in step 0, next to the S3 check, before it changes anything. Role rows have no earlier home and are dropped on downgrade; re-grant through the CLI after upgrading again. Content changes stay in the standard asset, EXIF and album tables.

### Permission matrices

`server/test/medium/specs/gallery/super-administrator.medium.spec.ts` runs the real services from truth tables written in the spec, checks the asset row and the audit after every request, and snapshots the outcome grids. Each gate (role check, API-key exclusion, Locked exclusion, deleted-owner exclusion, permanent-delete exclusion, owner-only change gate, grantor-only and operator-only revocation) was removed once and the suite failed. It also pins the status, the Space list, the activity log (names, details with before and after values, order and paging), and the owner's view: a bulk edit across two owners shows each owner only their entries and notifies each once.

Tagging, drawing a face, setting metadata and running a job are in the same table. Separate cases pin which photos a tagging records, that a refused face records nothing, and the motion video of a live photo in every visibility. Removing the tag record, the motion-video condition, or the order of the checks in `createFace` each failed them.

The same file pins share links over every signed-in requester and seven ways to publish one, and bulk edits, trash and restore of 14,000 photos.

`server/test/medium/specs/gallery/super-administrator-spaces.medium.spec.ts` runs `SharedSpaceService` over every actor (owner, editor, viewer, non-member ordinary administrator, non-member super-administrator, super-administrator who is a viewer, super-administrator via API key, revoked holder), the server's editor member-management switches off and on, and every Space read and write above plus the member's own timeline switch. It checks the Space, members, photos, albums, folders and audit after each request, and snapshots the grid. Removing the super-administrator arm of the manager, reader and unlink gates, the role check in the Space lookup, the manager's role comparison, or one write's record call each failed it.

`server/test/medium/specs/gallery/super-administrator-space-people.medium.spec.ts` does the same for the people, face and library tools: 17 operations (list, open, a photo's faces, create, rename, delete, merge, featured face, assign, unassign, draw and delete a face, confirm a suggestion, find duplicates, link and unlink a library, the caller's own alias) over the same actors, checking people, face links, faces, libraries and aliases afterwards. Replacing one wrapper's gate with the member-only check, removing a record call, or forcing the merge's managed flag off each failed it.

Mobile: `mobile/test/gallery/super_administration/` covers the fail-closed status and Spaces reads, that no request is made for a non-administrator or a server without Spaces, the authority table, the server fallback for a non-member Space's albums and folders and their re-read after a change, the hidden timeline toggle and the All Spaces page. Keeping member Spaces in the non-member list, or dropping the re-read, each failed it.

| Requester | Other users' Timeline, Archive and Hidden photos | Locked photos | Albums, timeline browse, Spaces (as owner) |
| --- | --- | --- | --- |
| Super-administrator, session | read, download, edit, archive, add to album, trash (not lock, not permanent delete) | nothing | allowed |
| Super-administrator via API key or shared link; revoked, demoted or deactivated holder; ordinary administrator; normal user | nothing | nothing | nothing |

| Actor → target | Password, PIN, email, admin flag, delete | Name, quota, storage label, force password change |
| --- | --- | --- |
| Ordinary administrator or another super-administrator → role holder (effective or demoted) | Forbidden | Allowed |
| Anyone → account without an assignment | Allowed (upstream rules) | Allowed |
| The account itself | Allowed, except upstream's own refusals of self-demotion and self-deletion | Allowed |

## Existing shared-album behavior

The owner of an ordinary shared album can read a contributor's photo. The contributor retains ownership and can correct its date. If the album is linked to a Space, the album owner can also correct the date when they are a Space Owner or Editor and the contributor is a Space member. Server-admin status has no bearing on these decisions.

`server/test/medium/specs/gallery/shared-album-metadata-edit.medium.spec.ts` pins this behavior through the asset detail response, the bulk editability endpoint, and single and bulk date writes. For a mixed selection that includes a photo the caller cannot edit, the test checks that neither photo's metadata changes and no sidecar job is queued. This is the baseline for ordinary album views when an administrative context is introduced.

## Decisions from the request

- A separate role is granted to selected accounts. Ordinary administrators are not automatically promoted.
- The role controls other users' libraries, albums and Spaces, including content the administrator cannot ordinarily see.
- The additional authority excludes locked content and permanent deletion of assets.
- Existing account ownership, Space membership and ordinary administrator behavior remain the default.

This is a cross-user administrative role, not a change to what album ownership or Space editorship means. It must not be implemented as `isAdmin || allowed`, by inventing Space memberships, or by silently replacing the actor with the asset owner.

## Permission model

The new role grants administrative authority over unlocked content. Existing owner permissions continue through their existing paths. A missing role, unsupported client capability or missing configuration is not a grant.

| Operation on another user's content | Ordinary administrator | Selected super-administrator |
| --- | --- | --- |
| Browse unlocked Timeline, Archive and Hidden assets | Existing sharing rules | Allowed |
| View and download an unlocked asset | Existing sharing rules | Allowed |
| Change description, taken date, location or rating | Existing owner/Space editor rules | Allowed |
| Edit image/video content and request reprocessing | Existing owner/Space editor rules | Allowed |
| Share unlocked content | Existing sharing rules | Allowed with accounts, retaining the real actor; public share links denied |
| Archive, unarchive, hide or unhide unlocked content | Existing owner rules | Allowed |
| Move unlocked content to trash or restore it | Existing owner rules | Allowed |
| Manage albums and Space settings/membership | Existing album/Space roles | Allowed |
| Manage external-library settings and scans | Existing administrator rules | Allowed |
| Read, download, modify, share or unlock another user's Locked content | No additional grant | Denied |
| Permanently delete another user's asset or empty another user's trash | No additional grant | Denied |
| Grant or revoke the new role | Not allowed | Allowed, subject to bootstrap/recovery rules |

Deleting an album or Space removes a collection, not the underlying original assets. Library deletion, account deletion, retention changes and automation need explicit treatment wherever they could indirectly destroy assets. An interface that hides “permanently delete” while leaving an equivalent server action available does not enforce the exclusion.

The exclusions describe the new cross-user content authority. Server operators still control the installation and its database, and the existing account-management powers must be documented accurately rather than implying a new confidentiality boundary against the host operator.

## Role assignment and account protection

Store the role as a Gallery-owned fact keyed to the existing user id; do not add a role column to Immich's user table or redefine `isAdmin`. Require a live, active administrator account as well as the explicit role assignment. An assignment on a deleted, disabled or demoted account grants nothing.

The installation operator bootstraps the first role through a server-local CLI. Subsequent grants and revocations are performed by an existing super-administrator, and recorded with actor, target and time. Ordinary administrators cannot grant themselves the role. Revocation is enforced on the next request rather than only at the next login. Recovery remains available to the installation operator.

The account boundary needs more than a new role flag. Today an ordinary administrator can reset another administrator's password/PIN or change their email. Those paths, demotion/deletion of a super-administrator account, and authentication configuration changes that could enable account takeover must respect the new boundary. Preserve ordinary administrative functions while protecting the new privileged identities and role assignments. API keys and shared links must never inherit authority from the identity of a link owner or from a spoofed client header.

## Administrative context and UI

The owner replaced the explicit context with an always-on role (see Owner decisions above). The banner now appears on the user-library page; the rest of this section still holds.

Provide an explicit super-administration context with a persistent banner identifying the real actor. It offers cross-user browsing and management without depending on album ownership or Space membership. Locked assets must be excluded in the server's listing, search, thumbnail, download, original-file, edit, sharing and websocket paths; the UI is not the enforcement boundary.

Retain actual ownership in every result and write. In particular, administrative stacking must not create a stack owned by the administrator over another user's assets, and administrative actions must not accidentally run the administrator's workflows as the asset owner. Private per-user state such as favorites needs an explicit subject rather than silently writing the wrong user's row.

Ordinary views continue to use the existing permissions. New UI controls fail closed against an older server and do not infer this authority from `isAdmin`, an album role, Space membership or a cached client-side assertion.

## Audit

Record the real administrative actor, operation, target ids, subject/owner and timestamp. Audit entries must distinguish a normal owner edit from a cross-user administrative action. Record role grants, role revocations, administrative-context entry/exit and content changes. Do not log credentials, file bytes or location/description values into ordinary diagnostic logs.

A denied operation leaves no partial write, no new sharing grant, no queued mutation and no success audit entry. Bulk requests containing an excluded Locked asset or a forbidden permanent-delete operation are refused before any part of the requested write runs.

## Compatibility and layering

Keep new services, policies, repositories, controllers and UI under Gallery namespaces. Upstream files receive narrow registration or delegation hooks. Record every new fork foreign key to an upstream key, register migrations in the Gallery ledger and account for their removal in revert-to-Immich. Role/audit rollback semantics must be explicit; the underlying assets and metadata retain Immich's meaning.

All new response fields are optional. Old Gallery and stock Immich clients retain their existing behavior and receive no new required enum values or sync types. A newer web client against an older Gallery or stock server hides the super-administration context. Administrative access never changes the stored asset owner or requires a stock client to understand the new role.

## Verification required before enabling the role

An independent truth table must drive a real-service database matrix covering normal user, ordinary administrator, selected super-administrator, revoked/deleted/demoted role holder, non-member, every Space role, shared-link sessions and API-key sessions. Cross those with ownership/sharing, Timeline/Archive/Hidden/Locked/trash state, the administrative-context state and every supported operation.

Check both discovery and direct-id access, read and mutation, single and bulk requests, and real database state after denials. Pin exact outcome grids and mutation-check removal of each role, Locked-content, permanent-delete, account-protection and assignment gate. Exercise credential-reset and authentication-configuration takeover attempts, ownership preservation, real-actor audit attribution, and workflow/job side effects.

Client tests must prove the role is visible only to selected accounts, the current administrative context is obvious, unsupported servers fail closed, and ordinary administrators retain their usual views and controls. Measure every changed upstream file against the pinned Immich base and report growth or shrinkage in the PR.

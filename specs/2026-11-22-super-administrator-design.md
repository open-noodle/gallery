# Selected-account super-administration

Proposal for [issue 916](https://github.com/open-noodle/gallery/issues/916). The reported inability to correct another user's uploaded photo is the starting example; the requested feature is now broader than metadata editing.

Status: the role, its account protection, cross-user management of unlocked photos and albums through the ordinary interface, Space management without membership, a readable activity log and the first-administrator setup notice are implemented. Transferring a photo to another owner, and the people tools inside a Space, are not yet built.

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

### Enabling it

The operator grants the first role from the server's admin CLI: `immich-admin grant-super-admin`, which asks for the administrator's email. `revoke-super-admin` removes it. No environment setting is involved; removing every role turns the feature off.

### Who holds the authority

`isSuperAdministrator` (`src/gallery/utils/super-administrator-access.ts`) is true only for a request authenticated with a session (no API key, no shared link) by an administrator whose account is active and not deleted and who has a row in `super_administrator`. It is rechecked on every request, so a revocation, demotion or deactivation applies to the next request. Stock Immich clients signed in as a holder get the same authority on the ids they ask for; nothing they decode changes.

### What it grants

Every grant runs after upstream's and the fork's own grants, over the ids they refused, so owners, partners and Space members keep their usual paths and write no audit row. Every grant excludes Locked assets and content whose owner is deleted or deactivated.

| Operation on another user's content | Where it is decided |
| --- | --- |
| View, thumbnail, download, read edits; read albums, Spaces, stacks; browse a user's timeline | `checkAccess` (`withSuperAdministratorGrant` after `galleryAccessGrants`) for `AssetRead`, `AssetView`, `AssetDownload`, `AssetEditGet`, `AlbumRead`, `AlbumDownload`, `SharedSpaceRead`, `StackRead`, `TimelineRead` |
| Image edits (crop, rotate, mirror) | `checkAccess` for `AssetEditCreate`, `AssetEditDelete` |
| Add to an album or shared link; manage an album, its sharing and its photos | `checkAccess` for `AssetShare`, `AlbumUpdate`, `AlbumDelete`, `AlbumShare`, `AlbumAssetCreate`, `AlbumAssetDelete`, `AlbumUser*` |
| Description, date, location, rating, metadata, jobs, tags, faces | `requireAssetEditAccess` / `checkAssetEditAccess`, which also set the asset response's `canEdit` |
| Archive, unarchive, hide | `checkAssetManageAccess` at the owner gate of `AssetService.update` / `updateAll` |
| Move to trash, restore from trash | `requireAssetTrashAccess` in `AssetService.deleteAll` and `TrashService.restoreAssets` |
| Add to a Space the caller can edit | `requireSpaceShareAccess` |
| Read and manage any Space as its owner | `requireSpaceReader` / `requireSpaceManager` in `SharedSpaceService` (see Spaces) |

Refused to a super-administrator on another user's content: anything on a Locked asset, moving an asset into Locked, permanent deletion (a request that mixes in another user's asset is refused before anything is written), re-linking a motion photo, duplicate grouping, stacking, memories, a Space member's own settings, and the people and face tools inside a Space they do not edit as a member. Upstream's `AssetUpdate`, `AssetDelete` and `AssetCopy` keep their owner-only meaning; the grants are added only at the call sites above.

The trashed photo sits in its owner's trash, so the owner's trash retention still applies and the owner can restore it.

`canManage`, an optional field on single-asset reads, tells the web viewer whether to show archive and trash for a photo the caller does not own. An older server omits it and the viewer shows those controls only to the owner, as before.

### Spaces

Where the caller's own membership does not allow a request, `SharedSpaceService` lets a super-administrator act with owner authority without inventing a membership row. Only the methods that call the two helpers take part, so each is a reviewed opt-in:

- `requireSpaceReader` (reads, nothing recorded): `get`, `getMembers`, `getLinkedAlbums`, `getAlbumFolders`, `getActivities`, `getAssetLinkedAlbums`, and the Space people reads (`getSpacePeople`, their statistics, faces, thumbnails and assets).
- `requireSpaceManager(minimumRole)` (writes): `update` (every setting, the owner-only ones included), `remove`, `addMember`, `updateMember`, `removeMember` of another member, `addAssets`, `removeAssets`, `linkAlbum`, `updateAlbumLink`, `setAlbumFolder`, `createAlbumFolder`, `updateAlbumFolder`, `deleteAlbumFolder`. `unlinkAlbum` checks the same authority before its album-owner arm, so the change is recorded as a Space change.

Both return the caller's membership when it suffices. Otherwise they return a stand-in with the owner role that carries the Space's creator, and each write records one audit entry against the Space and its creator once it has succeeded (`recordSuperAdministrator`), so a refused or failed write records nothing. A super-administrator who is also a member below owner gets the same authority, and `get` reports the owner's member-management controls to them. Left with members: the caller's own settings (hide from my timeline, share person metadata, per-album timeline hiding, the hide previews, leaving, viewed state), "add all my photos", Space person aliases, and every people and face write (naming, merging, suggestions, face boxes), which stay with the Space's owners and editors.

The Space's own activity feed records the super-administrator as the actor of member and album changes, the same as for an owner.

### Web

**Administration → Super-administration** lists the other active users, each linking to `/super-administration/{userId}`: that user's timeline with a banner naming the owner, and actions applied to the whole selection (add to album or Space, trash, download, rotate, date, description, location, archive). The personal views keep their owner-only filters. In the photo viewer, `canEdit` and `canManage` light up the usual edit, archive and trash controls. The navigation entry and the page appear when `GET /gallery/super-administration/status` says the caller holds the role (`available`). While it says nobody holds the role (`configured: false`), every administrator sees the entry and a page that explains the role and the CLI command; the same text is an optional step of the first administrator's onboarding (`galleryOnboardingSteps`, one spread into upstream's onboarding steps). An older server answers 404, or omits `configured`, and everything stays hidden.

The page also lists every Space (`GET /gallery/super-administration/spaces`), each opening the ordinary Space pages, and the activity log (see Audit). On a Space page, `spaceAuthority` (`web/src/lib/gallery/super-administration/space-authority.ts`) gives a super-administrator the owner's controls on the Photos, Albums and Members tabs and the Space menu, with a banner, while their own settings and Leave still follow their real membership. The People tab keeps the member's own role. Mobile is unchanged: it computes the role from membership, so it shows a super-administrator only what their membership allows.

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

Open: without the access key, an ordinary administrator who changes the OAuth configuration to an identity provider they control could sign in as a holder. Closing it needs the caller on `SystemConfigService.updateAdminConfig`, an upstream signature, so it waits for a decision. The host operator remains able to do anything; the role is not a confidentiality boundary against them.

### Audit

`super_administrator_audit` records role changes and every write that only the role allowed: the real actor, the content owner, the target, the operation and, where the operation alone does not say, `details` (jsonb): the fields an edit set, the member and role a membership change affected, the number of photos added or removed, the album a Space link concerned, or the name of a Space since deleted. Operations are the `Permission`, `asset.trash`, `asset.restore`, `sharedSpaceAsset.create`, the Space changes `sharedSpace.update`, `.delete`, `.member.add|update|remove`, `.asset.add|remove`, `.album.link|unlink|update`, `.folder.create|update|delete`, and the role changes. One edit records one entry: archiving is an `asset.update` whose fields include `visibility`. Reads are not recorded. A request the checks refuse records nothing; a request that filters a selection (adding several photos to an album) records the photos it was allowed to add.

`GET /gallery/super-administration/activity` returns the newest entries first, readable by role holders only, with the actor, owner, member and linked-album names and the target's type and name looked up from whichever table holds its id (null once deleted). It pages by entry (`before` is an entry id, compared on `(createdAt, id)` read from that row), since entries of one bulk change share a timestamp. Owners do not yet see changes made to their own content.

### Compatibility and rollback

The role, Space-list and activity endpoints are internal to Gallery web and excluded from the generated clients; `configured` is an added field on the status. `canManage` is an added optional field. A newer web app against an older server reads a missing `configured` as "unknown" and shows no setup text; on a Space page it shows a super-administrator owner controls only when the server says they hold the role, and an older server answers the Space requests with 403, which returns them to the Spaces list. Old Gallery apps and stock Immich clients keep their behaviour; the role only widens what the server allows. Downgrade or revert stops while `super_administrator_audit` holds rows: export it from PostgreSQL, clear it, then roll back. Role rows have no earlier home and are dropped on downgrade; re-grant through the CLI after upgrading again. Content changes stay in the standard asset, EXIF and album tables.

### Permission matrices

`server/test/medium/specs/gallery/super-administrator.medium.spec.ts` runs the real services from truth tables written in the spec, checks the asset row and the audit after every request, and snapshots the outcome grids. Each gate (role check, API-key exclusion, Locked exclusion, deleted-owner exclusion, permanent-delete exclusion, owner-only change gate, grantor-only and operator-only revocation) was removed once and the suite failed. It also pins the status, the Space list and the activity log (names, details, order and paging).

`server/test/medium/specs/gallery/super-administrator-spaces.medium.spec.ts` runs `SharedSpaceService` over every actor (owner, editor, viewer, non-member ordinary administrator, non-member super-administrator, super-administrator who is a viewer, super-administrator via API key, revoked holder), the server's editor member-management switches off and on, and every Space read and write above plus the member's own timeline switch. It checks the Space, members, photos, albums, folders and audit after each request, and snapshots the grid. Removing the super-administrator arm of the manager, reader and unlink gates, the role check in the Space lookup, the manager's role comparison, or one write's record call each failed it.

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
| Share unlocked content | Existing sharing rules | Allowed, retaining the real publishing actor |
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

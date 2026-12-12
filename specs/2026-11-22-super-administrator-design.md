# Selected-account super-administration

Proposal for [issue 916](https://github.com/open-noodle/gallery/issues/916). The reported inability to correct another user's uploaded photo is the starting example; the requested feature is now broader than metadata editing.

Status: the role assignment, its account protection and a first content operation (browsing photos and correcting their dates) are implemented. The wider permission table below describes the rest of the proposed role.

## Implemented: role, context and date correction

### Enabling it

The operator sets `GALLERY_SUPER_ADMIN_KEY` to a separately distributed 32-byte random key encoded as unpadded base64url (`node -p "require('node:crypto').randomBytes(32).toString('base64url')"`), restarts the server, and grants the first role from the server's admin CLI: `immich-admin grant-super-admin`, which asks for the administrator's email. In the Compose development stack, set the key in `docker/.env`. Without the key nothing is available, whatever the assignments say. Rotating the key ends every open context.

### Role assignment

`super_administrator` holds one row per assigned account, keyed to `user.id` (`ON DELETE CASCADE`, listed in `gallery-upstream-fks.json`), with the granting super-administrator (null for an operator grant) and the time. The role grants authority only while its holder is also an active, non-deleted administrator; a demoted, disabled or deleted holder keeps the row and gets nothing from it. Every request rechecks the assignment inside the same transaction that checks the context, so a revocation applies on the next request, and revoking also deletes the holder's open contexts.

| Path | Who | Notes |
| --- | --- | --- |
| `immich-admin grant-super-admin` / `revoke-super-admin` | Installation operator | Bootstrap and recovery. Grant requires an active administrator. Audited as `role.grant.operator` / `role.revoke.operator` with the subject as actor, since the operator has no Gallery identity. |
| `PUT` / `DELETE /gallery/super-administration/roles/{id}` | A super-administrator in an active context | Grant requires an active administrator. Self-revocation is refused, so the web can never remove the last holder; the CLI can. Audited as `role.grant` / `role.revoke`. |
| `GET /gallery/super-administration/roles` | A super-administrator in an active context | Holders (with whether the role is currently effective and who granted it) and the administrators who could receive it. |

Ordinary administrators cannot see, grant or revoke the role.

### Account protection

While an account holds an assignment (effective or not), `UserAdminService.update` and `.delete` refuse, for any actor other than the account itself, a password reset, a PIN set or clear, an email change, an administrator-flag change, and deletion. Other super-administrators are included: to reset a holder's sign-in, revoke the role first (audited) or use the CLI. Name, quota, storage label, avatar and "require password change" stay available. The admin edit form always resubmits email and the administrator flag, so only a changed value counts. The guard is one call per method into `src/gallery/utils/super-administrator-protection.ts`.

Takeover paths that do not go through these endpoints, for example an administrator pointing OAuth at an identity provider they control, are covered by the operator key: an attacker who signs in as a holder still cannot open a context without it. The host operator remains able to do anything; the role is not a confidentiality boundary against them.

### Context

Entering requires the operator key, an interactive session (no API key or shared link), a Gallery client and an effective assignment. The context lasts 15 minutes, is bound to that session and account, and is replaced on re-entry. The UI keeps its token in memory only and discards it on exit or navigation.

### Date correction

The private photo browser lists Timeline, Archive and Hidden images from active accounts. The list, thumbnail and date endpoints share the same visibility and ownership-state restrictions. The date writer locks the photo row and stores the date, timeline timestamps and real-actor audit entry in one transaction; the sidecar write is queued after commit, and a queue failure returns a saved date with a sidecar warning. No original-file downloads, share links, deletion, bulk edits or other metadata changes are added.

### Compatibility and rollback

The endpoints are internal to Gallery web and excluded from the generated OpenAPI clients. Stock Immich and existing Gallery clients keep their existing access; a new Gallery web client hides the navigation entry against a server without the capability. Downgrade or revert stops while `super_administrator_audit` holds rows: export it from PostgreSQL, clear it, then roll back. Role rows have no earlier home and are dropped on downgrade; re-grant through the CLI after upgrading again. Corrected dates stay in the standard asset and EXIF tables.

### Permission matrices

`server/test/medium/specs/gallery/super-administrator.medium.spec.ts` drives the real service from truth tables written in the spec and checks the database after every denial.

| Requester (presenting the holder's context) | Completes |
| --- | --- |
| Holder, original login, any Space role or none | status, browse, thumbnail, date, list/grant/revoke roles, exit, enter |
| Holder, second login | status, enter (its own context) |
| Holder with the operator key rotated | status only (entry needs the new key) |
| Holder with the key unset; holder via API key, shared link or stock client | nothing |
| Revoked, demoted or deleted holder | nothing |
| Ordinary administrator, any Space role or none; normal user, with or without a stale assignment row | nothing |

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

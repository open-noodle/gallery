# Family trees

Status: approved, 2026-11-29. Replaces PR #1064, which is kept as a spike and closed when this ships. Approach chosen by the owner: **A, relational tables with one link to the face identity**.

Markers used below: **[owner]** decided by the owner in the design conversation; **[call]** filled in by the author, open to correction; everything else follows from those two or from the codebase.

## Why

PR #1064 recorded relationships directly between face identities. Two things made it hard to use:

- A relative had to be a recognised person in someone's photos. An ancestor who died before cameras could only be a nameless empty seat, and siblings whose parent was never photographed had no natural place. A user asked about exactly that on the PR.
- There was no tree. A "tree" was a connected component, so it could not be named, started with one person, kept separate from another, or shared. Making several was awkward, and connecting two silently fused them.

The interface also did not feel good: drop zones were unclear, existing links were hard to repair, and nothing could be started from an empty screen.

People want this for two reasons: to see how the people in their photos are related (discussion 953), and to record family history, many generations back.

## Goals

- A relative exists in a tree whether or not they appear in a photo. **[owner]**
- A tree is a named thing a user creates, has several of, and shares, including into a shared space. **[owner]**
- The tree is pleasant to explore: it opens at the top, pans and zooms freely, and looks like the rest of Gallery. **[owner]**
- Every fact can be added, changed, moved, removed and undone from the board. **[owner]**
- Families are representable as they are: divorce, remarriage, half and step siblings, more than two parents. **[owner]**

## Non-goals for the first version

- Relation labels outside the tree ("your niece" under a face). Planned next; the data supports them without a tree change. **[owner]** See "Later".
- Mobile. The phone app shows no trees. **[call]**
- GEDCOM import and export. **[call]**
- Public shared links to a tree. **[call]**
- Live collaboration. Another editor's change appears on the next load or window focus. **[call]**
- Free placement. Dragging changes relationships; the layout arranges itself. **[owner, accepted in the mockup]**

## Anti-goals

- Opening anyone's photos because a tree was shared with them.
- Telling a viewer that a hidden person exists in somebody's library beyond what the tree itself states.
- A face merge, detach or person deletion losing or inventing family facts.
- Two editors overwriting each other without noticing.
- Any column on an Immich table.
- A person gaining or keeping access to a tree through a Link, an undo, a space they left, or an inherited account.

## Approaches

- **A. Relational tables, one link to `face_identity` (chosen).** Someone links Theo once and every viewer who can already see photos of Theo gets his face. A merge moves the link. Cost: a tree person inherits identity joins, so every face read must check the viewer. Identity joins made from private photos (#1317) are fixed on `main` since #1354.
- **B. Relational tables, each viewer links their own people.** Identity mistakes cannot cross accounts. Cost: ten relatives each link 34 people, and the links add foreign keys onto `person_group_pkey`, the key an upstream rebase is most likely to rebuild.
- **C. Each tree is one saved document.** Simplest, with easy undo. Cost: simultaneous editors overwrite each other, sharing a person between trees barely works, and labels must read whole documents.

## Interaction reference

The approved behaviour is the running mockup in `.claude/worktrees/family-tree-mock` (`web/src/lib/gallery/family-mock/`, uncommitted, throwaway). It is a reference for behaviour and look, not code to copy: it holds no persistence, i18n, tests or viewer mode. Its data shape (`Union` plus `extras`) is **not** the schema below. Screenshots are in `specs/mockups/2026-11-29-family-trees-*.png`. This section states the behaviour so the mockup can go.

### Family trees page (`/family`)

Sidebar entry "Family trees", after People. A card per tree the viewer can open: small live preview, name, number of people (placeholders not counted), earliest birth year, and who can see it, as far as the viewer may know (see Access). "New tree" opens a dialog that asks for a name only; a new tree is private and sharing is a later step on its page. Made on a space's tab, it is linked to that space at once and the dialog says so. Empty state with the same button. **[owner, after testing]**

### Family trees in a space **[owner]**

A space page has a **Family trees** tab beside Photos, Albums and People. It lists the trees linked to that space as the same cards.

| In the space | Viewer | Editor | Owner |
|---|---|---|---|
| See the tab and open its trees | yes | yes | yes |
| Edit the people and relationships in its trees | no | yes | yes |
| New tree (created by them, linked at once) | no | yes | yes |
| Link a tree | no | their own trees | their own trees |
| Unlink any tree from this space | no | yes | yes |

- The tab shows whenever the feature is on and the space has a tree, or the viewer may add one. Empty state explains what a family tree is, with New tree.
- A tree whose owner leaves or is removed from the space is unlinked, as their albums are.
- A card opens `/spaces/{spaceId}/family/{treeId}`: the same tree page inside the space, so back, breadcrumb and switcher (that space's trees) stay in the space. The server does not trust the space in the URL; access comes from the tree alone.
- The people list there offers the space's people first, then the viewer's own.
- Unlinking asks for confirmation and says who loses access. It never deletes the tree.
- Linking and unlinking write a space activity entry (`family_tree_link`, `family_tree_unlink`) holding the tree id. The name is resolved when read and only while the tree is linked to that space; otherwise it reads "a family tree". The DTO type is a plain string and mobile does not read the feed, so the new types are safe. **[call]**
- In the web shell, the tab's count is fetched only when the feature flag is on and fails on its own: the layout's `Promise.all` sends any 403 or 404 to `/spaces`, so a family request must not join it. `isDetailRoute` must include `family`, or the tree page nests inside the shell.
- A tree can be in several spaces at once, and one space can hold many trees.

### Tree page (`/family/{treeId}`)

Header: back, tree name opening a switcher (all trees plus New tree), who can see it, Undo, Find, Share (owner only), Add person, and a menu with Rename and Delete (owner only) or Leave (someone it was shared with directly).

**Board.** Portraits in generation rows: oldest at the top, newest at the bottom, couples joined by a line with their years, children hanging from their main parents. An ended partnership is dashed. The path from the selected person (or "you") to their ancestors is highlighted. Opens at the top of the tree. Drag or scroll pans; pinch or Ctrl/Cmd-scroll zooms. Controls: Top, Find me, Whole tree, zoom. When zoomed out, years hide and names grow. People not connected to the main tree sit beside it as separate groups.

**Several tops.** The board opens on one line of descent and draws the families of people who married in beside it, outside everyone else on each row. **[owner, after testing]** The family of somebody in the middle of a row stands at the edge, its line routed above the row. Nobody is hidden unless the viewer asks: a person's details offer "Hide Hanlie's family", remembered per tree in that browser, and the pill brings it back. Only where a line loops back into the tree is it not drawn by itself: that person carries a pill, "Cilliers side, 2 above", and clicking it redraws the tree from their line, for this viewer and not stored. **[owner, after testing]**

The opening line is the same for everyone: the line of the member chosen with "Open the tree here" when set, else the line that draws the most people, ties broken by the earliest known birth, then member id. Every person is reachable: lines through pills, separate groups beside the main one, extra parents through badges, and Find redraws from whichever line contains the result. The card preview draws the same opening line. **[owner]**

**People list** (left, editors only, collapsible, hidden below `lg` while Details is open). The viewer's people who are not in this tree, with search, unnamed ones included. At the top: "Someone without photos". Any of them can be dragged to the board, or clicked to add unconnected. **[owner]**

**Drag and drop.** **[owner]** Dragging a person (from the list or the board) over another opens a menu around them while the rest fades:

| Where it is released | Result |
|---|---|
| on them | Partner |
| left or right | Sibling |
| above | Parent |
| below | Child |
| on an Unknown person | "This is them": takes that person's place |

A sentence states the result before release. A direction that cannot apply is dimmed; choosing it shows the reason in red and changes nothing. Moving away cancels. Released on empty board: a list person is added unconnected, a board person is left where they were. The menu keeps its size at every zoom.

What each does, when it needs more than one fact:

- **Partner**: adds a partnership only. If the target has children with no second parent, asks "Is Ruth also a parent of Alex and Juno?".
- **Child**: adds both the target and their partner as main parents when there is exactly one current or only partner; with several partners (or children without a second parent), asks who the other parent is. "Unknown" there means no second parent is recorded; it creates no placeholder. A board person who already has parents is **moved**: their main parents are replaced, extra parents kept.
- **Parent**: fills a free main seat, else adds an extra parent and asks the kind.
- **Sibling**: if the target has parents, the dragged person gets the same main parents (replacing their own if they had some). If only the dragged person has parents, the target gets theirs. If neither has, an Unknown parent is created for both.

**Add bar and dashed seats.** The selected person has a bar: Parent, Partner, Child, Sibling. Each opens one box: type a name and press Enter, or pick someone from your photos. A tree with one person shows dashed seats instead, which accept a click or a drop. An empty tree asks "Who do you want to start with?": Start with me, Someone without photos, or drop anyone. **[owner]**

**Fixing.** Clicking a child line lists that child's parents with Remove on each. Clicking a couple line edits years and status, or removes the partnership (parents of their children are unchanged). Details (right panel) edits name, dates, notes, portrait and photo link, lists every relative with a remove button, and removes the person. Removing someone whose removal would split the tree asks: keep their place as Unknown, or separate the branches. **[owner]**

**More than two parents.** A child has up to two main parents, drawn with solid lines, and any number of extra ones, drawn dashed with their kind. An extra parent too far away to draw becomes a "+1 parent" badge on the child. "Draw under" in Details swaps an extra parent in. **[owner]**

**Unknown people.** A placeholder (`isPlaceholder`), not merely someone without a name: dashed outline, "Unknown / Add a name". Not counted in the tree's size. Giving it a name, dates, notes, a portrait or a photo link, or dropping someone on it, makes it a real person. Left as a placeholder, it is removed automatically once fewer than two others depend on it (no parents of its own, and fewer than two of children plus partners). **[owner]** A real person whose name is empty (an unnamed face, or a cleared name) shows as "Unnamed", counts, and is never removed automatically. **[call]**

**Undo** covers every edit the user made in this session, from the header, Cmd/Ctrl+Z, or the toast after a move or removal. If someone else changed the same facts since, undo is refused with "Something changed since", and the board reloads. The undo list is lost on reload. **[call]**

**Viewers** see the board and Details read-only: no people list, add bar, dashed seats, drag or delete.

**Keyboard and touch.** Everything drag can do is also possible from the add bar and Details. On touch, drag starts after a press and hold so that a swipe pans. Below `md` the people list is hidden and Details is a bottom sheet. **[call]**

## Data model

All tables are fork tables in `server/src/schema/tables/`, created by one migration in `migrations-gallery/` numbered above the newest at implementation time (today `1801400000000`). Every one is added to `scripts/revert-to-immich.sql` with its indexes, triggers and `migration_overrides`. Foreign keys onto Immich keys are only onto `user`, listed in `gallery-upstream-fks.json`. Must run on PostgreSQL 14 and be expressible in sql-tools.

```
family_tree
  id, name, ownerId -> user SET NULL (nullable), revision int default 0,
  createdAt, updatedAt, updateId

family_tree_opening          where the tree opens (at most one row per tree)
  treeId PK, memberId; composite FK (treeId, memberId) -> family_member (treeId, id) CASCADE

family_tree_space            a tree shared into a space
  treeId -> family_tree CASCADE, spaceId -> shared_space CASCADE, addedById -> user SET NULL, createdAt
  PK (treeId, spaceId)

family_tree_user             a tree shared directly with a user
  treeId -> family_tree CASCADE, userId -> user CASCADE, role ('viewer' | 'editor'), createdAt
  PK (treeId, userId)

family_member                a person in one tree; belongs to that tree only
  id, treeId -> family_tree CASCADE, name (may be empty), isPlaceholder,
  born, died, bornApprox, diedApprox, isDeceased, notes, version int
  UNIQUE (treeId, id)

family_member_photo          the photo link
  memberId -> family_member CASCADE PK, identityId -> face_identity SET NULL (nullable),
  linkedById -> user SET NULL, viaSpace boolean, spaceId -> shared_space SET NULL
  (the scope it was linked through: that space, or linkedById's own person; viaSpace stays true when
  the space is deleted, so the link is never mistaken for a personal one)

family_member_portrait       optional uploaded portrait
  memberId -> family_member CASCADE PK, data bytea, contentType, updatedAt

family_member_sync           two members, in different trees, kept in step
  memberAId -> family_member CASCADE, memberBId -> family_member CASCADE,
  linkedById -> user CASCADE, createdAt
  PK (memberAId, memberBId), CHECK memberAId < memberBId

family_partnership
  id, treeId, memberAId, memberBId, status, startDate, endDate, createdById -> user SET NULL, version
  composite FKs (treeId, memberAId) and (treeId, memberBId) -> family_member (treeId, id) CASCADE
  CHECK memberAId <> memberBId

family_parent
  treeId, childId, parentId, kind (nullable), isMain, sortOrder, version
  composite FKs (treeId, childId) and (treeId, parentId) -> family_member (treeId, id) CASCADE
  PK (childId, parentId), CHECK childId <> parentId

family_self                  which identity is "me", per user
  userId -> user CASCADE PK, identityId -> face_identity CASCADE, viaSpace boolean, spaceId -> shared_space SET NULL

family_tree_change           undo, kept 24 hours
  id, treeId -> family_tree CASCADE, actorId -> user CASCADE, revision, createdAt,
  inverse jsonb (no identity ids, no portrait bytes), touched jsonb (row -> version after the change)

family_tree_change_photo     photo links an undo would restore
  changeId -> family_tree_change CASCADE, memberId, identityId -> face_identity CASCADE,
  linkedById -> user SET NULL, viaSpace boolean, spaceId -> shared_space SET NULL
  PK (changeId, memberId)

family_tree_change_portrait  portraits an undo would restore
  changeId -> family_tree_change CASCADE, memberId, data bytea, contentType
  PK (changeId, memberId)
```

- **Composite keys** make it impossible for a relationship to connect two trees.
- **Every tree owns its rows.** The graph of a tree carries nothing from another tree except, for editors, the names of linked trees they can open.
- **`version`** is set to the tree's new `revision` by every user edit and every crossing write, so a row removed and added again never repeats one. Background work does not touch it. `@UpdatedAtTrigger` also fires on background work, so `updateId` is never used to decide conflicts or undo.
- **Where a tree opens**: set by an editor, for everyone. A separate table because PostgreSQL 14 has no `SET NULL` on one column of a composite key. **[owner for the behaviour]**
- **Partnership status**: `married | partnered | separated | divorced | widowed`, default `partnered`. The same two people may have several partnerships. A second undated one for the same two, in either order, is refused, also when an edit clears dates. **[call]**
- **Parent kind**: `birth | adoptive | foster | step | guardian`, or null for "Parent". **[owner]** A parent who is already extra and becomes main is promoted and keeps their kind.
- **Main parents**: at most two per child, enforced in the service under the tree lock.
- **Siblings** are not stored. The same two main parents is full; one shared main parent while each has a different second one is half; otherwise, as with children of a lone recorded parent, simply sibling. **[owner for full and half, call for the rest]**
- **Placeholders** are created only to join siblings with no recorded parents, or when a removed person's place is kept.
- **Dates** are text `YYYY`, `YYYY-MM` or `YYYY-MM-DD`, years 0001 to 9999, with an "about" flag. Postgres `date` cannot hold a bare year. `isDeceased` covers someone known to have died on an unknown date. **[call]**
- **Portraits live in the database**, re-encoded to at most 512 px JPEG (about 60 KB), uploaded through a fork in-memory handler capped at 10 MB: they must outlive any one user's storage folder, work identically on disk and S3, and be in database backups. At most 1 000 portraits per tree. **[call]**
- **No gender column yet.** It is only needed for label wording and comes with labels. It is never inferred. **[call]**
- **Limits**: 5 000 members per tree, 200 trees per owner. **[call]**

### Copy and Link between trees **[owner for the behaviour]**

When an editor adds a person who is already in another tree they can edit, they choose Copy or Link.

- **Copy**: a new member with the same name, dates, portrait and photo link. Nothing connects the two afterwards. Notes and relationships are not copied.
- **Link**: the same, plus a `family_member_sync` row. Name, dates, portrait and photo link then stay in step. Notes and relationships never do.

How Link stays safe:

- **Making one** always creates a member in this tree (or fills a placeholder); two existing members are never joined. It needs edit rights in **both** trees, and in the tree of every member the source is already linked to through an agreement that holds. Lapsed ones are deleted before that check, so they cannot block anyone. It adds one row per such member, each with the caller as its maker, so every pair has its own agreement.
- **It lasts as long as its maker's rights.** A row holds only while `linkedById` can edit both trees, their account is active and the feature is on. This is evaluated live, with current roles, for every label and every write; nothing is cached and losing a role needs no hook. Writes and the nightly job delete rows that fail. A maker who regains rights before either has seen the row keeps it; that window is accepted and tested.
- **Writing.** An editor of either tree changes their own tree's member. Only the **fields this operation changed**, among the four shared ones, cross to directly linked members, and only where the other side still holds the value this side had before. If it differs, nothing is written there and that row is deleted: the two had already diverged, and the other editor's value wins in their tree. So nothing overwrites a value unseen, and nothing reaches a third tree through a second one.
- **What a crossing write may do.** It is the one write that reaches a tree the editor may not be able to open, and it is what Link was chosen for. It never touches notes or relationships, and sets the other member's `version` and the other tree's `revision`. A crossing portrait that would exceed the other tree's limit is skipped and the row deleted, without telling the editor why.
- **Photo link.** The identity is written to the other member with its scope; every viewer there still resolves it with their own access.
- **Unlink** is open to any editor of either tree, and to neither side's viewers.
- **Placeholders** cannot be copied or linked. Two members of one tree cannot be linked to each other.
- A copy or link source in a tree the caller can only view, cannot open, or that does not exist gives one identical error.
- **What each side is told.** "Kept in step with Mia's side" when the caller can open that tree, else "Kept in step with another tree". Viewers are told neither, and a lapsed agreement is never shown as in step.

**Where the choice is offered. [owner]**

- **By name, with or without photos.** The add box lists "From your other trees" under "From your photos": people from other trees the caller can **edit**, matched by name, with dates and tree name. `GET /family-trees/{id}/candidates?query=` returns at most 20, needs edit rights on `{id}`, excludes placeholders and people already linked to a member here, and never searches a tree the caller can only view.
- **By face.** The people list says which people match a member of another tree the caller can edit, and adding one asks the same question.

Copy is the default. The Link option states that editors of both trees can change these details.

## Photo link

`family_member_photo.identityId` points at `face_identity`.

### Resolver

One resolver decides which profiles a caller can see, for linking, reading, the people list, "You" and "Also linked to". It takes identity ids and the caller, and returns the caller's profile or nothing. A profile counts if it is:

- the caller's own person, not hidden, with at least one face on a Timeline-visibility asset they can see, as on their People page; or
- a person in a space the caller belongs to, not hidden there, where the space has face recognition on, **whether or not the space is in the caller's timeline** (hiding a space tidies a timeline and never restricts access).

Pets never resolve, on reading as well as linking, because a person can become a pet later. Someone the caller hid in their own library still resolves through a space that shows them, the rule #1354 set. Someone seen only in an album kept off the space's Photos tab does not resolve through that space, as in the space's own People list today. `hydrateAccessiblePeople` is the base. It already requires Timeline-visibility assets; it gates on timeline spaces in the `timeline_spaces` CTE and the `hasTimelineSpaces` flag. It gains an option that uses every membership, adds the recognition check, and returns the profile's own name beside the alias. Existing callers emit the same SQL.

### Use

- **A name given later.** While the tree has no name for a linked person, the reply carries `profileName`, the profile's own name (never an alias), to callers for whom the link resolves. It is shown, not stored; an editor can store it with one click. A name the tree has is never replaced. **[owner, after testing]**
- **Linking** takes a profile reference (`ScopedPersonProfileRef`) that resolves for the caller, never an identity id. The name box is prefilled for the editor to confirm, from the profile's own name and **never from the caller's private alias**. The birthday is offered when the member has none.
- **Reading** resolves every member once per request. A visible link returns the caller's profile (`type`, `id`, `spaceId`, `filterId`) and nothing else; the web builds thumbnail and "See photos" URLs with the existing helpers. Viewers get no sign of a link they cannot resolve. Editors get a flag, "Linked to someone you can't see", so they do not replace it unknowingly. **[call]**
- **Versions and the tree's `revision`** go to editors only, so a viewer cannot infer a change to something they cannot see.
- **Portrait shown**: uploaded portrait, else the caller's visible face thumbnail, else initials. **[owner for the fallback, call for the order]** An uploaded portrait is part of the tree and is visible to everyone it is shared with; the share dialog says so.
- **Identity ids never leave the server.**
- **Also linked to**: two members of one tree may hold the same identity (after a merge). Details says so only when the caller can resolve it. Nothing is merged automatically. There is no unique index, so a face merge can never fail because of a tree.
- **People list**: `GET /family-trees/{id}/people?query=&spaceId=` (editors only) returns the caller's People plus the people of spaces the tree is linked to that the caller belongs to (that `spaceId` first, when the caller is a member and the tree is linked to it, else 404), deduplicated by identity on the server, without those already in the tree, each with its profile reference and matching members of other editable trees.

### Me

The user picks their person once, with a profile reference that resolves for them (Start with me; or This is me, offered only on a member whose link they can see). "You" marks every member whose link resolves for the caller now and is that identity. If it no longer resolves there is no "You". **[owner for choosing once]**

### Identity events

| Event | Effect |
|---|---|
| Identities merged | Photo links, `family_self` and pending undo photos move to the survivor, in the same transaction, before the source row is deleted, and **only for the identities actually merged** (`mergeableSourceIdentityIds`; both paths skip some sources). One call into a fork module from `mergeIdentities` and `mergeIdentitiesAfterProfileResolution`. |
| Profile detached | Hook in the private `detachScopedProfileIn(trx, ...)`, which both `detachScopedProfile` and the #1317 repair use. Links, pending undo photos and `family_self` on the old identity whose **scope** is the detached profile's (a personal one: `linkedById`/`userId` is its owner and not `viaSpace`; a space one: that `spaceId`) move to the new identity; others stay. Scope rather than a profile id, because merging two people deletes one profile, and each owner and each space has at most one profile per identity. |
| Profile regrouped without an identity merge (space dedup, backfill, forced detection or recognition) | The link may stop resolving for some viewers. It is kept, and can be made again. |
| Identity deleted (`deleteUnreferencedIdentities` runs on normal maintenance, not only on reset) | The member stays, without photos. Undo of an older change restores the member without photos. |
| Person turned into a pet, hidden, or deleted by its owner | Resolution changes; the tree does not. |

**Locks.** The existing merge advisory lock is not taken by `mergeIdentities` or the public detach, so it is not relied on. The merge and detach hooks lock the source `face_identity` rows `FOR UPDATE` before moving links; linking and undo lock theirs `FOR KEY SHARE` and re-check. Every path locks in one order: identities, then trees, then members, each by id. Batches resolve and lock identities before any photo write.

## Access

### Feature switch

`server.familyTrees` in `GalleryServerExtension` / `galleryServerDefaults`, default **on**. **[owner]** Rule 7 asks for opt-in when a change widens who can do something; this one widens nothing that exists. A tree starts visible to its creator only, sharing it is a deliberate act, and no existing photo, person or space becomes readable or writable to anyone through it. Admins can switch it off. Reported as an optional `familyTrees` boolean in `GalleryServerFeaturesExtension`; absent means off. Off hides every entry point and every route answers 404 (after the auth guard, so a shared link still gets its usual 403); data is kept. The per-user grants of PR #1064 are dropped. **[owner]**

### Who can do what

A user's role on a tree is the strongest of: owner, direct share role, and for each linked space their current space role (Viewer gives viewer; Editor and Owner give editor). It is resolved from the database on every request and never cached. A server admin who is none of these has no access.

| Operation | Owner | Editor | Viewer | None |
|---|---|---|---|---|
| Create a tree | any user, when the feature is on; into a space only as its Editor or Owner (Viewer 403, non-member 404) | | | |
| Open; see everyone and every fact | yes | yes | yes | 404 |
| Change people, relationships, portraits, notes; where it opens; undo own change | yes | yes | 403 | 404 |
| People list, candidates | yes | yes | 403 | 404 |
| Copy or Link from another tree | yes, with edit rights there (see Link) | same | 403 | 404 |
| Rename, delete | yes | 403 | 403 | 404 |
| Share with a user, change or remove a share | yes | 403 | 403 | 404 |
| Link into a space | yes, and Editor or Owner of that space | 403 | 403 | 404 |
| Unlink from a space | yes, member of it or not | only as Editor or Owner of that space | 403 | 404 |
| Leave (remove own direct share) | n/a | yes; 404 if they have none | yes; 404 if they have none | 404 |

- Sharing only to active users. The owner cannot be given a share.
- Deleting a space removes only that way in.
- **Leaving or being removed from a space unlinks the trees that member owns** from it, inside the transaction that unlinks their albums (`removeMemberAndOwnedAlbumsAtomically`), matched by tree owner only, with the same activity entries. **[call]** Otherwise they could not see who edits their tree.
- Sharing shows names, dates, notes, portraits and relationships to everyone it is shared with. The share dialog says so, and that photos in Gallery are never shared by it. **[owner]**
- **Who else has access is not public.** The owner sees every space and user. Anyone else sees only the spaces they belong to themselves; if none, "Shared with you". `?spaceId=` needs membership of that space, else 404 as for an unknown space. Cards, graph and errors follow this.
- Ids are client-supplied and insert-only, never upserted. An id that already exists anywhere gets the same error as a malformed request.
- Role checks live in one fork resolver, mounted beside `sharedSpace`. `Permission` and `checkAccess` are not extended: `@Authenticated()` without a permission already means `Permission.All`, so only a session or an all-permission key passes, and shared links are refused.

### When the owner's account is deleted **[call]**

A deleted user's own spaces are deleted with them. Before `userRepository.delete`, one call into a fork module from `UserService.handleUserDelete` (the only hard-delete caller) hands each of their trees to the first of:

1. Owners of linked spaces whose `createdById` is not the deleted user, by link date, then `joinedAt`;
2. Editors of those spaces, in the same order;
3. direct editors, by share date.

Soft-deleted users and the deleted user are skipped; the tree limit does not apply; only people who could already edit the tree qualify. At handover the new owner's own share row is removed, and the tree is unlinked, without an activity entry (it would name the new owner to people who do not know them), from spaces the new owner is not a member of, so inheriting a tree never names a space to them that they could not know. Direct shares stay and become visible to them, as to any owner; their access is unchanged. A tree nobody else could edit is deleted. Soft-deleted owners keep their trees until the purge. `ownerId` is `SET NULL` as a backstop: an ownerless tree keeps working for its editors, and the nightly job assigns an owner by the same order but never deletes a tree.

The nightly job (owners, undo rows) hooks an existing fork nightly job rather than `QueueService`.

## API

Fork controller `/family-trees`, in `server/src/gallery/`.

| Route | Purpose |
|---|---|
| `GET /family-trees` | Trees the caller can open: role, counts, span, sharing as allowed above, preview graph; `?spaceId=` filters |
| `GET /family-trees/space-count?spaceId=` | Members only; cheap, for the space tab |
| `POST /family-trees` | Create; optional `spaceId` |
| `GET /family-trees/{id}` | Full graph, revision, caller's role |
| `PUT`, `DELETE /family-trees/{id}` | Rename, delete |
| `POST /family-trees/{id}/changes` | Apply a batch |
| `POST /family-trees/{id}/changes/{changeId}/undo` | Undo one |
| `GET /family-trees/{id}/people`, `/candidates` | Editors only |
| `PUT`, `DELETE /family-trees/{id}/users/{userId}`, `/spaces/{spaceId}` | Share; `DELETE users/{self}` is Leave |
| `GET /family-trees/{id}/members/{memberId}/portrait` | Portrait |
| `PUT`, `DELETE` on the same | Upload, remove. Behave as one-operation changes: same locks, version, crossing rules, change id and undo |
| `GET`, `PUT`, `DELETE /family-trees/me` | Which person is me (declared before `{id}`) |

**Changes.** One gesture is one batch in one transaction. It finds the affected trees (this one and those reached by Link), locks them with `SELECT ... FOR UPDATE` in id order, re-reads the agreements and retries if the set grew, all before any check, so concurrent edits cannot combine into a loop or three main parents, and two linked trees cannot deadlock. Deleting a tree takes the same locks. Roles are resolved inside the transaction.

Ids of people and partnerships come from the client. `family_used_id` keeps every id with the tree that first used it, also after the person or tree is gone, and another tree is refused it with the same 400 each time: an id somebody saw before they lost access does not tell whether it still exists, and cannot be taken over. Operations are a flat object with a `type` and optional fields (a discriminated union does not survive the Dart generator): add, update and remove person; take a placeholder's place; add, update and remove partnership; add, update and remove parent; set main parents; set where the tree opens; link and unlink photo; copy from, link to and unlink from a member of another tree. Every id in a batch must belong to this tree, except the source of a copy or link. The response is the new graph, the new revision and a change id.

**Conflicts.** An operation that replaces or removes something carries the `version` the editor saw. If it changed, the whole batch is refused with 409, the board reloads, and the user is told someone else changed it. The 409 names only rows of this tree.

**Undo.** The stored inverse stays on the server.

- Accepted within 24 hours (checked when undoing, not only by cleanup) from the actor who made the change, while the feature is on and they can edit the tree **now**, and only if every row it touched **in this tree** still has the version the change left it at.
- **Authorised like the forward operation, now.** Agreements are restored one by one, each needing the undoing actor's rights in both trees and recording **them** as maker; where rights are missing the member comes back as a plain copy. Restoring a photo link does not need the actor to see it and does not show it to them.
- **Other trees** never block an undo and are never described. The crossing half is undone field by field, only where the agreement holds and the other side still has the value this change left; otherwise it is skipped and the row deleted.
- Portraits and photo links come back, unless the identity is gone.
- A fact a rule now refuses is not restored; the undo is refused with the reason.
- Rows are deleted after 24 hours and beyond the newest 200 per tree. Copies kept for a member of another tree are deleted with that tree.

**Rules** on the resulting graph: no loops through main parents of any kind, nor through birth, adoptive or unspecified parents, main or extra; at most two main parents; no partnership between a person and an ancestor or descendant by those kinds (step, foster and guardian relations do not block one); no duplicate undated partnership; limits. All graph walks tolerate loops through step, foster and guardian parents. Automatic removal of placeholders runs last and is part of the batch and its inverse.

## Web

- `web/src/lib/gallery/family/`: `layout.ts` (pure layout, no Svelte), `plan.ts` (pure: what a drop means, its sentence and its batch, or the reason it cannot apply), `family-tree-manager.svelte.ts` (graph, undo, reload on focus), components, `routes/(user)/family/`.
- Pure modules carry the logic so drag and layout are unit tested without a browser; a component maps pointer positions to `plan.ts` inputs.
- Reuses `UserPageLayout`, `@immich/ui`, the theme tokens, `PersonPicker` conventions, `modalManager` and `toastManager`. No raw colours.
- Upstream files touched, one line or call each: `UserSidebar.svelte`, `Route`, the admin settings page, `UserService.handleUserDelete`. Space routes and `face-identity.repository.ts` are fork-owned.
- Strings go in the i18n overlay: `en` plus the nine maintained locales, in the same commit. Kinship words used as labels (Parent, Partner, Child, Sibling, the parent kinds) need care for gender and register.
- Target: a 1 000-person tree opens and pans smoothly; off-screen people are not rendered.

## Version pairings

| Pairing | Sees |
|---|---|
| Any Gallery mobile app, any server | No change. No sync entity is added. |
| New web, older server | Never mixed: web ships with the server. |
| Stock Immich app on a Gallery server | No change. |
| Stock Immich server on a Gallery database | Unaffected; fork tables are ignored and dropped by the revert script. |

`down()` has no older location to move tree data to, so it drops the tables. The PR says so; releases notes tell admins that downgrading past this release loses trees. **[call]**

## Tests

- **Access tests (rule 7).** All run the real service and database; expected values come from truth tables written in the specs, never from the production role resolver. Each checks the database afterwards so a refusal leaves no partial write, snapshots its outcome grid, and is mutation-checked once with the gate removed (the result goes in the PR). In `server/test/medium/specs/gallery/`:
  1. `family-tree-role-matrix`: **actors** (owner; direct viewer; direct editor; space Viewer, Editor, Owner; direct viewer who is also space Editor; member of two linked spaces with different roles; non-member; removed space member; removed direct share; Viewer promoted to Editor and back; space co-owner who is not the creator; tree owner who left the linked space; editor of an ownerless tree; maker of a Link who since lost the other tree; editor of B only, where a member is linked to A; member of a space the tree was unlinked from; server admin with no access; partner of the owner; shared-album member of the owner) × **feature switch** on/off × **every route and every change operation type**. Enumerated from the controller's route metadata and the operation enum, so a new route or operation fails the spec until it has rows.
  2. `family-tree-isolation`: two trees with no common access. Every id a request can carry, in path, query or body (tree, member, partnership, change, space, user, profile reference, copy and link source) is tried with an id from the other tree: in the path, in a batch, as a Link or Copy source, as where a tree opens, as an undo. All are refused, both trees unchanged.
  3. `family-tree-photo-privacy`: each actor × each state of the linked person (own; own but only in archived photos; shown in a common space; that space kept off the timeline; recognition off there; pets off there; hidden by the caller; hidden by the caller but shown in a space; hidden in the space; known by the caller's private alias; only in another account; pet; turned into a pet after linking; only in an album kept off the space's Photos tab; detached through this scope and through another; profile merged, then detached; identity merged; identity deleted). Asserts what the graph, candidates, portrait and people list return, and that the reply for a link the actor cannot see is **deep-equal** to the reply for no link, apart from the editors' "linked" flag, with nothing normalised away.
  4. `family-tree-disclosure`: for a member Linked into a private tree, no reply to someone without access to that tree contains its id, name, members, notes or relationships, nor a count from which they follow; no reply names a space or user the caller may not know has access. Covers graph, list, candidates, "Also in", conflicts (409 bodies), undo, websocket and activity entries, and error text. A recursive walk of every reply asserts no key or value equals any `face_identity.id` in the database, nor the maker or scope stored on a photo link or agreement.
  5. `family-tree-existence`: for someone without access, every route, and every id in a body, gives the same status and body for an existing but inaccessible id and a random one, so ids cannot be probed.
  6. `family-tree-revocation`: access ends on the next request after unshare, unlink, leaving or removal from the space, role downgrade, space deletion, account soft-delete and feature off. After each: reading, writing, portrait, undo of a change made while access existed, and for Links: the maker's edits in the remaining tree no longer reach the lost one, edits in the lost one no longer reach them, undo of an unlink restores a plain copy, and linking onward is refused. Re-granting: access lost and regained with a write or nightly run in between leaves no agreement; with neither, it continues. The same for a maker's account deactivated and restored. The feature switch keeps data, so switching it off and on never ends an agreement. Undo of an unlink by someone other than the original maker records that person; undo of removing a member with several agreements restores only those the actor has rights for.
  7. `family-tree-sharing`: who may share to whom. Linking needs tree ownership **and** Owner or Editor in that space; sharing to a user, changing a role, leaving, unlinking by a space Editor of a tree they do not own.
  8. `family-tree-auth-kinds`: session, API key (none, all, unrelated permissions), shared link (album, individual, space) and a soft-deleted user's session and key, on every route **through `AuthService.authenticate` with the route's real metadata**, since a hand-built `AuthDto` would prove nothing. Shared links are always refused.
  9. `family-tree-link-graph`: three trees with every combination of Link makers and editors. Asserts which writes cross, that notes and relationships never do, that only changed fields cross, that a diverged value is never overwritten, that partly lapsed triangles carry nothing to the third tree, that a crossing write never changes a tree outside the four details, that a notes-only edit in one tree never blocks or is revealed by an undo in the other, and the portrait limit on the far side.
- **RBAC oracle.** Add tree list, graph and candidates to `rbac-oracle.medium.spec.ts` as surfaces, so a later change to space scope that widens a tree shows in its snapshot. Photo and person surfaces in that oracle must stay unchanged by this feature.
- **E2E access**: a Viewer's board offers no editing control and a hand-made request is refused; a removed member loses the tab and the tree without reloading into an error page.
- **Graph rules**: property tests that random batches never yield a loop, a third main parent or a cross-tree edge, and that a batch followed by its undo restores the graph, photo links and portraits included. Concurrent batches against a real database.
- **Identity events**: merge (both paths), detach, delete, recognition reset.
- **Account deletion**: every succession case, including that nobody is handed a tree they could not already edit, that the new owner sees no space they are not in, that no leftover share row remains, and what becomes of agreements made by a deleted or soft-deleted user.
- **Copy and Link**: values copied and kept in step, unlink from either side, tree deletion on either side, placeholders refused.
- **Locking**: concurrent edits in two linked trees, tree deletion racing a Link, a photo link racing `mergeIdentities`, and a batch with photo links racing a manual merge, against a real database.
- **Schema**: revert script, FK registry, migration drift, downgrade.
- **Web**: layout snapshots for the hard shapes (remarriage, half siblings, extra parents, several tops, Unknown, separate groups), `plan.ts` for every direction and refusal, component tests for viewer mode.
- **E2E (Playwright)**: start from empty, build three generations by drag, repair, undo; make two trees, share each into a different space, and confirm each space's tab lists only its own; copy someone without photos from one tree to another; viewer sees a tree read-only.

## Delivery

One feature branch, reviewed in this order, each green on its own: (1) schema, access, trees and sharing; (2) changes endpoint with rules and inverse; (3) photo link, portraits, identity and account events; (4) layout and read-only board; (5) editing; (6) Copy and Link; (7) space tab, admin setting, docs, i18n. Only (7) turns the entry points on. **[call]**

Docs: `docs/docs/features/family-trees.md`, the Shared Spaces permissions table, and `specs/shared-spaces-permission-matrix.md`.

## Left to the builder

Component structure, layout algorithm details beyond the behaviour above, exact copy, virtualisation technique, operation field names, index choices, and how previews are drawn.

## Later

- **Relation labels**: computed per viewer from `family_self`, never stored. Uses every tree the viewer can open; a path stays inside one tree; if trees disagree, the closest relationship wins; only that viewer sees them. Adds an optional gender to `family_member`. **[owner]**
- Memories that use relationships, mobile viewing, GEDCOM, copying a branch, bridges that jump between trees.

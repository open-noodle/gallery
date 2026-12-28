/**
Access oracle: runs checkAccess for every Permission, for a fixed cast of actors, over every fixture id, and
snapshots the granted ids by label. Any change to who can reach what shows up as a snapshot diff, so a refactor of
the grant code (upstream switch plus src/gallery/utils/access-grants.ts) must leave this file's snapshot untouched.
A new upstream Permission adds a snapshot entry: review it, then update with `-u`.

Private mode (specs/2026-12-27-private-mode-design.md, Tests): the `privateMode*` fixtures are marked private, and
`expectNoPrivateLeak` checks every permission against the truth table before the snapshot: only the owner on an
unlocked session (`ownerPrivateUnlocked`) is granted them, on top of exactly what the locked `owner` is granted.
*/
import { Kysely } from 'kysely';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { AlbumUserRole, AssetFileType, AssetVisibility, Permission, SharedLinkType } from 'src/enum.js';
import { checkAssetEditAccess } from 'src/gallery/utils/access-grants.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { checkAccess } from 'src/utils/access.js';
import { unlockSessions } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [AccessRepository],
    mock: [LoggingRepository],
  });

  const { user: owner } = await ctx.newUser();
  const { user: spaceEditor } = await ctx.newUser();
  const { user: spaceViewer } = await ctx.newUser();
  const { user: partner } = await ctx.newUser();
  const { user: albumViewer } = await ctx.newUser();
  const { user: stranger } = await ctx.newUser();

  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceEditor.id, role: 'editor' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceViewer.id, role: 'viewer' });
  await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id });

  const { asset: ownAsset } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: spaceAsset } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: lockedSpaceAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Locked });
  const { asset: editorAsset } = await ctx.newAsset({ ownerId: spaceEditor.id });
  const { asset: albumSpaceAsset } = await ctx.newAsset({ ownerId: owner.id });
  const { library } = await ctx.newLibrary({ ownerId: owner.id });
  const { asset: libraryAsset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id });
  const { asset: stackAsset } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: spaceAsset.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: lockedSpaceAsset.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: editorAsset.id });
  await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

  const { album: ownAlbum } = await ctx.newAlbum({ ownerId: owner.id }, [ownAsset.id]);
  await ctx.newAlbumUser({ albumId: ownAlbum.id, userId: albumViewer.id, role: AlbumUserRole.Viewer });
  const { album: spaceAlbum } = await ctx.newAlbum({ ownerId: owner.id }, [albumSpaceAsset.id]);
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: spaceAlbum.id });

  const { person: spacePerson } = await ctx.newPerson({ ownerId: owner.id });
  const { person: privatePerson } = await ctx.newPerson({ ownerId: owner.id });
  const { result: spaceFace } = await ctx.newAssetFace({
    assetId: spaceAsset.id,
    personGroupId: spacePerson.personGroupId,
  });
  const { result: privateFace } = await ctx.newAssetFace({
    assetId: ownAsset.id,
    personGroupId: privatePerson.personGroupId,
  });

  const { memory } = await ctx.newMemory({ ownerId: owner.id });
  const { stack } = await ctx.newStack({ ownerId: owner.id }, [stackAsset.id, ownAsset.id]);
  const { tag } = await ctx.newTag({ userId: owner.id, value: 'oracle' });
  const { session } = await ctx.newSession({ userId: owner.id });

  const { sharedLink: albumLink } = await ctx.newSharedLink({
    userId: owner.id,
    type: SharedLinkType.Album,
    albumId: ownAlbum.id,
  });
  const { sharedLink: spaceLink } = await ctx.newSharedLink({
    userId: owner.id,
    type: SharedLinkType.Individual,
    spaceId: space.id,
    assetIds: [spaceAsset.id, editorAsset.id],
  });

  // Grant branches the fixtures above leave unexercised: a cross-owner album contribution (album_space_asset), an
  // archived space asset (the Archive half of spaceVisibleAssetVisibilities), people reached only through the library
  // and album arms of spaceAssetPathBranches, and an album link made from the space (shared-link contributedAssets).
  const { asset: contributedAsset } = await ctx.newAsset({ ownerId: spaceEditor.id });
  await ctx.newAlbumSpaceAsset({
    albumId: spaceAlbum.id,
    assetId: contributedAsset.id,
    spaceId: space.id,
    addedById: spaceEditor.id,
  });
  const { asset: archivedSpaceAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: archivedSpaceAsset.id });
  const { person: libraryPerson } = await ctx.newPerson({ ownerId: owner.id });
  const { result: libraryFace } = await ctx.newAssetFace({
    assetId: libraryAsset.id,
    personGroupId: libraryPerson.personGroupId,
  });
  const { person: albumPerson } = await ctx.newPerson({ ownerId: owner.id });
  const { result: albumFace } = await ctx.newAssetFace({
    assetId: albumSpaceAsset.id,
    personGroupId: albumPerson.personGroupId,
  });
  const { sharedLink: spaceAlbumLink } = await ctx.newSharedLink({
    userId: owner.id,
    type: SharedLinkType.Album,
    albumId: spaceAlbum.id,
    spaceId: space.id,
  });

  // #1243: a stack whose photos are all in the space (members may read it), and one with a photo outside the space
  // (owner only, or the stack would hand that photo to members). Their assets stay unlabeled, so only the stack
  // labels are new.
  const { asset: spaceStackCover } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: spaceStackOriginal } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: spaceStackCover.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: spaceStackOriginal.id });
  const { stack: spaceStack } = await ctx.newStack({ ownerId: owner.id }, [spaceStackCover.id, spaceStackOriginal.id]);
  const { asset: partialStackCover } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: partialStackPrivate } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: partialStackCover.id });
  const { stack: partialSpaceStack } = await ctx.newStack({ ownerId: owner.id }, [
    partialStackCover.id,
    partialStackPrivate.id,
  ]);
  // ...and one whose photos reach the space only through its linked album.
  const { asset: albumStackCover } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: albumStackOriginal } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newAlbumAsset({ albumId: spaceAlbum.id, assetId: albumStackCover.id });
  await ctx.newAlbumAsset({ albumId: spaceAlbum.id, assetId: albumStackOriginal.id });
  const { stack: albumSpaceStack } = await ctx.newStack({ ownerId: owner.id }, [
    albumStackCover.id,
    albumStackOriginal.id,
  ]);

  // Private mode (specs/2026-12-27-private-mode-design.md, Tests): photos marked private, one per arm that could grant
  // them by id. Only the owner on an unlocked session (`ownerPrivateUnlocked`) may be granted the `privateMode*`
  // labels, and never `privateModeContribution`, which is the space editor's. The Live Photo video half has no row
  // of its own, so it must be refused through its still. The stacks' other photos stay unlabeled, so the stack labels
  // are the only new non-photo labels; stacks are narrowed where their contents are read, not by id.
  const markPrivate = (assetIds: string[]) =>
    ctx.database
      .insertInto('asset_private')
      .values(assetIds.map((assetId) => ({ assetId })))
      .execute();
  const { asset: privateModeAsset } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: privateModeArchived } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
  const { asset: privateModeSpaceAsset } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: privateModeSpaceAsset.id });
  const { result: privateModeFace } = await ctx.newAssetFace({
    assetId: privateModeSpaceAsset.id,
    personGroupId: spacePerson.personGroupId,
  });
  const [{ id: privateModeFile }] = await ctx.database
    .insertInto('asset_file')
    .values({ assetId: privateModeAsset.id, type: AssetFileType.Thumbnail, path: '/oracle/private-mode-thumbnail.jpg' })
    .returning('id')
    .execute();
  const { asset: privateModeAlbumAsset } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newAlbumAsset({ albumId: ownAlbum.id, assetId: privateModeAlbumAsset.id });
  const { asset: privateModeLinkAsset } = await ctx.newAsset({ ownerId: owner.id });
  const { sharedLink: individualLink } = await ctx.newSharedLink({
    userId: owner.id,
    type: SharedLinkType.Individual,
    assetIds: [ownAsset.id, privateModeLinkAsset.id],
  });
  const { asset: privateModeContribution } = await ctx.newAsset({ ownerId: spaceEditor.id });
  await ctx.newAlbumSpaceAsset({
    albumId: spaceAlbum.id,
    assetId: privateModeContribution.id,
    spaceId: space.id,
    addedById: spaceEditor.id,
  });
  const { asset: privateModeStackPrimary } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: openStackMember } = await ctx.newAsset({ ownerId: owner.id });
  const { stack: privatePrimaryStack } = await ctx.newStack({ ownerId: owner.id }, [
    privateModeStackPrimary.id,
    openStackMember.id,
  ]);
  const { asset: openStackPrimary } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: privateModeStackMember } = await ctx.newAsset({ ownerId: owner.id });
  const { stack: privateMemberStack } = await ctx.newStack({ ownerId: owner.id }, [
    openStackPrimary.id,
    privateModeStackMember.id,
  ]);
  const { asset: privateModeLiveVideo } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
  const { asset: privateModeLiveStill } = await ctx.newAsset({
    ownerId: owner.id,
    livePhotoVideoId: privateModeLiveVideo.id,
  });
  await markPrivate([
    privateModeAsset.id,
    privateModeArchived.id,
    privateModeSpaceAsset.id,
    privateModeAlbumAsset.id,
    privateModeLinkAsset.id,
    privateModeContribution.id,
    privateModeStackPrimary.id,
    privateModeStackMember.id,
    privateModeLiveStill.id,
  ]);
  const { session: unlockedSession } = await ctx.newSession({ userId: owner.id });
  const { session: editorUnlockedSession } = await ctx.newSession({ userId: spaceEditor.id });
  await unlockSessions(ctx.database, unlockedSession.id, editorUnlockedSession.id);

  const labels = new Map<string, string>(
    Object.entries({
      owner: owner.id,
      spaceEditor: spaceEditor.id,
      spaceViewer: spaceViewer.id,
      partner: partner.id,
      albumViewer: albumViewer.id,
      stranger: stranger.id,
      space: space.id,
      ownAsset: ownAsset.id,
      spaceAsset: spaceAsset.id,
      lockedSpaceAsset: lockedSpaceAsset.id,
      editorAsset: editorAsset.id,
      albumSpaceAsset: albumSpaceAsset.id,
      libraryAsset: libraryAsset.id,
      stackAsset: stackAsset.id,
      ownAlbum: ownAlbum.id,
      spaceAlbum: spaceAlbum.id,
      spacePerson: spacePerson.personGroupId,
      privatePerson: privatePerson.personGroupId,
      spaceFace,
      privateFace,
      memory: memory.id,
      stack: stack.id,
      tag: tag.id,
      session: session.id,
      albumLink: albumLink.id,
      spaceLink: spaceLink.id,
      contributedAsset: contributedAsset.id,
      archivedSpaceAsset: archivedSpaceAsset.id,
      libraryPerson: libraryPerson.personGroupId,
      albumPerson: albumPerson.personGroupId,
      libraryFace,
      albumFace,
      spaceAlbumLink: spaceAlbumLink.id,
      spaceStack: spaceStack.id,
      partialSpaceStack: partialSpaceStack.id,
      albumSpaceStack: albumSpaceStack.id,
      privateModeAsset: privateModeAsset.id,
      privateModeArchived: privateModeArchived.id,
      privateModeSpaceAsset: privateModeSpaceAsset.id,
      privateModeFace,
      privateModeFile,
      privateModeAlbumAsset: privateModeAlbumAsset.id,
      privateModeLinkAsset: privateModeLinkAsset.id,
      individualLink: individualLink.id,
      privateModeContribution: privateModeContribution.id,
      privateModeStackPrimary: privateModeStackPrimary.id,
      privateModeStackMember: privateModeStackMember.id,
      privatePrimaryStack: privatePrimaryStack.id,
      privateMemberStack: privateMemberStack.id,
      privateModeLiveStill: privateModeLiveStill.id,
      privateModeLiveVideo: privateModeLiveVideo.id,
    }).map(([label, id]) => [id as string, label]),
  );

  const user = (id: string, sessionId?: string) =>
    factory.auth({ user: { id }, session: sessionId ? { id: sessionId } : undefined });
  const actors = {
    // `owner` is on a session with no unlock row: locked, so it is granted no private photo.
    owner: user(owner.id, session.id),
    ownerPrivateUnlocked: user(owner.id, unlockedSession.id),
    spaceEditor: user(spaceEditor.id),
    spaceViewer: user(spaceViewer.id),
    partner: user(partner.id),
    albumViewer: user(albumViewer.id),
    stranger: user(stranger.id),
    albumLink: factory.auth({ user: { id: owner.id }, sharedLink: { id: albumLink.id, albumId: ownAlbum.id } }),
    spaceLink: factory.auth({
      user: { id: owner.id },
      sharedLink: { id: spaceLink.id, spaceId: space.id, allowUpload: true },
    }),
    spaceAlbumLink: factory.auth({
      user: { id: owner.id },
      sharedLink: { id: spaceAlbumLink.id, albumId: spaceAlbum.id, spaceId: space.id },
    }),
    individualLink: factory.auth({ user: { id: owner.id }, sharedLink: { id: individualLink.id } }),
  };

  // Not in `actors`: only its own test asks about it.
  const spaceEditorPrivateUnlocked = user(spaceEditor.id, editorUnlockedSession.id);

  return { accessRepo: ctx.get(AccessRepository), labels, actors, spaceEditorPrivateUnlocked };
};

let world: Awaited<ReturnType<typeof seed>>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
  world = await seed();
});

/**
The private-mode truth table, independent of the snapshot: no actor but `ownerPrivateUnlocked` is granted a private
photo, and that actor is granted exactly what the locked `owner` is plus the owner's own private photos.
*/
const isPrivateLabel = (name: string) => name.startsWith('privateMode');
const expectNoPrivateLeak = (granted: Record<string, string[]>) => {
  const leaks = Object.entries(granted)
    .map(([actor, names]) => [
      actor,
      names.filter((name) =>
        actor === 'ownerPrivateUnlocked' ? name === 'privateModeContribution' : isPrivateLabel(name),
      ),
    ])
    .filter(([, leaked]) => leaked.length > 0);
  expect(Object.fromEntries(leaks)).toEqual({});
  const unlockedWithoutPrivate = (granted.ownerPrivateUnlocked ?? []).filter((name) => !isPrivateLabel(name));
  expect(unlockedWithoutPrivate).toEqual(granted.owner ?? []);
};

const grantedBy = async (
  check: (auth: AuthDto, ids: string[]) => Promise<Set<string>>,
  { idsNamePhotos = true } = {},
) => {
  const { labels, actors } = world;
  // Where the ids name users rather than photos, the private photos are left out of the request: they would only
  // be echoed back.
  const requested = labels
    .entries()
    .filter(([, label]) => idsNamePhotos || !isPrivateLabel(label))
    .map(([id]) => id)
    .toArray();
  const granted: Record<string, string[]> = {};
  for (const [actor, auth] of Object.entries(actors)) {
    const ids = await check(auth, requested);
    const names = ids
      .values()
      .map((id) => labels.get(id) ?? `unknown:${id}`)
      .toArray()
      .toSorted();
    if (names.length > 0) {
      granted[actor] = names;
    }
  }
  expectNoPrivateLeak(granted);
  return granted;
};

describe('checkAccess oracle', () => {
  it.each(Object.values(Permission))('%s', async (permission) => {
    // asset.upload's ids name the uploader, not a photo: a link that allows uploads grants every id it is given.
    const granted = await grantedBy((auth, ids) => checkAccess(world.accessRepo, { auth, permission, ids }), {
      idsNamePhotos: permission !== Permission.AssetUpload,
    });
    expect(granted).toMatchSnapshot();
  });

  // The other half of the truth table: the unlocked owner is granted each of their private photos, the Live Photo's
  // video half included, and not the space editor's.
  it('grants the unlocked owner their own private photos', async () => {
    const granted = await grantedBy((auth, ids) =>
      checkAccess(world.accessRepo, { auth, permission: Permission.AssetRead, ids }),
    );
    expect(granted.ownerPrivateUnlocked.filter((name) => isPrivateLabel(name))).toEqual([
      'privateModeAlbumAsset',
      'privateModeArchived',
      'privateModeAsset',
      'privateModeLinkAsset',
      'privateModeLiveStill',
      'privateModeLiveVideo',
      'privateModeSpaceAsset',
      'privateModeStackMember',
      'privateModeStackPrimary',
    ]);
  });

  // Truth-table rows with no actor in the cast: the owner's API key is never unlocked, even beside the unlocked
  // session, so it is granted what the locked owner is; a server admin who is no member is granted no private photo.
  it('grants an API key of the owner what the locked owner is, and an admin who is no member no private photo', async () => {
    const { accessRepo, labels, actors } = world;
    const ids = labels.keys().toArray();
    const apiKey = factory.auth({
      user: { id: actors.owner.user.id },
      apiKey: {},
      session: { id: actors.ownerPrivateUnlocked.session!.id },
    });
    const admin = factory.auth({ user: { id: actors.stranger.user.id, isAdmin: true }, session: {} });
    const grantedTo = async (auth: AuthDto, permission: Permission) => {
      const granted = await checkAccess(accessRepo, { auth, permission, ids });
      return [...granted].map((id) => labels.get(id) ?? id).toSorted();
    };
    for (const permission of Object.values(Permission)) {
      expect({ permission, apiKey: await grantedTo(apiKey, permission) }).toEqual({
        permission,
        apiKey: await grantedTo(actors.owner, permission),
      });
      const adminGranted = await grantedTo(admin, permission);
      expect({ permission, admin: adminGranted.filter((name) => isPrivateLabel(name)) }).toEqual({
        permission,
        admin: [],
      });
    }
  });

  // privateModeContribution is the space editor's photo in the owner's space album: unlocked, the editor is granted
  // it, and no other private photo.
  it('grants the unlocked space editor their own private contribution', async () => {
    const { accessRepo, labels, spaceEditorPrivateUnlocked: auth } = world;
    const granted = await checkAccess(accessRepo, {
      auth,
      permission: Permission.AssetRead,
      ids: labels.keys().toArray(),
    });
    const names = granted.values().map((id) => labels.get(id) ?? id);
    expect(names.filter((name) => isPrivateLabel(name)).toArray()).toEqual(['privateModeContribution']);
  });

  // The space editor's asset edits (owner, then space Owner/Editor), granted at the call sites that want them.
  it('requireAssetEditAccess', async () => {
    const granted = await grantedBy((auth, ids) => checkAssetEditAccess(world.accessRepo, { auth, ids }));
    expect(granted).toMatchSnapshot();
  });
});

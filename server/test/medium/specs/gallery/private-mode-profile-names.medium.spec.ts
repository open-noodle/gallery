/**
A Space profile names a person on the People page only while one of its faces is on a photo the reader may see
(specs/2026-12-27-private-mode-design.md, "Counts and covers"), as the Space's own people list and the admin console
already do.

The world: the owner's person, one identity, is in two Spaces the member reads in their timeline. In `seen` it has a
nameless profile on a photo everyone sees, which is how the member reaches the identity at all; in `secret` a profile
named `Secret` whose only face is on the owner's private photo. Marked private, `Secret` names the person to nobody but
the unlocked owner; unmarked, the member reads it again (the control).

Mutation-checked once: without the private check in `hydrateAccessiblePeople`'s profiles, the member's hydrated name
was `Secret` while the photo was private.
*/
import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database,
    real: [
      AccessRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PersonRepository,
      SessionRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
    ],
    mock: [JobRepository, LoggingRepository],
  });
  const identities = ctx.get(FaceIdentityRepository);
  const spaces = ctx.get(SharedSpaceRepository);
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { person } = await ctx.newPerson({ ownerId: owner.id, name: '' });
  const identity = await identities.ensurePersonIdentity(person.personGroupId);

  /** A Space both read in their timeline, holding one owner photo with the person's face and a profile named `name`. */
  const profileIn = async (name: string) => {
    const { space } = await ctx.newSharedSpace({ createdById: owner.id, faceRecognitionEnabled: true });
    for (const [userId, role] of [
      [owner.id, SharedSpaceRole.Owner],
      [member.id, SharedSpaceRole.Viewer],
    ]) {
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId, role, showInTimeline: true });
    }
    const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
    await identities.linkFace({ assetFaceId: assetFace.id, identityId: identity.id, source: 'owner-person' });
    const profile = await spaces.createPerson({
      spaceId: space.id,
      name,
      identityId: identity.id,
      representativeFaceId: assetFace.id,
    });
    await spaces.addPersonFaces([{ personId: profile.id, assetFaceId: assetFace.id }]);
    return asset.id;
  };
  await profileIn('');
  const secret = await profileIn('Secret');
  await new PrivateModeRepository(database).markPrivate([secret]);

  const { session } = await ctx.newSession({ userId: member.id });
  const privateViewer = { userId: member.id, sessionId: session.id! };
  return { identities, member, identity, secret, privateViewer };
};

describe("a Space profile on another member's private photo", () => {
  let world: Awaited<ReturnType<typeof seed>>;

  beforeAll(async () => {
    world = await seed();
  });

  const read = async () => {
    const { identities, member, identity, privateViewer } = world;
    const [person] = await identities.hydrateAccessiblePeople({
      userId: member.id,
      identityIds: [identity.id],
      withHidden: false,
      privateViewer,
    });
    const found = await identities.getAccessiblePeopleIdentityPage({
      userId: member.id,
      withHidden: false,
      limit: 50,
      offset: 0,
      minimumFaceCount: 1,
      searchName: 'Secret',
      privateViewer,
    });
    return { name: person?.name, foundBySecret: found.map(({ identityId }) => identityId) };
  };

  it('names the person to nobody who may not see the photo, nor finds it by that name', async () => {
    await expect(read()).resolves.toEqual({ name: '', foundBySecret: [] });
  });

  it('names it again once the photo is unmarked', async () => {
    await new PrivateModeRepository(database).unmarkPrivate([world.secret]);
    await expect(read()).resolves.toEqual({ name: 'Secret', foundBySecret: [world.identity.id] });
  });
});

import { Kysely } from 'kysely';
import { randomBytes } from 'node:crypto';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { NEUTRAL_IMAGE_ADJUST } from 'src/gallery/dtos/image-adjust.dto.js';
import { ImageAdjustRepository } from 'src/gallery/repositories/image-adjust.repository.js';
import { EditCopyService } from 'src/gallery/services/edit-copy.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import { MetadataRepository } from 'src/repositories/metadata.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import type { Bitmap } from 'src/types.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

// Hand-authored: specs/2026-12-24-save-a-copy-design.md. A copy needs the same access as an edit of the photo, and it
// is always a photo of whoever made it.
//   S = copy made and stacked under the original, C = copy made by itself, - = refused, nothing written
const states = ['timeline', 'archive', 'hidden', 'locked', 'locked-elevated', 'trashed', 'detached'] as const;
const memberships = Object.fromEntries(Object.values(SharedSpaceRole).map((role) => [`space ${role}`, role]));
const actors = ['self', ...Object.keys(memberships), 'outsider', 'admin', 'partner'];
const refused = '-------';
const expected: Record<string, string> = {
  self: 'SSS-CCS',
  'space owner': 'CC-----',
  'space editor': 'CC-----',
  'space viewer': refused,
  outsider: refused,
  admin: refused,
  partner: refused,
};

const visibilityOf = (state: (typeof states)[number]) =>
  ({
    archive: AssetVisibility.Archive,
    hidden: AssetVisibility.Hidden,
    locked: AssetVisibility.Locked,
    'locked-elevated': AssetVisibility.Locked,
    timeline: AssetVisibility.Timeline,
    trashed: AssetVisibility.Timeline,
    detached: AssetVisibility.Timeline,
  })[state];

describe('Save a copy: actor × state of the original × timeline preference', () => {
  let db: Kysely<DB>;
  beforeAll(async () => {
    StorageCore.setMediaLocation('/data');
    db = await getKyselyDB();
  });
  afterAll(async () => {
    await db?.destroy();
  });

  it('gives the copy to whoever may edit the photo, and writes nothing for anyone else', async () => {
    const { sut, ctx } = newMediumService(EditCopyService, {
      database: db,
      real: [
        AccessRepository,
        AssetEditRepository,
        AssetJobRepository,
        AssetRepository,
        ConfigRepository,
        ImageAdjustRepository,
        StackRepository,
        SystemMetadataRepository,
      ],
      mock: [
        CryptoRepository,
        EventRepository,
        JobRepository,
        LoggingRepository,
        MediaRepository,
        MetadataRepository,
        ResourceRepository,
        StorageRepository,
      ],
    });
    ctx.getMock(CryptoRepository).hashFile.mockImplementation(() => Promise.resolve(randomBytes(20)));
    ctx.getMock(EventRepository).emit.mockResolvedValue(undefined);
    ctx.getMock(JobRepository).queue.mockResolvedValue(undefined);
    ctx.getMock(MediaRepository).generateThumbnail.mockResolvedValue(undefined);
    ctx.getMock(MediaRepository).decodeImage.mockResolvedValue({
      width: 200,
      height: 100,
      isTransparent: false,
      [Symbol.dispose]: () => {},
    } as Bitmap);
    ctx.getMock(MetadataRepository).writeTags.mockResolvedValue(undefined);
    ctx.getMock(ResourceRepository).send.mockReturnValue(undefined);
    const storage = ctx.getMock(StorageRepository);
    storage.mkdirSync.mockReturnValue(undefined);
    storage.stat.mockResolvedValue({ size: 1000 } as any);
    storage.utimes.mockResolvedValue(undefined);
    storage.unlink.mockResolvedValue(undefined);

    const grid: string[] = [];
    for (const role of actors) {
      for (const showInTimeline of [true, false]) {
        const { user: host } = await ctx.newUser();
        const { user: other } = await ctx.newUser({ isAdmin: role === 'admin' });
        const actor = role === 'self' ? host : other;
        const { space } = await ctx.newSharedSpace({ createdById: host.id });
        await ctx.newSharedSpaceMember({ spaceId: space.id, userId: host.id, role: SharedSpaceRole.Editor });
        const memberRole = memberships[role];
        if (memberRole) {
          await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role: memberRole, showInTimeline });
        }
        if (role === 'partner') {
          await ctx.newPartner({ sharedById: host.id, sharedWithId: actor.id, inTimeline: showInTimeline });
        }

        let outcomes = '';
        for (const state of states) {
          const { asset } = await ctx.newAsset({
            ownerId: host.id,
            visibility: visibilityOf(state),
            deletedAt: state === 'trashed' ? new Date() : null,
          });
          await ctx.newExif({ assetId: asset.id, exifImageWidth: 200, exifImageHeight: 100 });
          await ctx.get(ImageAdjustRepository).upsert(asset.id, { ...NEUTRAL_IMAGE_ADJUST, exposure: 7 });
          if (state !== 'detached') {
            await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: host.id });
          }

          const users = [host.id, actor.id];
          const read = async () => ({
            original: await db
              .selectFrom('asset')
              .select(['ownerId', 'visibility', 'deletedAt', 'isEdited', 'checksum', 'originalPath'])
              .where('id', '=', asset.id)
              .executeTakeFirstOrThrow(),
            adjust: await ctx.get(ImageAdjustRepository).get(asset.id),
            photos: await db.selectFrom('asset').select('id').where('ownerId', 'in', users).orderBy('id').execute(),
            stacks: await db.selectFrom('stack').select('id').where('ownerId', 'in', users).orderBy('id').execute(),
          });
          const before = await read();

          const auth = factory.auth({
            user: { id: actor.id, isAdmin: role === 'admin' },
            session: { hasElevatedPermission: state === 'locked-elevated' },
          });
          const result = await sut
            .create(auth, asset.id, { adjust: { exposure: 20, contrast: 0, saturation: 0, invert: false } })
            .catch((error: Error) => {
              expect(error.message, `${role}/${state}`).toContain('no asset.edit.create access');
              return null;
            });

          const after = await read();
          // The original is never touched, whoever asked.
          expect(after.original).toEqual(before.original);
          expect(after.adjust).toEqual(before.adjust);
          if (!result) {
            expect(after).toEqual(before);
            outcomes += '-';
            continue;
          }

          expect(after.photos).toHaveLength(before.photos.length + 1);
          expect(after.stacks).toHaveLength(before.stacks.length + (result.stackId ? 1 : 0));
          const copy = await db
            .selectFrom('asset')
            .select(['ownerId', 'visibility', 'isEdited', 'libraryId', 'stackId'])
            .where('id', '=', result.id)
            .executeTakeFirstOrThrow();
          expect(copy, `${role}/${state}`).toEqual({
            ownerId: actor.id,
            visibility: role === 'self' ? visibilityOf(state) : AssetVisibility.Timeline,
            isEdited: false,
            libraryId: null,
            stackId: result.stackId,
          });
          if (result.stackId) {
            const stack = await db
              .selectFrom('stack')
              .select(['ownerId', 'primaryAssetId'])
              .where('id', '=', result.stackId)
              .executeTakeFirstOrThrow();
            expect(stack).toEqual({ ownerId: host.id, primaryAssetId: asset.id });
          }
          outcomes += result.stackId ? 'S' : 'C';
        }
        expect(outcomes, `${role}/${showInTimeline}`).toBe(expected[role]);
        grid.push(`${role}/${showInTimeline ? 'in' : 'not in'} timeline: ${outcomes}`);
      }
    }
    expect(grid).toMatchSnapshot();
  });
});

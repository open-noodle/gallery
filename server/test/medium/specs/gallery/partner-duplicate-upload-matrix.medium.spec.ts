/**
Skip partner duplicates: SETTING × PARTNER RELATION × ASSET STATE × UPLOAD ENTRY POINT matrix.

`server.skipPartnerDuplicates` answers "duplicate" with another user's asset id, a role and setting check inside a
service that the access oracles do not reach (specs/2026-12-23-skip-partner-duplicates-design.md, "The matrix").
The expected outcome comes from `expectedDuplicate`, a restatement of the design's truth table that does not use
the production helper or query. Entry points: the checksum header of `POST /assets` and `POST /assets/raw`
(`getUploadAssetIdByChecksum`), `bulkUploadCheck`, and the resumable `startUpload`. After every case the uploader
has no asset and no upload for a skipped file.

Mutation-checked: returning no partner duplicates, or dropping the setting check, each fails this spec.
*/
import { Kysely } from 'kysely';
import { randomBytes, randomUUID } from 'node:crypto';
import type { IncomingMessage } from 'node:http';
import { Readable, Writable } from 'node:stream';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetStatus, AssetType, AssetVisibility, SharedLinkType, SystemMetadataKey } from 'src/enum.js';
import { PartnerDuplicateRepository } from 'src/gallery/repositories/partner-duplicate.repository.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetUploadRepository } from 'src/repositories/asset-upload.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetMediaService } from 'src/services/asset-media.service.js';
import { AssetUploadService } from 'src/services/asset-upload.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
  (storageBackends as any).diskBackend = new DiskStorageBackend('/tmp/immich-test', {} as StorageRepository);
  StorageCore.setMediaLocation('/tmp/immich-test');
  return () => {
    StorageCore.reset();
    clearConfigCache();
  };
});

const RELATIONS = [
  'partner-in-timeline',
  'partner-not-in-timeline',
  'reverse-direction',
  'stranger',
  'stranger-admin',
  'deleted-partner',
] as const;
type Relation = (typeof RELATIONS)[number];

const STATES = ['timeline', 'archived', 'locked', 'hidden', 'trashed'] as const;
type State = (typeof STATES)[number];

const expectedDuplicate = (setting: boolean, relation: Relation, state: State) =>
  setting && relation === 'partner-in-timeline' && state === 'timeline';

const ASSET_STATE: Record<State, { visibility?: AssetVisibility; status?: AssetStatus; deletedAt?: Date }> = {
  timeline: {},
  archived: { visibility: AssetVisibility.Archive },
  locked: { visibility: AssetVisibility.Locked },
  hidden: { visibility: AssetVisibility.Hidden },
  trashed: { status: AssetStatus.Trashed, deletedAt: new Date() },
};

const all = (id: string | undefined) => ({ header: id, bulk: id, resumable: id });

const setup = () => {
  const options = {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AssetRepository,
      AssetUploadRepository,
      ConfigRepository,
      CryptoRepository,
      PartnerDuplicateRepository,
      PartnerRepository,
      SharedLinkRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, StorageRepository],
  };
  const { sut: media, ctx } = newMediumService(AssetMediaService, options);
  const uploads = ctx.getService(AssetUploadService);
  // The upload lock lives in Redis, which this spec does not run.
  Object.assign(uploads, { lockRepository: { lock: () => ({ [Symbol.asyncDispose]: async () => {} }) } });

  const storage = ctx.getMock(StorageRepository);
  storage.createWriteStream.mockImplementation(() => new Writable({ write: (_chunk, _encoding, done) => done() }));
  storage.mkdirSync.mockReturnValue(undefined);
  storage.utimes.mockResolvedValue();
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();

  const enable = async (skipPartnerDuplicates: boolean) => {
    await ctx.get(SystemMetadataRepository).set(SystemMetadataKey.SystemConfig, {
      server: { skipPartnerDuplicates },
    });
    clearConfigCache();
  };

  const newAuth = async (dto: { isAdmin?: boolean } = {}): Promise<AuthDto> => {
    const { user } = await ctx.newUser(dto);
    return { user: { ...user, quotaSizeInBytes: null, quotaUsageInBytes: 0 } } as AuthDto;
  };

  const newAsset = async (ownerId: string, checksum: Buffer, dto: Record<string, unknown> = {}) => {
    const { asset } = await ctx.newAsset({ ownerId, checksum, ...dto });
    return asset.id;
  };

  /** An uploader and an owner related as named, the owner holding one asset in the named state. */
  const scenario = async (relation: Relation, state: State = 'timeline') => {
    const auth = await newAuth({ isAdmin: relation === 'stranger-admin' });
    const owner = await newAuth();
    const [sharedById, sharedWithId] = [owner.user.id, auth.user.id];
    switch (relation) {
      case 'partner-in-timeline':
      case 'deleted-partner': {
        await ctx.newPartner({ sharedById, sharedWithId });
        break;
      }
      case 'partner-not-in-timeline': {
        await ctx.newPartner({ sharedById, sharedWithId, inTimeline: false });
        break;
      }
      case 'reverse-direction': {
        await ctx.newPartner({ sharedById: sharedWithId, sharedWithId: sharedById });
        break;
      }
      case 'stranger':
      case 'stranger-admin': {
        break;
      }
    }
    const checksum = randomBytes(20);
    const assetId = await newAsset(owner.user.id, checksum, ASSET_STATE[state]);
    if (relation === 'deleted-partner') {
      await ctx.database.updateTable('user').set({ deletedAt: new Date() }).where('id', '=', owner.user.id).execute();
    }
    return { auth, owner, checksum, assetId };
  };

  const byHeader = async (auth: AuthDto, checksum: Buffer) => {
    const response = await media.getUploadAssetIdByChecksum(auth, checksum.toString('hex'));
    return response?.id;
  };

  const byBulkCheck = async (auth: AuthDto, checksum: Buffer) => {
    const { results } = await media.bulkUploadCheck(auth, {
      assets: [{ id: 'file', checksum: checksum.toString('hex') }],
    });
    return results[0].assetId;
  };

  /** The duplicate's id, or undefined when the server takes the file (it then holds an unfinished upload). */
  const byResumable = async (auth: AuthDto, checksum: Buffer) => {
    const req = Object.assign(Readable.from([Buffer.alloc(4)]), { setTimeout: () => {} });
    let code = 0;
    let body: { id: string; status: string } | undefined;
    const res = {
      setHeader: () => res,
      set: () => res,
      status: (status: number) => {
        code = status;
        return res;
      },
      send: (sent?: { id: string; status: string }) => {
        body = sent;
        return res;
      },
    };
    await uploads.startUpload(
      auth,
      req as unknown as IncomingMessage,
      res as never,
      {
        isResumable: true,
        isComplete: false,
        checksum,
        uploadLength: 1024,
        contentLength: 4,
        version: 8,
        assetData: {
          originalFileName: 'IMG_0001.jpg',
          fileCreatedAt: new Date(),
          fileModifiedAt: new Date(),
        },
      } as never,
    );
    if (body?.status === 'duplicate') {
      return body.id;
    }
    expect(code).toBe(201);
  };

  // The resumable upload last: it is the one that writes when the file is taken.
  const answers = async (auth: AuthDto, checksum: Buffer) => ({
    header: await byHeader(auth, checksum),
    bulk: await byBulkCheck(auth, checksum),
    resumable: await byResumable(auth, checksum),
  });

  const ownedBy = (userId: string) =>
    ctx.database.selectFrom('asset').select('id').where('ownerId', '=', userId).execute();
  const uploadsOf = (userId: string) =>
    ctx.database.selectFrom('asset_upload').select('checksum').where('ownerId', '=', userId).execute();

  return {
    ctx,
    media,
    enable,
    newAuth,
    newAsset,
    scenario,
    byHeader,
    byBulkCheck,
    byResumable,
    answers,
    all,
    ownedBy,
    uploadsOf,
  };
};

describe('skip partner duplicates', () => {
  let t: ReturnType<typeof setup>;

  beforeAll(() => {
    t = setup();
  });

  it('follows the truth table for every setting, relation, state and entry point', async () => {
    const grid: string[] = [];
    for (const setting of [false, true]) {
      await t.enable(setting);
      for (const relation of RELATIONS) {
        for (const state of STATES) {
          const label = `setting=${setting} ${relation} ${state}`;
          const { auth, checksum, assetId } = await t.scenario(relation, state);
          const duplicate = expectedDuplicate(setting, relation, state);

          const actual = await t.answers(auth, checksum);

          expect(actual, label).toEqual(all(duplicate ? assetId : undefined));
          await expect(t.ownedBy(auth.user.id), label).resolves.toEqual([]);
          await expect(t.uploadsOf(auth.user.id), label).resolves.toEqual(duplicate ? [] : [{ checksum }]);
          grid.push(`${label}: ${duplicate ? 'duplicate' : 'accepted'}`);
        }
      }
    }
    expect(grid).toHaveLength(2 * RELATIONS.length * STATES.length);
    expect(grid).toMatchSnapshot();
  });

  describe('with the setting on', () => {
    beforeAll(() => t.enable(true));

    it.each([
      ['own asset', {}, false],
      ['own trashed asset', ASSET_STATE.trashed, true],
      ['own archived asset', ASSET_STATE.archived, false],
    ])("answers with the uploader's %s, not the partner's", async (_, dto, isTrashed) => {
      const { auth, checksum } = await t.scenario('partner-in-timeline');
      const ownId = await t.newAsset(auth.user.id, checksum, dto);

      await expect(t.answers(auth, checksum)).resolves.toEqual(all(ownId));
      const { results } = await t.media.bulkUploadCheck(auth, {
        assets: [{ id: 'file', checksum: checksum.toString('hex') }],
      });
      expect(results[0]).toMatchObject({ assetId: ownId, isTrashed });
    });

    it("answers with the uploader's own tombstone, not the partner's asset", async () => {
      const { auth, checksum } = await t.scenario('partner-in-timeline');
      const keptId = await t.newAsset(auth.user.id, randomBytes(20));
      await t.ctx.database
        .insertInto('asset_duplicate_checksum')
        .values({ assetId: keptId, ownerId: auth.user.id, checksum })
        .execute();

      await expect(t.answers(auth, checksum)).resolves.toEqual(all(keptId));
    });

    it('never matches for a shared-link upload', async () => {
      const { auth, checksum } = await t.scenario('partner-in-timeline');
      const sharedLink = await t.ctx.get(SharedLinkRepository).create({
        userId: auth.user.id,
        type: SharedLinkType.Individual,
        key: randomBytes(16),
        allowUpload: true,
      });
      const linkAuth = { ...auth, sharedLink: { ...sharedLink, userId: auth.user.id } } as unknown as AuthDto;

      await expect(t.answers(linkAuth, checksum)).resolves.toEqual(all(undefined));
    });

    it.each([
      ['the video of a Live Photo', AssetType.Video, randomUUID(), false],
      ['a video of its own', AssetType.Video, null, true],
      ['the still of a Live Photo', AssetType.Image, randomUUID(), true],
    ])('treats %s as %s', async (_, type, livePhotoCID, matches) => {
      const { auth, checksum, assetId } = await t.scenario('partner-in-timeline');
      await t.ctx.database.updateTable('asset').set({ type }).where('id', '=', assetId).execute();
      await t.ctx.newExif({ assetId, livePhotoCID });

      await expect(t.answers(auth, checksum)).resolves.toEqual(all(matches ? assetId : undefined));
    });

    it.each([
      [
        'the partner trashes theirs',
        ({ assetId }: { assetId: string }) =>
          t.ctx.database.updateTable('asset').set(ASSET_STATE.trashed).where('id', '=', assetId).execute(),
      ],
      [
        'the partner deletes theirs for good',
        ({ assetId }: { assetId: string }) => t.ctx.database.deleteFrom('asset').where('id', '=', assetId).execute(),
      ],
      [
        'the partner stops sharing',
        ({ auth, owner }: { auth: AuthDto; owner: AuthDto }) =>
          t.ctx.database
            .deleteFrom('partner')
            .where('sharedById', '=', owner.user.id)
            .where('sharedWithId', '=', auth.user.id)
            .execute(),
      ],
    ])('accepts the file again once %s', async (_, change) => {
      const scenario = await t.scenario('partner-in-timeline');
      const { auth, checksum, assetId } = scenario;
      await expect(t.byBulkCheck(auth, checksum)).resolves.toBe(assetId);

      await change(scenario);

      await expect(t.answers(auth, checksum)).resolves.toEqual(all(undefined));
    });

    it('answers each file of a batch on its own', async () => {
      const { auth, checksum, assetId } = await t.scenario('partner-in-timeline');
      const own = randomBytes(20);
      const ownId = await t.newAsset(auth.user.id, own);

      const { results } = await t.media.bulkUploadCheck(auth, {
        assets: [checksum, own, randomBytes(20)].map((sha1, i) => ({ id: String(i), checksum: sha1.toString('hex') })),
      });

      expect(results).toEqual([
        { id: '0', action: 'reject', reason: 'duplicate', assetId, isTrashed: false },
        { id: '1', action: 'reject', reason: 'duplicate', assetId: ownId, isTrashed: false },
        { id: '2', action: 'accept' },
      ]);
    });

    it('stores a file sent without a checksum, as before', async () => {
      const { auth, checksum } = await t.scenario('partner-in-timeline');

      const result = await t.media.uploadAsset(
        auth,
        { fileCreatedAt: new Date(), fileModifiedAt: new Date() },
        { uuid: randomUUID(), checksum, originalPath: '/tmp/immich-test/IMG.jpg', originalName: 'IMG.jpg', size: 4 },
      );

      expect(result.status).toBe('created');
      await expect(t.ownedBy(auth.user.id)).resolves.toEqual([{ id: result.id }]);
    });
  });
});

import {
  AddUsersDto,
  AlbumResponseDto,
  AlbumUserRole,
  AssetMediaCreateDto,
  AssetMediaResponseDto,
  AssetMediaStatus,
  AssetResponseDto,
  AssetVisibility,
  CreateAlbumDto,
  CreateLibraryDto,
  JobCreateDto,
  MaintenanceAction,
  ManualJobName,
  MetadataSearchDto,
  Permission,
  PersonCreateDto,
  QueueCommandDto,
  QueueName,
  QueuesResponseLegacyDto,
  SharedLinkCreateDto,
  SharedSpaceCreateDto,
  SharedSpaceMemberCreateDto,
  SharedSpaceResponseDto,
  TagResponseDto,
  UpdateLibraryDto,
  UserAdminCreateDto,
  UserPreferencesUpdateDto,
  ValidateLibraryDto,
  addAssets as addSpaceAssets,
  addMember as addSpaceMember,
  addUsersToAlbum,
  createAlbum,
  createApiKey,
  createJob,
  createLibrary,
  createPartner,
  createPerson,
  createSharedLink,
  createSpace,
  createStack,
  createUserAdmin,
  deleteAssets,
  deleteDatabaseBackup,
  deleteLibrary,
  getAssetInfo,
  getConfig,
  getConfigDefaults,
  getQueuesLegacy,
  listDatabaseBackups,
  login,
  markSpaceViewed,
  runQueueCommandLegacy,
  scanLibrary,
  linkAlbum as sdkLinkAlbum,
  unlinkAlbum as sdkUnlinkAlbum,
  searchAssets,
  setBaseUrl,
  setHeaders,
  setMaintenanceMode,
  setupPinCode,
  signUpAdmin,
  tagAssets,
  unlockAuthSession,
  updateAdminOnboarding,
  updateAlbumUser,
  updateAssets,
  updateConfig,
  updateLibrary,
  updateMyPreferences,
  updateSpace,
  upsertTags,
  validate,
} from '@immich/sdk';
import { BrowserContext, Page } from '@playwright/test';
import { exec, spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { createWriteStream, existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { mkdtemp } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { setTimeout as setAsyncTimeout } from 'node:timers/promises';
import { promisify } from 'node:util';
import { createGzip } from 'node:zlib';
import pg from 'pg';
import { io, type Socket } from 'socket.io-client';
import { loginDto, signupDto } from 'src/fixtures.js';
import { GALLERY_APP_HEADER } from 'src/gallery-client.js';
import { makeRandomImage } from 'src/generators.js';
import request from 'supertest';
import { playwrightDbHost, playwrightDbPort, playwrightHost, playwriteBaseUrl } from '../playwright.config.js';

export type { Emitter } from '@socket.io/component-emitter';

type CommandResponse = { stdout: string; stderr: string; exitCode: number | null };
type EventType = 'assetUpload' | 'assetUpdate' | 'assetDelete' | 'userDelete' | 'assetHidden';
type WaitOptions = { event: EventType; id?: string; total?: number; timeout?: number };
type AdminSetupOptions = { onboarding?: boolean };
type FileData = { bytes?: Buffer; filename: string };

const dbUrl = `postgres://postgres:postgres@${playwrightDbHost}:${playwrightDbPort}/immich`;
export const baseUrl = playwriteBaseUrl;
export const shareUrl = `${baseUrl}/share`;
export const app = `${baseUrl}/api`;
// TODO move test assets into e2e/assets
export const testAssetDir = resolve(import.meta.dirname, '../test-assets');
export const testAssetDirInternal = '/test-assets';
export const tempDir = tmpdir();
export const asBearerAuth = (accessToken: string) => ({ Authorization: `Bearer ${accessToken}` });
export const asKeyAuth = (key: string) => ({ 'x-api-key': key });
export const immichCli = (args: string[]) =>
  executeCommand('pnpm', ['exec', 'immich', '-d', `/${tempDir}/immich/`, ...args], { cwd: '../packages/cli' }).promise;
export const dockerExec = (args: string[]) =>
  executeCommand('docker', ['exec', '-i', 'immich-e2e-server', '/bin/bash', '-c', args.join(' ')]);
export const immichAdmin = (args: string[]) => dockerExec([`immich-admin ${args.join(' ')}`]);
export const specialCharStrings = ["'", '"', ',', '{', '}', '*'];
export const TEN_TIMES = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9];

const executeCommand = (command: string, args: string[], options?: { cwd?: string }) => {
  let _resolve: (value: CommandResponse) => void;
  const promise = new Promise<CommandResponse>((resolve) => (_resolve = resolve));
  const child = spawn(command, args, { stdio: 'pipe', cwd: options?.cwd });

  let stdout = '';
  let stderr = '';

  child.stdout.on('data', (data) => (stdout += data.toString()));
  child.stderr.on('data', (data) => (stderr += data.toString()));
  child.on('exit', (exitCode) => {
    _resolve({
      stdout: stdout.trim(),
      stderr: stderr.trim(),
      exitCode,
    });
  });

  return { promise, child };
};

let client: pg.Client | null = null;

const events: Record<EventType, Set<string>> = {
  assetHidden: new Set<string>(),
  assetUpload: new Set<string>(),
  assetUpdate: new Set<string>(),
  assetDelete: new Set<string>(),
  userDelete: new Set<string>(),
};

const idCallbacks: Record<string, () => void> = {};
const countCallbacks: Record<string, { count: number; callback: () => void }> = {};

const execPromise = promisify(exec);

const onEvent = ({ event, id }: { event: EventType; id: string }) => {
  // console.log(`Received event: ${event} [id=${id}]`);
  const set = events[event];

  set.add(id);

  const idCallback = idCallbacks[id];
  if (idCallback) {
    idCallback();
    delete idCallbacks[id];
  }

  const item = countCallbacks[event];
  if (item) {
    const { count, callback: countCallback } = item;

    if (set.size >= count) {
      countCallback();
      delete countCallbacks[event];
    }
  }
};

const isRetryableError = (error: any) =>
  error?.code === '40P01' || // deadlock
  error?.message?.includes('terminated') ||
  error?.message?.includes('Connection') ||
  error?.message?.includes('ECONNREFUSED');

export const utils = {
  connectDatabase: async () => {
    if (!client) {
      client = new pg.Client(dbUrl);
      client.on('end', () => (client = null));
      client.on('error', () => (client = null));
      await client.connect();
    }

    return client;
  },

  disconnectDatabase: async () => {
    if (client) {
      await client.end();
    }
  },

  resetDatabase: async (tables?: string[]) => {
    client = await utils.connectDatabase();

    tables ||= [
      // TODO e2e test for deleting a stack, since it is quite complex
      'stack',
      'library',
      'shared_link',
      'person',
      'person_group',
      'cluster_group',
      'album',
      'asset',
      'asset_face',
      'activity',
      'api_key',
      'session',
      'user',
      'system_metadata',
      'tag',
      'integrity_report',
      'user_group',
    ];

    const truncateTables = tables.filter((table) => table !== 'system_metadata');
    const sql: string[] = [];

    if (truncateTables.length > 0) {
      sql.push(`TRUNCATE "${truncateTables.join('", "')}" CASCADE;`);
    }

    if (tables.includes('system_metadata')) {
      sql.push(
        `DELETE FROM "system_metadata" where "key" NOT IN ('reverse-geocoding-state', 'system-flags');`,
        // Gallery: machine learning is off after a reset, as the env default made it before immich-33636 turned that
        // variable into a lock (docker-compose.yml). The CLIP model is the one the specs' 512-d embeddings belong to:
        // switching smart search on with a model other than the stored one deletes every embedding (SmartInfoService),
        // and the default is SigLIP2 since immich-33842 (src/gallery-ml-default.setup.ts).
        `INSERT INTO "system_metadata" ("key", "value") VALUES ('system-config', '{"machineLearning":{"enabled":false,"clip":{"modelName":"ViT-B-32__openai"}}}');`,
      );
    }

    const query = sql.join('\n');
    const maxRetries = 3;

    for (let attempt = 1; attempt <= maxRetries; attempt++) {
      try {
        await client.query(query);
        return;
      } catch (error: any) {
        if (isRetryableError(error) && attempt < maxRetries) {
          // Force reconnect on connection errors
          try {
            await client.end();
          } catch {
            // ignore cleanup errors
          }
          client = null;
          await new Promise((resolve) => setTimeout(resolve, 500 * attempt));
          client = await utils.connectDatabase();
          continue;
        }
        console.error('Failed to reset database', error);
        throw error;
      }
    }
  },

  unzip: async (input: string, output: string) => {
    await execPromise(`unzip -o -d "${output}" "${input}"`);
  },

  sha1: (bytes: Buffer) => createHash('sha1').update(bytes).digest('base64'),

  connectWebsocket: async (accessToken: string) => {
    const websocket = io(baseUrl, {
      path: '/api/socket.io',
      transports: ['websocket'],
      extraHeaders: { Authorization: `Bearer ${accessToken}` },
      autoConnect: true,
      forceNew: true,
    });

    return new Promise<Socket>((resolve) => {
      websocket
        .on('connect', () => resolve(websocket))
        .on('on_upload_success', (data: AssetResponseDto) => onEvent({ event: 'assetUpload', id: data.id }))
        .on('on_asset_update', (data: AssetResponseDto) => onEvent({ event: 'assetUpdate', id: data.id }))
        .on('on_asset_hidden', (assetId: string) => onEvent({ event: 'assetHidden', id: assetId }))
        .on('on_asset_delete', (assetId: string) => onEvent({ event: 'assetDelete', id: assetId }))
        .on('on_user_delete', (userId: string) => onEvent({ event: 'userDelete', id: userId }))
        .connect();
    });
  },

  disconnectWebsocket: (ws: Socket) => {
    if (ws?.connected) {
      ws.disconnect();
    }

    for (const set of Object.values(events)) {
      set.clear();
    }
  },

  resetEvents: () => {
    for (const set of Object.values(events)) {
      set.clear();
    }
  },

  waitForWebsocketEvent: ({ event, id, total: count, timeout: ms = 10_000 }: WaitOptions): Promise<void> => {
    return new Promise<void>((resolve, reject) => {
      if (!id && !count) {
        reject(new Error('id or count must be provided for waitForWebsocketEvent'));
      }

      const timeout = setTimeout(() => reject(new Error(`Timed out waiting for ${event} event`)), ms);
      const type = id ? `id=${id}` : `count=${count}`;
      console.log(`Waiting for ${event} [${type}]`);
      const set = events[event];
      const onId = () => {
        clearTimeout(timeout);
        resolve();
      };
      if ((id && set.has(id)) || (count && set.size >= count)) {
        onId();
        return;
      }

      if (id) {
        idCallbacks[id] = onId;
      }

      if (count) {
        countCallbacks[event] = {
          count,
          callback: onId,
        };
      }
    });
  },

  initSdk: () => {
    setBaseUrl(app);
    setHeaders({ [GALLERY_APP_HEADER]: 'e2e' });
  },

  adminSetup: async (options?: AdminSetupOptions) => {
    options ||= { onboarding: true };

    await signUpAdmin({ signUpDto: signupDto.admin });
    const response = await login({ loginCredentialDto: loginDto.admin });
    if (options.onboarding) {
      await updateAdminOnboarding(
        { adminOnboardingUpdateDto: { isOnboarded: true } },
        { headers: asBearerAuth(response.accessToken) },
      );
    }
    return response;
  },

  userSetup: async (accessToken: string, dto: UserAdminCreateDto & { password: string }) => {
    await createUserAdmin({ userAdminCreateDto: dto }, { headers: asBearerAuth(accessToken) });
    return login({
      loginCredentialDto: { email: dto.email, password: dto.password },
    });
  },

  /**
  Give the session elevated (PIN-verified) permission.
  
  Required before a SINGLE `PUT /assets/:id` that sets `visibility: locked`. That endpoint writes the
  visibility and then returns `this.get(auth, id)`, and `AssetAccess.checkOwnerAccess` excludes Locked
  assets from a non-elevated session — so the write lands but the response is a 400. The bulk endpoint
  (`PUT /assets`) returns void and therefore never hits the read-back, which is why most specs get away
  with it. Upstream's AssetService.update has the identical shape, so this is the caller's job, not a
  fork patch.
  */
  elevateSession: async (accessToken: string, pinCode = '123456') => {
    // Idempotent: setupPinCode 400s with 'User already has a PIN code', so a second call for the same
    // user (another test in the same file, a retry) must not fail the suite.
    try {
      await setupPinCode({ pinCodeSetupDto: { pinCode } }, { headers: asBearerAuth(accessToken) });
    } catch {
      // already set — fall through to the unlock
    }
    await unlockAuthSession({ sessionUnlockDto: { pinCode } }, { headers: asBearerAuth(accessToken) });
  },

  createApiKey: (accessToken: string, permissions: Permission[]) => {
    return createApiKey({ apiKeyCreateDto: { name: 'e2e', permissions } }, { headers: asBearerAuth(accessToken) });
  },

  createAlbum: (accessToken: string, dto: CreateAlbumDto) =>
    createAlbum({ createAlbumDto: dto }, { headers: asBearerAuth(accessToken) }),

  updateAlbumUser: (accessToken: string, args: Parameters<typeof updateAlbumUser>[0]) =>
    updateAlbumUser(args, { headers: asBearerAuth(accessToken) }),

  createSpace: (accessToken: string, dto: SharedSpaceCreateDto) =>
    createSpace({ sharedSpaceCreateDto: dto }, { headers: asBearerAuth(accessToken) }),

  addSpaceMember: (accessToken: string, spaceId: string, dto: SharedSpaceMemberCreateDto) =>
    addSpaceMember({ id: spaceId, sharedSpaceMemberCreateDto: dto }, { headers: asBearerAuth(accessToken) }),

  addSpaceAssets: (accessToken: string, spaceId: string, assetIds: string[]) =>
    addSpaceAssets({ id: spaceId, sharedSpaceAssetAddDto: { assetIds } }, { headers: asBearerAuth(accessToken) }),

  updateSpace: (
    accessToken: string,
    spaceId: string,
    dto: { thumbnailAssetId?: string; name?: string; faceRecognitionEnabled?: boolean },
  ) => updateSpace({ id: spaceId, sharedSpaceUpdateDto: dto }, { headers: asBearerAuth(accessToken) }),

  markSpaceViewed: (accessToken: string, spaceId: string) =>
    markSpaceViewed({ id: spaceId }, { headers: asBearerAuth(accessToken) }),

  linkSpaceAlbum: (accessToken: string, spaceId: string, albumId: string) =>
    sdkLinkAlbum({ id: spaceId, albumId }, { headers: asBearerAuth(accessToken) }),

  unlinkSpaceAlbum: (accessToken: string, spaceId: string, albumId: string) =>
    sdkUnlinkAlbum({ id: spaceId, albumId }, { headers: asBearerAuth(accessToken) }),

  /**
  Upload an asset.
  
  Idempotent across vitest retries. `retry` re-runs the test body but not `beforeAll`/`beforeEach`,
  so an upload that reached the server on a previous attempt is still there. Re-uploading the same
  bytes hits the per-owner checksum constraint and the server answers DUPLICATE, which turns one
  slow upload into a deterministic failure on every remaining attempt (the asset checksum index has
  no `deletedAt` predicate, so even trashing the asset would not free it).
  
  A DUPLICATE response is therefore reported as CREATED, carrying the existing asset's id — the
  postcondition callers actually depend on ("an asset with these bytes exists, here is its id")
  already holds. `waitForWebsocketEvent` replays already-seen ids, so downstream waits still settle.
  
  Pass `allowDuplicate` to observe the raw status when duplicate detection is what's under test.
  */
  createAsset: async (
    accessToken: string,
    dto?: Partial<Omit<AssetMediaCreateDto, 'assetData' | 'sidecarData'>> & {
      assetData?: FileData;
      sidecarData?: FileData;
    },
    options?: { allowDuplicate?: boolean },
  ) => {
    const _dto = {
      fileCreatedAt: new Date().toISOString(),
      fileModifiedAt: new Date().toISOString(),
      ...dto,
    };

    const assetData = dto?.assetData?.bytes || makeRandomImage();
    const filename = dto?.assetData?.filename || 'example.png';

    if (dto?.assetData?.bytes) {
      console.log(`Uploading ${filename}`);
    }

    const builder = request(app)
      .post(`/assets`)
      .attach('assetData', assetData, filename)
      .set('Authorization', `Bearer ${accessToken}`);

    if (dto?.sidecarData?.bytes) {
      void builder.attach('sidecarData', dto.sidecarData.bytes, dto.sidecarData.filename);
    }

    for (const [key, value] of Object.entries(_dto)) {
      void builder.field(key, String(value));
    }

    const { body } = await builder;
    const response = body as AssetMediaResponseDto;

    if (!options?.allowDuplicate && response.status === AssetMediaStatus.Duplicate) {
      return { ...response, status: AssetMediaStatus.Created };
    }

    return response;
  },

  createImageFile: (path: string) => {
    if (!existsSync(dirname(path))) {
      mkdirSync(dirname(path), { recursive: true });
    }
    writeFileSync(path, makeRandomImage());
  },

  createDirectory: (path: string) => {
    if (!existsSync(path)) {
      mkdirSync(path, { recursive: true });
    }
  },

  removeImageFile: (path: string) => {
    if (!existsSync(path)) {
      return;
    }

    rmSync(path);
  },

  renameImageFile: (oldPath: string, newPath: string) => {
    if (!existsSync(oldPath)) {
      return;
    }

    renameSync(oldPath, newPath);
  },

  removeDirectory: (path: string) => {
    if (!existsSync(path)) {
      return;
    }

    rmSync(path, { recursive: true });
  },

  getSystemConfig: (accessToken: string) => getConfig({ headers: asBearerAuth(accessToken) }),

  getAssetInfo: (accessToken: string, id: string) => getAssetInfo({ id }, { headers: asBearerAuth(accessToken) }),

  searchAssets: async (accessToken: string, dto: MetadataSearchDto) => {
    return searchAssets({ metadataSearchDto: dto }, { headers: asBearerAuth(accessToken) });
  },

  archiveAssets: (accessToken: string, ids: string[]) =>
    updateAssets(
      { assetBulkUpdateDto: { ids, visibility: AssetVisibility.Archive } },
      { headers: asBearerAuth(accessToken) },
    ),

  deleteAssets: (accessToken: string, ids: string[]) =>
    deleteAssets({ assetBulkDeleteDto: { ids } }, { headers: asBearerAuth(accessToken) }),

  createPerson: async (accessToken: string, dto?: PersonCreateDto) => {
    const person = await createPerson({ personCreateDto: dto || {} }, { headers: asBearerAuth(accessToken) });
    await utils.setPersonThumbnail(person.id);

    return person;
  },

  createFace: async ({
    assetId,
    personGroupId,
    sourceType = 'machine-learning',
    withEmbedding = false,
  }: {
    assetId: string;
    personGroupId: string;
    /**
    Defaults to the schema default, `machine-learning`, because that is what the face-repair
    surfaces require: getScanFlaggedFaces (and the cross-engine console) join `face_search` on
    `sourceType = MachineLearning`, so a face seeded any other way is invisible to them and the
    scan silently finds nothing — see face-cleanup / face-review-cross-engine.
    
    Pass `'manual'` from specs that upload real assets and let detection run: on a stack with
    facial recognition enabled, `handleDetectFaces` treats an existing MachineLearning-sourced
    face as a prior ML detection, re-runs detection, finds 0 real faces in these fixtures, and
    deletes every face whose id was not re-confirmed — wiping the seeded face.
    
    Pass `'exif'` for a face imported from file metadata (a RegionInfo import) — combined with
    `withEmbedding: false` (the default), that is exactly what nothing else in the face-repair
    console can see: no embedding means the scan's inner join on `face_search` excludes it, and
    force-recognition only unassigns `machine-learning`-sourced faces. See face-dissolve.
    */
    sourceType?: 'machine-learning' | 'manual' | 'exif';
    /**
    Additive option, defaults to `false` — today's behaviour for every existing caller is to leave
    the face with no `face_search` row at all, so this must stay opt-in rather than change what
    those nine specs' faces look like. Pass `true` to give the face an embedding, e.g. to exercise
    a dissolve scope (`without-embedding`) or console surface that discriminates on its presence.
    */
    withEmbedding?: boolean;
  }): Promise<string> => {
    if (!client) {
      throw new Error('Database client not connected');
    }

    const result = await client.query(
      `
      WITH inserted_face AS (
        INSERT INTO asset_face ("assetId", "personGroupId", "sourceType")
        VALUES ($1, $2, $3)
        RETURNING id
      ),
      person_row AS (
        SELECT
          p."ownerId",
          pi."identityId",
          CASE WHEN pp."personGroupId" IS NULL THEN 'person' ELSE 'pet' END AS type
        FROM "person" p
        LEFT JOIN "person_identity" pi ON pi."personGroupId" = p."personGroupId"
        LEFT JOIN "person_pet" pp ON pp."personGroupId" = p."personGroupId"
        WHERE p."personGroupId" = $2
      ),
      inserted_identity AS (
        INSERT INTO "face_identity" ("type", "representativeFaceId")
        SELECT type, (SELECT id FROM inserted_face)
        FROM person_row
        WHERE "identityId" IS NULL
        RETURNING id
      ),
      resolved_identity AS (
        SELECT COALESCE((SELECT "identityId" FROM person_row), (SELECT id FROM inserted_identity)) AS id
      ),
      inserted_person_identity AS (
        INSERT INTO "person_identity" ("personGroupId", "ownerId", "identityId")
        SELECT $2, "ownerId", (SELECT id FROM inserted_identity)
        FROM person_row
        WHERE "identityId" IS NULL
      ),
      updated_person AS (
        UPDATE "person"
        SET "faceAssetId" = COALESCE("faceAssetId", (SELECT id FROM inserted_face))
        WHERE "personGroupId" = $2
      ),
      updated_identity AS (
        UPDATE "face_identity"
        SET "representativeFaceId" = COALESCE("representativeFaceId", (SELECT id FROM inserted_face))
        WHERE id = (SELECT id FROM resolved_identity)
      )
      INSERT INTO "face_identity_face" ("assetFaceId", "identityId", "source")
      SELECT (SELECT id FROM inserted_face), (SELECT id FROM resolved_identity), 'manual'
      RETURNING "assetFaceId" AS id
      `,
      [assetId, personGroupId, sourceType],
    );
    const faceId = result.rows[0].id as string;

    if (withEmbedding) {
      // Same dummy-vector shape as utils.createPet's pet_search seed — the exact value is irrelevant here,
      // only that a row exists so `face_search`-joining queries (scan eligibility, the `without-embedding`
      // dissolve scope) see this face as having an embedding.
      const embedding = `[${Array.from({ length: 512 }, () => '0.1').join(',')}]`;
      await client.query(`INSERT INTO "face_search" ("faceId", "embedding") VALUES ($1, $2::vector)`, [
        faceId,
        embedding,
      ]);
    }

    return faceId;
  },

  /**
  Seeds a bare, UNASSIGNED asset_face (`personGroupId IS NULL`) directly via SQL — there is no HTTP
  path that leaves a face unassigned: `POST /faces` (owner) requires `personId`, and the space
  draw endpoint (`POST /shared-spaces/:id/assets/:assetId/faces`) always attaches on creation.
  In production an unassigned face comes from ML detection, which does not run in this stack.
  Used by the space-editor face-assign journey to seed the "unrecognised face" an editor names.
  */
  createUnassignedFace: async (assetId: string): Promise<string> => {
    if (!client) {
      throw new Error('Database client not connected');
    }

    const result = await client.query(
      `INSERT INTO asset_face ("assetId", "personGroupId", "sourceType") VALUES ($1, NULL, 'machine-learning') RETURNING id`,
      [assetId],
    );
    return result.rows[0].id as string;
  },

  /**
  Spec §6.3.1: `face_identity_face`'s `identityId` for one face, or `undefined` if the face
  has no identity link yet. No SDK/HTTP surface exposes this directly (space-person reads go
  through `shared_space_person_face`, not the identity layer), so the space-editor face-assign
  journey reads it straight from the DB to prove the identity-write-vs-skip behaviour that
  `writeIdentity` gates -- without asserting on internal repository calls.
  */
  getFaceIdentityId: async (assetFaceId: string): Promise<string | undefined> => {
    if (!client) {
      throw new Error('Database client not connected');
    }

    const result = await client.query(`SELECT "identityId" FROM "face_identity_face" WHERE "assetFaceId" = $1`, [
      assetFaceId,
    ]);
    return result.rows[0]?.identityId as string | undefined;
  },

  /**
  Spec §6.3.1 (revised): the OWNER-side `asset_face.personGroupId` for one face, plus the owning
  `person`'s name when it is set.
  
  This is the column a space-editor face edit now propagates onto, and it is the column the
  asset-detail People row is seeded from -- so reading it directly is the sharpest available
  proof that an editor's attach/detach reached the owner's own layer rather than stopping at
  the space projection. The owner-facing `GET /assets/:id` assertion in the same spec proves the
  user-visible half; this proves which column moved.
  */
  getFaceOwnerPerson: async (assetFaceId: string): Promise<{ personId: string | null; name: string | null }> => {
    if (!client) {
      throw new Error('Database client not connected');
    }

    const result = await client.query(
      `SELECT af."personGroupId", p."name"
         FROM "asset_face" af
         LEFT JOIN "person" p ON p."personGroupId" = af."personGroupId"
        WHERE af."id" = $1`,
      [assetFaceId],
    );
    return {
      // Still spelled `personId`: under the person_group re-key `personGroupId` IS the person id the
      // HTTP API hands back (`PersonResponseDto.id`), which is what callers compare this against.
      personId: (result.rows[0]?.personGroupId as string | null) ?? null,
      name: (result.rows[0]?.name as string | null) ?? null,
    };
  },

  // Slice 3 — M2: PersonResponseDto does not expose `faceAssetId` (only `thumbnailPath`, which is
  // populated asynchronously via the PersonGenerateThumbnail job). Representative-face write-scope
  // specs need to assert "left unchanged" / "changed to X" directly, so read the column via SQL.
  getPersonFaceAssetId: async (personId: string): Promise<string | null> => {
    if (!client) {
      throw new Error('Database client not connected');
    }

    const result = await client.query(`SELECT "faceAssetId" FROM "person" WHERE "personGroupId" = $1`, [personId]);
    return (result.rows[0]?.faceAssetId as string | undefined) ?? null;
  },

  setPersonThumbnail: async (personId: string) => {
    if (!client) {
      return;
    }

    await client.query(`UPDATE "person" set "thumbnailPath" = '/my/awesome/thumbnail.jpg' where "personGroupId" = $1`, [
      personId,
    ]);
  },

  // eslint-disable-next-line unicorn/prefer-default-parameters
  createPet: async (ownerId: string, species: string, name?: string) => {
    if (!client) {
      throw new Error('Database client not connected');
    }

    const result = await client.query(
      `WITH new_group AS (
       INSERT INTO "person_group" ("clusterGroupId")
       SELECT "clusterGroupId" FROM "user" WHERE "id" = $1
       RETURNING id
       ), new_pet AS (
       INSERT INTO "person_pet" ("personGroupId", "species")
       SELECT new_group.id, $2 FROM new_group
       )
       INSERT INTO "person" ("ownerId", "personGroupId", "name", "thumbnailPath")
       SELECT $1, new_group.id, $3, '/my/awesome/thumbnail.jpg' FROM new_group
       RETURNING "personGroupId" AS id`,
      [ownerId, species, name ?? species],
    );

    return result.rows[0].id as string;
  },

  // Slice 9 (R9.9): the e2e stack has no ML service, so the force-reset flow can't be exercised by
  // running detect->embed->cluster — it needs a pet person that already has an assigned face *and*
  // a `pet_search` embedding row, seeded directly. Composes utils.createPet + utils.createFace (the
  // person + assigned-face halves) and adds the one piece neither covers: a `pet_search` row.
  // Inserting a 512-d vector literal is uncharted elsewhere in e2e — no existing util writes
  // face_search/pet_search. Unlike Kysely's typed inserts (server/test/medium/...), the node-postgres
  // client has no notion of the `vector` column type, so the parameter needs an explicit `::vector`
  // cast in the query text rather than relying on the target column to coerce a bare string.
  createPetWithEmbedding: async (
    ownerId: string,
    species: string,
    assetId: string,
    name?: string,
  ): Promise<{ personGroupId: string; faceId: string }> => {
    if (!client) {
      throw new Error('Database client not connected');
    }

    const personGroupId = await utils.createPet(ownerId, species, name);
    const faceId = await utils.createFace({ assetId, personGroupId });

    const embedding = `[${Array.from({ length: 512 }, () => '0.1').join(',')}]`;
    await client.query(`INSERT INTO "pet_search" ("faceId", "embedding", "species") VALUES ($1, $2::vector, $3)`, [
      faceId,
      embedding,
      species,
    ]);

    return { personGroupId, faceId };
  },

  /**
  Publishes existing faces in a space as one space person, the way recognition would. Another member can read a
  person only while a space they belong to shows a space person for one of its faces (#1317), so a spec that seeds
  faces with `createFace` and reads the person as a member calls this. The space person is linked to the faces'
  identity and created in one transaction, for the same dedup race `createSpacePerson` describes.
  */
  showFacesInSpace: async (spaceId: string, faceIds: string[], name: string): Promise<string> => {
    if (!client) {
      throw new Error('Database client not connected');
    }
    try {
      await client.query('BEGIN');
      const spacePerson = await client.query(
        `INSERT INTO shared_space_person
           ("spaceId", name, "isHidden", "faceCount", "assetCount", "representativeFaceId", "identityId", "type")
         SELECT $1, $2, false, $3, 1, af.id, pi."identityId", 'person'
         FROM asset_face af
         LEFT JOIN person_identity pi ON pi."personGroupId" = af."personGroupId"
         WHERE af.id = $4
         RETURNING id`,
        [spaceId, name, faceIds.length, faceIds[0]],
      );
      const spacePersonId = spacePerson.rows[0].id as string;
      for (const faceId of faceIds) {
        await client.query(`INSERT INTO "shared_space_person_face" ("personId", "assetFaceId") VALUES ($1, $2)`, [
          spacePersonId,
          faceId,
        ]);
      }
      await client.query('COMMIT');
      return spacePersonId;
    } catch (error) {
      try {
        await client.query('ROLLBACK');
      } catch {
        // best-effort rollback; surface the original error
      }
      throw error;
    }
  },

  createSpacePerson: async (
    spaceId: string,
    name: string,
    ownerId: string,
    assetId: string,
    options?: { type?: 'person' | 'pet' },
  ): Promise<{ globalPersonId: string; spacePersonId: string; faceId: string }> => {
    if (!client) {
      throw new Error('Database client not connected');
    }

    // All 4 inserts are wrapped in a single transaction to avoid a race with the
    // background SharedSpacePersonDedup job. That job runs after every asset-add
    // on the FacialRecognition queue and calls deleteOrphanedPersons, which
    // deletes any shared_space_person with no shared_space_person_face rows.
    // Without a transaction, on slow runners (arm) the dedup job can fire between
    // steps 3 and 4 and hard-delete the just-created shared_space_person, causing
    // step 4's FK insert to fail with shared_space_person_face_personId_fkey.
    const spaceType = options?.type ?? 'person';
    try {
      await client.query('BEGIN');

      // 1. Create a global person row with a non-empty thumbnailPath. The shared-space
      // listing query at shared-space.repository.ts:512-513 filters on
      // `person.thumbnailPath IS NOT NULL AND != ''` (the fork's "minFaces gate"); without
      // a value here, every getPersonsBySpaceId call would return empty.
      const personResult = await client.query(
        `WITH new_group AS (
           INSERT INTO "person_group" ("clusterGroupId")
           SELECT "clusterGroupId" FROM "user" WHERE "id" = $1
           RETURNING id
         )
         INSERT INTO "person" ("ownerId", "personGroupId", "name", "thumbnailPath")
         SELECT $1, new_group.id, $2, '/my/awesome/thumbnail.jpg' FROM new_group
         RETURNING "personGroupId" AS id`,
        [ownerId, name],
      );
      const globalPersonId = personResult.rows[0].id as string;

      // 2. Create a face row linking the asset to the global person. sourceType: 'manual' — see the
      // comment on utils.createFace above; left at the default it gets silently deleted by
      // handleDetectFaces on any stack with facial recognition enabled.
      const faceResult = await client.query(
        `INSERT INTO "asset_face" ("assetId", "personGroupId", "sourceType") VALUES ($1, $2, 'manual') RETURNING id`,
        [assetId, globalPersonId],
      );
      const faceId = faceResult.rows[0].id as string;

      // 3. Create the shared_space_person row pointing at the face as its representative.
      const spacePersonResult = await client.query(
        `INSERT INTO shared_space_person
           ("spaceId", name, "isHidden", "faceCount", "assetCount", "representativeFaceId", "type")
         VALUES ($1, $2, false, 1, 1, $3, $4) RETURNING id`,
        [spaceId, name, faceId, spaceType],
      );
      const spacePersonId = spacePersonResult.rows[0].id as string;

      // 4. Insert the load-bearing junction row. shared-space.repository.ts queries
      // getPersonAssetIds, reassignPersonFaces, isPersonFaceAssigned, getPersonsForDedup,
      // the faceCount/assetCount denormalization (lines 693-708), and the
      // takenAfter/takenBefore EXISTS subquery (lines 522-528) all traverse this table.
      // Without it, T07-T14 queries return empty.
      await client.query(`INSERT INTO "shared_space_person_face" ("personId", "assetFaceId") VALUES ($1, $2)`, [
        spacePersonId,
        faceId,
      ]);

      await client.query('COMMIT');
      return { globalPersonId, spacePersonId, faceId };
    } catch (error) {
      try {
        await client.query('ROLLBACK');
      } catch {
        // best-effort rollback; surface the original error
      }
      throw error;
    }
  },

  createSharedLink: (accessToken: string, dto: SharedLinkCreateDto) =>
    createSharedLink({ sharedLinkCreateDto: dto }, { headers: asBearerAuth(accessToken) }),

  createLibrary: (accessToken: string, dto: CreateLibraryDto) =>
    createLibrary({ createLibraryDto: dto }, { headers: asBearerAuth(accessToken) }),

  validateLibrary: (accessToken: string, id: string, dto: ValidateLibraryDto) =>
    validate({ id, validateLibraryDto: dto }, { headers: asBearerAuth(accessToken) }),

  updateLibrary: (accessToken: string, id: string, dto: UpdateLibraryDto) =>
    updateLibrary({ id, updateLibraryDto: dto }, { headers: asBearerAuth(accessToken) }),

  deleteLibrary: (accessToken: string, id: string) => deleteLibrary({ id }, { headers: asBearerAuth(accessToken) }),

  createPartner: (accessToken: string, id: string) =>
    createPartner({ partnerCreateDto: { sharedWithId: id } }, { headers: asBearerAuth(accessToken) }),

  updateMyPreferences: (accessToken: string, userPreferencesUpdateDto: UserPreferencesUpdateDto) =>
    updateMyPreferences({ userPreferencesUpdateDto }, { headers: asBearerAuth(accessToken) }),

  createStack: (accessToken: string, assetIds: string[]) =>
    createStack({ stackCreateDto: { assetIds } }, { headers: asBearerAuth(accessToken) }),

  setAssetDuplicateId: (accessToken: string, assetId: string, duplicateId: string | null) =>
    updateAssets({ assetBulkUpdateDto: { ids: [assetId], duplicateId } }, { headers: asBearerAuth(accessToken) }),

  upsertTags: (accessToken: string, tags: string[]) =>
    upsertTags({ tagUpsertDto: { tags } }, { headers: asBearerAuth(accessToken) }),

  tagAssets: (accessToken: string, tagId: string, assetIds: string[]) =>
    tagAssets({ id: tagId, bulkIdsDto: { ids: assetIds } }, { headers: asBearerAuth(accessToken) }),

  createJob: async (accessToken: string, jobCreateDto: JobCreateDto) =>
    createJob({ jobCreateDto }, { headers: asBearerAuth(accessToken) }),

  queueCommand: async (accessToken: string, name: QueueName, queueCommandDto: QueueCommandDto) =>
    runQueueCommandLegacy({ name, queueCommandDto }, { headers: asBearerAuth(accessToken) }),

  setAuthCookies: async (context: BrowserContext, accessToken: string, domain = playwrightHost) =>
    await context.addCookies([
      {
        name: 'immich_access_token',
        value: accessToken,
        domain,
        path: '/',
        expires: 2_058_028_213,
        httpOnly: true,
        secure: false,
        sameSite: 'Lax',
      },
      {
        name: 'immich_auth_type',
        value: 'password',
        domain,
        path: '/',
        expires: 2_058_028_213,
        httpOnly: true,
        secure: false,
        sameSite: 'Lax',
      },
      {
        name: 'immich_is_authenticated',
        value: 'true',
        domain,
        path: '/',
        expires: 2_058_028_213,
        httpOnly: false,
        secure: false,
        sameSite: 'Lax',
      },
    ]),

  setMaintenanceAuthCookie: async (context: BrowserContext, token: string, domain = '127.0.0.1') =>
    await context.addCookies([
      {
        name: 'immich_maintenance_token',
        value: token,
        domain,
        path: '/',
        expires: 2_058_028_213,
        httpOnly: true,
        secure: false,
        sameSite: 'Lax',
      },
    ]),

  enterMaintenance: async (accessToken: string) => {
    let setCookie: string[] | undefined;

    await setMaintenanceMode(
      {
        setMaintenanceModeDto: {
          action: MaintenanceAction.Start,
        },
      },
      {
        headers: asBearerAuth(accessToken),
        fetch: (...args: Parameters<typeof fetch>) =>
          // eslint-disable-next-line unicorn/prefer-await
          fetch(...args).then((response) => {
            setCookie = response.headers.getSetCookie();
            return response;
          }),
      },
    );

    return setCookie;
  },

  resetTempFolder: () => {
    rmSync(`${testAssetDir}/temp`, { recursive: true, force: true });
    mkdirSync(`${testAssetDir}/temp`, { recursive: true });
  },

  putFile(source: string, dest: string) {
    return executeCommand('docker', ['cp', source, `immich-e2e-server:${dest}`]).promise;
  },

  async putTextFile(contents: string, dest: string) {
    const dir = await mkdtemp(join(tmpdir(), 'test-'));
    const fn = join(dir, 'file');
    await pipeline(Readable.from(contents), createWriteStream(fn));
    return executeCommand('docker', ['cp', fn, `immich-e2e-server:${dest}`]).promise;
  },

  async move(source: string, dest: string) {
    return executeCommand('docker', ['exec', 'immich-e2e-server', 'mv', source, dest]).promise;
  },

  async copyFolder(source: string, dest: string) {
    return executeCommand('docker', ['exec', 'immich-e2e-server', 'cp', '-r', source, dest]).promise;
  },

  async deleteFile(path: string) {
    return executeCommand('docker', ['exec', 'immich-e2e-server', 'rm', path]).promise;
  },

  async deleteFolder(path: string) {
    return executeCommand('docker', ['exec', 'immich-e2e-server', 'rm', '-r', path]).promise;
  },

  async truncateFolder(path: string) {
    return executeCommand('docker', [
      'exec',
      'immich-e2e-server',
      'find',
      path,
      '-type',
      'f',
      '-exec',
      'truncate',
      '-s',
      '1',
      '{}',
      ';',
    ]).promise;
  },

  async mkFolder(path: string) {
    return executeCommand('docker', ['exec', 'immich-e2e-server', 'mkdir', '-p', path]).promise;
  },

  createBackup: async (accessToken: string) => {
    await utils.createJob(accessToken, {
      name: ManualJobName.BackupDatabase,
    });

    await utils.waitForQueueFinish(accessToken, 'backupDatabase');

    return utils.poll(
      () => request(app).get('/admin/database-backups').set('Authorization', `Bearer ${accessToken}`),
      ({ status, body }) => status === 200 && body.backups.length === 1,
      ({ body }) => body.backups[0].filename,
    );
  },

  resetBackups: async (accessToken: string) => {
    const { backups } = await listDatabaseBackups({ headers: asBearerAuth(accessToken) });
    await deleteDatabaseBackup(
      { databaseBackupDeleteDto: { backups: backups.map((dto) => dto.filename) } },
      { headers: asBearerAuth(accessToken) },
    );
  },

  prepareTestBackup: async (generate: 'empty' | 'corrupted') => {
    const dir = await mkdtemp(join(tmpdir(), 'test-'));
    const fn = join(dir, 'file');

    const sql = Readable.from(generate === 'corrupted' ? 'IM CORRUPTED;' : 'SELECT 1;');
    const gzip = createGzip();
    const writeStream = createWriteStream(fn);
    await pipeline(sql, gzip, writeStream);

    await executeCommand('docker', ['cp', fn, `immich-e2e-server:/data/backups/development-${generate}.sql.gz`])
      .promise;
  },

  resetAdminConfig: async (accessToken: string) => {
    const headers = asBearerAuth(accessToken);
    const [defaults, { machineLearning }] = await Promise.all([getConfigDefaults({ headers }), getConfig({ headers })]);
    const adminConfigDto = {
      ...defaults,
      machineLearning: { ...defaults.machineLearning, enabled: machineLearning.enabled },
    };
    await updateConfig({ adminConfigDto }, { headers });
  },

  isQueueEmpty: async (accessToken: string, queue: keyof QueuesResponseLegacyDto) => {
    const queues = await getQueuesLegacy({ headers: asBearerAuth(accessToken) });
    const jobCounts = queues[queue].jobCounts;
    return !jobCounts.active && (!jobCounts.waiting || queues[queue].queueStatus.isPaused);
  },

  waitForQueueFinish: (accessToken: string, queue: keyof QueuesResponseLegacyDto, ms: number = 15_000) => {
    // eslint-disable-next-line no-async-promise-executor
    return new Promise<void>(async (resolve, reject) => {
      const timeout = setTimeout(() => reject(new Error('Timed out waiting for queue to empty')), ms);

      while (true) {
        const done = await utils.isQueueEmpty(accessToken, queue);
        if (done) {
          break;
        }
        await setAsyncTimeout(200);
      }

      clearTimeout(timeout);
      resolve();
    });
  },

  waitForQueuePaused: (accessToken: string, queue: keyof QueuesResponseLegacyDto, ms?: number) => {
    // eslint-disable-next-line no-async-promise-executor
    return new Promise<void>(async (resolve, reject) => {
      const timeout = setTimeout(() => reject(new Error('Timed out waiting for queue to pause')), ms || 10_000);

      while (true) {
        const queues = await getQueuesLegacy({ headers: asBearerAuth(accessToken) });
        if (queues[queue].queueStatus.isPaused) {
          break;
        }
        await setAsyncTimeout(200);
      }

      clearTimeout(timeout);
      resolve();
    });
  },

  cliLogin: async (accessToken: string) => {
    const { secret } = await utils.createApiKey(accessToken, [Permission.All]);
    await immichCli(['login', app, secret]);
    return secret;
  },

  scan: async (accessToken: string, id: string) => {
    await scanLibrary({ id }, { headers: asBearerAuth(accessToken) });

    await utils.waitForQueueFinish(accessToken, 'library');
    await utils.waitForQueueFinish(accessToken, 'sidecar');
    await utils.waitForQueueFinish(accessToken, 'metadataExtraction');
  },

  async poll<T>(cb: () => Promise<T>, validate: (value: T) => boolean, map?: (value: T) => any) {
    let timeout = 0;
    while (true) {
      try {
        const data = await cb();
        if (validate(data)) {
          return map ? map(data) : data;
        }
        timeout++;
        if (timeout >= 10) {
          throw 'Could not clean up test.';
        }
        await new Promise((resolve) => setTimeout(resolve, 5e2));
      } catch {
        // no-op
      }
    }
  },

  // ---------------------------------------------------------------------------
  // cmdk palette helpers (Tasks 25–30 of the cmdk v1.1 plan)
  //
  // These compose the granular utils.* wrappers above to set up multi-section
  // palette fixtures (albums, spaces, people, places, tags) without each
  // E2E spec re-deriving the same setup. The "all section types" helper has
  // a few caveats called out inline.
  // ---------------------------------------------------------------------------

  cmdkSeedAlbums: (accessToken: string, names: string[]): Promise<AlbumResponseDto[]> =>
    Promise.all(names.map((albumName) => utils.createAlbum(accessToken, { albumName }))),

  cmdkSeedSpaces: (
    accessToken: string,
    names: string[],
    dto?: Omit<SharedSpaceCreateDto, 'name'>,
  ): Promise<SharedSpaceResponseDto[]> =>
    Promise.all(names.map((name) => utils.createSpace(accessToken, { name, ...dto }))),

  // Compound fixture: an admin (caller-supplied) seeds 2 albums + 2 spaces,
  // both with "Hawaii" prefixes so a single 'hawaii' query in the palette
  // exercises the mixed-section path (Task 25).
  cmdkSetupAlbumsAndSpaces: async (
    accessToken: string,
  ): Promise<{ albums: AlbumResponseDto[]; spaces: SharedSpaceResponseDto[] }> => {
    const albums = await utils.cmdkSeedAlbums(accessToken, ['Hawaii Beach', 'Hawaii Mountains']);
    const spaces = await utils.cmdkSeedSpaces(accessToken, ['Hawaii Family', 'Hawaii Friends']);
    return { albums, spaces };
  },

  // Inject a recent entry pointing at a space id that doesn't exist server-side,
  // so activation triggers the stale-cache → toast → removal path (Task 28).
  // The localStorage key matches cmdk-recent.ts's STORAGE_KEY_PREFIX scheme.
  // Use a well-formed-but-unallocated UUID so the server's UUIDParamDto accepts
  // the param and the controller actually reaches `requireAccess` — Gallery's
  // requireAccess middleware raises BadRequestException (HTTP 400) for both
  // "row missing" and "user lacks access", which the activate handler treats
  // identically to 404/403. A literal 'nonexistent' string would also 400, but
  // earlier (UUID validation), bypassing the access check we want to exercise.
  cmdkSeedRecentWithNonexistentSpace: async (page: Page, userId: string): Promise<void> => {
    await page.evaluate(
      ({ userId }) => {
        const ghostSpaceId = '00000000-0000-0000-0000-000000000000';
        const entry = {
          kind: 'space',
          id: `space:${ghostSpaceId}`,
          spaceId: ghostSpaceId,
          label: 'Ghost Space',
          colorHex: null,
          lastUsed: Date.now(),
        };
        localStorage.setItem(`cmdk.recent:${userId}`, JSON.stringify([entry]));
      },
      { userId },
    );
  },

  // Seed at least one match in every entity section the palette renders.
  //
  // Coverage notes:
  // - photos: a real upload, named with the query so filename mode hits.
  // - albums + spaces + tags: pure SDK creates, query is in the name.
  // - places: relies on reverse geocoding of GPS exif from thompson-springs.jpg
  //   (the same fixture used by metadata/gps-position tests). The geocoded
  //   country/city is fixed (Utah, US), so the caller's query won't generally
  //   match the place name — Task 29's order assertion treats places as best-
  //   effort. If the caller needs a guaranteed place match, they can fall back
  //   to checking that the photo upload populated *some* place rather than
  //   one whose label contains `query`.
  // - people: createPerson works without ML (face detection skipped), but the
  //   palette filters on faceCount > 0, so a bare API-created person won't
  //   surface in search results. We seed via createPerson for consistency, but
  //   Task 29 should treat people as best-effort the same way places are.
  cmdkSeedAllSectionTypes: async (
    accessToken: string,
    query: string = 'testmatch',
  ): Promise<{
    photo: AssetMediaResponseDto;
    albums: AlbumResponseDto[];
    spaces: SharedSpaceResponseDto[];
    person: { id: string };
    tags: TagResponseDto[];
  }> => {
    // Upload a GPS-tagged photo. The filename embeds the query so filename mode
    // matches; metadata extraction populates exif (city/country) for places.
    const gpsImagePath = `${testAssetDir}/metadata/gps-position/thompson-springs.jpg`;
    const photo = await utils.createAsset(accessToken, {
      assetData: {
        bytes: readFileSync(gpsImagePath),
        filename: `${query}-photo.jpg`,
      },
    });
    // Drain metadataExtraction so EXIF (and reverse-geocoded place) is committed
    // before the test queries the palette. Per feedback_e2e_tag_suggestions_arm_flake,
    // tag/rating mutations race the queue otherwise. Caller token must have queue
    // read access (admin); for non-admin callers, switch to expect.poll.
    await utils.waitForQueueFinish(accessToken, 'metadataExtraction');

    const albums = await utils.cmdkSeedAlbums(accessToken, [`${query} Album`]);
    const spaces = await utils.cmdkSeedSpaces(accessToken, [`${query} Space`]);

    // People: API-created without a face will be filtered out by the palette's
    // faceCount > 0 gate. We seed it for ordering completeness; tests that
    // assert a People row should call utils.createSpacePerson or build a face
    // chain themselves (see feedback_e2e_space_person_face_chain).
    const person = await utils.createPerson(accessToken, { name: `${query} Person` });

    const tags = await utils.upsertTags(accessToken, [`${query}-tag`]);

    return { photo, albums, spaces, person, tags };
  },

  // Owner creates an album + invites buddy as viewer. Used by Task 30 to assert
  // that the same album doesn't duplicate-render across owned and shared lists.
  cmdkCreateAndShareAlbum: async (
    ownerAccessToken: string,
    buddyUserId: string,
    albumName: string,
  ): Promise<AlbumResponseDto> => {
    const album = await utils.createAlbum(ownerAccessToken, { albumName });
    const addUsersDto: AddUsersDto = {
      albumUsers: [{ userId: buddyUserId, role: AlbumUserRole.Viewer }],
    };
    await addUsersToAlbum({ id: album.id, addUsersDto }, { headers: asBearerAuth(ownerAccessToken) });
    return album;
  },
};

utils.initSdk();

if (!existsSync(`${testAssetDir}/albums`)) {
  throw new Error(
    `Test assets not found. Please checkout https://github.com/immich-app/test-assets into ${testAssetDir} before testing`,
  );
}

/**
Workflows and private mode (specs/2026-12-27-private-mode-design.md, "Who may see or act on a private photo", case 2).
A workflow run is processing of the photo that triggered it: it may act on that photo even when it is private, as on any
other. Each core action is run here on a private photo through the real plugin host, as the core plugin's own spec runs
it on an ordinary one. The boundary is tested too: the run's login reaches no other private photo, its owner's
included, and never another user's.

Mutation-checked once each: with `workflowAssetIds` ignored by `privateViewer`, the five action tests failed; with
the photo-id condition removed from `notPrivateFor`, "reaches no other private photo" failed; with the owner condition
removed, "never reaches another user's private photo" failed.
*/
import { WorkflowStepConfig, WorkflowTrigger } from '@immich/plugin-sdk';
import { Kysely } from 'kysely';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, LogLevel, Permission } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PluginRepository } from 'src/repositories/plugin.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { WorkflowRepository } from 'src/repositories/workflow.repository.js';
import { DB } from 'src/schema/index.js';
import { WorkflowExecutionService } from 'src/services/workflow-execution.service.js';
import { checkAccess } from 'src/utils/access.js';
import { resolveMethod } from 'src/utils/workflow.js';
import { MediumTestContext } from 'test/medium.factory.js';
import { mockEnvData } from 'test/repositories/config.repository.mock.js';
import { getKyselyDB } from 'test/utils.js';

let isInitialized = false;

class WorkflowTestContext extends MediumTestContext<typeof WorkflowExecutionService> {
  constructor(database: Kysely<DB>) {
    super(WorkflowExecutionService, {
      database,
      real: [
        AccessRepository,
        AlbumRepository,
        AssetRepository,
        // #763: the assetFavorite core-plugin action calls AssetService.update() with isFavorite set,
        // which routes through AssetFavoriteRepository (asset_favorite is the per-user overlay that
        // asset.isFavorite projects for the owner). Same wiring reason as SharedSpaceRepository below:
        // the plugin-host AssetService is built via BaseService.create(AssetService, this).
        AssetFavoriteRepository,
        CryptoRepository,
        DatabaseRepository,
        LoggingRepository,
        PartnerRepository,
        PluginRepository,
        // Slice 3: AssetService.update() now routes visibility through applyVisibilityTransitionSideEffects,
        // which uses this.sharedSpaceRepository (space purge/restore emits). The plugin-host AssetService is
        // built via BaseService.create(AssetService, this), reading repos off this WorkflowExecutionService —
        // so the harness must wire SharedSpaceRepository (real: no-op for the non-space assets used here).
        SharedSpaceRepository,
        StorageRepository,
        // Spatial Scene: AssetService.get() (which update() returns through) reads the system config to
        // decide the asset's spatialScene flag, so the plugin-host AssetService needs the metadata repo.
        // Real: the empty system_metadata table yields the defaults, where Spatial Scene is off.
        SystemMetadataRepository,
        TagRepository,
        UserRepository,
        WorkflowRepository,
      ],
      mock: [ResourceRepository, ConfigRepository, EventRepository, WebsocketRepository],
    });
  }

  async init() {
    if (isInitialized) {
      return;
    }

    const mockData = mockEnvData({});
    mockData.resourcePaths.corePlugin = '../packages/plugin-core';
    mockData.plugins.external.allow = false;
    this.getMock(ConfigRepository).getEnv.mockReturnValue(mockData);
    // album.service emits AlbumAssetsAdd/Remove on asset mutations; this harness doesn't exercise
    // space sync, so stub the emit to a no-op (automock throws on unimplemented calls).
    this.getMock(EventRepository).emit.mockResolvedValue();
    this.getMock(WebsocketRepository).clientSend.mockReturnValue();
    this.get(LoggingRepository).setLogLevel(LogLevel.Verbose);

    await this.sut.onPluginSync();
    await this.sut.onPluginLoad();

    isInitialized = true;
  }
}

type WorkflowTemplate = {
  ownerId: string;
  trigger: WorkflowTrigger;
  steps: WorkflowTemplateStep[];
};

type WorkflowTemplateStep = {
  method: string;
  config?: WorkflowStepConfig;
};

const createWorkflow = async (template: WorkflowTemplate) => {
  const workflowRepo = ctx.get(WorkflowRepository);
  const pluginRepo = ctx.get(PluginRepository);

  const methods = await pluginRepo.getForValidation();
  const steps = template.steps.map((step) => {
    const pluginMethod = resolveMethod(methods, step.method);
    if (!pluginMethod) {
      throw new Error(`Plugin method not found: ${step.method}`);
    }

    return { ...step, pluginMethod };
  });

  return workflowRepo.create(
    {
      enabled: true,
      name: 'Test workflow',
      description: 'A workflow to test the core plugin',
      ownerId: template.ownerId,
      trigger: template.trigger,
    },
    steps.map((step) => ({
      enabled: true,
      pluginMethodId: step.pluginMethod.id,
      config: step.config,
    })),
  );
};

let ctx: WorkflowTestContext;

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
  ctx = new WorkflowTestContext(db);
  await ctx.init();
}, 30_000);

const markPrivate = (assetId: string) => db.insertInto('asset_private').values({ assetId }).execute();

const run = async (ownerId: string, assetId: string, method: string, config?: WorkflowStepConfig) => {
  const workflow = await createWorkflow({ ownerId, trigger: WorkflowTrigger.AssetCreate, steps: [{ method, config }] });
  return ctx.sut.handleAssetTrigger({ workflowId: workflow.id, assetId, trigger: WorkflowTrigger.AssetCreate });
};

const stillPrivate = async (assetId: string) =>
  expect(
    db.selectFrom('asset_private').select('assetId').where('assetId', '=', assetId).execute(),
  ).resolves.toHaveLength(1);

/** The login a workflow run triggered by `assetId` carries. */
const workflowLogin = (userId: string, assetId: string) =>
  ({ user: { id: userId }, workflowAssetIds: [assetId] }) as AuthDto;

// Every by-id action (update, add to album or Space, tag, download) is decided by checkAccess.
const allowed = (auth: AuthDto, ids: string[], permission = Permission.AssetUpdate) =>
  checkAccess(ctx.get(AccessRepository), { auth, permission, ids: new Set(ids) });

describe('workflows on private photos', () => {
  it('archives a private photo', async () => {
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    await markPrivate(asset.id);

    await expect(run(user.id, asset.id, 'immich-plugin-core#assetArchive')).resolves.toBeUndefined();

    await expect(ctx.get(AssetRepository).getById(asset.id)).resolves.toMatchObject({
      visibility: AssetVisibility.Archive,
    });
    await stillPrivate(asset.id);
  });

  it('favourites a private photo', async () => {
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    await markPrivate(asset.id);

    await expect(run(user.id, asset.id, 'immich-plugin-core#assetFavorite')).resolves.toBeUndefined();

    await expect(ctx.get(AssetRepository).getById(asset.id)).resolves.toMatchObject({ isFavorite: true });
  });

  it('moves a private photo to the Locked Folder', async () => {
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    await markPrivate(asset.id);

    await expect(run(user.id, asset.id, 'immich-plugin-core#assetLock')).resolves.toBeUndefined();

    await expect(ctx.get(AssetRepository).getById(asset.id)).resolves.toMatchObject({
      visibility: AssetVisibility.Locked,
    });
  });

  it('adds a private photo to an album', async () => {
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    const { album } = await ctx.newAlbum({ ownerId: user.id });
    await markPrivate(asset.id);

    await expect(
      run(user.id, asset.id, 'immich-plugin-core#assetAddToAlbums', { albumIds: [album.id] }),
    ).resolves.toBeUndefined();

    await expect(ctx.get(AlbumRepository).getAssetIds(album.id, [asset.id])).resolves.toContain(asset.id);
    await stillPrivate(asset.id);
  });

  it('tags a private photo', async () => {
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    const { tag } = await ctx.newTag({ userId: user.id, value: 'Holiday' });
    await markPrivate(asset.id);

    await expect(
      run(user.id, asset.id, 'immich-plugin-core#assetAddTags', { tags: [tag.id] }),
    ).resolves.toBeUndefined();

    await expect(db.selectFrom('tag_asset').select('tagId').where('assetId', '=', asset.id).execute()).resolves.toEqual(
      [{ tagId: tag.id }],
    );
  });

  describe('the boundary: only the photo it processes', () => {
    it("reaches no other private photo of its owner's", async () => {
      const { user } = await ctx.newUser();
      const { asset: trigger } = await ctx.newAsset({ ownerId: user.id });
      const { asset: other } = await ctx.newAsset({ ownerId: user.id });
      const { asset: ordinary } = await ctx.newAsset({ ownerId: user.id });
      await markPrivate(trigger.id);
      await markPrivate(other.id);

      await expect(allowed(workflowLogin(user.id, trigger.id), [trigger.id, other.id, ordinary.id])).resolves.toEqual(
        new Set([trigger.id, ordinary.id]),
      );
    });

    it("never reaches another user's private photo, even named as the photo it processes", async () => {
      // A partner, so that without private mode the photo would be theirs to see.
      const { user: owner } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();
      await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id });
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      const { asset: ordinary } = await ctx.newAsset({ ownerId: owner.id });
      await markPrivate(asset.id);

      await expect(
        allowed(workflowLogin(partner.id, asset.id), [asset.id, ordinary.id], Permission.AssetRead),
      ).resolves.toEqual(new Set([ordinary.id]));
    });

    it("does not run another user's workflow on the owner's photo", async () => {
      const { user: owner } = await ctx.newUser();
      const { user: other } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await markPrivate(asset.id);

      await expect(run(other.id, asset.id, 'immich-plugin-core#assetFavorite')).resolves.toBeUndefined();

      await expect(ctx.get(AssetRepository).getById(asset.id)).resolves.toMatchObject({ isFavorite: false });
    });
  });
});

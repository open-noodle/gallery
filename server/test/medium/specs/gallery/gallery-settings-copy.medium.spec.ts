import { Kysely } from 'kysely';
import type { SystemConfig } from 'src/dtos/config.dto.js';
import { AssetVisibility, SystemMetadataKey } from 'src/enum.js';
import { PetFaceRepository } from 'src/gallery/repositories/pet-face.repository.js';
import { GallerySettingsCopyService } from 'src/gallery/services/gallery-settings-copy.service.js';
import { ClassificationRepository } from 'src/repositories/classification.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { ClassificationService } from 'src/services/classification.service.js';
import { PetRecognitionService } from 'src/services/pet-recognition.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

beforeEach(async () => {
  await database.deleteFrom('system_metadata').execute();
});

const setup = () => {
  const real = [
    ClassificationRepository,
    ConfigRepository,
    DatabaseRepository,
    PersonRepository,
    PetFaceRepository,
    SystemMetadataRepository,
  ];
  const mock = [JobRepository, LoggingRepository];
  const { sut: classification, ctx } = newMediumService(ClassificationService, { database, real, mock });
  const { sut: copy } = newMediumService(GallerySettingsCopyService, { database, real, mock });
  const { sut: pets, ctx: petCtx } = newMediumService(PetRecognitionService, { database, real, mock });
  const jobs = petCtx.getMock(JobRepository);
  jobs.empty.mockResolvedValue();
  jobs.queue.mockResolvedValue();
  jobs.queueAll.mockResolvedValue();
  jobs.getJobCounts.mockResolvedValue({ active: 0, delayed: 0, waiting: 0 } as never);
  const metadata = ctx.get(SystemMetadataRepository);

  const boot = async () => {
    await copy.onBootstrap();
    const newConfig = await ctx.getConfig({ withCache: false });
    await classification.onConfigInit({ newConfig });
    await pets.onConfigInit({ newConfig });
    return newConfig;
  };

  const save = async (change: (config: SystemConfig) => void) => {
    const config = structuredClone(await ctx.getConfig({ withCache: false }));
    change(config);
    return ctx.updateConfig(config);
  };

  return { ctx, metadata, pets, boot, save };
};

// The row an Immich 4.0.1 server left after an admin changed the trash days: it keeps only the settings it knows.
const saveInStockImmich = (metadata: SystemMetadataRepository) =>
  metadata.set(SystemMetadataKey.SystemConfig, { trash: { days: 31 } });

const receipts = {
  name: 'Receipts',
  prompts: ['a receipt'],
  similarity: 0.3,
  action: 'tag_and_archive' as const,
  enabled: true,
  faceExclusion: 'off' as const,
};

const newArchivedReceipt = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const { user } = await ctx.newUser();
  const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Archive });
  const { tag } = await ctx.newTag({ userId: user.id, value: `Auto/${receipts.name}` });
  await ctx.newTagAsset({ tagIds: [tag.id], assetIds: [asset.id] });
  return () =>
    database
      .selectFrom('asset')
      .leftJoin('tag_asset', 'tag_asset.assetId', 'asset.id')
      .select(['asset.visibility', 'tag_asset.tagId'])
      .where('asset.id', '=', asset.id)
      .execute()
      .then((rows) => rows.map(({ visibility, tagId }) => ({ visibility, tagged: tagId === tag.id })));
};

const newNamedPet = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const { user } = await ctx.newUser();
  const { asset } = await ctx.newAsset({ ownerId: user.id });
  const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Rex', type: 'pet', species: 'dog' });
  const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
  await database
    .insertInto('pet_search')
    .values({ faceId: assetFace.id, embedding: JSON.stringify(Array.from({ length: 512 }, () => 0.1)) })
    .execute();
  return () =>
    database.selectFrom('person').select('name').where('personGroupId', '=', person.personGroupId!).execute();
};

describe('Gallery settings after a settings save in stock Immich', () => {
  it('keeps the auto tags, the archived photos, the named pets and the setting changed in Immich', async () => {
    const { ctx, metadata, pets, boot, save } = setup();
    await boot();
    await save((config) => {
      config.classification.categories = [receipts];
      config.machineLearning.petRecognition.enabled = true;
      config.machineLearning.petRecognition.modelName = 'pet-recognition-large';
      config.server.spaceEditorsCanAddMembers = true;
    });
    await boot();
    const receipt = await newArchivedReceipt(ctx);
    const pet = await newNamedPet(ctx);

    await saveInStockImmich(metadata);
    const config = await boot();
    await pets.handleQueuePetRecognition({ nightly: true });

    await expect(receipt()).resolves.toEqual([{ tagged: true, visibility: AssetVisibility.Archive }]);
    await expect(pet()).resolves.toEqual([{ name: 'Rex' }]);
    expect(config.trash.days).toBe(31);
    expect(config.server.spaceEditorsCanAddMembers).toBe(true);
  });

  it('writes the copy on the first start after an upgrade, before any save', async () => {
    const { ctx, metadata, boot } = setup();
    await metadata.set(SystemMetadataKey.SystemConfig, { classification: { categories: [receipts] } });
    await boot();
    const receipt = await newArchivedReceipt(ctx);

    await saveInStockImmich(metadata);
    await boot();

    await expect(receipt()).resolves.toEqual([{ tagged: true, visibility: AssetVisibility.Archive }]);
  });

  it('still clears the tags of a category removed in Gallery, and does not bring it back', async () => {
    const { ctx, boot, save } = setup();
    await save((config) => {
      config.classification.categories = [receipts];
    });
    await boot();
    const receipt = await newArchivedReceipt(ctx);

    await save((config) => {
      config.classification.categories = [];
    });
    const config = await boot();

    expect(config.classification.categories).toEqual([]);
    await expect(receipt()).resolves.toEqual([{ tagged: false, visibility: AssetVisibility.Timeline }]);
  });

  it('keeps the pets named under the default model by an older Gallery that never saw the copy', async () => {
    const { ctx, metadata, boot, save } = setup();
    await save((config) => {
      config.classification.categories = [receipts];
      config.machineLearning.petRecognition.enabled = true;
      config.machineLearning.petRecognition.modelName = 'pet-recognition-large';
    });
    await boot();

    // An older Gallery started on the stripped row: it switched to the default model and recorded that.
    await saveInStockImmich(metadata);
    await metadata.set(SystemMetadataKey.PetRecognitionState, { modelName: 'pet-recognition-base' });
    const pet = await newNamedPet(ctx);
    const config = await boot();

    expect(config.machineLearning.petRecognition).toMatchObject({ enabled: true, modelName: 'pet-recognition-base' });
    expect(config.classification.categories).toEqual([receipts]);
    await expect(pet()).resolves.toEqual([{ name: 'Rex' }]);
  });

  it('copies what an older Gallery saved after a rollback, so a later trial restores that', async () => {
    const { metadata, boot, save } = setup();
    await save((config) => {
      config.classification.categories = [receipts];
    });
    const renamed = { ...receipts, name: 'Bills' };
    await metadata.set(SystemMetadataKey.SystemConfig, { classification: { categories: [renamed] } });
    await boot();

    await saveInStockImmich(metadata);
    const config = await boot();

    expect(config.classification.categories).toEqual([renamed]);
  });

  it('keeps the settings when an immich-admin command saves before the first start', async () => {
    const { metadata, boot, save } = setup();
    await save((config) => {
      config.classification.categories = [receipts];
    });

    await saveInStockImmich(metadata);
    await save((config) => {
      config.passwordLogin.enabled = false;
    });
    const config = await boot();

    expect(config.classification.categories).toEqual([receipts]);
    expect(config.passwordLogin.enabled).toBe(false);
    expect(config.trash.days).toBe(31);
  });
});

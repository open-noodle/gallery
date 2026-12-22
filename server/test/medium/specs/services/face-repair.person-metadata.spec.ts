import { NotFoundException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { FaceRepairService } from 'src/services/face-repair.service.js';
import { seedSharedSpaceName } from 'test/gallery/person-name-fixture.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// Slice 3 of manual face review (spec specs/2026-07-23-manual-face-review-mode-design.md §5.5/§7):
// GET admin/face-repair/person/:personId. The manual review page has no scan to read personName/ownerId off,
// so it needs this dedicated, admin-gated lookup. faceCount/thumbnailFaceId must agree with
// searchOwnerPeople's browser-grid counts, so getPersonMetadata reuses that method's exact join conditions.
let db: Kysely<DB>;

const setup = () => {
  return newMediumService(FaceRepairService, {
    database: db,
    real: [FaceRepairRepository],
    mock: [LoggingRepository],
  });
};

beforeAll(async () => {
  db = await getKyselyDB();
});

describe('FaceRepairService.getPersonMetadata', () => {
  it('returns the row for an existing person', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
    await ctx.database
      .updateTable('person')
      .set({ faceAssetId: assetFace.id })
      .where('personGroupId', '=', person.personGroupId)
      .execute();

    const result = await sut.getPersonMetadata(person.personGroupId, user.id);

    expect(result).toEqual({
      id: person.personGroupId,
      name: 'Alice',
      ownerId: user.id,
      faceCount: 1,
      thumbnailFaceId: assetFace.id,
    });
  });

  it('404s for an unknown person id', async () => {
    const { sut } = setup();
    await expect(
      sut.getPersonMetadata('00000000-0000-4000-a000-000000000099', '00000000-0000-4000-a000-000000000001'),
    ).rejects.toThrow(NotFoundException);
  });

  it('succeeds for a person owned by a DIFFERENT user than the caller (admin-gated at the controller, not here)', async () => {
    const { sut, ctx } = setup();
    const { user: owner } = await ctx.newUser();
    // A second, unrelated user exists purely to prove the metadata read is not scoped to it.
    const { user: admin } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: owner.id, name: 'Bob' });

    const result = await sut.getPersonMetadata(person.personGroupId, admin.id);

    expect(result.id).toBe(person.personGroupId);
    expect(result.ownerId).toBe(owner.id);
  });

  it("returns an unnamed person's raw empty name unchanged, with no server-side display-string coercion", async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, name: '' });

    const result = await sut.getPersonMetadata(person.personGroupId, user.id);

    expect(result.name).toBe('');
  });

  it('resolves the shared-space name for a person whose local name is empty', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, name: '' });
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
    await seedSharedSpaceName(db, {
      personGroupId: person.personGroupId,
      ownerId: user.id,
      spacePersonName: 'Avery',
      assetFaceId: assetFace.id,
    });

    const result = await sut.getPersonMetadata(person.personGroupId, user.id);

    expect(result.name).toBe('Avery');
  });

  it('treats a whitespace-only local name as empty', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, name: ' '.repeat(3) });
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
    await seedSharedSpaceName(db, {
      personGroupId: person.personGroupId,
      ownerId: user.id,
      spacePersonName: 'Avery',
      assetFaceId: assetFace.id,
    });

    const result = await sut.getPersonMetadata(person.personGroupId, user.id);

    expect(result.name).toBe('Avery');
  });

  it.each(['hidden', 'deleted', 'invisible', 'pet'] as const)(
    'keeps an excluded (%s) space profile out of the manual-review header name',
    async (exclusion) => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: '' });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
      await seedSharedSpaceName(db, {
        personGroupId: person.personGroupId,
        ownerId: user.id,
        spacePersonName: 'Ghost Avery',
        assetFaceId: assetFace.id,
        isHidden: exclusion === 'hidden',
        type: exclusion === 'pet' ? 'pet' : 'person',
        face: exclusion === 'deleted' || exclusion === 'invisible' ? exclusion : 'visible',
      });

      const result = await sut.getPersonMetadata(person.personGroupId, user.id);

      expect(result.name).toBe('');
    },
  );

  it('keeps names from an invisible or foreign space out of the manual-review header', async () => {
    const { sut, ctx } = setup();
    const { user: owner } = await ctx.newUser();
    const { user: admin } = await ctx.newUser();
    const { user: spaceOwner } = await ctx.newUser();
    const { person: invisiblePerson } = await ctx.newPerson({ ownerId: owner.id, name: '' });
    const { asset: invisibleAsset } = await ctx.newAsset({ ownerId: owner.id });
    const { assetFace: invisibleFace } = await ctx.newAssetFace({
      assetId: invisibleAsset.id,
      personGroupId: invisiblePerson.personGroupId,
    });
    await seedSharedSpaceName(db, {
      personGroupId: invisiblePerson.personGroupId,
      ownerId: owner.id,
      viewerId: admin.id,
      spacePersonName: 'Invisible Space Name',
      assetFaceId: invisibleFace.id,
      spaceCreatedById: spaceOwner.id,
      member: { userId: admin.id, showInTimeline: false },
    });

    const invisible = await sut.getPersonMetadata(invisiblePerson.personGroupId, admin.id);
    expect(invisible.name).toBe('');

    const { person: foreignPerson } = await ctx.newPerson({ ownerId: owner.id, name: '' });
    const { asset: foreignAsset } = await ctx.newAsset({ ownerId: owner.id });
    const { assetFace: foreignFace } = await ctx.newAssetFace({
      assetId: foreignAsset.id,
      personGroupId: foreignPerson.personGroupId,
    });
    await seedSharedSpaceName(db, {
      personGroupId: foreignPerson.personGroupId,
      ownerId: owner.id,
      viewerId: admin.id,
      spacePersonName: 'Foreign Space Name',
      assetFaceId: foreignFace.id,
      spaceCreatedById: spaceOwner.id,
      member: null,
    });

    const foreign = await sut.getPersonMetadata(foreignPerson.personGroupId, admin.id);
    expect(foreign.name).toBe('');
  });

  it('returns faceCount 0 and thumbnailFaceId null for a person with zero faces', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Nobody', faceAssetId: null });

    const result = await sut.getPersonMetadata(person.personGroupId, user.id);

    expect(result.faceCount).toBe(0);
    expect(result.thumbnailFaceId).toBeNull();
  });

  it('excludes soft-deleted and non-visible faces from faceCount, mirroring searchOwnerPeople', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Carla' });

    const { asset: visibleAsset } = await ctx.newAsset({ ownerId: user.id });
    await ctx.newAssetFace({
      assetId: visibleAsset.id,
      personGroupId: person.personGroupId,
      isVisible: true,
      deletedAt: null,
    });

    const { asset: deletedAsset } = await ctx.newAsset({ ownerId: user.id });
    await ctx.newAssetFace({
      assetId: deletedAsset.id,
      personGroupId: person.personGroupId,
      isVisible: true,
      deletedAt: new Date(),
    });

    const { asset: hiddenAsset } = await ctx.newAsset({ ownerId: user.id });
    await ctx.newAssetFace({
      assetId: hiddenAsset.id,
      personGroupId: person.personGroupId,
      isVisible: false,
      deletedAt: null,
    });

    const result = await sut.getPersonMetadata(person.personGroupId, user.id);

    expect(result.faceCount).toBe(1);
  });
});

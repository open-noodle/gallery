import { JobStatus } from 'src/enum.js';
import { PersonService } from 'src/services/person.service.js';
import { AssetFaceFactory } from 'test/factories/asset-face.factory.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { PersonGroupFactory } from 'test/factories/person-group.factory.js';
import { PersonFactory } from 'test/factories/person.factory.js';
import { getForFaceSearch, getForFacialRecognitionJob } from 'test/mappers.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// Gallery hooks in PersonService, tested beside upstream's person.service.spec.ts.
describe(PersonService.name, () => {
  let sut: PersonService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(PersonService));
    mocks.sharedSpace.getSpaceIdsForAsset.mockResolvedValue([]);
    mocks.faceIdentity.ensurePersonIdentity.mockResolvedValue({ id: 'identity-1' } as any);
  });

  /** Recognises one face, with video face detection on and `createPeople` as given. */
  const recognise = async ({ createPeople, isVideo }: { createPeople: boolean; isVideo: boolean }) => {
    const asset = AssetFactory.create();
    const face = AssetFaceFactory.create({ assetId: asset.id });
    const group = PersonGroupFactory.create();
    mocks.systemMetadata.get.mockResolvedValue({
      machineLearning: { facialRecognition: { minFaces: 1, video: { enabled: true, createPeople } } },
    });
    mocks.person.getFaceForFacialRecognitionJob.mockResolvedValue(getForFacialRecognitionJob(face, asset));
    mocks.search.searchFaces.mockResolvedValueOnce([getForFaceSearch(face, 0)]).mockResolvedValueOnce([]);
    mocks.videoFace.isVideoFace.mockResolvedValue(isVideo);
    mocks.person.createGroup.mockResolvedValue(group);
    mocks.person.create.mockResolvedValue(PersonFactory.create({ personGroupId: group.id }));

    await sut.handleRecognizeFaces({ id: face.id, deferred: true });
  };

  /** Recognises one video face whose best sighting has `score`, with `minRecognitionScore` as given. */
  const recogniseScored = async ({ score, minRecognitionScore }: { score?: number; minRecognitionScore?: number }) => {
    const asset = AssetFactory.create();
    const face = AssetFaceFactory.create({ assetId: asset.id });
    const group = PersonGroupFactory.create();
    mocks.systemMetadata.get.mockResolvedValue({
      machineLearning: {
        facialRecognition: { minFaces: 1, video: { enabled: true, createPeople: true, minRecognitionScore } },
      },
    });
    mocks.person.getFaceForFacialRecognitionJob.mockResolvedValue(getForFacialRecognitionJob(face, asset));
    mocks.search.searchFaces.mockResolvedValueOnce([getForFaceSearch(face, 0)]).mockResolvedValueOnce([]);
    mocks.videoFace.isVideoFace.mockResolvedValue(true);
    mocks.videoFace.getBestSightingScore.mockResolvedValue(score);
    mocks.person.createGroup.mockResolvedValue(group);
    mocks.person.create.mockResolvedValue(PersonFactory.create({ personGroupId: group.id }));

    return sut.handleRecognizeFaces({ id: face.id, deferred: true });
  };

  describe('getAll', () => {
    // #1417: the People page's order must reach the paged query, or each page is sorted on its own.
    it.each(['photoCount', 'name', undefined] as const)(
      'forwards sortBy=%s to the identity resolver',
      async (sortBy) => {
        const auth = AuthFactory.create();
        const faceIdentity = mocks.faceIdentity as any;
        mocks.user.getMetadata.mockResolvedValue([]);
        faceIdentity.getAccessiblePeople ??= vi.fn();
        faceIdentity.getAccessiblePeople.mockResolvedValue({ total: 0, hidden: 0, hasNextPage: false, people: [] });

        await sut.getAll(auth, { withHidden: false, withSharedSpaces: true, page: 2, size: 150, sortBy });

        expect(faceIdentity.getAccessiblePeople).toHaveBeenCalledWith(
          auth.user.id,
          expect.objectContaining({ page: 2, size: 150, sortBy }),
        );
      },
    );
  });

  describe('handleRecognizeFaces', () => {
    it('leaves the other faces of the same video out of both recognition searches (issue 1306)', async () => {
      const asset = AssetFactory.create();
      const face = AssetFaceFactory.create({ assetId: asset.id });
      const group = PersonGroupFactory.create();
      mocks.systemMetadata.get.mockResolvedValue({ machineLearning: { facialRecognition: { minFaces: 1 } } });
      mocks.person.getFaceForFacialRecognitionJob.mockResolvedValue(getForFacialRecognitionJob(face, asset));
      mocks.search.searchFaces.mockResolvedValueOnce([getForFaceSearch(face, 0)]).mockResolvedValueOnce([]);
      mocks.person.createGroup.mockResolvedValue(group);
      mocks.person.create.mockResolvedValue(PersonFactory.create({ personGroupId: group.id }));

      await sut.handleRecognizeFaces({ id: face.id });

      expect(mocks.search.searchFaces).toHaveBeenCalledTimes(2);
      expect(mocks.search.searchFaces).toHaveBeenNthCalledWith(
        1,
        expect.objectContaining({ excludeOtherFacesOfVideo: face.id }),
      );
      expect(mocks.search.searchFaces).toHaveBeenNthCalledWith(
        2,
        expect.objectContaining({ hasPerson: true, excludeOtherFacesOfVideo: face.id }),
      );
    });

    it('keeps both recognition searches inside the account of the photo owner (#1790)', async () => {
      const asset = AssetFactory.create();
      const face = AssetFaceFactory.create({ assetId: asset.id });
      const group = PersonGroupFactory.create();
      mocks.systemMetadata.get.mockResolvedValue({ machineLearning: { facialRecognition: { minFaces: 1 } } });
      mocks.person.getFaceForFacialRecognitionJob.mockResolvedValue(getForFacialRecognitionJob(face, asset));
      mocks.search.searchFaces.mockResolvedValueOnce([getForFaceSearch(face, 0)]).mockResolvedValueOnce([]);
      mocks.person.createGroup.mockResolvedValue(group);
      mocks.person.create.mockResolvedValue(PersonFactory.create({ personGroupId: group.id }));

      await sut.handleRecognizeFaces({ id: face.id });

      expect(mocks.search.searchFaces.mock.calls.map(([{ ownerId, hasPerson }]) => ({ ownerId, hasPerson }))).toEqual([
        { ownerId: asset.ownerId, hasPerson: undefined },
        { ownerId: asset.ownerId, hasPerson: true },
      ]);
    });

    describe('minRecognitionScore', () => {
      it('leaves a video face below the score unassigned, without searching (default 0.75)', async () => {
        await expect(recogniseScored({ score: 0.74 })).resolves.toBe(JobStatus.Skipped);

        expect(mocks.search.searchFaces).not.toHaveBeenCalled();
        expect(mocks.person.createGroup).not.toHaveBeenCalled();
        expect(mocks.person.reassignFaces).not.toHaveBeenCalled();
      });

      it('recognises a video face at or above the score', async () => {
        await recogniseScored({ score: 0.75 });

        expect(mocks.search.searchFaces).toHaveBeenCalled();
        expect(mocks.person.createGroup).toHaveBeenCalled();
      });

      it('recognises every video face when set to 0', async () => {
        await recogniseScored({ score: 0.2, minRecognitionScore: 0 });

        expect(mocks.videoFace.getBestSightingScore).not.toHaveBeenCalled();
        expect(mocks.person.createGroup).toHaveBeenCalled();
      });

      it('recognises photo faces and unscored faces as before', async () => {
        await recogniseScored({ score: undefined });

        expect(mocks.person.createGroup).toHaveBeenCalled();
      });
    });

    describe('createPeople', () => {
      it('lets a video face start a new person by default', async () => {
        await recognise({ createPeople: true, isVideo: true });

        expect(mocks.person.createGroup).toHaveBeenCalled();
      });

      it('never starts a person from a video face when off', async () => {
        await recognise({ createPeople: false, isVideo: true });

        expect(mocks.person.createGroup).not.toHaveBeenCalled();
      });

      it('still starts people from photo faces when off', async () => {
        await recognise({ createPeople: false, isVideo: false });

        expect(mocks.person.createGroup).toHaveBeenCalled();
      });
    });
  });

  // Person covers (specs/2026-11-21-person-cover-quality-design.md).
  describe('person covers', () => {
    it('records a featured photo set through PUT /people/:id as hand-picked', async () => {
      const auth = AuthFactory.create();
      const person = PersonFactory.create();
      const face = AssetFaceFactory.create({ personGroupId: person.personGroupId });
      mocks.person.getByGroupIdOnly.mockResolvedValue(person);
      mocks.person.update.mockResolvedValue(person);
      mocks.person.getForFeatureFaceUpdate.mockResolvedValue(face);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([face.assetId]));
      mocks.access.galleryPerson.checkOwnerAccess.mockResolvedValue(new Set([person.personGroupId]));

      await sut.update(auth, person.personGroupId, { featureFaceAssetId: face.assetId });

      expect(mocks.personCover.recordHandPick).toHaveBeenCalledWith(person.personGroupId, face.id);
    });

    it('records nothing for an update that leaves the cover alone', async () => {
      const auth = AuthFactory.create();
      const person = PersonFactory.create();
      mocks.person.getByGroupIdOnly.mockResolvedValue(person);
      mocks.person.update.mockResolvedValue(person);
      mocks.access.galleryPerson.checkOwnerAccess.mockResolvedValue(new Set([person.personGroupId]));

      await sut.update(auth, person.personGroupId, { name: 'Ada' });

      expect(mocks.personCover.recordHandPick).not.toHaveBeenCalled();
    });
  });
});

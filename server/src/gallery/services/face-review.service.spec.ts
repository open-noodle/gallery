import { ConflictException, ForbiddenException } from '@nestjs/common';
import { Permission } from 'src/enum.js';
import { FaceReviewService } from 'src/gallery/services/face-review.service.js';
import { PersonService } from 'src/services/person.service.js';
import { CROSS_OWNER_MERGE_ERROR_CODE } from 'src/utils/merge-policy.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// What the questions and answers do to the library is in test/medium/specs/gallery/face-review.medium.spec.ts.
describe(FaceReviewService.name, () => {
  let sut: FaceReviewService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(FaceReviewService));
  });

  it('does not search for questions while face suggestions are off', async () => {
    mocks.systemMetadata.get.mockResolvedValue({
      machineLearning: { facialRecognition: { suggestions: { enabled: false } } },
    });

    await expect(sut.getQuestions(AuthFactory.create(), { size: 12, skipIds: [] })).resolves.toEqual({
      enabled: false,
      total: 0,
      questions: [],
    });
    expect(mocks.faceReview.getUnnamedGroups).not.toHaveBeenCalled();
  });

  it.each([Permission.PersonCreate, Permission.PersonUpdate, Permission.PersonMerge])(
    'refuses an API key without %s',
    async (missing) => {
      const permissions = [Permission.PersonCreate, Permission.PersonUpdate, Permission.PersonMerge].filter(
        (permission) => permission !== missing,
      );
      const auth = AuthFactory.from().apiKey({ permissions }).build();

      await expect(
        sut.saveAnswers(auth, { answers: [{ id: newUuid(), kind: 'group', answer: 'hide' }] }),
      ).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.person.getByGroupIdOnly).not.toHaveBeenCalled();
    },
  );

  it('hands back why a merge was refused, so the screen can ask', async () => {
    const [id, personId] = [newUuid(), newUuid()];
    mocks.access.galleryPerson.checkOwnerAccess.mockImplementation((_, ids) => Promise.resolve(ids));
    mocks.person.getByGroupIdOnly.mockResolvedValue({ name: '', isHidden: false } as never);
    mocks.faceReview.getFaceIds.mockResolvedValue([]);
    const merge = vi
      .spyOn(PersonService.prototype, 'mergePerson')
      .mockRejectedValue(new ConflictException({ code: CROSS_OWNER_MERGE_ERROR_CODE.confirmationRequired }));

    const { results } = await sut.saveAnswers(AuthFactory.create(), {
      answers: [{ id, kind: 'group', answer: 'same', personId }],
    });

    expect(results).toEqual([{ id, acted: false, error: CROSS_OWNER_MERGE_ERROR_CODE.confirmationRequired }]);
    merge.mockRestore();
  });

  it('reports an unexpected failure without its details', async () => {
    const id = newUuid();
    mocks.access.galleryPerson.checkOwnerAccess.mockResolvedValue(new Set([id]));
    mocks.person.getByGroupIdOnly.mockRejectedValue(new Error('connection lost'));

    const { results } = await sut.saveAnswers(AuthFactory.create(), {
      answers: [{ id, kind: 'group', answer: 'hide' }],
    });

    expect(results).toEqual([{ id, acted: false, error: 'failed' }]);
  });
});

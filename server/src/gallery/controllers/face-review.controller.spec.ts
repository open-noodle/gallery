import request from 'supertest';
import { Permission } from 'src/enum.js';
import { FaceReviewController } from 'src/gallery/controllers/face-review.controller.js';
import { FaceReviewService } from 'src/gallery/services/face-review.service.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { newUuid } from 'test/small.factory.js';
import { ControllerContext, automock, controllerSetup, mockBaseService } from 'test/utils.js';

describe(FaceReviewController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(FaceReviewService);

  beforeAll(async () => {
    ctx = await controllerSetup(FaceReviewController, [
      { provide: FaceReviewService, useValue: service },
      { provide: LoggingRepository, useValue: automock(LoggingRepository, { strict: false }) },
    ]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  const post = (path: string, body: object) =>
    request(ctx.getHttpServer()).post(`/face-review/${path}`).set('Authorization', 'Bearer token').send(body);

  it.each([
    ['questions', Permission.PersonUpdate],
    ['answers', Permission.PersonMerge],
  ])('POST /face-review/%s requires %s', async (path, permission) => {
    await post(path, {});
    expect(ctx.authenticate).toHaveBeenCalledWith(
      expect.objectContaining({ metadata: expect.objectContaining({ permission }) }),
    );
  });

  it('asks for twelve questions and skips none by default', async () => {
    service.getQuestions.mockResolvedValue({ enabled: true, total: 0, questions: [] });
    const { status } = await post('questions', {});

    expect(status).toBe(200);
    expect(service.getQuestions).toHaveBeenCalledWith(undefined, { size: 12, skipIds: [] });
  });

  it.each([
    ['no answers', []],
    ['a "same" without a person', [{ id: newUuid(), kind: 'group', answer: 'same' }]],
    ['a "different" without a person', [{ id: newUuid(), kind: 'face', answer: 'different' }]],
    ['a "name" without a name', [{ id: newUuid(), kind: 'group', answer: 'name' }]],
    ['a blank name', [{ id: newUuid(), kind: 'group', answer: 'name', name: '  ' }]],
    ['an unknown answer', [{ id: newUuid(), kind: 'group', answer: 'maybe' }]],
  ])('refuses %s', async (_, answers) => {
    const { status } = await post('answers', { answers });

    expect(status).toBe(400);
    expect(service.saveAnswers).not.toHaveBeenCalled();
  });
});

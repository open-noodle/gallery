import { FaceReviewManager, IDLE_MS, UNDO_STEPS } from '#lib/gallery/people/review/face-review-manager.svelte.ts';
import {
  FaceReviewAnswerType,
  FaceReviewKind,
  getFaceReviewQuestions,
  saveFaceReviewAnswers,
  type FaceReviewQuestionDto,
} from '@immich/sdk';

vi.mock('@immich/sdk', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@immich/sdk')>()),
  getFaceReviewQuestions: vi.fn(),
  saveFaceReviewAnswers: vi.fn(),
}));

const sdkMock = {
  getFaceReviewQuestions: vi.mocked(getFaceReviewQuestions),
  saveFaceReviewAnswers: vi.mocked(saveFaceReviewAnswers),
};

const { Same, Different, Name, Hide } = FaceReviewAnswerType;

const question = (id: string, kind = FaceReviewKind.Group) =>
  ({ id, kind, photoCount: 3, hasMatch: true, people: [], faces: [] }) satisfies FaceReviewQuestionDto;

const setup = async (ids: string[], total = ids.length) => {
  const callbacks = { confirmCrossOwner: vi.fn(() => Promise.resolve(true)), onSaveErrors: vi.fn() };
  sdkMock.getFaceReviewQuestions.mockResolvedValueOnce({
    enabled: true,
    total,
    questions: ids.map((id) => question(id, id.startsWith('face') ? FaceReviewKind.Face : FaceReviewKind.Group)),
  });
  const manager = new FaceReviewManager(callbacks);
  await manager.load();
  return { manager, ...callbacks };
};

const savedIds = () =>
  sdkMock.saveFaceReviewAnswers.mock.calls.flatMap(([{ faceReviewAnswersDto }]) =>
    faceReviewAnswersDto.answers.map(({ id }) => id),
  );

describe('FaceReviewManager', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.resetAllMocks();
    sdkMock.getFaceReviewQuestions.mockResolvedValue({ enabled: true, total: 0, questions: [] });
    sdkMock.saveFaceReviewAnswers.mockImplementation(({ faceReviewAnswersDto }) =>
      Promise.resolve({
        results: faceReviewAnswersDto.answers.map(({ id, personId }) => ({
          id,
          acted: true,
          personId: personId ?? `person-of-${id}`,
        })),
      }),
    );
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it.each([Same, Different, Name, Hide, 'skip'] as const)(
    'undoes "%s" without anything having been sent',
    async (type) => {
      const { manager } = await setup(['a', 'b']);

      if (type === 'skip') {
        manager.skip();
      } else {
        manager.answer(type, { personId: 'anna', name: 'Anna' });
      }
      expect(manager.current?.id).toBe('b');
      expect(manager.left).toBe(1);

      expect(manager.undo()).toMatchObject({ type, question: { id: 'a' } });
      await manager.flush();

      expect(manager.current?.id).toBe('a');
      expect(manager.left).toBe(2);
      expect(manager.skippedCount).toBe(0);
      expect(sdkMock.saveFaceReviewAnswers).not.toHaveBeenCalled();
    },
  );

  it('saves the oldest answer once more than the undo steps are waiting', async () => {
    const { manager } = await setup(['a', 'b', 'c', 'd', 'e', 'f', 'g']);
    for (let i = 0; i < UNDO_STEPS; i++) {
      manager.answer(Hide);
    }
    expect(savedIds()).toEqual([]);

    manager.answer(Same, { personId: 'anna', name: 'Anna' });
    await vi.advanceTimersByTimeAsync(0);

    expect(savedIds()).toEqual(['a']);
    expect(manager.unsavedCount).toBe(UNDO_STEPS);
    for (let i = 0; i < UNDO_STEPS; i++) {
      manager.undo();
    }
    expect(manager.undo()).toBeUndefined();
    expect(manager.current?.id).toBe('b');
  });

  it('saves everything in order after a while without an answer, and never a skip', async () => {
    const { manager } = await setup(['a', 'b', 'c']);
    manager.answer(Name, { name: 'Edda' });
    manager.skip();
    manager.answer(Different, { personId: 'anna', name: 'Anna' });

    await vi.advanceTimersByTimeAsync(IDLE_MS - 1);
    expect(savedIds()).toEqual([]);
    await vi.advanceTimersByTimeAsync(1);

    expect(sdkMock.saveFaceReviewAnswers).toHaveBeenCalledTimes(1);
    expect(sdkMock.saveFaceReviewAnswers.mock.calls[0][0].faceReviewAnswersDto.answers).toEqual([
      { id: 'a', kind: 'group', answer: 'name', name: 'Edda', personId: undefined },
      { id: 'c', kind: 'group', answer: 'different', name: undefined, personId: 'anna' },
    ]);
    expect(manager.steps).toEqual([]);
  });

  it('sends the waiting answers with keepalive when the page goes away', async () => {
    const { manager } = await setup(['a']);
    manager.answer(Hide);

    void manager.flush({ keepalive: true });

    // at once: a page that is going away runs nothing later
    expect(sdkMock.saveFaceReviewAnswers).toHaveBeenCalledWith(expect.anything(), { keepalive: true });
  });

  it('puts the questions of answers that were not saved back, and says so', async () => {
    const { manager, onSaveErrors } = await setup(['a', 'b', 'c']);
    sdkMock.saveFaceReviewAnswers.mockRejectedValueOnce(new Error('offline'));
    manager.answer(Hide);
    manager.answer(Hide);

    await manager.flush();

    expect(manager.questions.map(({ id }) => id)).toEqual(['a', 'b', 'c']);
    expect(onSaveErrors.mock.calls[0][0]).toHaveLength(2);
  });

  it('keeps the saved ones when only some answers fail', async () => {
    const { manager, onSaveErrors } = await setup(['a', 'b', 'c']);
    sdkMock.saveFaceReviewAnswers.mockResolvedValueOnce({
      results: [
        { id: 'a', acted: true },
        { id: 'b', acted: false, error: 'not_found' },
      ],
    });
    manager.answer(Hide);
    manager.answer(Hide);

    await manager.flush();

    expect(manager.questions.map(({ id }) => id)).toEqual(['b', 'c']);
    expect(onSaveErrors).toHaveBeenCalledWith([expect.objectContaining({ error: 'not_found' })]);
  });

  it.each([true, false])("asks before a merge reaches into another user's people (%s)", async (confirmed) => {
    const { manager, confirmCrossOwner, onSaveErrors } = await setup(['a']);
    confirmCrossOwner.mockResolvedValue(confirmed);
    sdkMock.saveFaceReviewAnswers.mockResolvedValueOnce({
      results: [{ id: 'a', acted: false, error: 'cross_owner_merge_confirmation_required' }],
    });
    manager.answer(Same, { personId: 'anna', name: 'Anna' });

    await manager.flush();

    const calls = sdkMock.saveFaceReviewAnswers.mock.calls;
    expect(calls).toHaveLength(confirmed ? 2 : 1);
    expect(calls.at(-1)?.[0].faceReviewAnswersDto.answers[0].confirmCrossOwner).toBe(confirmed ? true : undefined);
    expect(manager.questions.map(({ id }) => id)).toEqual(confirmed ? [] : ['a']);
    expect(onSaveErrors).not.toHaveBeenCalled();
  });

  it('offers a person named a moment ago, and keeps both answers undoable for a group', async () => {
    const { manager } = await setup(['a', 'b']);
    manager.answer(Name, { name: 'Edda' });
    expect(manager.newPeople.map(({ name }) => name)).toEqual(['Edda']);

    await manager.answerNewPerson(manager.newPeople[0]);

    expect(savedIds()).toEqual([]);
    await manager.flush();
    expect(sdkMock.saveFaceReviewAnswers.mock.calls[0][0].faceReviewAnswersDto.answers[1]).toMatchObject({
      id: 'b',
      answer: 'same',
      personId: 'a',
    });
  });

  it('saves a face that was just named first when the next answer is about the same person', async () => {
    const { manager } = await setup(['face-1', 'b', 'c']);
    manager.answer(Name, { name: 'Edda' });

    await manager.answerNewPerson(manager.newPeople[0]);

    expect(savedIds()).toEqual(['face-1']);
    expect(manager.steps).toMatchObject([{ type: Same, personId: 'person-of-face-1', question: { id: 'b' } }]);
  });

  it('loads more before the questions run out, without the ones it already has', async () => {
    const { manager } = await setup(['a', 'b', 'c', 'd', 'e', 'f'], 7);
    sdkMock.getFaceReviewQuestions.mockResolvedValueOnce({ enabled: true, total: 1, questions: [question('g')] });

    manager.skip();
    await vi.advanceTimersByTimeAsync(0);

    const skipIds = sdkMock.getFaceReviewQuestions.mock.calls.at(-1)?.[0].faceReviewQueryDto.skipIds;
    expect(new Set(skipIds)).toEqual(new Set(['a', 'b', 'c', 'd', 'e', 'f']));
    expect(manager.questions.map(({ id }) => id)).toEqual(['b', 'c', 'd', 'e', 'f', 'g']);
    expect(manager.left).toBe(6);
  });

  it('asks again who somebody is after "different" was saved', async () => {
    const { manager } = await setup(['a']);
    sdkMock.getFaceReviewQuestions.mockResolvedValueOnce({ enabled: true, total: 1, questions: [question('a')] });
    manager.answer(Different, { personId: 'anna', name: 'Anna' });
    expect(manager.current).toBeUndefined();

    await manager.flush();
    await vi.advanceTimersByTimeAsync(0);

    expect(manager.current?.id).toBe('a');
  });

  it('goes through the skipped questions again', async () => {
    const { manager } = await setup(['a']);
    manager.skip();
    expect(manager.skippedCount).toBe(1);
    sdkMock.getFaceReviewQuestions.mockResolvedValueOnce({ enabled: true, total: 1, questions: [question('a')] });

    await manager.reviewSkipped();

    expect(sdkMock.getFaceReviewQuestions.mock.calls.at(-1)?.[0].faceReviewQueryDto.skipIds).toEqual([]);
    expect(manager.current?.id).toBe('a');
    expect(manager.skippedCount).toBe(0);
  });
});

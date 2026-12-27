import { factory } from '#test/unit/factories.ts';
import { test as base } from '#test/unit/fixtures.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import type { FaceReviewQuestionDto } from '@immich/sdk';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import Page from '../../../../routes/(user)/people/review/+page.svelte';
import { load } from '../../../../routes/(user)/people/review/+page.ts';

const uuid = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const person = (id: number, name: string) => ({ id: uuid(id), name, updatedAt: '2026-01-01T00:00:00.000Z' });
const [anna, ben, cara] = [person(1, 'Anna'), person(2, 'Ben'), person(3, 'Cara')];

const question = (id: number, overrides: Partial<FaceReviewQuestionDto> = {}): FaceReviewQuestionDto => ({
  id: uuid(id),
  kind: 'group' as FaceReviewQuestionDto['kind'],
  photoCount: 12,
  hasMatch: true,
  people: [anna, ben, cara],
  faces: [1, 2].map((n) => ({
    assetFaceId: uuid(id * 10 + n),
    assetId: uuid(id * 10 + n + 5),
    imageWidth: 100,
    imageHeight: 100,
    boundingBoxX1: 10,
    boundingBoxX2: 40,
    boundingBoxY1: 10,
    boundingBoxY2: 40,
  })),
  ...overrides,
});

const test = base.extend<{ review: (questions: FaceReviewQuestionDto[], enabled?: boolean) => Promise<void> }>({
  review: async ({ api, router, render, settle }, use) => {
    await use(async (questions, enabled = true) => {
      api.on({
        getFaceReviewQuestions: ({ body }) => {
          const open = questions.filter(({ id }) => !body.skipIds?.includes(id));
          return { json: { enabled, total: open.length, questions: open } };
        },
        saveFaceReviewAnswers: ({ body }) => ({
          json: { results: body.answers.map(({ id }) => ({ id, acted: true })) },
        }),
        searchPerson: ({ params }) => ({
          json: [factory.person({ id: ben.id, name: 'Ben', type: 'person' })].filter(({ name }) =>
            name?.toLowerCase().startsWith(params.name.toLowerCase()),
          ),
        }),
      });
      await router.goto('/people/review');
      await render(Page, load);
      await settle();
    });
  },
});

const heading = () => page.getByRole('heading', { level: 2 });
const button = (id: string) => page.getByTestId(`face-review-${id}`);
const current = () => document.querySelector<HTMLElement>('[data-testid=face-review-question]')?.dataset.id;
const expectSaved = (api: Mock['api'], answers: object[]) =>
  vi.waitFor(() =>
    expect(api.saveFaceReviewAnswers).toHaveBeenCalledWith({
      body: { answers: answers.map((answer) => expect.objectContaining(answer)) },
    }),
  );
const leave = () => dispatchEvent(new Event('pagehide'));

test('shows the group beside its closest person, the next two, and what the answer covers', async ({ review }) => {
  await review([question(11)]);

  await expect.element(heading()).toHaveTextContent('face_suggestion_modal_title');
  await expect.element(button('match')).toHaveTextContent('Anna');
  expect(button('other').elements()).toHaveLength(2);
  await expect.element(button('covers')).toHaveTextContent('face_review_covers');
  await expect.element(button('left')).toHaveTextContent('face_review_left');
});

test('answers with the buttons, shows the next question at once, and saves when the page goes away', async ({
  review,
  api,
}) => {
  await review([question(11), question(12), question(13), question(14)]);

  await button('same').click();
  expect(current()).toBe(uuid(12));
  await button('different').click();
  await button('other').first().click();
  await button('hide').click();
  await expect.element(button('end')).toBeVisible();
  expect(api.saveFaceReviewAnswers).not.toHaveBeenCalled();

  leave();

  await expectSaved(api, [
    { id: uuid(11), answer: 'same', personId: anna.id },
    { id: uuid(12), answer: 'different', personId: anna.id },
    { id: uuid(13), answer: 'same', personId: ben.id },
    { id: uuid(14), answer: 'hide' },
  ]);
});

test('answers and undoes with the keyboard', async ({ review, api }) => {
  await review([question(11), question(12)]);

  for (const key of ['s', 'd', '1', '2', 'h', '{ArrowRight}']) {
    await userEvent.keyboard(key);
    expect(current()).toBe(uuid(12));
    await userEvent.keyboard('u');
    expect(current()).toBe(uuid(11));
  }

  leave();
  expect(api.saveFaceReviewAnswers).not.toHaveBeenCalled();
});

test('moves the focus to the new question', async ({ review }) => {
  await review([question(11), question(12)]);

  await button('same').click();

  await expect.element(heading()).toHaveFocus();
});

test('someone else: Enter picks the person with exactly that name', async ({ review, api }) => {
  await review([question(11)]);

  await userEvent.keyboard('e');
  await expect.element(button('name')).toHaveFocus();
  await userEvent.keyboard('ben{Enter}');
  await expect.element(button('end')).toBeVisible();
  leave();

  await expectSaved(api, [{ answer: 'same', personId: ben.id }]);
});

test('someone else: Enter makes a new person of any other name', async ({ review, api }) => {
  await review([question(11)]);

  await button('someone-else').click();
  await userEvent.keyboard('Be{Enter}');
  await expect.element(button('end')).toBeVisible();
  leave();

  await expectSaved(api, [{ answer: 'name', name: 'Be' }]);
});

test('letters typed into the name box answer nothing, and Escape leaves it', async ({ review }) => {
  await review([question(11), question(12)]);

  await userEvent.keyboard('e');
  await userEvent.keyboard('sdh');
  expect(current()).toBe(uuid(11));
  await userEvent.keyboard('{Escape}');

  await expect.element(button('name')).not.toBeInTheDocument();
  await expect.element(heading()).toHaveFocus();
});

test('asks who somebody is when nobody is close', async ({ review }) => {
  await review([question(11, { hasMatch: false })]);

  await expect.element(heading()).toHaveTextContent('face_review_who');
  await expect.element(button('name')).toBeVisible();
  await expect.element(button('same')).not.toBeInTheDocument();
  await expect.element(button('different')).not.toBeInTheDocument();
});

test('offers to go through skipped questions again at the end', async ({ review }) => {
  await review([question(11)]);

  await button('skip').click();
  await button('skipped').click();

  await expect.poll(current).toBe(uuid(11));
});

test('says that there is nothing to review', async ({ review }) => {
  await review([]);
  await expect.element(heading()).toHaveTextContent('face_review_done');
});

test('says that suggestions are off', async ({ review }) => {
  await review([], false);
  await expect.element(heading()).toHaveTextContent('face_review_off');
});

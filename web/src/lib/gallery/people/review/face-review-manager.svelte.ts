import {
  FaceReviewAnswerType,
  FaceReviewKind,
  getFaceReviewQuestions,
  saveFaceReviewAnswers,
  type FaceReviewAnswerDto,
  type FaceReviewAnswerResultDto,
  type FaceReviewQuestionDto,
} from '@immich/sdk';
import { SvelteSet } from 'svelte/reactivity';

/**
The face review queue on the client (specs/2026-12-26-face-review-queue-design.md).

An answer is not sent when it is given. Merging a group cannot be taken back on the server, so the last few answers
wait here, and undo simply never sends them. They are saved, oldest first, once more than UNDO_STEPS are waiting, after
IDLE_MS without an answer, and when the user leaves.
*/
export const UNDO_STEPS = 5;
export const IDLE_MS = 60_000;
const PAGE_SIZE = 12;
/** Ask for more questions when fewer than this are left on the client. */
const LOW_WATER = 6;

/** Someone who was given a name in an answer that is not saved yet. */
export type NewPerson = { name: string; question: FaceReviewQuestionDto };

export type FaceReviewStep = {
  question: FaceReviewQuestionDto;
  type: FaceReviewAnswerType | 'skip';
  /** The person of a same or different answer. */
  personId?: string;
  /** Who the answer is about, for the undo line. */
  name?: string;
};

export type FaceReviewSaveError = { step: FaceReviewStep; error: string };

export type FaceReviewCallbacks = {
  /** Asks about a merge that reaches into another user's people; true to go ahead. */
  confirmCrossOwner: () => Promise<boolean>;
  /** Answers that were not saved. Their questions are back at the front of the queue. */
  onSaveErrors: (errors: FaceReviewSaveError[]) => void;
};

const CONFIRMATION_REQUIRED = 'cross_owner_merge_confirmation_required';

export class FaceReviewManager {
  /** Loaded questions; the first one is on screen. */
  questions = $state.raw<FaceReviewQuestionDto[]>([]);
  /** Answers and skips that can still be undone, oldest first. */
  steps = $state.raw<FaceReviewStep[]>([]);
  enabled = $state(true);
  loading = $state(true);
  loadFailed = $state(false);

  /** Questions on the server beyond the loaded ones. */
  #remaining = $state(0);
  #skipped = new SvelteSet<string>();
  #saving = new SvelteSet<string>();
  #saved: Promise<void> = Promise.resolve();
  #loadingMore?: Promise<void>;
  #idle?: ReturnType<typeof setTimeout>;
  #callbacks: FaceReviewCallbacks;

  current = $derived(this.questions[0]);
  skippedCount = $derived(this.#skipped.size);
  left = $derived(this.questions.length + this.#remaining);
  unsavedCount = $derived(this.steps.filter(({ type }) => type !== 'skip').length);
  newPeople = $derived.by(() => {
    const people: NewPerson[] = [];
    for (const { type, name, question } of this.steps) {
      if (type === FaceReviewAnswerType.Name && name) {
        people.push({ name, question });
      }
    }
    return people;
  });

  constructor(callbacks: FaceReviewCallbacks) {
    this.#callbacks = callbacks;
  }

  async load() {
    this.loading = true;
    this.loadFailed = false;
    try {
      await this.#loadMore();
    } catch {
      this.loadFailed = true;
    } finally {
      this.loading = false;
    }
  }

  answer(type: FaceReviewAnswerType, details: { personId?: string; name?: string } = {}) {
    this.#step({ type, ...details });
  }

  skip() {
    this.#step({ type: 'skip' });
  }

  /** The question is somebody an unsaved answer just gave a name to. */
  async answerNewPerson({ name, question }: NewPerson) {
    const current = this.current;
    if (question.kind === FaceReviewKind.Group) {
      // a named group keeps its id, and answers are saved in order
      this.answer(FaceReviewAnswerType.Same, { personId: question.id, name });
      return;
    }
    // a face gets its person only when the answer is saved
    const index = this.steps.findIndex((step) => step.question.id === question.id);
    const results = await this.#save(this.steps.slice(0, index + 1));
    const personId = results.find(({ id }) => id === question.id)?.personId;
    if (personId && current && this.current?.id === current.id) {
      this.answer(FaceReviewAnswerType.Same, { personId, name });
    }
  }

  undo(): FaceReviewStep | undefined {
    const step = this.steps.at(-1);
    if (!step) {
      return;
    }
    this.steps = this.steps.slice(0, -1);
    this.#skipped.delete(step.question.id);
    this.questions = [step.question, ...this.questions];
    this.#restartIdle();
    return step;
  }

  /** Go through the skipped questions again. */
  async reviewSkipped() {
    this.steps = this.steps.filter(({ type }) => type !== 'skip');
    this.#skipped.clear();
    await this.load();
  }

  /** Save every answer still waiting. With `keepalive` the request outlives the page. */
  async flush(options: { keepalive?: boolean } = {}) {
    clearTimeout(this.#idle);
    await this.#save(this.steps, options);
  }

  destroy() {
    clearTimeout(this.#idle);
  }

  #step(step: Omit<FaceReviewStep, 'question'>) {
    const question = this.current;
    if (!question) {
      return;
    }
    this.questions = this.questions.slice(1);
    this.steps = [...this.steps, { question, ...step }];
    if (step.type === 'skip') {
      this.#skipped.add(question.id);
    }
    if (this.steps.length > UNDO_STEPS) {
      void this.#save(this.steps.slice(0, -UNDO_STEPS));
    }
    this.#restartIdle();
    this.#topUp();
  }

  #restartIdle() {
    clearTimeout(this.#idle);
    if (this.steps.length > 0) {
      this.#idle = setTimeout(() => void this.flush(), IDLE_MS);
    }
  }

  #topUp() {
    if (this.questions.length < LOW_WATER && this.#remaining > 0) {
      this.#loadMore().catch(() => {
        // the loaded questions are still there; it is a failure only once they run out
        this.loadFailed = this.questions.length === 0;
      });
    }
  }

  #loadMore() {
    this.#loadingMore ??= this.#fetch().finally(() => (this.#loadingMore = undefined));
    return this.#loadingMore;
  }

  async #fetch() {
    const skipIds = [
      ...this.questions.map(({ id }) => id),
      ...this.steps.map(({ question }) => question.id),
      ...this.#saving,
      ...this.#skipped,
    ];
    const { enabled, total, questions } = await getFaceReviewQuestions({
      faceReviewQueryDto: { size: PAGE_SIZE, skipIds },
    });
    this.enabled = enabled;
    this.loadFailed = false;
    // an answer that failed meanwhile has put its question back already
    const isNew = ({ id }: FaceReviewQuestionDto) => this.questions.every((question) => question.id !== id);
    this.questions = [...this.questions, ...questions.filter((question) => isNew(question))];
    this.#remaining = total - questions.length;
  }

  /** Saves run one after the other, so an answer can build on the ones before it. */
  #save(steps: FaceReviewStep[], options: { keepalive?: boolean } = {}): Promise<FaceReviewAnswerResultDto[]> {
    const answers = steps.filter(({ type }) => type !== 'skip');
    this.steps = this.steps.filter((step) => !steps.includes(step));
    for (const { question } of answers) {
      this.#saving.add(question.id);
    }
    // A page that is going away gets no later turn, so it does not wait for one either.
    const run = async () => (answers.length > 0 ? this.#send(answers, options) : []);
    const result = options.keepalive ? run() : this.#saved.then(run);
    this.#saved = Promise.all([this.#saved, result]).then(() => {});
    return result;
  }

  async #send(steps: FaceReviewStep[], options: { keepalive?: boolean }): Promise<FaceReviewAnswerResultDto[]> {
    const failed: FaceReviewSaveError[] = [];
    let results: FaceReviewAnswerResultDto[] = [];
    try {
      ({ results } = await saveFaceReviewAnswers(
        { faceReviewAnswersDto: { answers: steps.map((step) => toAnswer(step)) } },
        options,
      ));
    } catch {
      failed.push(...steps.map((step) => ({ step, error: 'failed' })));
    }

    for (const [index, { error }] of results.entries()) {
      const step = steps[index];
      // turned down, or refused again: the question comes back
      if (error === CONFIRMATION_REQUIRED && (await this.#callbacks.confirmCrossOwner())) {
        results[index] = await this.#confirm(step);
      }
      const finalError = results[index].error;
      if (finalError) {
        failed.push({ step, error: finalError });
      }
    }

    for (const { question } of steps) {
      this.#saving.delete(question.id);
    }
    if (failed.length > 0) {
      this.questions = [...failed.map(({ step }) => step.question), ...this.questions];
      const reported = failed.filter(({ error }) => error !== CONFIRMATION_REQUIRED);
      if (reported.length > 0) {
        this.#callbacks.onSaveErrors(reported);
      }
    }
    // "Not Anna" leaves the question who it is instead. A request already on its way was told to leave it out.
    if (steps.some(({ type }) => type === FaceReviewAnswerType.Different) && this.questions.length < LOW_WATER) {
      void Promise.allSettled([this.#loadingMore]).then(() => this.#loadMore().catch(() => {}));
    }
    return results;
  }

  async #confirm(step: FaceReviewStep): Promise<FaceReviewAnswerResultDto> {
    try {
      const { results } = await saveFaceReviewAnswers({
        faceReviewAnswersDto: { answers: [{ ...toAnswer(step), confirmCrossOwner: true }] },
      });
      return results[0];
    } catch {
      return { id: step.question.id, acted: false, error: 'failed' };
    }
  }
}

const toAnswer = ({ question, type, personId, name }: FaceReviewStep): FaceReviewAnswerDto => ({
  id: question.id,
  kind: question.kind,
  answer: type as FaceReviewAnswerType,
  personId,
  name: type === FaceReviewAnswerType.Name ? name : undefined,
});

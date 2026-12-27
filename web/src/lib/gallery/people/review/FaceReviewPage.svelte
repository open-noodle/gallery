<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import ShortcutKeycap from '#lib/gallery/components/shortcut-keycap.svelte';
  import FaceReviewNameBox from '#lib/gallery/people/review/FaceReviewNameBox.svelte';
  import FaceReviewPhotoModal from '#lib/gallery/people/review/FaceReviewPhotoModal.svelte';
  import FaceReviewThumbnail from '#lib/gallery/people/review/FaceReviewThumbnail.svelte';
  import {
    FaceReviewManager,
    type FaceReviewSaveError,
    type FaceReviewStep,
    type NewPerson,
  } from '#lib/gallery/people/review/face-review-manager.svelte.ts';
  import { getVideoFaceCropUrl } from '#lib/gallery/people/video-face-crop.ts';
  import ShortcutsModal from '#lib/modals/ShortcutsModal.svelte';
  import { Route } from '#lib/route.ts';
  import { getPeopleThumbnailUrl } from '#lib/utils.ts';
  import { CrossOwnerMergeErrorCode, createCrossOwnerMergeHandlers } from '#lib/utils/cross-owner-merge.ts';
  import { FaceReviewAnswerType, FaceReviewKind, type FaceReviewPersonDto, type PersonResponseDto } from '@immich/sdk';
  import { Button, IconButton, LoadingSpinner, modalManager, shortcuts, toastManager } from '@immich/ui';
  import {
    mdiAccountCheckOutline,
    mdiAccountRemoveOutline,
    mdiAccountSearchOutline,
    mdiArrowLeft,
    mdiClose,
    mdiEyeOffOutline,
    mdiKeyboardOutline,
    mdiSkipNextOutline,
    mdiUndo,
  } from '@mdi/js';
  import { onDestroy, onMount, tick } from 'svelte';
  import { t } from 'svelte-i18n';
  import { beforeNavigate, goto } from '$app/navigation';

  const crossOwnerMerge = createCrossOwnerMergeHandlers();

  const manager = new FaceReviewManager({
    confirmCrossOwner: () => withOverlay(crossOwnerMerge.confirmCrossOwner),
    onSaveErrors,
  });

  let heading = $state<HTMLElement>();
  let nameBox = $state<ReturnType<typeof FaceReviewNameBox>>();
  /** "Someone else" was chosen for the current question. */
  let naming = $state(false);
  /** A dialog is open on top, so the review's keys must not answer the question behind it. */
  let overlays = $state(0);
  let leaving = false;

  const question = $derived(manager.current);
  const isGroup = $derived(question?.kind === FaceReviewKind.Group);
  const match = $derived(question?.hasMatch ? question.people[0] : undefined);
  const others = $derived(match ? question.people.slice(1, 3) : []);
  const title = $derived(
    match ? $t('face_suggestion_modal_title', { values: { name: match.name } }) : $t('face_review_who'),
  );
  const lastStep = $derived(manager.steps.at(-1));

  const personThumbnail = (person: FaceReviewPersonDto) =>
    getPeopleThumbnailUrl(person as unknown as PersonResponseDto);

  onMount(() => manager.load());
  onDestroy(() => manager.destroy());

  // The next question appears at once, so its pictures have to be there already.
  $effect(() => {
    for (const next of manager.questions.slice(1, 4)) {
      const urls = [
        ...next.faces.map((face) => getVideoFaceCropUrl(face.assetFaceId, face)),
        ...next.people.map((person) => personThumbnail(person)),
      ];
      for (const url of urls) {
        new Image().src = url;
      }
    }
  });

  beforeNavigate((navigation) => {
    const { to } = navigation;
    if (navigation.willUnload || leaving || manager.unsavedCount === 0 || !to) {
      return;
    }
    // The page behind should show what was answered here, so save first and go then.
    navigation.cancel();
    leaving = true;
    void manager.flush().then(() => (navigation.type === 'popstate' ? history.go(navigation.delta) : goto(to.url)));
  });

  // A phone may drop a page in the background without another word.
  const saveInBackground = () => {
    if (document.visibilityState === 'hidden') {
      void manager.flush({ keepalive: true });
    }
  };

  function onSaveErrors(errors: FaceReviewSaveError[]) {
    if (errors.some(({ error }) => error === CrossOwnerMergeErrorCode.Blocked)) {
      crossOwnerMerge.onBlocked();
    }
    const count = errors.filter(({ error }) => error !== CrossOwnerMergeErrorCode.Blocked).length;
    if (count > 0) {
      // Once the page is left, nobody sees the question come back.
      const message = leaving ? 'face_review_save_error_left' : 'face_review_save_error';
      toastManager.danger($t(message, { values: { count } }));
    }
  }

  async function withOverlay<T>(show: () => Promise<T>): Promise<T> {
    overlays++;
    try {
      return await show();
    } finally {
      overlays--;
    }
  }

  /** The buttons may be gone or mean something else now; the new question is where a reader goes on. */
  async function focusQuestion(): Promise<void> {
    naming = false;
    await tick();
    heading?.focus({ preventScroll: true });
  }

  const answer = (type: FaceReviewAnswerType, person?: { id?: string; name: string }) => {
    if (question) {
      manager.answer(type, { personId: person?.id, name: person?.name });
      void focusQuestion();
    }
  };
  const same = (person: { id: string; name: string } | undefined = match) =>
    person && answer(FaceReviewAnswerType.Same, person);
  const different = () => match && answer(FaceReviewAnswerType.Different, match);
  const hide = () => answer(FaceReviewAnswerType.Hide);
  const skip = () => {
    manager.skip();
    void focusQuestion();
  };
  const undo = (): void => {
    if (manager.undo()) {
      void focusQuestion();
    }
  };
  const answerNewPerson = async (person: NewPerson) => {
    await manager.answerNewPerson(person);
    await focusQuestion();
  };

  async function someoneElse() {
    naming = true;
    await tick();
    nameBox?.focus();
  }

  const showPhoto = (index: number) => {
    if (question) {
      const { faces } = question;
      void withOverlay(() => modalManager.show(FaceReviewPhotoModal, { faces, index }));
    }
  };

  const stepText = ({ type, name, question }: FaceReviewStep) => {
    switch (type) {
      case FaceReviewAnswerType.Same: {
        return $t('face_review_step_same', { values: { name } });
      }
      case FaceReviewAnswerType.Different: {
        return $t('face_review_step_different', { values: { name } });
      }
      case FaceReviewAnswerType.Name: {
        return $t('face_review_step_name', { values: { name } });
      }
      case FaceReviewAnswerType.Hide: {
        return question.kind === FaceReviewKind.Group ? $t('face_review_step_hide') : $t('face_review_step_ignore');
      }
      default: {
        return $t('face_review_step_skip');
      }
    }
  };

  // one list for the keys and one for the `?` overlay, side by side so they stay the same
  const keys = $derived(
    overlays > 0
      ? []
      : [
          { shortcut: { key: 's' }, onShortcut: () => same() },
          { shortcut: { key: 'd' }, onShortcut: different },
          { shortcut: { key: '1' }, onShortcut: () => others[0] && same(others[0]) },
          { shortcut: { key: '2' }, onShortcut: () => others[1] && same(others[1]) },
          { shortcut: { key: 'e' }, onShortcut: () => question && void someoneElse() },
          { shortcut: { key: 'h' }, onShortcut: hide },
          { shortcut: { key: 'ArrowRight' }, onShortcut: () => question && skip() },
          { shortcut: { key: 'u' }, onShortcut: undo },
          { shortcut: { key: 'z', ctrl: true }, onShortcut: undo },
          { shortcut: { key: 'z', meta: true }, onShortcut: undo },
          { shortcut: { key: 'p' }, onShortcut: () => showPhoto(0) },
          { shortcut: { key: '?', shift: true }, onShortcut: (): void => void showShortcuts() },
        ],
  );
  const shortcutList = $derived({
    general: [
      { key: ['p'], action: $t('face_review_show_photo') },
      { key: ['→'], action: $t('skip') },
      { key: ['u'], action: $t('undo') },
    ],
    actions: [
      { key: ['s'], action: $t('face_suggestion_same') },
      { key: ['d'], action: $t('face_suggestion_different') },
      { key: ['1', '2'], action: $t('face_review_or_is_it') },
      { key: ['e'], action: $t('face_review_someone_else') },
      { key: ['h'], action: `${$t('hide_person')} / ${$t('face_suggestion_ignore')}` },
    ],
  });
  const showShortcuts = (): Promise<unknown> =>
    withOverlay(() => modalManager.show(ShortcutsModal, { shortcuts: shortcutList }));
</script>

<svelte:document {@attach shortcuts(keys)} onvisibilitychange={saveInBackground} />
<svelte:window onpagehide={() => void manager.flush({ keepalive: true })} />

<UserPageLayout title={$t('face_review')}>
  {#snippet leading()}
    <IconButton
      variant="ghost"
      shape="round"
      color="secondary"
      icon={mdiArrowLeft}
      aria-label={$t('back')}
      onclick={() => goto(Route.people())}
    />
  {/snippet}
  {#snippet buttons()}
    <!-- Touch-only devices have no keyboard to use the list on. -->
    <IconButton
      class="hidden pointer-fine:flex"
      variant="ghost"
      shape="round"
      color="secondary"
      icon={mdiKeyboardOutline}
      aria-label={$t('show_keyboard_shortcuts')}
      onclick={() => void showShortcuts()}
    />
  {/snippet}

  <section class="review mx-auto flex min-h-full max-w-4xl flex-col px-4 pt-2 xl:pt-4">
    <!-- What happened last, and that it can still be taken back. It keeps its height, so nothing moves. -->
    <div class="flex h-11 items-center justify-between gap-2 text-sm text-gray-600 dark:text-gray-300">
      <span class="shrink-0 tabular-nums" data-testid="face-review-left">
        {#if question}
          {$t('face_review_left', { values: { count: manager.left } })}
        {/if}
      </span>
      {#if lastStep}
        <div class="flex min-w-0 items-center gap-1">
          <span class="truncate" data-testid="face-review-last">{stepText(lastStep)}</span>
          <Button
            size="small"
            variant="ghost"
            shape="round"
            leadingIcon={mdiUndo}
            class="shrink-0"
            data-testid="face-review-undo"
            onclick={undo}
          >
            {$t('undo')}
            <ShortcutKeycap key="u" class="ms-1" />
          </Button>
        </div>
      {/if}
    </div>

    {#if question}
      <div class="flex flex-col items-center gap-1 text-center">
        <h2
          bind:this={heading}
          tabindex="-1"
          class="text-2xl font-semibold text-balance outline-none"
          aria-live="polite"
        >
          {title}
        </h2>
        <p class="text-sm text-gray-600 dark:text-gray-300" data-testid="face-review-covers">
          {$t('face_review_covers', { values: { count: question.photoCount } })}
        </p>
      </div>

      <div class="mt-4 flex justify-center gap-3 sm:gap-8" data-testid="face-review-question" data-id={question.id}>
        <figure class={['face flex min-w-0 flex-col gap-2', match ? 'w-1/2' : 'w-2/3']}>
          <button
            type="button"
            class="aspect-square w-full overflow-hidden rounded-2xl bg-gray-200 dark:bg-gray-800"
            aria-label={$t('face_review_show_photo')}
            title={$t('face_review_show_photo')}
            data-testid="face-review-face"
            onclick={() => showPhoto(0)}
          >
            {#key question.id}
              <FaceReviewThumbnail face={question.faces[0]} />
            {/key}
          </button>
          {#if question.faces.length > 1}
            <div class="grid grid-cols-5 gap-1 sm:gap-1.5">
              {#each question.faces.slice(1) as face, index (face.assetFaceId)}
                <button
                  type="button"
                  class="aspect-square overflow-hidden rounded-lg bg-gray-200 dark:bg-gray-800"
                  aria-label={$t('face_review_show_photo')}
                  title={$t('face_review_show_photo')}
                  onclick={() => showPhoto(index + 1)}
                >
                  <FaceReviewThumbnail {face} />
                </button>
              {/each}
            </div>
          {/if}
        </figure>

        {#if match}
          <figure class="face flex w-1/2 min-w-0 flex-col gap-2">
            <div class="aspect-square w-full overflow-hidden rounded-2xl bg-gray-200 dark:bg-gray-800">
              {#key match.id}
                <img src={personThumbnail(match)} alt={match.name} class="size-full object-cover" draggable="false" />
              {/key}
            </div>
            <figcaption class="truncate text-center font-medium" data-testid="face-review-match">
              {match.name}
            </figcaption>
          </figure>
        {/if}
      </div>

      <p class="hint mt-2 text-center text-xs text-gray-500 dark:text-gray-400">{$t('face_review_tap_for_photo')}</p>

      <!-- Within reach of a thumb on a phone; under the faces where there is room. Everything that answers is in here,
           so nothing to choose from can be hidden behind it. -->
      <div class="actions bottom-0 mt-auto flex flex-col gap-2 bg-light py-4 lg:mt-4" data-testid="face-review-actions">
        {#if others.length > 0 && !naming}
          <div class="others mb-2 flex flex-wrap items-center justify-center gap-2">
            <span class="shrink-0 text-sm text-gray-600 dark:text-gray-300">{$t('face_review_or_is_it')}</span>
            {#each others as person, index (person.id)}
              <button
                type="button"
                class="flex min-h-11 max-w-44 min-w-0 items-center gap-2 rounded-full border border-gray-300 py-1 ps-1 pe-4 hover:bg-gray-100 dark:border-gray-600 dark:hover:bg-gray-800"
                data-testid="face-review-other"
                onclick={() => same(person)}
              >
                <img src={personThumbnail(person)} alt="" class="size-9 shrink-0 rounded-full object-cover" />
                <span class="truncate text-sm">{person.name}</span>
                <ShortcutKeycap key={String(index + 1)} />
              </button>
            {/each}
          </div>
        {/if}
        {#if naming || !match}
          <div class="mx-auto w-full max-w-md">
            <FaceReviewNameBox
              bind:this={nameBox}
              suggestions={match ? others : question.people}
              newPeople={manager.newPeople}
              onPerson={(person) => answer(FaceReviewAnswerType.Same, person)}
              onNewPerson={(person) => void answerNewPerson(person)}
              onName={(name) => answer(FaceReviewAnswerType.Name, { name })}
              onCancel={() => void focusQuestion()}
            />
          </div>
        {/if}
        {#if match && !naming}
          <div class="mx-auto grid w-full max-w-md grid-cols-2 gap-2">
            <Button
              shape="round"
              size="large"
              color="secondary"
              leadingIcon={mdiAccountRemoveOutline}
              data-testid="face-review-different"
              onclick={different}
            >
              {$t('face_review_different')}
              <ShortcutKeycap key="d" class="ms-1" />
            </Button>
            <Button
              shape="round"
              size="large"
              leadingIcon={mdiAccountCheckOutline}
              data-testid="face-review-same"
              onclick={() => same()}
            >
              {$t('face_review_same')}
              <ShortcutKeycap key="s" class="ms-1" />
            </Button>
          </div>
        {/if}
        <div class="mx-auto flex flex-wrap justify-center sm:gap-x-1">
          {#if match}
            <Button
              class="px-2 text-sm sm:px-3 sm:text-base"
              variant="ghost"
              shape="round"
              color="secondary"
              leadingIcon={naming ? mdiClose : mdiAccountSearchOutline}
              data-testid={naming ? 'face-review-cancel' : 'face-review-someone-else'}
              onclick={() => void (naming ? focusQuestion() : someoneElse())}
            >
              {naming ? $t('cancel') : $t('face_review_someone_else')}
              <ShortcutKeycap key={naming ? 'Esc' : 'e'} class="ms-1" />
            </Button>
          {/if}
          <Button
            class="px-2 text-sm sm:px-3 sm:text-base"
            variant="ghost"
            shape="round"
            color="secondary"
            leadingIcon={mdiEyeOffOutline}
            data-testid="face-review-hide"
            onclick={hide}
          >
            {isGroup ? $t('face_review_hide') : $t('face_review_ignore')}
            <ShortcutKeycap key="h" class="ms-1" />
          </Button>
          <Button
            class="px-2 text-sm sm:px-3 sm:text-base"
            variant="ghost"
            shape="round"
            color="secondary"
            leadingIcon={mdiSkipNextOutline}
            data-testid="face-review-skip"
            onclick={skip}
          >
            {$t('skip')}
            <ShortcutKeycap key="→" class="ms-1" />
          </Button>
        </div>
        <p class="note min-h-4 text-center text-xs text-gray-500 dark:text-gray-400" data-testid="face-review-unsaved">
          {#if manager.unsavedCount > 0}
            {$t('face_review_unsaved', { values: { count: manager.unsavedCount } })}
          {/if}
        </p>
      </div>
    {:else if manager.loading || manager.left > 0}
      <div class="flex grow items-center justify-center py-24"><LoadingSpinner size="giant" /></div>
    {:else}
      <div class="flex grow flex-col items-center justify-center gap-4 py-24 text-center" data-testid="face-review-end">
        <h2 bind:this={heading} tabindex="-1" class="text-xl font-semibold outline-none" aria-live="polite">
          {#if !manager.enabled}
            {$t('face_review_off')}
          {:else if manager.loadFailed}
            {$t('errors.unable_to_load_face_suggestions')}
          {:else}
            {$t('face_review_done')}
          {/if}
        </h2>
        {#if manager.enabled && !manager.loadFailed}
          <p class="max-w-md text-sm text-gray-600 dark:text-gray-300">
            {manager.unsavedCount > 0
              ? $t('face_review_unsaved', { values: { count: manager.unsavedCount } })
              : $t('face_review_done_hint')}
          </p>
        {/if}
        <div class="flex flex-wrap justify-center gap-2">
          {#if manager.loadFailed}
            <Button shape="round" onclick={() => void manager.load()}>{$t('retry')}</Button>
          {/if}
          {#if manager.unsavedCount > 0}
            <Button shape="round" data-testid="face-review-save" onclick={() => void manager.flush()}>
              {$t('face_review_save_now')}
            </Button>
          {/if}
          {#if manager.skippedCount > 0}
            <Button
              shape="round"
              color="secondary"
              data-testid="face-review-skipped"
              onclick={() => void manager.reviewSkipped()}
            >
              {$t('face_review_show_skipped', { values: { count: manager.skippedCount } })}
            </Button>
          {/if}
          <Button shape="round" color="secondary" onclick={() => goto(Route.people())}>{$t('people')}</Button>
        </div>
      </div>
    {/if}
  </section>
</UserPageLayout>

<style>
  /* The faces take the height that is left, so the question and every answer fit in the window together. */
  .face {
    max-width: clamp(5.5rem, (100dvh - var(--rest, 36rem)) / 1.2, 18rem);
  }

  .actions {
    position: sticky;
  }

  @media (max-height: 719px) {
    .review {
      padding-top: 0;
    }

    .face {
      --rest: 30.5rem;
    }

    .actions {
      gap: 0.25rem;
      margin-top: auto;
      padding-block: 0.5rem;
    }

    .others {
      flex-wrap: nowrap;
      margin-bottom: 0.25rem;
    }

    /* Said elsewhere too: the faces have a label, and Undo shows that an answer can be taken back. */
    .hint,
    .note {
      display: none;
    }
  }

  /* A phone on its side: the bar would cover the faces, so it scrolls with them. */
  @media (max-height: 559px) {
    .actions {
      position: static;
    }
  }
</style>

<script lang="ts">
  import RecapPage from '#lib/gallery/recap/RecapPage.svelte';
  import { saveRecapPoster } from '#lib/gallery/recap/recap-poster.ts';
  import { markRecapSeen } from '#lib/gallery/recap/recap.query.ts';
  import { knownPages } from '#lib/gallery/recap/recap.ts';
  import { createQuery, executeMutation } from '#lib/queries/client.ts';
  import { searchMemoriesQuery, updateMemoryMutation } from '#lib/queries/memory.query.ts';
  import { Route } from '#lib/route.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import type { MemoryResponseDto, RecapResponseDto } from '@immich/sdk';
  import { Button, IconButton } from '@immich/ui';
  import { mdiClose, mdiHeart, mdiHeartOutline, mdiPause, mdiPlay } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';

  type Props = { recap: RecapResponseDto; memory: MemoryResponseDto };
  const { recap, memory: opened }: Props = $props();

  const query = createQuery(() => ({ ...searchMemoriesQuery({ id: opened.id }), initialData: [opened] }));
  const memory = $derived(query.data?.[0] ?? opened);

  onMount(() => void markRecapSeen(opened));

  // Holding longer than this pauses instead of turning the page.
  const HOLD_MS = 250;

  const pages = $derived(knownPages(recap.pages));
  let index = $state(0);
  let isPaused = $state(false);
  let isHeld = $state(false);
  let isSaving = $state(false);
  let holdTimer: ReturnType<typeof setTimeout> | undefined;
  // Whether the next click only ends a hold. On touch the finger has "left" the button before its click comes.
  let isHoldClick = false;

  const isLast = $derived(index === pages.length - 1);
  const isLight = $derived(['count', 'days', 'cameras'].includes(pages[index]));

  const go = (step: number) => {
    index = Math.min(pages.length - 1, Math.max(0, index + step));
  };
  const close = () => goto(Route.memories());

  const onpointerdown = () => {
    clearTimeout(holdTimer);
    isHoldClick = false;
    holdTimer = setTimeout(() => {
      isHeld = true;
      isHoldClick = true;
    }, HOLD_MS);
  };
  const onpointerup = () => clearTimeout(holdTimer);
  const release = () => {
    clearTimeout(holdTimer);
    isHeld = false;
  };
  const turn = (step: number) => {
    release();
    if (!isHoldClick) {
      go(step);
    }
    isHoldClick = false;
  };

  const onkeydown = (event: KeyboardEvent) => {
    // a long hold may end without a click, and a key's click is never one of a hold
    isHoldClick = false;
    if (event.ctrlKey || event.metaKey || event.altKey) {
      return;
    }
    const isOnButton = event.target instanceof HTMLButtonElement;
    switch (event.key) {
      case 'ArrowRight': {
        go(1);
        break;
      }
      case 'ArrowLeft': {
        go(-1);
        break;
      }
      case 'Escape': {
        void close();
        break;
      }
      case ' ': {
        if (!isOnButton) {
          event.preventDefault();
          isPaused = !isPaused;
        }
        break;
      }
    }
  };

  const toggleSaved = () => {
    const isSaved = !memory.isSaved;
    return executeMutation(
      () => updateMemoryMutation({ success: { toast: isSaved ? 'added_to_favorites' : 'removed_from_favorites' } }),
      [{ id: memory.id, memoryUpdateDto: { isSaved } }],
    );
  };

  const save = async () => {
    isSaving = true;
    try {
      await saveRecapPoster(recap, {
        title: String(recap.year),
        lines: [
          $t('memory_assets_count', { values: { count: recap.count } }),
          ...(recap.countries.length > 0 ? [$t('recap_countries', { values: { count: recap.countries.length } })] : []),
        ],
      });
    } catch (error) {
      handleError(error, $t('recap_save_failed'));
    } finally {
      isSaving = false;
    }
  };
</script>

<svelte:window {onkeydown} />

<div class="fixed inset-0 flex justify-center bg-black" lang={$locale}>
  <div
    class="relative h-full w-[max(28rem,62.5dvh)] max-w-full overflow-hidden select-none"
    class:paused={isPaused || isHeld}
  >
    {#key index}
      <RecapPage {recap} page={pages[index]} />
    {/key}

    <button
      type="button"
      class="absolute inset-y-0 inset-s-0 w-1/3 touch-manipulation"
      aria-label={$t('previous')}
      disabled={index === 0}
      onclick={() => turn(-1)}
      {onpointerdown}
      {onpointerup}
      onpointercancel={release}
      onpointerleave={release}
    ></button>
    <button
      type="button"
      class="absolute inset-y-0 inset-e-0 w-2/3 touch-manipulation"
      aria-label={$t('next')}
      disabled={isLast}
      onclick={() => turn(1)}
      {onpointerdown}
      {onpointerup}
      onpointercancel={release}
      onpointerleave={release}
    ></button>

    <div class="pointer-events-none absolute inset-x-3 top-3 flex gap-1 {isLight ? 'text-black' : 'text-white'}">
      {#each pages as page, at (page)}
        <span class="h-1 flex-1 overflow-hidden rounded-full bg-current/25">
          {#if at < index || (at === index && isLast)}
            <span class="block h-full bg-current"></span>
          {:else if at === index}
            <span class="bar block h-full origin-left bg-current rtl:origin-right" onanimationend={() => go(1)}></span>
          {/if}
        </span>
      {/each}
    </div>

    <div class="absolute inset-x-2 top-6 flex justify-between {isLight ? '' : 'dark'}">
      <IconButton
        shape="round"
        color="secondary"
        variant="ghost"
        icon={mdiClose}
        aria-label={$t('close')}
        onclick={close}
      />
      <div class="flex">
        <IconButton
          shape="round"
          color="secondary"
          variant="ghost"
          icon={memory.isSaved ? mdiHeart : mdiHeartOutline}
          aria-label={memory.isSaved ? $t('unfavorite') : $t('favorite')}
          onclick={toggleSaved}
        />
        {#if !isLast}
          <IconButton
            shape="round"
            color="secondary"
            variant="ghost"
            icon={isPaused ? mdiPlay : mdiPause}
            aria-label={isPaused ? $t('play') : $t('pause')}
            onclick={() => (isPaused = !isPaused)}
          />
        {/if}
      </div>
    </div>

    {#if isLast}
      <div class="absolute inset-x-6 bottom-6 flex justify-center gap-3">
        <Button shape="round" color="secondary" loading={isSaving} onclick={save}>{$t('recap_save_poster')}</Button>
      </div>
    {/if}
  </div>
</div>

<style>
  .bar {
    animation: bar 5s linear both;
  }
  .paused :global(*) {
    animation-play-state: paused !important;
  }
  @keyframes bar {
    from {
      transform: scaleX(0);
    }
  }
</style>

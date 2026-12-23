<script lang="ts">
  import RecapMusicSheet from '#lib/gallery/recap/RecapMusicSheet.svelte';
  import RecapPage from '#lib/gallery/recap/RecapPage.svelte';
  import { RecapMusic, findTrack } from '#lib/gallery/recap/recap-music.ts';
  import { saveRecapPoster } from '#lib/gallery/recap/recap-poster.ts';
  import { knownPages } from '#lib/gallery/recap/recap.ts';
  import { Route } from '#lib/route.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import type { RecapResponseDto } from '@immich/sdk';
  import { Button, IconButton } from '@immich/ui';
  import { mdiClose, mdiMusicNote, mdiMusicNoteOff, mdiPause, mdiPlay } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import { persisted } from 'svelte-persisted-store';
  import { goto } from '$app/navigation';

  type Props = { recap: RecapResponseDto };
  const { recap }: Props = $props();

  // Holding longer than this pauses instead of turning the page.
  const HOLD_MS = 250;
  const PAGE_SECONDS = 5;

  // Off until someone turns it on, then what they chose last on this device.
  const chosenMusic = persisted<string | null>('recap-music', null);
  const music = new RecapMusic();

  const pages = $derived(knownPages(recap.pages));
  let index = $state(0);
  let isPaused = $state(false);
  let isHeld = $state(false);
  let isSaving = $state(false);
  let isChoosing = $state(false);
  let isHidden = $state(false);
  let seconds = $state(PAGE_SECONDS);
  let holdTimer: ReturnType<typeof setTimeout> | undefined;

  const isLast = $derived(index === pages.length - 1);
  const isLight = $derived(['count', 'days', 'cameras'].includes(pages[index]));

  const go = (step: number) => {
    const next = Math.min(pages.length - 1, Math.max(0, index + step));
    if (next !== index) {
      seconds = music.pageSeconds(PAGE_SECONDS);
      index = next;
    }
  };

  const playMusic = async (id: string | null) => {
    try {
      await music.play(id);
    } catch (error) {
      handleError(error, $t('recap_music_failed'));
    }
  };
  const chooseMusic = (id: string | null) => {
    $chosenMusic = id;
    void playMusic(id);
  };
  onMount(() => {
    void playMusic(findTrack($chosenMusic) ? $chosenMusic : null);
    return () => music.close();
  });
  // while choosing, the pages wait and the music is what one listens to
  const followMusic = () => music.pause(isHidden || (!isChoosing && (isPaused || isHeld)));
  $effect(followMusic);
  const close = () => goto(Route.memories());

  const onpointerdown = () => {
    holdTimer = setTimeout(() => (isHeld = true), HOLD_MS);
  };
  const onpointerup = () => clearTimeout(holdTimer);
  const release = () => {
    clearTimeout(holdTimer);
    isHeld = false;
  };
  const turn = (step: number) => {
    // the click that ends a hold only lets go
    if (isHeld) {
      release();
      return;
    }
    go(step);
  };

  const onkeydown = (event: KeyboardEvent) => {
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

  const save = async () => {
    isSaving = true;
    try {
      await saveRecapPoster(recap, {
        title: recap.year === null ? $t('recap_all_time') : String(recap.year),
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
<!-- opened from a link, the browser keeps the music silent until the first tap or key -->
<svelte:document
  onclickcapture={followMusic}
  onkeydowncapture={followMusic}
  onvisibilitychange={() => (isHidden = document.hidden)}
/>

<div class="fixed inset-0 flex justify-center bg-black" lang={$locale}>
  <div
    class="relative size-full max-w-md overflow-hidden select-none"
    class:paused={isPaused || isHeld || isHidden || isChoosing}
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
            <span
              class="bar block h-full origin-left bg-current rtl:origin-right"
              style:animation-duration="{seconds}s"
              onanimationend={() => go(1)}
            ></span>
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
          icon={findTrack($chosenMusic) ? mdiMusicNote : mdiMusicNoteOff}
          aria-label={$t('recap_music')}
          onclick={() => (isChoosing = true)}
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
        <Button shape="round" color="secondary" variant="filled" href={Route.memories()}>
          {$t('recap_all_recaps')}
        </Button>
      </div>
    {/if}

    {#if isChoosing}
      <RecapMusicSheet
        selected={findTrack($chosenMusic)?.id ?? null}
        onSelect={chooseMusic}
        onClose={() => (isChoosing = false)}
      />
    {/if}
  </div>
</div>

<style>
  .bar {
    animation: bar linear both;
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

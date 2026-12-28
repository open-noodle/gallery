<script lang="ts">
  import { getImportActivity, getImportTitle } from '#lib/gallery/import/import-status.ts';
  import { takeoutImportManager as manager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { Button, CloseButton, IconButton, ProgressBar } from '@immich/ui';
  import { mdiPause, mdiPlay } from '@mdi/js';
  import { locale, t } from 'svelte-i18n';
  import { fly } from 'svelte/transition';
  import { page } from '$app/state';

  const isVisible = $derived(
    manager.stage === 'import' && page.url.pathname !== Route.import() && !assetViewerManager.isViewing,
  );

  const onbeforeunload = (event: BeforeUnloadEvent) => {
    if (manager.isRunning) {
      event.preventDefault();
    }
  };

  // A lock of its own: the upload panel releases the shared one whenever its queue is empty.
  $effect(() => {
    if (!manager.isRunning || manager.isPaused || !('wakeLock' in navigator)) {
      return;
    }
    let isActive = true;
    let lock: WakeLockSentinel | undefined;
    const acquire = async () => {
      if (document.visibilityState !== 'visible') {
        return;
      }
      try {
        // eslint-disable-next-line tscompat/tscompat -- checked above
        const next = await navigator.wakeLock.request('screen');
        if (isActive) {
          lock = next;
        } else {
          // eslint-disable-next-line tscompat/tscompat
          await next.release();
        }
      } catch {
        // The import still runs, the computer may just go to sleep.
      }
    };
    const onVisibilityChange = () => void acquire();
    onVisibilityChange();
    // The browser drops the lock whenever the tab is hidden.
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      isActive = false;
      document.removeEventListener('visibilitychange', onVisibilityChange);
      void lock?.release();
    };
  });
</script>

<svelte:window {onbeforeunload} />

{#if isVisible}
  <section
    transition:fly={{ y: 100, duration: 250 }}
    aria-label={$t(getImportTitle(manager))}
    data-testid="takeout-import-panel"
    class="fixed inset-x-4 bottom-4 z-50 mx-auto flex max-w-sm flex-col gap-2 rounded-2xl border bg-light p-4 text-sm shadow-lg"
  >
    <div class="flex items-center gap-2">
      <div class="min-w-0 flex-1">
        <p class="truncate font-semibold">{$t(getImportTitle(manager))}</p>
        <p class="truncate text-xs text-muted tabular-nums">
          {$t('import_progress_count', {
            values: {
              done: manager.processed.toLocaleString($locale ?? undefined),
              total: manager.total.toLocaleString($locale ?? undefined),
            },
          })}
          {#if manager.isRunning}· {getImportActivity($t, manager, $locale ?? undefined)}{/if}
        </p>
      </div>
      {#if manager.phase === 'uploading'}
        <IconButton
          icon={manager.isPaused ? mdiPlay : mdiPause}
          shape="round"
          variant="ghost"
          color="secondary"
          size="small"
          aria-label={$t(manager.isPaused ? 'import_resume' : 'import_pause')}
          onclick={() => (manager.isPaused ? manager.resume() : manager.pause())}
        />
      {/if}
      <Button size="small" variant="ghost" href={Route.import()}>{$t('import_panel_open')}</Button>
      {#if manager.phase === 'done' && !manager.hasProblems}
        <CloseButton size="small" onclick={() => manager.reset()} />
      {/if}
    </div>
    {#if manager.isRunning}
      <ProgressBar
        progress={manager.total > 0 ? manager.processed / manager.total : 0}
        size="tiny"
        animate={false}
        aria-label={$t(getImportTitle(manager))}
      />
    {/if}
  </section>
{/if}

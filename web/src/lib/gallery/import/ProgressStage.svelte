<script lang="ts">
  import ImportFailures from '#lib/gallery/import/ImportFailures.svelte';
  import { getImportActivity, getImportTitle } from '#lib/gallery/import/import-status.ts';
  import { takeoutImportManager as manager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { getByteUnitString } from '#lib/utils/byte-units.ts';
  import { Button, Icon, ProgressBar } from '@immich/ui';
  import {
    mdiAlertCircleOutline,
    mdiCheckCircleOutline,
    mdiPause,
    mdiPlay,
    mdiRefresh,
    mdiStop,
    mdiStopCircleOutline,
  } from '@mdi/js';
  import { locale, t } from 'svelte-i18n';

  const { phase, hasProblems } = $derived(manager);
  const outcome = $derived.by(() => {
    if (phase === 'stopped') {
      return { icon: mdiStopCircleOutline, class: 'bg-primary/10 text-primary' };
    }
    return hasProblems
      ? { icon: mdiAlertCircleOutline, class: 'bg-warning/10 text-warning' }
      : { icon: mdiCheckCircleOutline, class: 'bg-success/10 text-success' };
  });
  const number = $derived((value: number) => value.toLocaleString($locale ?? undefined));

  const figures = $derived(
    [
      { id: 'imported', label: $t('import_status_imported'), value: manager.imported },
      { id: 'duplicates', label: $t('import_status_duplicates'), value: manager.duplicates },
      { id: 'trashed', label: $t('import_status_trashed'), value: manager.trashed },
      { id: 'failed', label: $t('import_status_failed'), value: manager.failures.size },
      { id: 'albums', label: $t('import_status_albums'), value: manager.albumsDone },
    ].filter(({ id, value }) => (id === 'albums' ? phase === 'done' : id !== 'trashed' || value > 0)),
  );
</script>

<div class="mx-auto flex w-full max-w-2xl flex-col gap-6">
  <div class="flex flex-col items-center gap-3 text-center">
    {#if !manager.isRunning}
      <span class="grid size-16 place-items-center rounded-full {outcome.class}">
        <Icon icon={outcome.icon} size="36" />
      </span>
    {/if}
    <h2 class="text-xl font-semibold" data-testid="import-title">{$t(getImportTitle(manager))}</h2>
    {#if manager.isRunning}
      <p class="text-sm text-muted">{$t('import_keep_tab_open')}</p>
    {:else if phase === 'stopped'}
      <p class="text-sm text-muted">
        {$t(manager.albumsUpToDate ? 'import_stopped_albums_body' : 'import_stopped_body')}
      </p>
    {/if}
  </div>

  {#if phase !== 'done'}
    <div class="flex flex-col gap-2">
      <ProgressBar
        progress={manager.total > 0 ? manager.processed / manager.total : 0}
        size="small"
        animate={false}
        aria-label={$t(getImportTitle(manager))}
      />
      <div class="flex justify-between gap-4 text-sm text-muted tabular-nums">
        <span data-testid="import-count">
          {$t('import_progress_count', {
            values: { done: number(manager.processed), total: number(manager.total) },
          })}
        </span>
        {#if manager.isRunning}
          <span class="text-end" data-testid="import-activity">
            {getImportActivity($t, manager, $locale ?? undefined)}
            {#if manager.bytesPerSecond && phase === 'uploading' && !manager.isPaused}
              · {$t('import_speed', {
                values: { speed: getByteUnitString(manager.bytesPerSecond, $locale ?? undefined) },
              })}
            {/if}
          </span>
        {/if}
      </div>
      <p class="h-5 truncate text-sm text-muted">{manager.currentItem?.name ?? manager.currentAlbum}</p>
    </div>
  {/if}

  <dl class="flex flex-wrap justify-center gap-x-10 gap-y-4 rounded-2xl bg-subtle p-5 text-center">
    {#each figures as { id, label, value } (id)}
      <div class="flex flex-col-reverse" data-testid="status-{id}">
        <dt class="text-xs text-muted">{label}</dt>
        <dd class="text-2xl font-semibold tabular-nums {id === 'failed' && value > 0 ? 'text-danger' : ''}">
          {number(value)}
        </dd>
      </div>
    {/each}
  </dl>

  <ImportFailures />

  <div class="flex flex-wrap justify-center gap-3">
    {#if phase === 'uploading'}
      {#if manager.isPaused}
        <Button leadingIcon={mdiPlay} onclick={() => manager.resume()}>{$t('import_resume')}</Button>
      {:else}
        <Button
          variant="outline"
          leadingIcon={mdiPause}
          disabled={manager.isStopping}
          onclick={() => manager.pause()}
          data-testid="pause-button"
        >
          {$t('import_pause')}
        </Button>
      {/if}
      <Button
        variant="ghost"
        color="danger"
        leadingIcon={mdiStop}
        disabled={manager.isStopping}
        onclick={() => manager.stop()}
      >
        {$t('import_stop')}
      </Button>
    {:else if phase === 'stopped'}
      <Button leadingIcon={mdiPlay} onclick={() => manager.continue()}>{$t('continue')}</Button>
      <Button variant="outline" color="secondary" onclick={() => manager.reset()}>{$t('import_start_over')}</Button>
    {:else if phase === 'done'}
      {#if hasProblems}
        <Button leadingIcon={mdiRefresh} onclick={() => manager.retry()}>{$t('import_retry_failed')}</Button>
      {/if}
      <Button variant={hasProblems ? 'outline' : 'filled'} href={Route.photos()}>{$t('import_view_photos')}</Button>
      <Button variant="outline" href={Route.albums()}>{$t('import_view_albums')}</Button>
      <Button variant="ghost" color="secondary" onclick={() => manager.reset()}>{$t('import_more')}</Button>
    {/if}
  </div>
</div>

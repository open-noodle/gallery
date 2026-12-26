<script lang="ts">
  import ImportNotice from '#lib/gallery/import/ImportNotice.svelte';
  import TakeoutGuide from '#lib/gallery/import/TakeoutGuide.svelte';
  import TakeoutSourceRow from '#lib/gallery/import/TakeoutSourceRow.svelte';
  import { findMissingParts, readPickedFiles, readPickedFolder } from '#lib/gallery/import/takeout-sources.ts';
  import { takeoutImportManager as manager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { Button, CloseButton, Icon } from '@immich/ui';
  import {
    mdiAlertOutline,
    mdiArrowRight,
    mdiFolderOpenOutline,
    mdiHistory,
    mdiTrayArrowDown,
    mdiZipBoxOutline,
  } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = { isDragging: boolean };

  let { isDragging }: Props = $props();

  let archiveInput = $state<HTMLInputElement>();
  let folderInput = $state<HTMLInputElement>();

  const missingParts = $derived(findMissingParts(manager.sources.map(({ name }) => name)));
  const isEmpty = $derived(manager.sources.length > 0 && !manager.isScanning && manager.total === 0);

  const pick = (read: typeof readPickedFiles) => (event: Event & { currentTarget: HTMLInputElement }) => {
    manager.addSources(read(event.currentTarget.files ?? []));
    event.currentTarget.value = '';
  };
</script>

<div class="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_20rem]">
  <div class="flex min-w-0 flex-col gap-4">
    {#if manager.unfinished}
      <ImportNotice icon={mdiHistory} color="primary">
        <p class="font-semibold">{$t('import_unfinished_title')}</p>
        <p>{$t('import_unfinished_body', { values: { ...manager.unfinished } })}</p>
        {#snippet actions()}
          <CloseButton size="small" onclick={() => manager.dismissUnfinished()} />
        {/snippet}
      </ImportNotice>
    {/if}

    <div
      data-testid="drop-zone"
      data-dragging={isDragging}
      class="flex flex-col items-center gap-4 rounded-2xl border-2 border-dashed px-6 text-center transition-colors
        {manager.sources.length > 0 ? 'py-6' : 'py-14'} {isDragging ? 'border-primary bg-primary/10' : ''}"
    >
      <Icon icon={mdiTrayArrowDown} size="40" class={isDragging ? 'text-primary' : 'text-muted'} />
      <div>
        <p class="font-semibold">{$t('import_drop_title')}</p>
        <p class="text-sm text-muted">{$t('import_drop_hint')}</p>
      </div>
      <div class="flex flex-wrap justify-center gap-3">
        <Button leadingIcon={mdiZipBoxOutline} onclick={() => archiveInput?.click()}>
          {$t('import_select_archives')}
        </Button>
        <Button variant="outline" leadingIcon={mdiFolderOpenOutline} onclick={() => folderInput?.click()}>
          {$t('import_select_folder')}
        </Button>
      </div>
      <input
        bind:this={archiveInput}
        type="file"
        accept=".zip,.tgz,.gz"
        multiple
        hidden
        onchange={pick(readPickedFiles)}
      />
      <input bind:this={folderInput} type="file" webkitdirectory hidden onchange={pick(readPickedFolder)} />
    </div>

    {#if manager.unsupported.length > 0}
      <ImportNotice icon={mdiAlertOutline}>
        {$t('import_unsupported', { values: { files: manager.unsupported.slice(0, 3).join(', ') } })}
      </ImportNotice>
    {/if}

    {#if missingParts.length > 0}
      <ImportNotice icon={mdiAlertOutline}>
        <p>{$t('import_missing_parts')}</p>
        <p class="mt-1 text-muted">{missingParts.slice(0, 10).join(', ')}{missingParts.length > 10 ? '…' : ''}</p>
      </ImportNotice>
    {/if}

    {#if isEmpty}
      <ImportNotice icon={mdiAlertOutline}>{$t('import_nothing_found')}</ImportNotice>
    {/if}

    {#if manager.sources.length > 0}
      <ul class="flex flex-col gap-2" data-testid="takeout-sources">
        {#each manager.sources as source (source.id)}
          <TakeoutSourceRow {source} onRemove={() => manager.removeSource(source.id)} />
        {/each}
      </ul>
      <div class="flex justify-end">
        <Button
          data-testid="next-button"
          trailingIcon={mdiArrowRight}
          disabled={!manager.canReview}
          loading={manager.isScanning}
          onclick={() => manager.review()}
        >
          {$t('import_step_review')}
        </Button>
      </div>
    {/if}
  </div>

  <TakeoutGuide />
</div>

<script lang="ts">
  import type { TakeoutSource } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { getByteUnitString } from '#lib/utils/byte-units.ts';
  import { Icon, IconButton, ProgressBar } from '@immich/ui';
  import { mdiClose, mdiFileMultipleOutline, mdiFolderOutline, mdiZipBoxOutline } from '@mdi/js';
  import { locale, t } from 'svelte-i18n';

  type Props = { source: TakeoutSource; onRemove: () => void };

  let { source, onRemove }: Props = $props();

  const icons = {
    zip: mdiZipBoxOutline,
    tgz: mdiZipBoxOutline,
    folder: mdiFolderOutline,
    files: mdiFileMultipleOutline,
  };
  const count = $derived(source.mediaCount);
  const status = $derived.by(() => {
    switch (source.status) {
      case 'waiting': {
        return $t('import_source_waiting');
      }
      case 'error': {
        return $t('import_source_error');
      }
      case 'scanning': {
        return $t('import_source_scanning', { values: { count } });
      }
      case 'ready': {
        return $t('import_source_ready', { values: { count } });
      }
    }
  });
</script>

<li class="flex items-center gap-3 rounded-2xl bg-subtle py-2 ps-4 pe-2" data-status={source.status}>
  <Icon icon={icons[source.kind]} size="24" class="shrink-0 text-muted" />
  <div class="min-w-0 flex-1">
    <p class="truncate text-sm font-medium" title={source.name}>
      {source.kind === 'files' ? $t('import_source_files') : source.name}
    </p>
    <p class="text-xs {source.status === 'error' ? 'text-danger' : 'text-muted'}">
      {status}{#if source.size > 0}&nbsp;· {getByteUnitString(source.size, $locale ?? undefined)}{/if}
    </p>
    {#if source.status === 'scanning'}
      <ProgressBar
        progress={source.progress}
        size="tiny"
        animate={false}
        containerClass="mt-1.5"
        aria-label={source.name}
      />
    {/if}
  </div>
  <IconButton
    icon={mdiClose}
    shape="round"
    variant="ghost"
    color="secondary"
    size="small"
    aria-label={$t('import_source_remove', { values: { name: source.name } })}
    onclick={onRemove}
  />
</li>

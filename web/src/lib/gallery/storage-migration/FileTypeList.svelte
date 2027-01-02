<script lang="ts">
  import {
    fileTypes,
    type ChosenFileTypes,
    type StoredFiles,
  } from '#lib/gallery/storage-migration/storage-migration.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { Checkbox } from '@immich/ui';
  import { t } from 'svelte-i18n';

  type Props = {
    chosen: ChosenFileTypes;
    /** The files of each type that can move. */
    files: StoredFiles;
  };

  let { chosen = $bindable(), files }: Props = $props();

  const id = $props.id();
</script>

<div class="grid grid-cols-[repeat(auto-fit,minmax(min(340px,100%),1fr))] gap-x-2.5 gap-y-2">
  {#each fileTypes as { type, label, description } (type)}
    <label
      class={[
        'flex min-h-14 cursor-pointer items-center gap-3 rounded-lg border px-3.5 py-2',
        chosen[type]
          ? 'border-gray-300 dark:border-gray-700'
          : 'border-gray-200 bg-gray-50 dark:border-gray-800 dark:bg-gray-950',
      ]}
    >
      <Checkbox
        size="tiny"
        shape="rectangle"
        class="rounded-[5px]"
        bind:checked={chosen[type]}
        aria-labelledby="{id}-{type}"
        aria-describedby="{id}-{type}-description"
      />
      <span class="flex min-w-0 flex-1 flex-col">
        <span id="{id}-{type}" class="text-sm font-medium">{$t(label)}</span>
        <span id="{id}-{type}-description" class="text-xs/[17px] text-muted">{$t(description)}</span>
      </span>
      <span class={['text-sm font-medium tabular-nums', !chosen[type] && 'text-muted']}>
        {files.fileCounts[type].toLocaleString($locale)}
      </span>
    </label>
  {/each}
</div>

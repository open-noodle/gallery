<script lang="ts">
  import type { PaletteTag } from '#lib/managers/global-search-manager.svelte.ts';
  import { Icon } from '@immich/ui';
  import { mdiTag } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    item: PaletteTag;
  }
  let { item }: Props = $props();

  // A nested tag shows its parent path, so `travel/japan` and a top-level `japan` differ (#915).
  const parentPath = $derived(item.value?.includes('/') ? item.value.slice(0, item.value.lastIndexOf('/')) : '');
  // Someone else's tag, reached through a space, names its owner, so it differs from the viewer's own of that name.
  const owner = $derived(item.isOthers ? item.ownerName || $t('shared') : '');
  const subtitle = $derived([parentPath, owner].filter(Boolean).join(' · '));
</script>

<div
  class="flex h-[52px] items-center gap-3 rounded-lg px-3 py-2 transition-colors duration-80 ease-out group-data-selected:bg-primary/10"
>
  <div class="flex size-8 items-center justify-center rounded-md bg-subtle/40">
    {#if item.color}
      <span class="size-2 rounded-full" style:background-color={item.color}></span>
    {:else}
      <Icon icon={mdiTag} size="1.125em" class="text-gray-500 dark:text-gray-400" />
    {/if}
  </div>
  <div class="min-w-0 flex-1">
    <div class="truncate text-sm font-medium">{item.name}</div>
    {#if subtitle}
      <div class="truncate text-xs text-gray-500 dark:text-gray-400" data-testid="tag-subtitle">{subtitle}</div>
    {/if}
  </div>
</div>

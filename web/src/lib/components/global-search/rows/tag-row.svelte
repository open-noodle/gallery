<script lang="ts">
  import type { PaletteTag } from '#lib/managers/global-search-manager.svelte.ts';
  import { tagSubtitle } from '#lib/utils/palette-tag.ts';
  import { Icon } from '@immich/ui';
  import { mdiTag } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    item: PaletteTag;
  }
  let { item }: Props = $props();

  // Parent path and, for someone else's tag, its owner: tags sharing a name differ (#915).
  const subtitle = $derived(tagSubtitle(item, $t('shared')));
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

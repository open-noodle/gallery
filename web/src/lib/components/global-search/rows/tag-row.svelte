<script lang="ts">
  import type { TagResponseDto } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiTag } from '@mdi/js';

  interface Props {
    item: TagResponseDto;
  }
  let { item }: Props = $props();

  // A nested tag shows its parent path, so `travel/japan` and a top-level `japan` differ (#915).
  const parentPath = $derived(item.value?.includes('/') ? item.value.slice(0, item.value.lastIndexOf('/')) : '');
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
    {#if parentPath}
      <div class="truncate text-xs text-gray-500 dark:text-gray-400" data-testid="tag-parent-path">{parentPath}</div>
    {/if}
  </div>
</div>

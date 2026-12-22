<script lang="ts">
  import { loadTakeoutThumbnail } from '#lib/gallery/import/takeout-thumbnail.ts';
  import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';
  import { Icon } from '@immich/ui';
  import { mdiImageMultipleOutline } from '@mdi/js';

  type Props = { item?: TakeoutMediaItem };

  let { item }: Props = $props();

  let url = $state<string>();

  // Read from the zip only once the row scrolls into view.
  const loadWhenVisible = (node: HTMLElement) => {
    const controller = new AbortController();
    let loaded: string | undefined;
    const observer = new IntersectionObserver(([{ isIntersecting }]) => {
      if (!isIntersecting || !item) {
        return;
      }
      observer.disconnect();
      void loadTakeoutThumbnail(item, controller.signal).then((result) => {
        loaded = result;
        url = result;
      });
    });
    observer.observe(node);

    return () => {
      observer.disconnect();
      controller.abort();
      if (loaded) {
        URL.revokeObjectURL(loaded);
      }
    };
  };
</script>

<span
  class="grid size-12 shrink-0 place-items-center overflow-hidden rounded-lg bg-primary/10 text-primary"
  aria-hidden="true"
  {@attach loadWhenVisible}
>
  {#if url}
    <img src={url} alt="" draggable="false" class="size-full object-cover" />
  {:else}
    <Icon icon={mdiImageMultipleOutline} size="20" class="opacity-70" />
  {/if}
</span>

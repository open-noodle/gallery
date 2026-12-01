<script lang="ts">
  import { initials } from './graph.ts';

  type Props = {
    name: string;
    url?: string;
    isPlaceholder?: boolean;
    isDeceased?: boolean;
    class?: string;
  };
  let { name, url, isPlaceholder = false, isDeceased = false, class: className = 'size-10 text-sm' }: Props = $props();

  let failedUrl = $state<string>();
  const shownUrl = $derived(url === failedUrl ? undefined : url);
  const tone = $derived.by(() => {
    if (isPlaceholder) {
      return 'border-2 border-dashed border-gray-300 bg-light text-gray-500 dark:border-gray-700';
    }
    if (shownUrl) {
      return 'bg-gray-200 dark:bg-gray-800';
    }
    return isDeceased
      ? 'bg-gray-200 text-gray-600 dark:bg-gray-700 dark:text-gray-200'
      : 'family-initials text-primary';
  });
</script>

<span
  class="flex shrink-0 items-center justify-center overflow-hidden rounded-full {tone} {className}"
  aria-hidden="true"
>
  {#if shownUrl}
    <img
      src={shownUrl}
      alt=""
      draggable="false"
      loading="lazy"
      class="size-full object-cover"
      onerror={() => (failedUrl = shownUrl)}
    />
  {:else if isPlaceholder}
    <span>–</span>
  {:else}
    <span class="font-medium tracking-tight">{initials(name) || '?'}</span>
  {/if}
</span>

<style>
  /* Opaque, so a line that runs behind a portrait does not show through it. */
  .family-initials {
    background: color-mix(in srgb, var(--color-primary) 12%, var(--color-light));
  }
</style>

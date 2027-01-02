<script lang="ts">
  import type { Snippet } from 'svelte';

  type Props = {
    /** The sections of the card, one element each. */
    children: Snippet;
  };

  const { children }: Props = $props();
</script>

<section
  class="divide-y divide-gray-200 overflow-clip rounded-2xl border border-gray-200 bg-white shadow-sm dark:divide-gray-700 dark:border-gray-700 dark:bg-gray-900"
>
  {@render children()}
</section>

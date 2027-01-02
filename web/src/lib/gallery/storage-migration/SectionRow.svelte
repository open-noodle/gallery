<script lang="ts">
  import type { Snippet } from 'svelte';

  type Props = {
    /** Labels the control of the row. The description gets the same id with `-description`. */
    id: string;
    title: string;
    description: string;
    /** The control of the row, beside the text or below it where there is no room. */
    children?: Snippet;
  };

  const { id, title, description, children }: Props = $props();
</script>

<div class="flex flex-wrap items-center justify-between gap-x-6 gap-y-3 px-6 py-5">
  <div class="flex min-w-0 flex-[1_1_320px] flex-col gap-1">
    <h2 {id} class="text-[17px]/6 font-semibold">{title}</h2>
    <p id="{id}-description" class="text-[13px]/[19px] text-pretty text-muted">{description}</p>
  </div>
  {@render children?.()}
</div>

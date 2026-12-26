<script lang="ts">
  import CreationCard from '#lib/gallery/creations/CreationCard.svelte';
  import { creationsQuery } from '#lib/gallery/creations/creation.query.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { ImageCarousel } from '@immich/ui';
  import type { ComponentProps } from 'svelte';

  /** ImageCarousel for the memories of the day, with the creations after them. */
  let { items, child: memory, ...rest }: ComponentProps<typeof ImageCarousel> = $props();

  const creations = createQuery(creationsQuery);
  const all = $derived([
    ...items,
    // Only the id counts: the card draws the creation itself.
    ...(creations.data ?? []).map(({ id }) => ({ id, title: '', href: '', src: '' })),
  ]);
</script>

<ImageCarousel items={all} {...rest}>
  {#snippet child(item)}
    {const creation = $derived(creations.data?.find(({ id }) => id === item.id))}
    {#if creation}
      <CreationCard {creation} />
    {:else}
      {@render memory?.(item)}
    {/if}
  {/snippet}
</ImageCarousel>

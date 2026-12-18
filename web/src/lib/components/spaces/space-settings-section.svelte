<script lang="ts">
  import { Text } from '@immich/ui';
  import type { Snippet } from 'svelte';

  // One section of a Space's Settings tab: a title, an optional line under it, then its settings.
  interface Props {
    title: string;
    description?: string;
    testId: string;
    children: Snippet;
  }

  let { title, description, testId, children }: Props = $props();
</script>

<section class="flex flex-col gap-5" data-testid={testId}>
  <div>
    <Text size="large" fontWeight="medium">{title}</Text>
    {#if description}
      <Text size="small" color="muted">{description}</Text>
    {/if}
  </div>
  {@render children()}
</section>

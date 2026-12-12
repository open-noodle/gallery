<script lang="ts">
  import { TooltipProvider, type ActionItem } from '@immich/ui';
  import type { Snippet } from 'svelte';

  // A page layout stand-in that lists the titles of the header actions it would offer, so a page test can check
  // which actions pass their `$if`.
  interface Props {
    title?: string;
    actions?: ActionItem[];
    children?: Snippet;
  }

  let { title, actions = [], children }: Props = $props();
  const offered = $derived(
    actions
      .filter((action) => action.$if?.() ?? true)
      .map((action) => action.title)
      .join(','),
  );
</script>

<TooltipProvider>
  <div data-testid="user-page-layout" data-title={title}>
    <div data-testid="page-actions">{offered}</div>
    {@render children?.()}
  </div>
</TooltipProvider>

<script lang="ts">
  import { Command } from 'bits-ui';
  import type { ComponentProps } from 'svelte';
  import GlobalSearchSection from '../../global-search-section.svelte';

  let props: ComponentProps<typeof GlobalSearchSection<{ id: string }>> = $props();
</script>

<Command.Root>
  <Command.List>
    <GlobalSearchSection {...props} />
  </Command.List>
</Command.Root>

<script lang="ts">
  import type { PhoneBar } from '#lib/components/filter-panel/phone-bar.svelte.ts';
  import { usePhoneViewport } from '#lib/components/filter-panel/phone-viewport.svelte.ts';
  import ScopedSearch from '#lib/components/search/scoped-search.svelte';

  /** The page's search field in its phone form (the whole page, the field at the top), opened by the floating bar's magnifier. */
  interface Props {
    bar: PhoneBar;
  }

  let { bar }: Props = $props();

  const phone = usePhoneViewport();
  let field = $state<ScopedSearch>();
  const search = $derived(phone.current ? bar.search : undefined);

  $effect(() => {
    bar.openSearch = field ? () => void field?.show() : undefined;
    return () => (bar.openSearch = undefined);
  });
  $effect(() => {
    if (!search) {
      bar.searchOpen = false;
    }
  });
</script>

{#if search}
  <ScopedSearch variant="page" {...search} bind:open={bar.searchOpen} bind:this={field} />
{/if}

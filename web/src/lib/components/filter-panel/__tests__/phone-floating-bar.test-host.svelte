<script lang="ts">
  import { setPhoneBar, type PhoneBar } from '#lib/components/filter-panel/phone-bar.svelte.ts';
  import PhoneFloatingBar from '#lib/components/filter-panel/phone-floating-bar.svelte';
  import type { TimelineGrouping } from '#lib/managers/timeline-manager/types.ts';

  interface Props {
    bar: PhoneBar;
    grouping?: TimelineGrouping;
    sizeControl?: boolean;
  }

  let { bar, grouping, sizeControl }: Props = $props();
  // svelte-ignore state_referenced_locally
  setPhoneBar(bar);
</script>

<PhoneFloatingBar {grouping} {sizeControl} onGroupingChange={() => {}} />

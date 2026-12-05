<script lang="ts">
  import SpaceMemberSettings from '#lib/components/spaces/space-member-settings.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import type { PageData } from './$types';

  let { data }: { data: PageData } = $props();
  const member = $derived(data.members.find(({ userId }) => userId === authManager.user.id));
</script>

<div class="mx-auto w-full max-w-3xl p-4">
  {#if member}
    <!-- Keyed by space: the switches start from this space's member row. -->
    {#key data.space.id}
      <SpaceMemberSettings space={data.space} {member} />
    {/key}
  {/if}
</div>

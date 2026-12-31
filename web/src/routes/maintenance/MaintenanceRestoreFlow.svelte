<script lang="ts">
  import RestoreFlowDetectInstall from './RestoreFlowDetectInstall.svelte';
  import RestoreFlowIntro from './RestoreFlowIntro.svelte';
  import RestoreFlowSelectBackup from './RestoreFlowSelectBackup.svelte';

  type Props = {
    end: () => void;
    expectedVersion: string;
  };

  const { end, expectedVersion }: Props = $props();

  let stage: 'overview' | 'detect-install' | 'select-backup' = $state('overview');
</script>

{#if stage === 'overview'}
  <RestoreFlowIntro flowToDatabase={() => (stage = 'detect-install')} {end} />
{:else if stage === 'detect-install'}
  <RestoreFlowDetectInstall next={() => (stage = 'select-backup')} previous={() => (stage = 'overview')} />
{:else if stage === 'select-backup'}
  <RestoreFlowSelectBackup previous={() => (stage = 'detect-install')} {end} {expectedVersion} />
{/if}

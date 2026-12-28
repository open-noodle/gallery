<script lang="ts">
  import FilesStage from '#lib/gallery/import/FilesStage.svelte';
  import ImportSteps from '#lib/gallery/import/ImportSteps.svelte';
  import ProgressStage from '#lib/gallery/import/ProgressStage.svelte';
  import ReviewStage from '#lib/gallery/import/ReviewStage.svelte';
  import { hasFiles, readTransfer } from '#lib/gallery/import/takeout-sources.ts';
  import { takeoutImportManager as manager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { Container, toastManager } from '@immich/ui';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  let isDragging = $state(false);

  onMount(() => manager.open());

  /**
  Files dropped or pasted anywhere on this page are Takeout parts. The app-wide upload overlay
  listens on the body and would take them first: it refuses zips, and uploads a folder without its
  albums and dates. Capturing on the window keeps them from reaching it.
  */
  const claim = (event: Event, transfer: DataTransfer | null): transfer is DataTransfer => {
    if (!hasFiles(transfer)) {
      return false;
    }
    event.preventDefault();
    event.stopPropagation();
    return true;
  };

  const add = async (transfer: DataTransfer) => {
    if (manager.stage !== 'files') {
      return;
    }
    try {
      manager.addSources(await readTransfer(transfer));
    } catch (error) {
      console.error('Failed to read the dropped files', error);
      toastManager.danger($t('import_source_error'));
    }
  };

  const ondragcapture = (event: DragEvent) => {
    if (claim(event, event.dataTransfer)) {
      isDragging = true;
    }
  };

  const ondragleavecapture = (event: DragEvent) => {
    // Leaving the window, rather than moving between elements in it.
    if (claim(event, event.dataTransfer) && !event.relatedTarget) {
      isDragging = false;
    }
  };

  const ondropcapture = (event: DragEvent) => {
    if (claim(event, event.dataTransfer)) {
      isDragging = false;
      void add(event.dataTransfer!);
    }
  };

  const onpastecapture = (event: ClipboardEvent) => {
    if (claim(event, event.clipboardData)) {
      void add(event.clipboardData!);
    }
  };
</script>

<svelte:window
  ondragentercapture={ondragcapture}
  ondragovercapture={ondragcapture}
  {ondragleavecapture}
  {ondropcapture}
  {onpastecapture}
/>

<Container size="large" center>
  <div class="flex flex-col gap-8 pt-6 {manager.stage === 'review' ? '' : 'pb-10'}">
    <ImportSteps stage={manager.stage} isDone={manager.phase === 'done'} />
    {#if manager.stage === 'files'}
      <FilesStage {isDragging} />
    {:else if manager.stage === 'review'}
      <ReviewStage />
    {:else}
      <ProgressStage />
    {/if}
  </div>
</Container>

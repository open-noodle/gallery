<script lang="ts">
  import type { ImportStage } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { Icon } from '@immich/ui';
  import { mdiCheck } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = { stage: ImportStage; isDone?: boolean };

  let { stage, isDone = false }: Props = $props();

  const steps = [
    { stage: 'files', label: 'import_step_files' },
    { stage: 'review', label: 'import_step_review' },
    { stage: 'import', label: 'import_step_import' },
  ] as const;
  const current = $derived(steps.findIndex((step) => step.stage === stage));
</script>

<ol class="flex items-center gap-2 text-sm sm:gap-3" data-testid="import-steps">
  {#each steps as step, index (step.stage)}
    {const isComplete = $derived(index < current || isDone)}
    {#if index > 0}
      <li
        aria-hidden="true"
        class="h-0.5 w-6 rounded-full sm:w-12 {index <= current ? 'bg-primary' : 'bg-subtle'}"
      ></li>
    {/if}
    <li
      class="flex items-center gap-2 {index <= current ? 'text-dark' : 'text-muted'}"
      aria-current={index === current ? 'step' : undefined}
    >
      <span
        class="grid size-6 place-items-center rounded-full text-xs font-semibold {isComplete
          ? 'bg-primary/15 text-primary'
          : index === current
            ? 'bg-primary text-light'
            : 'bg-subtle'}"
      >
        {#if isComplete}<Icon icon={mdiCheck} size="14" />{:else}{index + 1}{/if}
      </span>
      <!-- Three names side by side do not fit on a phone in every language. -->
      <span class={index === current ? 'font-semibold' : 'max-sm:sr-only'}>{$t(step.label)}</span>
    </li>
  {/each}
</ol>

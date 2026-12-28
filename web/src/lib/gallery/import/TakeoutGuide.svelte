<script lang="ts">
  import { Button } from '@immich/ui';
  import { mdiOpenInNew } from '@mdi/js';
  import { t } from 'svelte-i18n';

  const steps = ['import_guide_select', 'import_guide_format', 'import_guide_wait', 'import_guide_download'] as const;
</script>

<section class="flex flex-col gap-4 rounded-2xl bg-subtle p-5" aria-labelledby="takeout-guide-title">
  <h2 id="takeout-guide-title" class="font-semibold">{$t('import_guide_title')}</h2>
  <ol class="flex flex-col gap-3 text-sm">
    {#each steps as step, index (step)}
      <li class="flex gap-3">
        <span
          class="grid size-6 shrink-0 place-items-center rounded-full bg-primary/15 text-xs font-semibold text-primary"
          aria-hidden="true"
        >
          {index + 1}
        </span>
        <span class="pt-0.5">{$t(step)}</span>
      </li>
    {/each}
  </ol>
  <Button
    href="https://takeout.google.com"
    target="_blank"
    rel="noopener noreferrer"
    variant="outline"
    size="small"
    trailingIcon={mdiOpenInNew}
    class="self-start"
  >
    {$t('import_guide_open')}
  </Button>
</section>

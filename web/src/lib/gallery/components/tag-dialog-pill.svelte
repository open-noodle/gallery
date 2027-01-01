<script lang="ts">
  // The tag dialog's pill (`$lib/modals/AssetTagModal.svelte`): upstream's TagPill, or, without `onRemove`, the same
  // label with no remove button, for a tag of another user that is on the photo
  // (specs/2026-12-12-tag-picker-own-tag-design.md, "Remove control").
  import TagPill from '#lib/components/shared-components/TagPill.svelte';
  import { Tooltip } from '@immich/ui';
  import type { ComponentProps } from 'svelte';

  type Props = Omit<ComponentProps<typeof TagPill>, 'onRemove'> & { onRemove?: () => void };

  let { label, partial, tooltipText, onRemove }: Props = $props();
</script>

{#if onRemove}
  <TagPill {label} {partial} {tooltipText} {onRemove} />
{:else}
  <Tooltip text={tooltipText || null} delayDuration={300}>
    {#snippet child({ props })}
      <span
        {...props}
        class="inline-block h-min rounded-full px-3 py-1 text-center leading-none whitespace-nowrap text-gray-100 dark:text-immich-dark-gray {partial
          ? 'bg-gray-500'
          : 'bg-primary'}"
        data-testid="tag-pill-label"
      >
        <p class="text-sm">{label}</p>
      </span>
    {/snippet}
  </Tooltip>
{/if}

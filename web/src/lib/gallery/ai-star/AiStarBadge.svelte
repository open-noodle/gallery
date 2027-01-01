<script lang="ts">
  import { Icon } from '@immich/ui';
  import { mdiStarFourPoints } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    asset: { isAiStarred?: boolean };
    /** On a thumbnail: another mark, the favorite heart or the archive icon, has the corner. */
    shifted?: boolean;
    /** In the viewer's bar, with its name. */
    labelled?: boolean;
  }

  let { asset, shifted = false, labelled = false }: Props = $props();
</script>

{#if asset.isAiStarred && labelled}
  <div
    class="flex items-center gap-1 rounded-full bg-white/20 px-2 py-0.5 text-xs text-white"
    title={$t('ai_stars_hint')}
    data-testid="ai-star-label"
  >
    <Icon icon={mdiStarFourPoints} size="14" class="text-amber-400" />
    <span>{$t('ai_star')}</span>
  </div>
{:else if asset.isAiStarred}
  <div
    class={[
      'absolute bottom-2 z-2 filter-[drop-shadow(0_0_1px_rgb(0_0_0/0.8))_drop-shadow(0_1px_2px_rgb(0_0_0/0.5))]',
      shifted ? 'inset-s-10' : 'inset-s-2',
    ]}
  >
    <Icon data-testid="ai-star-icon" icon={mdiStarFourPoints} size="24" class="text-amber-400" title={$t('ai_star')} />
  </div>
{/if}

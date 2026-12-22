<script lang="ts">
  import SupporterArt from '#lib/gallery/supporter/SupporterArt.svelte';
  import { formatNames, formatSupporterDay } from '#lib/gallery/supporter/supporter-amounts.ts';
  import { mark } from '#lib/gallery/supporter/supporter-art.ts';
  import { supporterManager } from '#lib/gallery/supporter/supporter-manager.svelte.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  // The Supporter / Past supporter badge, a row at the foot of the Storage card (rendered inside its bubble in BottomInfo).
  const SUPPORTER_PATH = '/supporter';
  const info = $derived(supporterManager.state);

  onMount(() => {
    void supporterManager.load();
  });

  const tip = $derived.by(() => {
    if (!info || info.badge === 'none') {
      return '';
    }
    if (info.badge === 'past') {
      return $t('supporter_thanks_title');
    }
    const date = formatSupporterDay(info.until!, $locale);
    if (info.isMine && info.supporters.length <= 1) {
      return $t('supporter_tip_you', { values: { date } });
    }
    if (info.supporters.length > 0) {
      return $t('supporter_tip_named', {
        values: { names: formatNames(info.supporters, $locale), count: info.supporters.length, date },
      });
    }
    return $t('supporter_tip_anonymous', { values: { date } });
  });
</script>

{#if info && info.badge !== 'none'}
  <div class="supporter-badge-row bg-light-100">
    <a
      class="supporter-pill"
      class:supporter-was={info.badge === 'past'}
      href={SUPPORTER_PATH}
      title={tip}
      aria-label="{info.badge === 'past' ? $t('supporter_badge_past') : $t('supporter_badge')}. {tip}"
    >
      <SupporterArt svg={mark(info.badge === 'supporter')} />
      {info.badge === 'past' ? $t('supporter_badge_past') : $t('supporter_badge')}
    </a>
  </div>
{/if}

<style>
  .supporter-badge-row {
    display: flex;
    margin-top: -0.25rem;
    padding: 0 0.75rem 0.75rem;
    font-size: 0.875rem;
  }
  .supporter-pill {
    display: flex;
    align-items: center;
    gap: 5px;
    min-height: 32px;
    padding: 0 10px 0 6px;
    border-radius: 16px;
    font-weight: 600;
    font-size: 13px;
  }
  .supporter-pill:hover {
    background: light-dark(#f0f4f9, #28292a);
  }
  .supporter-pill.supporter-was {
    color: light-dark(#5f6368, #a5abb1);
  }
  .supporter-pill :global(svg) {
    width: 18px;
    height: 18px;
  }
</style>
